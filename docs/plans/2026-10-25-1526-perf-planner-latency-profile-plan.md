---
title: Planner latency profile - Plan
type: perf
date: 2026-10-25
topic: planner-latency-profile
artifact_contract: ce-unified-plan/v1
product_contract_source: ce-brainstorm
execution: code
---

# Planner latency profile - Plan

## Goal Capsule

- **Objective:** Drivers wait less for route plans because the time each planning stage consumes is measured and the stages profiling proves wasteful are fixed, with identical plans for identical inputs.
- **Means:** A stage timing ledger inside the planner, an A/B baseline from the same scenario, and the serial-wait fix the baseline proves (KTD1, KTD3).
- **Authority:** This plan governs measurement and speed only; planner accuracy, stop selection, and the UI stay as they are. The Product Contract wins on product behavior; KTDs win on implementation mechanism.
- **Stop conditions:** Stop if instrumentation cannot keep plan outputs identical, if no evidence vehicle can attribute stage time (no emulator profile and no JVM fixture attribution), or if the profile refutes the elevation candidate so no lawful reduction ships.
- **Execution profile:** `code`; changes in the planner, the Plan view-model and OBD service wiring, with JVM tests and `AGENTS.md` updated.
- **Finisher:** the pipeline implements, verifies, reviews, and opens the pull request.

## Product Contract

### Summary

Measure how long each planner stage takes on both planning paths, then remove the wasted time the profile proves. Plans stay equivalent for identical inputs, with no accuracy trade and no UI change.

### Problem Frame

Planning a route, and re-planning it while driving, sometimes leaves the driver waiting on a spinner. The planner reports stage labels but never durations, so nobody can say whether the time goes to routing, weather, charger sourcing, candidate scoring, elevation, or the process-wide one-request-per-second OSRM limit. Optimizing any of those without a profile would be a guess, and the likely suspects pull in different directions: fewer network calls, cheaper computation, or a different scheduling order.

### Key Decisions

- **Measure before optimizing.** The first deliverable is per-stage timing, not an optimization; fixes follow the profile. (session-settled: user-directed — chosen over optimizing known suspects: no evidence of the dominant cost.)
- **Plans stay equivalent for identical inputs.** Speed may not change stops, charge targets, arrival SoC, or ETAs. (session-settled: user-directed — chosen over a measured accuracy tolerance: confidence in plan correctness.)
- **Both planning paths are in scope.** The first plan and the background re-plan share one OSRM budget, so both get measured and fixed. (session-settled: user-directed — chosen over first-plan-only: the re-plan affects the driver too.)
- **The emulator is the measurement vehicle until the phone returns.** Absolute emulator timings are not phone-representative; only before/after deltas on the same emulator are trusted. (session-settled: user-directed — chosen over phone-only measurement: the phone is unavailable.)

### Requirements

**Measurement**

- R1. Every phone-initiated plan records wall-clock duration for each planner stage and a total, emitted to the debug log without changing plan behavior.
- R2. Every background re-plan records the same per-stage durations and total, tagged so the two paths can be compared.
- R3. Timing covers at least the initial route fetch, weather, charger sourcing including OCM gap-fill, stage-1 ranking, matrix refinement, stage-2 candidate evaluation, elevation and profile work, commit and onward routing, and any remaining planner work.

**Equivalence**

- R4. For identical inputs and fixtures, the instrumentation and every optimization leave stops, charge targets, arrival SoC, ETAs, and distance unchanged.
- R5. Existing planner oracle, call-budget, and progress-order tests keep passing; no change raises OSRM, OCM, or elevation request counts beyond the current pins.

**Optimization**

- R6. A fix ships only for a stage the emulator profile shows as a significant share of wall time or as provably wasted work.
- R7. Each shipped fix records before/after stage timings from the same emulator build and the same scenario.

**Reporting**

- R8. A before/after summary names the baseline, the winning fixes, and any stage left untouched with its measured cost.

### Acceptance Examples

- AE1. **Covers R1, R3.** Given a plan with a route and at least one charger candidate, when it runs, then the log reports each stage duration and a total, and the attributed stages plus any stated overhead account for the total.
- AE2. **Covers R4, R5.** Given the JVM planner fixtures, when the instrumented and optimized planner runs, then stops, targets, arrival SoC, ETAs, and distance match the pre-change results and the call-budget assertions still pass.
- AE3. **Covers R2.** Given an active navigation plan, when a background re-plan triggers, then its log carries the same stage timings and the active plan stays in force until the result swaps in.
- AE4. **Covers R6, R7.** Given the emulator and one fixed scenario, when it runs before and after a fix, then both stage timings are recorded and the targeted stage shows the improvement.

### Success Criteria

- The emulator profile identifies the dominant stages for a first plan and for a background re-plan.
- At least one proven wasted stage is reduced, with before/after evidence from the same emulator scenario.
- No fixture plan changes its stops, targets, arrival SoC, ETAs, or distance, and the existing test suite stays green.
- The instrumentation remains in the codebase as the permanent measurement contract.

### Scope Boundaries

- **Deferred:** cross-plan persistent caches, prefetch or precompute before the Plan tap, OSRM self-hosting with a DEM, and a user-visible timing panel.
- **Out of scope:** any accuracy or stop-selection trade, UI changes, and a phone re-baseline, which waits until the phone is available.

### Dependencies / Assumptions

- Measurement runs on the emulator; absolute timings are not phone-representative, only deltas from the same scenario are trusted.
- The OSRM limiter is process-wide at one request per second, and the background re-plan draws from it.
- The JVM planner fixtures are deterministic enough to prove plan equivalence.

### Outstanding Questions

- Deferred to Planning: the instrumentation mechanism and stage boundaries, the emulator scenario definition, and which proven hotspots to fix first.

### Sources / Research

- app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt
- app/src/main/java/com/mg4/routeplanner/data/net/RateLimiter.kt
- app/src/main/java/com/mg4/routeplanner/obd/ObdService.kt
- app/src/test/java/com/mg4/routeplanner/route/PlannerOracleTest.kt
- app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt
- docs/plans/2026-09-22-1710-perf-planner-precision-and-call-budget-plan.md

**Product Contract preservation:** unchanged.

---

## Planning Contract

### Key Technical Decisions

- KTD1. **Stable stage keys, not progress text.** The ledger records explicit stage keys at the start of each stage, including `stage2-net` and `stage2-eval` and `elevation-fetch` and `profile-build`, so a dominant bucket can be attributed to limiter wait, fetch, or CPU. The existing `report(...)` strings stay UI-only and unchanged, because `RoutePlannerTest` pins their order; the counter-bearing `Scoring chargers (n/m)` label is never a key. (Governs R1, R3.)
- KTD2. **Monotonic, injectable clock, one summary, one testable sink.** Timing uses `System.nanoTime` through a constructor-injected `nowMs`; the total runs from `plan()` entry to the `finally` boundary, and unattributed time is the total minus the summed intervals. A constructor-injected `onTiming` sink defaults to the debug log, because `android.util.Log` is a no-op in JVM tests. (Governs R1, R2, R3.)
- KTD3. **The candidate fix is bounded-concurrency elevation chunks.** `ElevationClient.elevations` fetches up to 100 points per request and loops chunks sequentially, so a long route makes many serial round-trips. If the baseline proves elevation material, the fix fans the chunks out with at most four in flight inside a `coroutineScope`, keeping the same chunk count, URLs, retry policy, and result order; no OSRM or OCM call changes, and no planner flow change. Every other candidate (cross-plan caches, fewer stage-2 evaluations, OCM concurrency, speculative onward routing) is deferred because it changes results or request counts. (Governs R4, R5, R6.)
- KTD4. **The plan tag travels with the planner.** A `label` set by callers (`plan` from `PlanViewModel`, `replan` from `ObdService`) appears in the summary, so the two paths compare without parsing separate log tags. (Governs R2.)
- KTD5. **Evidence is comparative, not absolute.** Baseline and after runs use the same fixed scenario on the same emulator build; warm-up runs until a plan reports zero OCM calls, then three measured runs with medians. One documented exception covers the re-plan path: the emulator has no OBD feed, so the `replan` tag is exercised on the same planner through the JVM fixtures, while the emulator profile covers the first plan. If the emulator cannot complete a plan because no OCM key is configured, the JVM fixture supplies stage attribution and the pull request states the substitution. (Governs R7, R8.)

### High-Level Technical Design

```mermaid
flowchart TB
  A[Plan or re-plan starts] --> B[Ledger marks stage boundaries]
  B --> C{Plan finishes, fails, or cancels}
  C -->|finally| D[Emit one summary line: tag, stages, total, unattributed]
  D --> E[Fixed-scenario baseline: emulator or JVM fixture]
  E --> F{Any stage at least 10 percent of total or provably wasted, and removable without result change?}
  F -->|yes| G[Apply bounded-concurrency elevation chunks]
  F -->|no| H[No lawful fix: stop and report the measured floor]
  G --> I[Same scenario after: record medians and OCM calls]
  H --> J[Stop blocked with the measured floor]
  I --> J[Ship instrumentation and evidence]
```

### Assumptions

- The emulator AVD `mg4test34` (API 34, x86_64) is the measurement target; it boots headless with software GPU.
- The fixed scenario is the MG4 XPOWER, Zürich HB (47.3779, 8.5403) to Roma Termini (41.9010, 12.5010), start SoC 100 %, max charge 80 %, arrival buffer 10 %, charger minimum 10 %. It is long enough to commit at least one charging stop.
- An OCM API key can be entered on the emulator. If it cannot, the JVM fixture baseline replaces the emulator baseline for R7 and the deviation is stated in the pull request.
- The emulator's fresh charger database is empty, so gap-fill warms it over repeated runs: run the scenario until a plan completes with zero OCM calls in its timing summary, discard the warm-up runs, and record that cache state. The next three runs are the measured baseline.
- The emulator cannot trigger an OBD-driven background re-plan, so re-plan stage attribution comes from the same planner run with the `replan` tag on the JVM fixtures.
- OSRM and Open-Meteo network latency varies between runs; only median deltas from the same scenario are trusted, and every measured run records a plan fingerprint (stops, targets, distance) so a degraded run is discarded rather than averaged in.
- OSRM and elevation request counts are enforced by the MockWebServer tests, not by the emulator summary; the emulator summary carries OCM calls and stage durations only.
- The `ObdService` label wiring is verified by diff inspection because that path has no JVM test; the formatter test covers the label itself.
- Concurrent elevation chunks can increase 429 responses from the shared Open-Meteo host; the four-in-flight bound and the existing retry policy limit it, and a run whose fingerprint differs is discarded rather than compared.

### Sequencing

U1 lands first because every later measurement depends on it and it wires both callers to the same instrumentation. U3 then runs the fixed-scenario baseline and ships the elevation-concurrency fix only when the profile justifies it. Review and shipping follow the pipeline.

---

## Implementation Units

### U1. Planner stage timing ledger

- **Goal:** Every `RoutePlanner.plan` run emits one summary line with per-stage durations, total, unattributed time, and its `plan` or `replan` tag, including on failure.
- **Requirements:** R1, R2, R3, AE1, AE3.
- **Dependencies:** none.
- **Files:** `app/src/main/java/com/mg4/routeplanner/route/PlanTiming.kt` (new), `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`, `app/src/main/java/com/mg4/routeplanner/route/PlannerClients.kt`, `app/src/main/java/com/mg4/routeplanner/data/ChargerSourcing.kt`, `app/src/main/java/com/mg4/routeplanner/ui/PlanViewModel.kt`, `app/src/main/java/com/mg4/routeplanner/obd/ObdService.kt`, `AGENTS.md`, `app/src/test/java/com/mg4/routeplanner/route/PlanTimingTest.kt` (new), `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`, `app/src/test/java/com/mg4/routeplanner/data/ChargerSourcingTest.kt`.
- **Approach:**
  1. Add a pure timing ledger of ordered marks: each mark closes the previous interval, repeated keys aggregate, and unattributed time is the total minus the summed intervals.
  2. Format one summary string with the tag, each stage in order, the total from `plan()` entry to the finish boundary, the unattributed remainder, and OCM calls.
  3. Expose the finder's OCM `remoteCalls` through the `ChargerFinder` seam with a default of zero.
  4. In `RoutePlanner`, add an injectable monotonic clock defaulting to `System.nanoTime`-based milliseconds, a `label` defaulting to `plan`, and an `onTiming` sink defaulting to the `Planner` debug log.
  5. Mark explicit, stable stage keys at the start of each stage: route, weather, sourcing, ranking, table, stage2-net, stage2-eval, elevation-fetch, profile-build, commit, detour-elevation, onward.
  6. Set the label where `PlanViewModel` and `ObdService` build their planners; leave the re-plan publish guard untouched.
  7. Emit the summary through the sink in a `finally` around the existing `plan` body, keeping the current exception and cancellation behavior.
  8. Record the ledger and the evidence rule in `AGENTS.md` as part of the unit.
- **Execution note:** Write the ledger test first; it is pure and cheap. Assert through the `onTiming` sink, because `android.util.Log` is a no-op in JVM tests.
- **Patterns to follow:** pure helpers with unit tests in `route/PlannerMath.kt`, `ui/MapMath.kt`, `data/CalibrationMath.kt`; injectable clock and callback seams in `data/net/RateLimiter.kt` and `RoutePlanner.onProgress`.
- **Test scenarios:**
  - Covers AE1. Fake clock with marks from plan entry to the finish boundary returns the exact per-stage durations and a total equal to finish minus start.
  - Repeated stage2-net or stage2-eval marks aggregate into one entry; a counter-bearing progress string never creates a stage.
  - An idle gap between marks is reported as unattributed rather than dropped, and the ledger never reports a negative value.
  - A planner run that throws `noChargerFailure` still emits one summary through the sink with the stages reached.
  - The formatter emits `plan` and `replan` verbatim for the two callers.
  - A cache-hit plan reports zero OCM calls in its summary; a gap-fill plan reports the finder's call count.
  - Existing `progress stages are reported in order` test passes unchanged.
- **Verification:** `PlanTimingTest` passes; a fixture plan emits exactly one summary through the sink whose stage entries plus unattributed equal the total; the JVM fixture run under the `replan` label carries that tag.

### U3. Baseline, then bounded-concurrency elevation chunks

- **Goal:** A recorded fixed-scenario baseline and, when the profile proves elevation material, a proven reduction from fetching chunks concurrently with identical plans.
- **Requirements:** R4, R5, R6, R7, R8, AE2, AE4.
- **Dependencies:** U1.
- **Files:** `app/src/main/java/com/mg4/routeplanner/data/net/Clients.kt` (candidate fix), `app/src/test/java/com/mg4/routeplanner/data/net/ElevationClientTest.kt`.
- **Approach:**
  1. Warm the emulator charger cache by repeating the fixed scenario until a complete plan reports zero OCM calls in its summary, then take three measured runs, recording stage medians, total, OCM calls, and the plan fingerprint.
  2. If elevation is at least 10 % of the total or the largest serial stage, fan the existing 100-point chunks out inside a `coroutineScope` bounded to four in flight, keeping chunk size, URLs, retry policy, and result order identical. Chunk and request counts do not change.
  3. Re-run the same scenario and compare medians; keep the fix only when the elevation stage drops without a change to the plan fingerprint or OCM count.
  4. If elevation is not material, stop the pipeline as blocked with the measured stage costs rather than shipping an unreduced plan as done.
- **Execution note:** Profile before editing the client. The elevation fix is a hypothesis to confirm, not a decided change; do not add speculative concurrency.
- **Patterns to follow:** the `async` fan-out and indexed result reassembly in `data/ChargerBulkCache.kt`; `MockWebServer` dispatchers in `data/net/ElevationClientTest.kt` and `OsrmClientTest.kt`.
- **Test scenarios:**
  - Covers AE2. The same points produce identical elevations in the same order before and after; the planner fixture's stops, targets, arrival SoC, ETAs, and distance are unchanged.
  - A multi-chunk request still issues exactly one HTTP request per 100-point chunk, and the dispatcher observes no more than four in flight.
  - A 429 on one chunk still retries with the existing backoff and yields the correct final elevations.
  - If every retry on a chunk fails, `elevations` throws as it does today, so the planner still falls back to flat terrain.
- **Verification:** `ElevationClientTest`, `PlannerOracleTest`, and `RoutePlannerTest` green; the pull request carries baseline and after tables with medians, OCM calls, and plan fingerprints.

---

## Verification Contract

| Gate | Command | Done signal |
|---|---|---|
| Unit tests | `./gradlew :app:testDebugUnitTest` | Green, including unchanged oracle call-budget and progress-order assertions |
| Build | `./gradlew :app:assembleDebug` | APK builds |
| Lint | `./gradlew :app:lintDebug` | Zero lint errors |
| Install and smoke | `adb install -r app/build/outputs/apk/debug/app-debug.apk` | App launches, no FATAL in logcat |
| Fixed scenario | MG4 XPOWER, Zürich HB to Roma Termini; warm-up runs until a plan reports zero OCM calls, then three measured runs | One summary per run, stage medians, identical plan fingerprint, OCM calls |
| Re-plan attribution | JVM fixture plan with the `replan` tag | One summary with the tag and the same stage fields |
| Elevation requests | Multi-chunk points in `ElevationClientTest` | One request per 100-point chunk before and after; identical ordered results |
| Equivalence | JVM fixtures plus the oracle | Identical stops, targets, arrival SoC, ETAs, distance, and call counts |

Optimization exit criterion: the shipped concurrency fix shows a median reduction in the elevation stage on the same scenario with an identical plan fingerprint. If elevation is not material, the run stops as blocked with the measured stage costs; an unreduced plan is not a pass.

---

## Definition of Done

- One summary line per plan and per re-plan carries stage durations, total, and unattributed time; failures and cancellation are covered.
- `PlanTimingTest` and the extended planner tests pass; oracle and budget assertions are unchanged and green, with additive assertions allowed.
- The fixed-scenario baseline and after evidence are recorded in the pull request with identical plan fingerprints; a JVM substitution is stated with its reason.
- The elevation chunk fetch ships with bounded concurrency and before/after numbers; if elevation is not material, the run reports blocked with the measured stage costs instead of declaring done.
- No plan output changes for the fixtures; no progress string changes; `AGENTS.md` records the ledger and the evidence rule.
- Abandoned profiling code and experimental branches are removed from the diff.
