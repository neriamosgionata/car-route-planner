# AGENTS.md — MG4 EV Route Planner (Android)

> **Maintenance rule:** whenever an agent session discovers new information about this app — bugs, fixes, API drift, conventions, pitfalls, changed architecture, new features — **update this file in the same session**. If in doubt, add it. This file is the single source of truth for future sessions.

Free, account-less, ABRP-style EV route planner for MG MG4 family (51/64/XPower), with Android Auto support. Physics-based consumption model + self-calibration via OBD + real charger data (Open Charge Map). No account, no paywall.

## Build & run

```bash
./gradlew :app:assembleDebug          # build
./gradlew :app:installDebug           # build + install
./gradlew :app:lintDebug              # static analysis (keep clean)
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.mg4.routeplanner/.ui.MainActivity
```

- Gradle 8.14.3 via sdkman (`gradle wrapper` regenerated the wrapper), AGP 8.11.1, Kotlin 2.1.20, compileSdk 36, minSdk 29 (Car App Library requires 29).
- `JAVA_HOME` = `/usr/lib/jvm/java-17-openjdk-amd64` (set in `~/.bashrc`; sdkman owns Java/Gradle).
- `ANDROID_HOME=~/Android/Sdk` (cmdline-tools, platform-tools, platforms;android-36, build-tools;36.0.0).
- Test device: Samsung Galaxy A34 (SM-A346B), USB-connected, authorized.

## Architecture

```
app/src/main/java/com/mg4/routeplanner/
  ui/          MapTab (MapLibre map + bottom sheet + chargers), ObdScreen, ConfigScreen, VMs
  route/       RoutePlanner (charger-aware, ABRP-style), PlanResult/ChargingStop models
  data/        VehicleProfile registry, ConsumptionModel, CalibrationStore, EnvStore, GeoTools
  data/net/    OsrmClient, ElevationClient (open-meteo), WeatherClient, OcmClient, Geocoder (Nominatim), NetClient
  obd/         Elm327 (ELM327 serial), ObdPid, ObdService (foreground poller), ObdState
  car/         CarAppService + Session + Map/StopList/Nav screens + RouteOverlay (surface drawing, dormant)
  RouteState.kt  in-process singleton shared phone<->car
```

- Phone UI = Compose, Material3, single Activity, 3 tabs (Map / OBD / Config).
- Map tab: MapLibre `11.13.5` + OpenFreeMap liberty style (OSM). **BottomSheetScaffold** — draggable sheet: drag handle + Plan button at peek (84 dp), full controls (chips, vehicle, Chargers toggle, SoC/Max/Arrival sliders, plan summary) when dragged up. SheetState constructed manually (see API drift).
- Map layers: blue start pin, red dest pin (custom teardrop bitmaps via `MarkerIcons`), teal charger pins ≥ zoom 11 / small circles < 11 (zoom-filtered SymbolLayer+CircleLayer on one source), green stop circles, blue location dot, blue route polyline.
- Android Auto: Car App Library `1.7.0` (`androidx.car.app:app-automotive`). Car app reads `RouteState` (same process).
- Planner data flow: OSRM route → simulate drain (400 m samples) → divert at **first SoC-threshold crossing** (15%, not lowest point!) → candidate chargers (OCM) probed along the **WHOLE remaining leg** (before the crossing = charge early; after = dive below threshold, ABRP degraded mode) scored **in parallel with flat-terrain profiles** (no elevation for losers) + straight-line legB heuristic → best by arrival time (feasible-first) → commit: real elevation for the winning detour, real OSRM onward leg fetched once.
- **Adaptive backtracking (ABRP-style)**: planner is a recursion over committed legs (`PlannerSession.planLeg`). If a leg finds no usable charger — or real elevation shows the winner unreachable — the stop is **unwound** (points/state/stops/used-charger set restored) and retried with a **higher charge target** (55→65→75→85→max); if that fails, the charger is **excluded and the level re-picks a different one** (`failedChargers` set, `CommitOutcome` sealed: Solved/DeeperFailed/WinnerUnreachable); if that fails, the unwind continues one stop further up. Final resort: 40 km search radius around the threshold crossing. All profile/route/OCM results cached per plan, so retries are mostly arithmetic; `osrmCache` keys `lat,lon→lat,lon` (OSRM ~250 req/min!). Plan fails only after the whole stack is exhausted (depth ≤ 10, attempts ≤ 30 guards).
- **Candidate evaluation pitfalls**: `evaluateCandidate`'s `beats` logic must ACCEPT the first infeasible candidate as baseline (`bestForCharger == null` in the infeasible branch) — the old "first-infeasible-never-set" bug made EVERY long-leg plan fail with "no reachable charger" (the classic 15%-error!). Probes with departure SoC < 4% are skipped (`usableProbes` filter). The threshold-crossing index is ALWAYS added to the probe set (`crossAdj`) — the sparse grid misses it otherwise, and negative-SoC garbage candidates then block the focused pass. Detour = legA+legB − route REMAINING from the departure point (subtracting the whole leg understates it).
- Chargers: crossing-region probe logs (`Log.d("Planner", ...)`) are the debugging tool for plan failures; `router.project-osrm.org` DNS now points at `routing.openstreetmap.de` (OSM Germany mirror, stricter rate limits) — self-hosting is the long-term fix.

## Conventions & hard-won rules

### Locale — CRITICAL
- **Never parse back a number formatted with `"%.2f".format()`** — uses device locale; Italian devices produce commas (`45,464200`) → `toDoubleOrNull()` = null. Coordinate strings MUST use `String.format(Locale.US, "%.6f", x)`.
- Display-only formats may stay locale-aware (cosmetic).

### SoC units — fraction vs percent
- Planner, VehicleProfile (`chargeCurve`, `bufferSoc`, `thresholdSoc`, `maxChargeSoc`), UI sliders, displays: **fraction 0..1** (display with `*100`).
- OBD readings (`ObdState.readings.soc`, PIDs like FUEL_LEVEL, SOC_MG4_*): **percent 0..100** (deliberate). `tripSocDropFraction()` divides by 100.

### Consumption customization & live OBD adaptation
- **"My typical consumption"** (Config tab, per vehicle, `CalibrationStore`): user kWh/100 km target scales the physics model so its flat-90 reference (`ConsumptionModel.referenceKwhPer100km`) matches it (clamped 0.6–1.6×). OBD-learned bias refines on top.
- **Live projection** (`route/LiveProjection.kt`): while navigating with OBD, the service rewrites `RouteState.plan` every poll: live factor = actual SoC drop ÷ plan-predicted drop (per trip anchor, charging stops move the anchor), remaining stops' arrival SoC/charge minutes/ETA recomputed, and the next stop's charge target is **bumped** if the projected arrival falls below the buffer (ABRP "charge longer"). **Idempotent**: predictions always derive from the original `RoutePoint.soc` curve — never from the projection's own output.
- **Background re-plan**: every 50 km driven or 30 min (`REPLAN_EVERY_KM/MIN` in ObdService), non-interrupting — current plan stays active until the new one is ready, then swapped atomically. Inputs: current position from the plan's own geometry at the driven distance (no GPS), live SoC, live consumption factor via `RoutePlanner.setLiveConsumptionFactor` → `ConsumptionModel.biasOverride`. Driven distance = ∫ OBD speed (1 s polls). Failure keeps the current plan. Charging settings come from `RouteState.maxChargeSoc/arrivalBufferSoc` (set by PlanViewModel on plan).
- MapTab polls `RouteState.plan` every 5 s so live projections reach the phone UI; ObdScreen shows a live projection card (arrival/ETA/factor/next stops).
- **Live-loop pitfalls**: the poll tick is ~1.5-2.5 s (PID reads + delay(1000)) — distance/avg-speed MUST use the measured dt (`tickStart - lastTickMs`, clamped 0.5-3 s), not a fixed 1 s. Re-plan bookkeeping (`lastReplanKm/Ms`) is set at TRIGGER time, so a failed re-plan doesn't retrigger every poll. Publish guards: the per-poll projection checks `RouteState.plan === plan`; the long-running re-plan checks `RouteState.plan?.points === capturedPlan.points` (projections preserve the points instance, a fresh phone plan doesn't) — prevents stale results from overwriting a fresh phone plan.

### ViewModels
- ViewModels taking `Application` MUST extend `AndroidViewModel` — a plain `ViewModel` with an `(Application)` constructor crashes at runtime with "Cannot create an instance" (compile-time silent!). Same for any VM instantiated via Compose `viewModel()`.


### Dependencies / API drift (versions pinned in `gradle/libs.versions.toml`)
- **MapLibre 11 renamed packages**: `com.mapbox.*` → `org.maplibre.android.*` (MapLibreMap, MapLibre.getInstance), geojson → `org.maplibre.geojson.*` (transitive `android-sdk-geojson`). `queryRenderedFeatures(PointF, vararg layers)`. `Property.LINE_CAP_ROUND`. `style.addImage(name, Bitmap)` for custom icons.
- **Car App Library 1.4+ broke the old API**: templates moved to `androidx.car.app.navigation.model` (MapTemplate, NavigationTemplate, Trip, Step, TravelEstimate, MapController); `MapAction`/`AppHeader`/`NavigationState`/`setManeuvers`/`setSurfaceCallback` GONE. Map surface = `CarContext.getCarService(AppManager::class.java).setSurfaceCallback(...)` + `SurfaceContainer.getSurface().lockHardwareCanvas()`. `Session.onCreateScreen(Intent)` non-null; `Screen` has NO `onDestroy` (use lifecycle observer); `SurfaceCallback.onScale(scale, oldScale, focusX)` = 3 params.
- **Material3 1.3 removed `rememberBottomSheetState`** (and `rememberSheetState` is internal). Use public `SheetState(skipPartiallyExpanded, density, initialValue, confirmValueChange, skipHiddenState)` + `remember { }`.

### Native crashes
- **Any throwable inside MapLibre listener callbacks (style-loaded, camera, click) aborts the process** (`jni::PendingJavaException` → SIGABRT). Never throw in them; wrap risky calls.
- `map.addMarker(MarkerOptions())` **requires `.position(...)`** — missing position throws inside the style callback → native crash (classic bug, already fixed — keep it that way).

### Networking
- Open-meteo elevation: 429-prone. Retry twice with backoff (ElevationClient), planner falls back to flat terrain. **Cache aggressively** (profile cache by geometry — cleared per plan, weather-dependent; flat profiles for scoring — never fetch elevation for losing candidates).
- OSRM public demo ~250 req/min; candidates are evaluated with `async`/`awaitAll` (OkHttpClient is thread-safe).
- OCM API host is **`api.openchargemap.io`**, NOT `openchargemap.org` (the latter returns an HTML login page). EnvStore migrates the legacy default. OCM key configured at runtime (Config tab) — never hardcode. Charger lookups cached per probe point/radius.

### State
- `RouteState` (volatile fields) shared phone↔car. Clear `plan` AND `navigating` whenever route inputs change.
- Mid-plan staleness: snapshot ALL plan inputs (points + SoC + maxCharge + buffer) and discard the result if any changed (a `PlanRequest` data class).

### OBD
- ELM327: drain input buffer before/after each command (slow ATZ clones poison reads); ATZ timeout 5 s; treat 5 consecutive all-null polls as a dropped link.
- Service = foreground `connectedDevice` type; `BLUETOOTH_CONNECT` runtime permission on 12+; startForegroundService requires the guard.
- Trip calibration: reset trip-start SoC on every `navigating` false→true edge. A mid-trip SoC jump (charging stop) moves the anchor and sets `tripSawCharge` — calibration is then REFUSED (whole-route prediction vs partial drop mismatch); only one continuous drive calibrates.
- `PlanResult.durationMinutes` ALREADY includes all charging time — never add `stops.sumOf { chargeMinutes }` again (was double-counted in NavScreen/MapScreen summaries). `stop.arrivalMinutes` is DRIVE time only: add prior stops' charge minutes for a stop ETA.

## Tooling quirks

- Tool-output compression (headroom hook) mangles repeated file reads — **read files with `awk '{printf "%04d: %s\n", NR, $0}' file`** (line numbers defeat dedup) or `sed` slices.
- Model can't view images: verify UI via pixel analysis (Python/PIL), `uiautomator dump`, and `adb` taps. UI dumps merge Compose text nodes — find suggestion rows by bounds.
- Ad-hoc UI testing: tap coordinates shift with keyboard/insets; re-dump bounds before tapping. Bottom-sheet drag: swipe must START inside the sheet (peek strip), not on the map.
- `/tmp/opencode/` = scratch; Hermes tooling + jadx live there (ABRP RE reference, `ota-713.dis`, etc. — see `~/Downloads/apk/abrp/`).

## Hardware-gated / not yet validated

- Car map surface drawing (`RouteOverlay.kt` wired to AppManager surface, dormant) — needs a real head unit.
- MG4 SoC PID candidates (`ObdPid.SOC_MG4_A/B/C`) — use the OBD tab "Run PID test" on the real car, then hardcode the winner in `ObdService.poll`.
- Android Auto `NavigationInfo` (turn-by-turn maneuvers) — host-dependent, not implemented.

## Known limitations (by design)

- Greedy per-stop charger CHOICE (which charger) — ABRP does global DP; our backtracking only re-charges longer at chosen stops, it never re-picks a different charger for a committed stop (re-runs after unwind can pick different ones). Flat-terrain + straight-line heuristic used for candidate SCORING (committed plan is fully real, charge time recomputed with real elevation).
- Single weather sample at route midpoint; wind = 50% of surface wind.
- Charger detour distance modeled via real re-routing; no charger price/cost data.
- OSRM public demo rate limits; self-hosting (with DEM) removes elevation calls entirely.

## Testing checklist after changes

1. `./gradlew :app:assembleDebug :app:lintDebug` — zero lint errors.
2. Install + launch, watch for FATAL in `adb logcat`.
3. Map tab: search → select → pins (blue start / red dest / teal chargers) → tap pin → charger card → drag sheet up/down → plan (graceful error without OCM key; real plan with key).
4. Tabs OBD/Config smoke test.
