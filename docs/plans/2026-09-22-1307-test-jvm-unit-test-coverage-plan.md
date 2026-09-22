---
title: JVM unit-test coverage across the app - Plan
type: test
date: 2026-09-22
artifact_contract: ce-unified-plan/v1
product_contract_source: ce-plan-bootstrap
execution: code
---

# JVM unit-test coverage across the app - Plan

## Goal Capsule

- **Objective:** Every pure-logic unit in the app is protected by deterministic JVM unit tests run by `:app:testDebugUnitTest`, so the physics model, planner math, OBD state machines, charger/network parsing, and map-fit math can change without silent regressions.
- **Means:** read-side interfaces with hand-written fakes for the planner's network collaborators (KTD1), `internal` top-level extraction for logic buried in Android/Compose files (KTD4), MockWebServer plus coroutines-test for wire-level client tests (KTD2), and `returnDefaultValues` to neutralize `android.util.Log` on planner paths (KTD3).
- **Authority:** the Product Contract wins on coverage scope; KTDs win on seam mechanism; unit bodies add unit-local detail only.
- **Stop conditions:** stop and report if a vehicle-profile invariant fails, if a seam would require a behavior change, or if a listed unit cannot be tested without an Android runtime.
- **Execution profile:** `code`; test-only except the named seams; no behavior changes.
- **Finisher:** the implementer lands units in dependency order, runs the Verification Contract gate, updates `AGENTS.md`, and installs the debug build when a production seam changed.

---

## Product Contract

### Summary

Expand the unit-test suite from four classes (model, projection, OBD state, poll helpers) to full coverage of the app's pure logic, adding the small production seams that make the planner's core algorithms reachable from JVM tests. Test-only by default; production changes are limited to visibility extraction, read-side interfaces, and injectable base URLs.

### Problem Frame

The app's highest-risk logic is the least covered. `RoutePlanner` — the adaptive-backtracking core whose documented pitfalls (first-infeasible baseline bug, 15% threshold crossing, detour arithmetic) have already produced user-visible failures — has zero tests because its constructor takes four final concrete network clients. Other pure logic is buried behind Android-coupled classes (`CalibrationStore.observe` math behind `SharedPreferences`, replan triggers inside the foreground service, camera-fit math private in a Compose file), so it cannot be exercised at all. The four existing test classes cover their happy paths but leave documented boundaries unasserted, and the whole suite is currently uncommitted in the working tree.

### Requirements

**Harness and policy**

- R1. Tests stay pure-JVM in `app/src/test`; the only new test dependencies are kotlinx-coroutines-test and OkHttp MockWebServer, pinned to the versions already used by the app (coroutines 1.10.1, OkHttp 4.12.0). No Robolectric, no `androidTest` source set.
- R2. A shared fixture layer provides production-shaped calibration values, global-state reset, and route/plan builders so no unit duplicates them.

**Coverage**

- R3. Data-layer pure logic has tests: coordinate math and polyline decoding, OBD PID formulas, JSON DTO decoding, vehicle-profile registry invariants, charger entity hashing/round-trip, and `RouteState` default coupling.
- R4. `ConsumptionModel` and the calibration bias update math have boundary tests, including the documented clamp ladders and temperature branches.
- R5. OBD trip state, poll-loop helpers, the replan trigger condition, and `LiveProjection` have boundary tests covering freshness windows, streak/boundary constants, and the windowed-factor fallbacks.
- R6. Network clients have wire-level tests: `NetClient` retry policy, OSRM URL/error handling, elevation chunking and retry layering, weather parsing, OCM filter matrix and `rawCount` semantics, and geocoder guards.
- R7. `RoutePlanner`'s pure math (decimation, polyline encoding, charge-target ladder, drain simulation) is testable and tested.
- R8. `RoutePlanner.plan()` is testable through fake collaborators and tested for stop selection, backtracking, charger exclusion, failure, progress reporting, and cache reuse.
- R9. The pure math currently private in the map UI file (cluster sizing/labels, car position/bearing, mercator, camera fit) is testable and tested.

**Production-change budget**

- R10. Production changes are limited to: four read-side client interfaces implemented by the existing concrete clients; `internal` top-level extraction of pure helpers into non-UI files; injectable base URLs on the elevation and weather clients with current constants as defaults; a Gradle `testOptions` flag. No behavior change anywhere.

**Defects and documentation**

- R11. Behaviors that look wrong are pinned by a test asserting today's behavior and recorded as follow-ups in the Appendix; they are not fixed in this work.
- R12. `AGENTS.md` gains the test inventory and seam notes in the same session, per its maintenance rule.

### Success Criteria

- `./gradlew :app:testDebugUnitTest` passes with every unit below landed and no disabled/ignored test.
- `./gradlew :app:assembleDebug :app:lintDebug` stays clean; the production seam diff is behavior-preserving as shown by the pre-existing tests continuing to pass.
- Every listed pure unit has at least one test file, and every listed boundary scenario is asserted or explicitly deferred in Scope Boundaries.

### Scope Boundaries

**In scope:** the units in this plan, the named seams, fixture infrastructure, and the `AGENTS.md` update.

#### Deferred to Follow-Up Work

- Room DAO/`ChargerStore.merge`/`tombstoneCircle` and coverage-record SQL — needs Robolectric or instrumented tests, both out of policy scope.
- `ChargerBulkCache` quadtree/seed-grid extraction — the job queue and coverage skip are entangled with the singleton's state; extracting pure grid functions is a separate refactor.
- `PlanViewModel`/`ObdViewModel` state machines, Compose rendering, Car App screens, MapLibre glue, `Elm327` IO, and the `ObdService` poll loop glue — Android-coupled; verified by build and device smoke per existing policy.
- Fixing the defects pinned under R11.

### Dependencies

- **Baseline commit prerequisite:** the existing four test classes, `TestFixtures.kt`, and the in-flight production seams are uncommitted. The implementer commits that baseline before starting so this plan's diff is reviewable and the suite cannot be lost to a working-tree reset.
- No upstream product document; this plan bootstrapped from the request.
- No external research was required: JUnit 4 conventions, the `internal`-helper seam pattern, and the `Calibration`/`FakeCalibration` precedent already exist in-repo.

---

## Planning Contract

### Key Technical Decisions

- KTD1. **Planner collaborators become read-side interfaces with hand-written fakes.** The four network clients become interfaces (`RouteFetcher`, `ElevationFetcher`, `WeatherFetcher`, `ChargerFinder`) implemented by the existing concrete classes; `RoutePlanner` takes the interfaces. Fakes live in `TestFixtures.kt` and drive `plan()` end-to-end without HTTP. Chosen over MockWebServer-driving the planner: repo precedent is `Calibration`/`FakeCalibration`, fakes are faster and localize failures, and wire behavior is covered separately by U5. Concrete client constructors stay unchanged so the two construction sites compile as-is.
- KTD2. **Wire-level client tests use MockWebServer and coroutines-test.** This is the one deliberate test-dependency addition; versions mirror the app's own OkHttp/coroutines versions so no version skew is introduced.
- KTD3. **`testOptions.unitTests.isReturnDefaultValues = true` neutralizes `android.util.Log` on planner paths.** Chosen over refactoring logging behind a seam: the log calls are diagnostic only, and a logging abstraction is not justified by this work.
- KTD4. **Buried pure logic moves to top-level `internal` helpers in non-UI files.** New `route/PlannerMath.kt` and `ui/MapMath.kt` (plus calibration math and the replan trigger near their owners) follow the existing `ObdService.kt` helper precedent; tests in the same module resolve `internal` via the friend path. No behavior change — call sites are updated mechanically.
- KTD5. **Suspicious behaviors are pinned, not fixed.** `energyKwh` returning +Infinity at zero speed and `liveSocFraction` returning unclamped fractions are asserted as-is and listed in the Appendix; changing them would alter planner behavior outside this plan's authority.
- KTD6. **Elevation/weather clients gain an injectable base URL defaulting to the current constants.** Required because those URLs are hardcoded today; OSRM and OCM already accept a base URL, and `NetClient` accepts full URLs so it needs no seam.

### High-Level Technical Design

The seam map: production keeps its concrete classes; tests substitute fakes only at the interface boundary, while wire-level tests point the real clients at a local MockWebServer.

```mermaid
flowchart TB
  subgraph prod[Production]
    P[RoutePlanner] --> RF[RouteFetcher]
    P --> EF[ElevationFetcher]
    P --> WF[WeatherFetcher]
    P --> CF[ChargerFinder]
    RF --> OsrmClient
    EF --> ElevationClient
    WF --> WeatherClient
    CF --> OcmClient
  end
  subgraph test[app/src/test]
    PT[RoutePlannerTest] --> FR[Fake fetchers in TestFixtures]
    FR -.implements.-> RF
    FR -.implements.-> EF
    FR -.implements.-> WF
    FR -.implements.-> CF
    CT[Client tests] --> MWS[MockWebServer]
    MWS -.HTTP.-> OsrmClient
    MWS -.HTTP.-> ElevationClient
    MWS -.HTTP.-> WeatherClient
    MWS -.HTTP.-> OcmClient
    NC[NetClientTest] --> MWS
  end
```

### Assumptions

- The working tree is the baseline; `git diff` content (uncommitted) matches what the tests will pin.
- Vehicle-profile invariants hold today for all three profiles; the known WLTP-range arithmetic mismatch is intentional (charging losses) and must not be asserted as coherence.
- MockWebServer's real retry backoff is acceptable in the suite (1.2 s per `NetClient` retry, 1.5 s per elevation retry); retry tests assert attempt counts, not timing.
- No new production dependency is needed; interfaces and extraction are pure Kotlin.

---

## Implementation Units

**Phase 1 — Foundation and no-seam coverage**

### U1. Test harness foundations

- **Goal:** The suite can run deterministic suspend tests, point HTTP clients at a local server, neutralize `android.util.Log`, and share fixtures.
- **Requirements:** R1, R2, R12
- **Dependencies:** none
- **Files:** `gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`, `AGENTS.md`
- **Approach:** Add `kotlinx-coroutines-test` and `okhttp-mockwebserver` entries pinned to the existing coroutines/OkHttp versions, wire them as `testImplementation`, add the `testOptions.unitTests.isReturnDefaultValues` flag. Extend the fixture file with a production-shaped calibration fake (bias 1.0, typical 15.5) as a separate fixture, leaving the existing `FakeCalibration` default (`typical = null`) unchanged because four existing tests depend on its scaling; add a global-state reset helper covering `ObdState` (readings, trip trackers, history, PID results), `RouteState` fields, and shared builders for route points, plans, and chargers. Note the new test dependencies and fixtures in `AGENTS.md`.
- **Patterns to follow:** existing `FakeCalibration` in `TestFixtures.kt`; the `@Before/@After` reset style in `ObdStateTest.kt`; version catalog conventions in `gradle/libs.versions.toml`.
- **Test expectation: none -- build configuration and shared fixtures; verified by every later unit compiling and using them, and by `:app:testDebugUnitTest` running on the new dependencies.**
- **Verification:** `:app:testDebugUnitTest` executes with the new dependencies resolved; a trivial coroutines-test run proves the runner works.

### U2. Data-layer pure tests

- **Goal:** Coordinate math, PID parsing, DTO decoding, vehicle invariants, charger hashing, and `RouteState` defaults are pinned.
- **Requirements:** R3
- **Dependencies:** U1
- **Files:** `app/src/test/java/com/mg4/routeplanner/data/GeoToolsTest.kt`, `app/src/test/java/com/mg4/routeplanner/obd/ObdPidTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/NetDtosTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/VehicleProfileTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/ChargerStoreTest.kt`, `app/src/test/java/com/mg4/routeplanner/RouteStateTest.kt`
- **Approach:** Literal-JSON decoding tests use a local `Json` instance configured like `NetClient`'s. `ChargerStore` tests construct `ChargerEntity` values directly and exercise only the pure surface (`dataHash`, `toCharger`); no Room runtime is touched. Vehicle-profile tests assert invariants, not WLTP coherence.
- **Patterns to follow:** assertion style and backtick names from `ConsumptionModelTest.kt`; existing `FakeCalibration` for any model-adjacent helper.
- **Test scenarios:**
  - `distanceKm` returns 0 for identical points; matches a known city pair within 1 km.
  - `distanceKm` across the antimeridian (0, 179.5) to (0, -179.5) is ≈ 111.2 km within 0.5 km.
  - `distanceKm` from the pole (90, 0) to (89, 0) is ≈ 111.2 km within 0.5 km.
  - `decodePolyline` decodes a known 6-precision fixture within 1e-5.
  - `decodePolyline` returns an empty list for an empty string.
  - `decodePolyline` with a truncated trailing pair returns the complete leading pairs (accepted: OSRM never sends truncated input).
  - `decodePolyline` handles negative coordinates and the precision-5 factor.
  - `ObdPid.parse` maps RPM, SPEED, VOLTAGE, BATTERY_CURRENT (offset-binary), BATTERY_TEMP, SOC_MG4_A/C, SOC_MG4_B to their documented formulas.
  - `ObdPid.parse` returns null on prefix mismatch, short payload, and non-hex bytes; ignores trailing bytes.
  - All DTOs decode from literal JSON; unknown keys are ignored and absent optional fields stay null.
  - OCM POI decoding handles nested address and connection-type structures.
  - `VehicleRegistry` ids are unique and `byId` falls back to the default profile for unknown ids.
  - Every profile has usable < gross kWh, arrival buffer ≤ charge threshold < max charge, curve keys strictly increasing within [0,1], curve values within (0, max DC power], and a non-increasing curve after the first segment.
  - `ChargerStore.dataHash` is stable for equal field sets, changes when any mapped field changes, ignores `id`, and distinguishes raw-bit variants.
  - `ChargerEntity.toCharger` round-trips all mapped fields through the entity conversion.
  - `RouteState.vehicleId` equals `VehicleRegistry.default.id`.
- **Verification:** all new files pass under `:app:testDebugUnitTest`; a failing vehicle invariant is reported, not silenced by weakening the assertion.

### U3. Consumption model and calibration math

- **Goal:** Model boundary branches and the bias update ladder are pinned; the bias math is reachable without `SharedPreferences`.
- **Requirements:** R4, R10, R11
- **Dependencies:** U1
- **Files:** `app/src/main/java/com/mg4/routeplanner/data/CalibrationStore.kt`, `app/src/test/java/com/mg4/routeplanner/data/ConsumptionModelTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/CalibrationMathTest.kt`
- **Approach:** Extract the `observe()` update computation to a top-level `internal` pure function beside the store; `CalibrationStore.observe` keeps its guard and persistence and delegates to it. Store-level persistence and reset semantics stay out of JVM scope (they require an Android Context) and remain covered by build plus device smoke. Extend the existing model test rather than duplicating it.
- **Patterns to follow:** `internal` helper precedent in `ObdService.kt`; existing `ConsumptionModelTest` builder helpers.
- **Test scenarios:**
  - `energyKwh` at zero speed with positive distance returns +Infinity today (pin; Appendix follow-up).
  - Negative ambient temperature raises consumption versus 20 °C; the battery-temp override changes the thermal and cold-derate terms while null equals the ambient path.
  - Combined learned bias and live override cap at 1.6 and floor at 0.6.
  - Typical-consumption target scaling clamps to 0.6–1.6× of the raw model; the flat-90 reference golden value per vehicle at 20 °C is pinned.
  - `chargeTimeMinutes` is 0 for 0→0 and for from > to; is finite for 0→1; values above 1 are outside the defined input domain but are not clamped.
  - `chargePowerKw` clamps below the first and above the last curve point; the 0 °C derate is ≈ 0.55× and is 1.0 at ≥ 10 °C; SoC input is coerced.
  - HVAC branches at 10–16 °C and above 28 °C, and the battery-thermal branch at 10–16 °C, produce the branch-specific values.
  - Bias update returns no change for non-positive predicted or actual energy; clamps the ratio to 0.6–1.6; applies the 0.05 EMA; clamps the result to 0.7–1.5.
  - The updated bias value round-trips through a Float conversion within 1e-6 (storage precision).
- **Verification:** model tests and the new calibration-math tests pass; `CalibrationStore` still compiles at both call sites.

**Phase 2 — OBD, projection, and network coverage**

### U4. OBD state, poll loop, replan trigger, and live projection

- **Goal:** Trip-state boundaries, the replan condition, and the live-factor fallbacks are asserted.
- **Requirements:** R5, R10, R11
- **Dependencies:** U1
- **Files:** `app/src/main/java/com/mg4/routeplanner/obd/ObdService.kt`, `app/src/test/java/com/mg4/routeplanner/obd/ObdStateTest.kt`, `app/src/test/java/com/mg4/routeplanner/obd/PollLoopTest.kt`, `app/src/test/java/com/mg4/routeplanner/route/LiveProjectionTest.kt`
- **Approach:** Extract the background-replan condition from the poll loop into a top-level `internal` pure function taking the trip counters, factors, and elapsed values, so the 50 km / 30 min / drift rules are testable; the service keeps its bookkeeping side effects. Extend the three existing test classes for the boundary gaps.
- **Patterns to follow:** existing `clampPollDt`/`nextChargeStreak` extraction shape; `ObdStateTest` reset discipline; `LiveProjectionTest` plan builders.
- **Test scenarios:**
  - `liveSocFraction` returns soc/100 for a fresh connected reading, null when older than the freshness window, null when disconnected, and returns an unclamped 1.2 for a 120% report (pin; Appendix follow-up).
  - `livePackTempC` follows the same freshness matrix for pack temperature.
  - `setConnected(false)` clears readings, device name, and SoC history; `setConnected(true)` refreshes the timestamp.
  - `markTripStart` records the anchor; `tripSocDropFraction` is null for non-positive drops; `resetTripSoc` clears the charge flag and history.
  - `tripAvgSpeedKmh` is null at exactly 5.0 s of moving time and non-null above it.
  - `nextChargeStreak` does not count a sample exactly 2.0 above the anchor, and confirms only after three consecutive rising samples.
  - `isHvEnergyPlausible` is false at exactly 0.4× and 2.5× and true strictly inside.
  - `clampPollDt` returns NaN for NaN input (pin).
  - The extracted replan condition triggers at 50 km since the last replan, at 30 minutes when a previous replan exists, and on factor drift only when the minimum km and minimum minutes have elapsed.
  - The replan condition does not trigger on the first tick (no previous replan) and does not retrigger while a replan is running.
  - `LiveProjection.liveFactor` with an anchor between route samples falls back to the trip factor and pins the resulting skew.
  - The recent-window length clamps at 25 km and at 30% of the driven distance; a window with insufficient span falls back to the trip factor.
  - `project` uses the plan's average speed and the 30 km/h floor when no live speed is supplied.
  - Multi-stop projections accumulate offsets across stops; a need of 0.01 or less does not bump a target; a bump is capped by the maximum charge SoC.
  - `project` returns null while the factor is unavailable.
- **Verification:** all three extended classes pass; `ObdService` compiles with the extracted condition and its behavior is unchanged at the call site.

### U5. Network layer seams and wire-level tests

- **Goal:** Retry policy, URL shapes, chunking, filtering, and guard clauses are asserted against a local HTTP server.
- **Requirements:** R6, R10
- **Dependencies:** U1
- **Files:** `app/src/main/java/com/mg4/routeplanner/data/net/Clients.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/NetClientTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/OsrmClientTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/ElevationClientTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/WeatherClientTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/OcmClientTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/GeocoderTest.kt`
- **Approach:** Add an optional `baseUrl` parameter to the elevation and weather clients defaulting to their current constants; OSRM and OCM already accept one. Every test constructs the real client against MockWebServer's URL, except the geocoder which needs a stubbed transport because its search URL is hardcoded — if the stub cannot be done without another seam, move the geocoder test to Deferred rather than widening the production budget.
- **Patterns to follow:** suspend tests via coroutines-test; `NetClient` is instantiated directly since it accepts full URLs.
- **Test scenarios:**
  - `NetClient` decodes a 200 response; throws immediately on 400 with exactly one request; retries exactly once on 429 and on 500 before throwing.
  - `NetClient` propagates a serialization failure for malformed JSON on a 200 response.
  - `OsrmClient` requests the expected path and query (`overview=full`, `geometries=polyline6`, `steps=true`) and throws on a non-Ok code or empty route list.
  - `ElevationClient` sends one request for up to 100 points and two requests (100 then the remainder) for 101 points, preserving order.
  - `ElevationClient` retries within its own layer up to its attempt limit on 429 and rethrows; an error payload throws without retry.
  - `WeatherClient` requests the expected query and parses current temperature and wind.
  - `OcmClient.nearby` filters out POIs with missing address, missing power, non-CCS connectors under fast-only, power below the minimum, and distance beyond the radius.
  - `OcmClient.nearby` returns the raw pre-filter count as `rawCount`, so a filtered fixture yields `rawCount > chargers.size`.
  - `OcmClient.nearby` sends `maxresults` from the limit parameter and returns an empty result with rawCount 0 for an empty payload.
  - OCM connector tie-breaking is asserted as a set membership when operational status and power are equal.
  - Geocoder returns an empty list for a blank query without any HTTP request; drops rows with unparseable coordinates; falls back to the display name; URL-encodes the query.
- **Verification:** all client tests pass offline; no test reaches a live host.

**Phase 3 — Planner and map math**

### U6. Planner pure-math extraction and tests

- **Goal:** The planner's deterministic math is callable from tests and pinned.
- **Requirements:** R7, R10
- **Dependencies:** U1
- **Files:** `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`, `app/src/main/java/com/mg4/routeplanner/route/PlannerMath.kt`, `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerMathTest.kt`
- **Approach:** Move the pure helpers (decimation, polyline encoding, charge-target ladder, sample appending, drain simulation over a profile) and their data types into `PlannerMath.kt` as top-level `internal` declarations; `RoutePlanner` calls them unchanged. The network-touching profile builder stays in the planner until U7.
- **Patterns to follow:** `internal` extraction precedent; keep the existing comments that document the threshold-crossing rule.
- **Test scenarios:**
  - Decimation emits samples roughly every 400 m and always preserves the first and last coordinates.
  - Decimation of a route shorter than one step returns first and last only; duplicate coordinates are tolerated.
  - Polyline encoding round-trips through `GeoTools.decodePolyline` within 1e-5, including negative coordinates, and encodes an empty list to an empty string.
  - The charge-target ladder adds 10%, clamps an overshoot to the maximum charge, and returns null at or above the cap minus its epsilon.
  - Drain simulation diverts at the first sample at or below the charge threshold, not the lowest point.
  - Drain simulation with no threshold crossing reports the lowest sample index and the arrival SoC from the last sample.
  - Drain simulation scales energy by usable battery kWh.
  - Sample appending skips a duplicated first point when continuing an existing point list.
- **Verification:** the math tests pass and `RoutePlanner` compiles with unchanged behavior; `:app:testDebugUnitTest` still green.

### U7. Planner orchestration with fake collaborators

- **Goal:** `plan()` is exercised end-to-end in JVM tests for stop selection, backtracking, exclusion, failure, progress, and cache reuse.
- **Requirements:** R8, R10
- **Dependencies:** U1, U6
- **Files:** `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`, `app/src/main/java/com/mg4/routeplanner/route/PlannerClients.kt`, `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`, `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
- **Approach:** Declare the four read-side interfaces in `PlannerClients.kt`, have the concrete clients implement them, and change the planner constructor to accept the interfaces. Fakes in `TestFixtures.kt` serve synthetic geometries, flat elevations, fixed weather, and scripted charger sets; the fake route fetcher counts calls so cache reuse is observable.
- **Patterns to follow:** `Calibration`/`FakeCalibration` interface-plus-fake precedent; `onProgress` callback already exists for stage assertions. Note for the R12 `AGENTS.md` update: its description of the real-elevation unreachable-winner path (unwind and charge longer) does not match the code, which excludes that charger and re-picks; correct that line while updating the test inventory.
- **Test scenarios:**
  - A route that arrives above the buffer with no threshold crossing produces a plan with no stops and monotonic cumulative distances.
  - A route that crosses the threshold produces one stop charged to the exact leg-B drop plus the destination buffer.
  - An onward leg that cannot be solved at the committed stop's initial target makes the planner unwind and retry the same stop at +10%; the retry succeeds on the second attempt.
  - A winner whose real-elevation detour is unreachable is excluded from the failed-charger set and a different charger is picked; when no candidate remains, the plan fails.
  - A committed stop's detour distance equals the real departure→charger→destination distance minus the original route remaining from the departure point (floored at zero), not minus the whole leg.
  - When the exact charge target exceeds the maximum charge, the charger is committed at the minimum charge instead of failing outright.
  - When every candidate fails, `plan()` throws with the charger-arrival minimum and lowest-SoC values in the message.
  - Progress stages are reported through the callback in order from route fetch to completion.
  - Repeated candidate evaluation reuses the cached OSRM leg (the fake's call count does not grow with charge-target retries).
  - A plan under `Locale.ITALY` succeeds, proving cache keys and formatted messages do not corrupt route lookup.
  - An elevation failure degrades to flat terrain and still produces a plan.
- **Verification:** the planner tests pass; the two production construction sites still compile against the interface constructor; a device install and a Map-tab plan smoke test confirm no behavioral drift (per the repo's build-and-install workflow rule).

### U8. Map math extraction and tests

- **Goal:** Cluster sizing, car positioning, bearing, mercator, and camera fit are testable and pinned, including the density factor that caused the camera-fit bug.
- **Requirements:** R9, R10
- **Dependencies:** U1
- **Files:** `app/src/main/java/com/mg4/routeplanner/ui/MapTab.kt`, `app/src/main/java/com/mg4/routeplanner/ui/MapMath.kt`, `app/src/test/java/com/mg4/routeplanner/ui/MapMathTest.kt`
- **Approach:** Move the pure functions out of the Compose file into `MapMath.kt` as top-level `internal`; change the camera-fit function to take the display density as a parameter so the caller supplies it from the context, keeping the math itself Android-free. Update `MapTab.kt` call sites mechanically.
- **Patterns to follow:** existing comments documenting the density factor and the 12% margin; keep them on the moved code.
- **Test scenarios:**
  - The cluster cell-size ladder returns the documented size at each zoom boundary (just below and at 5, 6, 7, …, 13).
  - Cluster labels format 999 as plain, 1000 as one decimal with a k suffix, and a million-scale count with an M suffix.
  - Car position at 0 km returns the first point; beyond the last cumulative km clamps to the end; a midpoint interpolates.
  - Car position with duplicate consecutive points picks the next distinct point for the heading; fewer than two points returns null.
  - Bearing is 0 north, 90 east, 180 south, 270 west, and wraps across the antimeridian.
  - Mercator and inverse round-trip within 1e-9 and mercator of 0° is 0.
  - Camera fit for a two-point diagonal places the route inside the visible band with the per-side margin applied.
  - Camera fit zoom scales by the density factor (density 2 vs 1 changes zoom by 1.0 when the fit uses a ~600 px band, where the 12% margin stays inside its clamp at both densities), pinning the fixed bug.
  - Camera fit returns null for a single point and does not crash on a degenerate band where the sheet top is above the top UI.
- **Verification:** map-math tests pass; `MapTab.kt` compiles and the app builds; device smoke on the Map tab confirms pins, trail fit, and car follow are unchanged.

---

## Verification Contract

| Check | Command | Applies to |
| --- | --- | --- |
| Unit suite (all tests) | `./gradlew :app:testDebugUnitTest` | Every unit |
| Static analysis | `./gradlew :app:lintDebug` | Every unit |
| Build | `./gradlew :app:assembleDebug` | Every unit; required after U3–U8 seams |
| Device smoke | `./gradlew :app:installDebug` then plan a route on the Map tab | U5, U7, U8 (production seams) |
| Baseline commit | Commit the existing uncommitted suite before U1 | Prerequisite, once |

No instrumented test source set exists and none may be added; anything that cannot run under `:app:testDebugUnitTest` belongs in Scope Boundaries.

---

## Definition of Done

- All requirements R1–R12 are covered by landed units; every unit's scenarios are implemented as tests.
- `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` passes with zero failures and zero lint errors.
- No production behavior changed: only interfaces, visibility extraction, injectable base URLs with current defaults, and the Gradle test flag differ.
- `AGENTS.md` carries the updated test inventory, the new seam names, and the pinned-defect notes.
- Cleanup criterion: no leftover experiment code, no duplicated fixtures (all shared state lives in `TestFixtures.kt`), and no test asserts values through locale-dependent formatting without pinning the locale.

---

## Appendix

### Pinned as-is (follow-up candidates, not fixed here)

- `ConsumptionModel.energyKwh` returns +Infinity for zero speed with positive distance (the traction term divides by speed) — pinned and flagged for a follow-up guard; only a headwind that exactly cancels the accessory load yields NaN.
- `ObdState.liveSocFraction` and `tripSocDropFraction` do not clamp out-of-range SoC reports (e.g. 120% yields 1.2).
- `LiveProjection.liveFactor` trip fallback can skew when the anchor km falls between route samples; the exact skew is pinned.
- `ElevationClient` retry layering multiplies with `NetClient` retries (up to four HTTP attempts per chunk: two client passes × two transport attempts); pinned, documented, not changed.
- `clampPollDt` passes NaN through unchanged (no non-finite guard); pinned.
- Vehicle-profile WLTP range arithmetic does not reconcile with usable kWh and consumption; treated as intentional, not asserted.
