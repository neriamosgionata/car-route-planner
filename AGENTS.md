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

> **Workflow rule:** after creating a new app build (assembleDebug succeeds), ALWAYS auto-install it on the device (`./gradlew :app:installDebug` or `adb install -r`) in the same session, without waiting to be asked. The user wants every new build pushed to the device immediately.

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
- Map tab: MapLibre `11.13.5` + OpenFreeMap liberty style (OSM). **BottomSheetScaffold** — draggable sheet: drag handle + Plan button at peek (84 dp), full controls (chips, vehicle, Chargers toggle, SoC/Max/Charger-min/Destination sliders, plan summary) when dragged up. SheetState constructed manually (see API drift).
- Map layers: blue start pin, red dest pin (custom teardrop bitmaps via `MarkerIcons`), teal charger pins ≥ zoom 11 / small circles < 11 (zoom-filtered SymbolLayer+CircleLayer on one source), green stop circles, blue location dot, blue route polyline.
- **Charger clustering (zoom-dependent, OOM fix)**: the map source NEVER holds all cached chargers — `refreshChargers` renders per-viewport data from the DB: below zoom 14 it runs `ChargerDao.clusterBy` (SQL `GROUP BY CAST(lat/lon/cellStep AS INTEGER)`, cell size from `clusterCellKm(zoom)`: 200 km at zoom 4 → 2.2 km at zoom 13) — each row becomes one cluster circle with its TRUE count (`label` = "12.3k" style) + white count text; at zoom ≥ 14 it runs `inBounds` and shows individual pins. Cluster tap = zoom +2 toward the cluster; pin tap popup ≥ 14 (`CHARGER_POPUP_MIN_ZOOM`). **Gotcha: a SymbolLayer with `textField` requires an explicit `textFont` (e.g. `arrayOf("Noto Sans Regular")`) and `Expression.not(has(...))` filters silently kill the whole source's rendering — keep filters simple (`has("count")`, zoom comparisons).** `querySourceFeatures` is unreliable for verification — trust rendered pixels. Heap after the fix: ~245 MB total vs OOM before.
- Charger pin taps show a **map-anchored popup card** (`ChargerPopupCard`, Compose overlay positioned via `map.getProjection().toScreenLocation` + `IntOffset`, `onSizeChanged` two-pass sizing) ONLY at zoom ≥ 14 (`CHARGER_POPUP_MIN_ZOOM`) — below that a pin tap does nothing. Any camera move closes it; the bottom sheet NEVER shows charger cards.
- Android Auto: Car App Library `1.7.0` (`androidx.car.app:app-automotive`). Car app reads `RouteState` (same process).
- Planner data flow: OSRM route → simulate drain (400 m samples) → divert at **first SoC-threshold crossing** (15%, not lowest point!) → candidate chargers (OCM) probed along the **WHOLE remaining leg** (before the crossing = charge early; after = lower arrival SoC, gated at the user's charger-arrival minimum) scored **in parallel with flat-terrain profiles** (no elevation for losers) + straight-line legB heuristic → charged to an **EXACT target** (legB drop + destination arrival buffer — no tolerance, no coarse ladder) → best by arrival time (feasible-first) → commit: real elevation for the winning detour, real OSRM onward leg fetched once.
- **Adaptive backtracking (ABRP-style)**: planner is a recursion over committed legs (`PlannerSession.planLeg`). If a leg finds no usable charger — or real elevation shows the winner unreachable — the stop is **unwound** (points/state/stops/used-charger set restored) and retried with a **higher charge target** (+10% steps up to the cap, starting from the EXACT target); if that fails, the charger is **excluded and the level re-picks a different one** (`failedChargers` set, `CommitOutcome` sealed: Solved/DeeperFailed/WinnerUnreachable); if that fails, the unwind continues one stop further up. Final resort: 40 km search radius around the threshold crossing. All profile/route/OCM results cached per plan, so retries are mostly arithmetic; `osrmCache` keys `lat,lon→lat,lon` (OSRM ~250 req/min!). Plan fails only after the whole stack is exhausted (depth ≤ 10, attempts ≤ 30 guards).
- **Candidate evaluation pitfalls**: `evaluateCandidate`'s `beats` logic must ACCEPT the first infeasible candidate as baseline (`bestForCharger == null` in the infeasible branch) — the old "first-infeasible-never-set" bug made EVERY long-leg plan fail with "no reachable charger" (the classic 15%-error!). Probes with departure SoC < 4% are skipped (`usableProbes` filter). The threshold-crossing index is ALWAYS added to the probe set (`crossAdj`) — the sparse grid misses it otherwise, and negative-SoC garbage candidates then block the focused pass. Detour = legA+legB − route REMAINING from the departure point (subtracting the whole leg understates it).
- Chargers: crossing-region probe logs (`Log.d("Planner", ...)`) are the debugging tool for plan failures; `router.project-osrm.org` DNS now points at `routing.openstreetmap.de` (OSM Germany mirror, stricter rate limits) — self-hosting is the long-term fix.
- **Post-plan map fit + stops drawer**: when a plan lands, `LaunchedEffect(state.plan)` in MapTab (a) opens the **stops drawer** (`StopsDrawer` composable — the stops list moved OUT of the bottom sheet into a drawer that slides down from under the search bar, `AnimatedVisibility` + `expandVertically`; closing it via the X expands the sheet to show the summary; it auto-closes when navigation starts or the plan clears), (b) fits the camera ABRP-style via `fitRouteCamera` — budget = the measured top-UI height (`topUiHeightPx` from `onSizeChanged` on the search Column) to the sheet's top (`sheetState.requireOffset()` — the sheet's top Y in the layout; peek ≈ 84 dp, expanded ≈ 0; `maxOf` with a peek estimate so a dragged-up sheet doesn't degenerate the fit), with the route centered in the VISIBLE band (camera target shifted north by `(bandCenterY − screenCenterY) × degPerPx × cos(centerLat)` so the route center lands at the band center, not the screen center; the vertical fit uses the true web-mercator y-span — the linear px/° formula overflows the budget by 1/cos(φ) at high latitudes). The sheet stays at PEEK after planning so the fitted route stays visible.
- **MapLibre 11 camera quirks (device-verified, Samsung A34)**: `map.animateCamera(update, durationMs)`/`easeCamera`/`setCameraPosition` with a LARGE zoom+pan delta (e.g. fly from the search zoom 12 to a route-fit zoom ~7) can freeze the render — the map keeps showing a mid-flight/anisotropic frame forever while `cameraPosition` reports the target. Use `animateCamera(update)` WITHOUT a duration (MapLibre picks a flyTo and renders it). `map.getProjection().toScreenLocation` is UNRELIABLE in this build (returns stable garbage that disagrees with cameraPosition AND the rendered pixels) — verify camera state via `cameraPosition` + rendered pixels only, never the projection API. The mapView is inset by the scaffold (~1905 px vs 2340 screen); making the scaffold full-screen fixes nothing and breaks the sheet's peek (its anchors land behind the nav bar) — don't. `SheetState.animateTo` is INTERNAL in material3 1.3.2 — use public `expand()`/`partialExpand()`. The sheet peek shows ONLY the drag handle + Plan button in the accessibility dump; plan summary/stops live below the fold.

## Conventions & hard-won rules

### UI/UX (theme & Compose pitfalls)
- `ui/theme/Theme.kt` = `AppTheme` with custom EV teal light/dark color schemes (both verified on device). `MaterialTheme {}` with NO args uses the purple baseline + light-only — always use `AppTheme`.
- Bottom nav = `NavigationBar` + `NavigationBarItem`. **`NavigationBarItem` is a `RowScope` extension** — a helper composable calling it MUST be declared `fun RowScope.NavItem(...)` or you get a baffling K2 "Unresolved reference 'NavigationBarItem'" (only error in the file; nothing else cascades). 4 tabs: Map / OBD / Config / **Vehicle**.
- Vehicle tab (`ui/VehicleScreen.kt`): selectable vehicle cards (per `VehicleRegistry.profiles`), live specs card, Canvas charge-curve chart (native canvas text labels, `toArgb()` + `nativeCanvas` imports required), and the per-vehicle "My typical consumption" slider (moved here from Config). Vehicle selection + consumption share `PlanViewModel` state and `CalibrationStore` per `vehicle.id`.
- `material-icons-extended` (BOM-pinned, 1.7.8) unlocked for real icons (EvStation, Route, ElectricBolt, MyLocation, TripOrigin…). Core `material-icons` is a tiny subset — assume an icon does NOT exist there.
- Sheet/plan summary uses `surfaceContainerHigh` cards + `SoCBadge` (primary/tertiary/error containers by arrival SoC ≥20/≥10/else %). OBD screen: `BigStatCard`/`StatCard` grid pattern. Error = `errorContainer` Card + Warning icon, never bare `Text`.
- Navigation start/stop lives in the sheet: after a plan, a big "Start navigation" `Button` (flips `RouteState.navigating` via `PlanViewModel.startNavigation` — OBD service picks up the false→true edge, resets trip anchor, starts live projection); while navigating it becomes a "Navigating" badge + "Stop" button; the Plan button is disabled. The sheet plan summary reads the LIVE `plan` state (polled from `RouteState.plan` every 5 s), so projected values show while driving; "Clear route" always stops navigation first.
- **Satnav car-follow** (MapTab follow loop, 2 s tick): while navigating + (OBD connected OR driven km > 0.5), position = `carPositionAtKm` (binary search on `RoutePoint.cumulativeKm`, bearing from segment heading); `SymbolLayer pt-car` arrow (`icon-rotate` from a "bearing" feature property — MapLibre `Marker` has NO rotation); camera animated to zoom 16.5 / tilt 55 / bearing=heading, targeted BEHIND the car (bearing+180, ~12% of screen height) so the arrow renders above the bottom sheet (screen center is covered). Follow pauses while the user touches the map via a `followActive`/`userMoved` flag pair set in the camera move/idle listeners (`map.gesturesManager.isGesturesInProgress` does NOT exist in MapLibre 11/gestures 0.0.4). No GPS fallback: without OBD the arrow stays hidden.
- App renders in dark mode on device default; map stays light (OpenFreeMap liberty) — acceptable, do not force dark map.

### Locale — CRITICAL
- **Never parse back a number formatted with `"%.2f".format()`** — uses device locale; Italian devices produce commas (`45,464200`) → `toDoubleOrNull()` = null. Coordinate strings MUST use `String.format(Locale.US, "%.6f", x)`.
- Display-only formats may stay locale-aware (cosmetic).

### SoC units — fraction vs percent
- Planner, VehicleProfile (`chargeCurve`, `bufferSoc`, `thresholdSoc`, `maxChargeSoc`), UI sliders, displays: **fraction 0..1** (display with `*100`).
- OBD readings (`ObdState.readings.soc`, PIDs like FUEL_LEVEL, SOC_MG4_*): **percent 0..100** (deliberate). `tripSocDropFraction()` divides by 100.

### Consumption customization & live OBD adaptation
- **"My typical consumption"** (Config tab, per vehicle, `CalibrationStore`): user kWh/100 km target scales the physics model so its flat-90 reference (`ConsumptionModel.referenceKwhPer100km`) matches it (clamped 0.6–1.6×). OBD-learned bias refines on top.
- **Live projection** (`route/LiveProjection.kt`): while navigating with OBD, the service rewrites `RouteState.plan` every poll: live factor = actual SoC drop ÷ plan-predicted drop (per trip anchor, charging stops move the anchor), remaining stops' arrival SoC/charge minutes/ETA recomputed, and the next stop's charge target is **bumped** if the projected arrival falls below its minimum (next stop: charger min; final: destination min, both from `RouteState`, NOT vehicle defaults) (ABRP "charge longer"). **Idempotent**: predictions always derive from the original `RoutePoint.soc` curve — never from the projection's own output.
- **Background re-plan**: every 50 km driven or 30 min (`REPLAN_EVERY_KM/MIN` in ObdService), non-interrupting — current plan stays active until the new one is ready, then swapped atomically. Inputs: current position from the plan's own geometry at the driven distance (no GPS), live SoC, live consumption factor via `RoutePlanner.setLiveConsumptionFactor` → `ConsumptionModel.biasOverride`. Driven distance = ∫ OBD speed (1 s polls). Failure keeps the current plan. Charging settings come from `RouteState.maxChargeSoc/arrivalBufferSoc/chargerArrivalSoc` (set by PlanViewModel on plan).
- MapTab polls `RouteState.plan` every 5 s so live projections reach the phone UI; ObdScreen shows a live projection card (arrival/ETA/factor/next stops).
- **Live-loop pitfalls**: the poll tick is ~1.5-2.5 s (PID reads + delay(1000)) — distance/avg-speed MUST use the measured dt (`tickStart - lastTickMs`, clamped 0.5-3 s), not a fixed 1 s. Re-plan bookkeeping (`lastReplanKm/Ms`) is set at TRIGGER time, so a failed re-plan doesn't retrigger every poll. Publish guards: the per-poll projection checks `RouteState.plan === plan`; the long-running re-plan checks `RouteState.plan?.points === capturedPlan.points` (projections preserve the points instance, a fresh phone plan doesn't) — prevents stale results from overwriting a fresh phone plan. Same identity trick in `MapOverlayUpdater`: key the route redraw/camera-fit on `plan.points` INSTANCE, not the `PlanResult` — projections replace the wrapper every poll, and refitting the camera every 5 s makes the map fight the driver.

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
- **OCM v3 `distance` param is a CAP, not a reach**: the API always returns the N nearest chargers (`maxresults` honored up to 2000+ verified; 500 results ≈ within 2-30 km in dense cities). One center fetch only ever fills a small screen chunk. Map layer uses a **12-point grid** (30 km radius/42 km spacing, center-clamped 4×3) with `minPowerKw=0` + `fastOnly=false` (CCS/CHAdeMO-only filter dropped ~80% of pins — AC chargers matter for the map), merged into a per-session cache; `limit=500`. Planner probes keep the fast-only default.
- **Bulk Europe cache** (`data/ChargerBulkCache.kt`, Config → "Cache all European chargers"): quadtree over Europe (seed grid 240 km/150 km radius), subdividing wherever the RAW result count hits the cap (limit=2000). **Hard-won bugs**: (1) coverage records must store the ACTUAL reach (max result distance), never the requested radius — overclaiming swallows the quadtree children; (2) the truncation test MUST use the raw API count (`NearbyResult.rawCount`), not the post-filter count — dropped power-less POIs hid the cap and left London with ZERO chargers (it sat in an inter-seed hole); (3) children must be placed beyond the parent's reach (`max(0.8R, reach×1.15)`) or they're coverage-skipped and the drill dies one level early. Exhaustive fetches claim the FULL requested circle (correct — everything within was returned); `coverageDao.clear()` at run start wipes stale claims. Runs pause at `DAILY_BUDGET` (900 req, OCM free keys ~1000/day) with a resume message — coverage records are the resume state, so re-runs are nearly free. Verified: 123,681 chargers cached (≈95% of Europe's usable OCM POIs), London 0→4,867, map renders without ANR.
- **Self-healing charger cache = Room DB** (`data/ChargerStore.kt`, `chargers.db`, Room 2.7.2 + KSP `2.1.20-1.0.31`): `ChargerEntity` (upsert on fetch, dataHash change detection, firstSeen/lastSeen/refreshCount preserved) + `CoverageEntity` (per-fetch circle, unique on center+radius, fresh for 7 days — covered grid points skip OCM entirely). **Tombstones (dead-charger deletion) run ONLY for single-point exhaustive fetches** (`plan.size == 1 && result < limit`) — grid points' boxes overlap neighbor circles and would delete chargers only the neighbor discovered (verified: lost ~30% of DB on first run). NO move-gate in `refreshChargers` (kills chargers on small pans — the grid is center-clamped, so any pan can expose uncovered area; the per-point coverage check is the dedupe); pins are re-rendered from the DB on every idle, so pans and toggle-on always show cached pins. Map layer: `pm clear` also wipes the OCM key from env.xml — re-enter via Config after data resets.

### State
- `RouteState` (volatile fields) shared phone↔car. Clear `plan` AND `navigating` whenever route inputs change.
- Mid-plan staleness: snapshot ALL plan inputs (points + SoC + maxCharge + buffer) and discard the result if any changed (a `PlanRequest` data class).

### OBD
- ELM327: drain input buffer before/after each command (slow ATZ clones poison reads); ATZ timeout 5 s; treat 5 consecutive all-null polls as a dropped link.
- Service = foreground `connectedDevice` type; `BLUETOOTH_CONNECT` runtime permission on 12+; startForegroundService requires the guard.
- **Live OBD data has priority when fresh** (`ObdState.liveSocFraction()`, 15 s freshness window): `PlanViewModel.plan()` uses the live battery SoC instead of the slider (slider = fallback/override when no OBD); the sheet SoC pill shows "X% LIVE" (primaryContainer) via `obdReadings` collectAsState. The mid-plan stale check compares the SLIDER against itself (`now.startSoc != s.startSoc`) — comparing against the resolved live value would discard every plan with OBD connected.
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
