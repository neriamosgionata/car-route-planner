---
title: Road-type routing selector - Plan
type: feat
date: 2026-10-26
topic: road-type-selector
artifact_contract: ce-unified-plan/v1
product_contract_source: ce-brainstorm
execution: code
---

# Road-type routing selector - Plan

## Goal Capsule

- **Objective:** Drivers can choose Highway, Normal, or Both and get the fastest route that obeys that choice, with the choice remembered and enforced in later plans and background re-plans.
- **Means:** Self-hosted OSRM profiles addressed by profile path behind one base URL, plus the selector, persisted state, fallback behavior, and a shipped reference backend setup (KTD1, KTD2).- **Product authority:** This plan governs road-type routing behavior and the reference backend; consumption, charger data, and the rest of the UI stay as they are.
- **Open blockers:** None before planning.

## Product Contract

### Summary

Add a persisted Highway / Normal / Both selector that drives which self-hosted OSRM profile a plan uses. Highway means motorway and trunk with normal roads only for access; Normal means no motorway with trunk allowed and the same access exception; Both keeps today's fastest route. Travel time decides within the chosen mode.

### Problem Frame

The planner currently takes whatever fastest route the public OSRM returns, so a plan can mix motorway and normal roads with no user control. The public demo cannot express either preference: `exclude=motorway` is rejected and it returns a single route. A driver who wants a motorway-biased trip, or a driver who wants to stay off motorways, has no way to say so, and the resulting charging stops follow the uncontrolled corridor.

### Key Decisions

- **Real routing profiles over client heuristics.** The modes are enforced by the routing backend, not by waypoint shaping or post-filtering. (session-settled: user-directed — chosen over staying on the current public OSRM: approximate modes would be unreliable.)
- **Highway means motorway plus trunk, access only otherwise.** Normal roads are allowed only for start/destination access and for reaching an off-highway charging stop. (session-settled: user-directed — chosen over motorway-only: trunk roads are often the only highway-grade option.)
- **Normal means no motorway, trunk allowed, symmetric access.** Motorways may be used only for start/destination access and for reaching a motorway charging stop. (session-settled: user-directed — chosen over avoiding trunk too: trunk is often the only road through mountains.)
- **Travel time always decides within a mode.** The fastest route that obeys the mode wins, and charging stops keep their time-based choice. (session-settled: user-directed — chosen over distance or scenic preferences: time is the deciding metric.)
- **No route in a mode falls back to Both.** The result is flagged as a fallback with a banner naming the failed mode, never presented as the chosen mode. (session-settled: user-directed — chosen over failing with a suggestion and over trying modes in sequence: one predictable recovery.)
- **Changing the mode clears the plan and is remembered.** No automatic re-plan; the choice persists across restarts and applies to the background re-plan. (session-settled: user-directed — chosen over auto-replan and session-only state: predictable and durable.)
- **The selector is locked while navigating.** The driver changes it only after stopping navigation. (session-settled: user-directed — chosen over a live mid-drive mode swap: avoid a route swap while driving.)
- **One base URL with profile paths, and a shipped reference setup.** The backend exposes the modes behind the existing OSRM base URL; the two profiles and a compose/runbook live in the repo. (session-settled: user-directed — chosen over separate URLs per mode and an external backend repo: one config surface, reproducible end to end.)

### Requirements

**Selector and state**

- R1. The plan controls offer exactly three modes — Both (default), Highway, Normal — and show which one is active.
- R2. The selected mode persists across app restarts; the first run defaults to Both.
- R3. Changing the mode clears the current plan without auto-planning, and the new mode is used by the next plan and by any background re-plan.
- R4. The selector is disabled while navigation is active.

**Routing semantics**

- R5. Both returns the fastest route from the stock car profile and reproduces today's route for identical inputs.
- R6. Highway returns the fastest route under a motorway/trunk-weighted profile: non-motorway/trunk ways carry a documented heavy penalty so they appear only as short access, not as long stretches.
- R7. Normal returns the fastest route that avoids motorway/motorway_link on routed legs while allowing trunk/trunk_link; endpoints snap to the nearest allowed road, and a motorway service-area charger is approached by the Both access detour, with the onward leg starting from the nearest allowed road.
- R8. Travel time within the mode's weight function decides the route, and charging stops keep their time-based choice; no distance, scenic, or toll preference is introduced.
- R9. When a mode has no viable route, the planner computes the fastest Both route, marks the result as a fallback, and shows a banner naming the mode that failed; the plan is never presented as obeying the failed mode.

**Backend contract**

- R10. One OSRM base URL serves all modes through profile paths; the app sends every route and table request with the profile that matches the plan's mode, except that candidate legA detours use Both (R13).
- R11. The app detects whether the backend can serve a mode. A backend that silently serves its default profile must not produce a route labeled as Highway or Normal; that case falls back per R9 with the banner and a recorded reason.
- R12. The repo ships the reference backend: a highway-preferring profile, the stock car profile used for Both and as Normal with `exclude=motorway`, and a compose/runbook exposing the profile paths behind one URL. The profiles encode R6–R8, and Both stays the stock car profile.

**Charging and re-plan**

- R13. Charger probes and detours follow the mode's route; a candidate's departure→charger detour uses Both as access, while the start→destination and charger→destination legs keep the mode.
- R14. The background re-plan uses the mode the active plan actually used: a plan that fell back to Both re-plans with Both until the driver taps Plan again with the requested mode.

### Acceptance Examples

- AE1. **Covers R5.** Given fixed inputs and Both selected, when the plan runs, then the route and plan match the pre-change result exactly.
- AE2. **Covers R6, R8.** Given a corridor with a motorway/trunk option, when Highway runs, then non-highway distance stays confined to short access under the documented penalty, and no faster route under the same weighted profile is skipped.
- AE3. **Covers R7, R13.** Given a route with trunk roads, when Normal runs, then no motorway appears on the main legs; a motorway service-area charger is approached with the Both detour, and the onward leg starts from the nearest allowed road.
- AE4. **Covers R9.** Given a mode with no viable route, when planning finishes, then the result is the fastest Both plan, marked as a fallback, with a banner naming the failed mode.
- AE5. **Covers R1–R4.** Given a persisted mode, when the app restarts, then the same mode is active; changing it clears the plan; while navigating the selector is disabled.
- AE6. **Covers R10, R11.** Given a backend that does not serve the requested profile, when Highway or Normal is chosen, then no route is labeled with that mode and the fallback banner explains why.

### Success Criteria

- On fixed test corridors, each mode's route obeys its weighted rule and is the fastest under that profile.
- Both reproduces today's route for the fixed scenario on the same backend, with no charging-stop or ETA change.
- A failed mode always produces a labelled Both fallback; no result is mislabelled, and the banner is visible on the post-plan phone surface and in the Android Auto summary.
- The mode survives a cold start and is used by the background re-plan (the used mode after a fallback).
- The reference backend starts from one documented command and serves all three mode paths.

### Scope Boundaries

- **Deferred:** toll avoidance, traffic-aware routing, per-segment road-class display, user-defined via points, third-party routing providers.
- **Out of scope:** consumption and charger-selection changes, UI redesign beyond the selector, non-car profiles.

### Dependencies / Assumptions

- The user operates the self-hosted OSRM; the app's single base URL points at the profile-path gateway.
- The standard OSRM car profile supports `exclude` classes when enabled; the highway profile enforces its rule with weights, so access-only remains a strong preference rather than a hard wall.
- The public demo remains usable as a fallback backend; modes it cannot serve fall back per R11/R9.
- OSRM routing responses for the custom profiles keep the same `route`/`table` shapes the app already parses.

### Outstanding Questions

- Deferred to Planning: the exact profile weights and access distance, the gateway implementation, the mode-support probe, the selector's visual treatment, and the reference setup's packaging.

### Sources / Research

- app/src/main/java/com/mg4/routeplanner/data/net/Clients.kt
- app/src/main/java/com/mg4/routeplanner/data/EnvStore.kt
- app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt
- app/src/main/java/com/mg4/routeplanner/ui/PlanViewModel.kt
- app/src/main/java/com/mg4/routeplanner/ui/MapTab.kt
- app/src/main/java/com/mg4/routeplanner/RouteState.kt
- app/src/main/java/com/mg4/routeplanner/obd/ObdService.kt
- OSRM profiles and `exclude` support: https://project-osrm.org/docs/v5.24.0/api/#route-service

**Product Contract preservation:** changed: R6–R8, R10, R12–R14, AE2, AE3, Success Criteria — the confirmed access-only rule is a profile weight rather than a hard filter, Normal uses the stock profile with `exclude=motorway`, legA detours use Both, and a fallback plan re-plans with its used mode. No other scope changed.

---

## Planning Contract

### Key Technical Decisions

- KTD1. **Two routing profiles, one gateway URL.** Both uses the stock car profile; Normal uses the same profile with `exclude=motorway`; Highway uses a custom car profile that multiplies non-motorway/trunk weight by 4. A path-routing gateway maps `/route/v1/{car|highway}` and `/table/v1/{car|highway}` to the matching OSRM instance and serves `GET /profiles`, so the app keeps one base URL. (Governs R6, R7, R10, R12.)
- KTD2. **Mode is part of the routing contract.** `RoadMode` travels on every route/table call and on the planner's route cache key; mode-blind caches are a correctness bug, not a performance detail. (Governs R5–R8, R10.)
- KTD3. **Access-only is a weight, not a filter.** The highway profile keeps motorway/trunk speeds and scales every other way's weight by 4 (`result.forward_rate`/`backward_rate` = rate / 4, `result.weight` = duration × 4), so short access stays cheap while long non-highway stretches become prohibitive. The runbook states the constant and the smoke corridor records the worst observed non-highway share. (Governs R6, R8.)
- KTD4. **Charger detours use Both; main legs use the selected mode.** The candidate's departure→charger route (legA) uses Both as access; the initial start→destination route and every charger→destination onward leg use the mode; the table call uses the mode and its mode-penalised legA cells only rank candidates, while stage 2 re-fetches legA with Both. (Governs R10, R13.)
- KTD5. **Capability is detected, never assumed.** The gateway serves `GET /profiles` → 200 JSON `{"profiles":{"car":{"exclude":["motorway"]},"highway":{}}}`. A `RoadModeSupport` seam (production implementation cached process-wide per base URL, paced by `RateLimiter.shared`, probed only for non-Both modes) reports support; missing, malformed, unborn, or non-200 responses mean only Both is served. (Governs R11.)
- KTD6. **Fallback is one planner retry with metadata.** `OsrmClient` parses OSRM error bodies and throws a typed `OsrmRoutingException(code)`; only `NoRoute`/`NoSegment` on a non-Both route, an unsupported mode, or a mode-attributable route failure trigger the retry. Charger-coverage failures, `WinnerUnreachable`, and `DeeperFailed` are not mode failures. The retry lives inside the same `plan()` call, emits one `plan-timing` line with mode/used/fallback fields, shares the finder's 6-call OCM budget across both attempts, and adds at most one extra Both route fetch. (Governs R9, R14.)
- KTD7. **Normal's exclusion snaps endpoints.** `exclude=motorway` applies to phantom-node snapping too, so a start or destination on a motorway/ramp snaps to the nearest allowed road; the app compares returned waypoints with the request and shows a warning when the shift is material. A service-area charger is approached with Both, and its onward leg starts from the nearest allowed road. (Governs R7, R13.)
- KTD8. **The fallback notice is visible post-plan.** It renders in the stops drawer header (the visible surface after a plan) and as a line in the Android Auto summary, not only in the sheet controls below the fold. (Governs R9.)
- KTD9. **The one-request-per-second limiter stays.** Self-hosting removes the demo policy but not the client pace; plans and the fallback retry still traverse `RateLimiter.shared`, and the fallback's extra route fetch is part of the measured cost. (Governs R9, R14.)

### High-Level Technical Design

```mermaid
flowchart TB
  UI[Selector: Both / Highway / Normal] --> ST[RouteState.roadMode + persisted store]
  ST --> VM[PlanViewModel + PlanRequest]
  VM --> PL[RoutePlanner(roadMode)]
  PL --> CAP{Backend serves the profile?}
  CAP -->|no| FB[Plan with Both, mark fallback]
  CAP -->|yes| ROUTE[Route/table with mode profile]
  ROUTE -->|NoRoute| FB
  ROUTE --> PLAN[Plan stops and onward legs]
  PLAN --> RESULT[PlanResult: requested/used mode, fallback reason]
  FB --> RESULT
  RESULT --> BANNER[Sheet banner + selector unchanged]
```

### Assumptions

- Docker (or an equivalent OSRM deployment) is available for the reference backend; the operator supplies an OSM extract and runs the extract/partition/customize steps in the runbook.
- The gateway can route `/route/v1/…` and `/table/v1/…` by the profile segment without rewriting the OSRM response body.
- The installed OSRM version compiles the custom highway profile and the stock car profile accepts `exclude=motorway`.
- A `PlanResult` carrying mode metadata does not change the charging, consumption, or navigation math.
- The public demo remains a valid Both backend; it will not advertise the highway/normal profiles, so those modes fall back per R9/R11.
- `RateLimiter.shared` keeps its one-request-per-second pace after self-hosting; the fallback's extra route fetch and the mode's table call are part of the measured cost.
- Normal's `exclude=motorway` also excludes ramps at snapping time, so endpoints on a motorway snap to the nearest allowed road and the app warns when the returned waypoint shifts materially.
- UI verification uses the emulator when the phone is unavailable; the fixed-scenario route comparison uses the JVM fixtures.

### Sequencing

U1 and U2 can proceed in parallel: the backend assets and the app routing contract do not share files. U3 depends on U2. U4 depends on U3 (the UI needs the result metadata and state). U5 closes with docs and regression evidence.

---

## Implementation Units

### U1. Reference OSRM backend and profile gateway

- **Goal:** One documented backend serves Both, Highway, and Normal at the same base URL through profile paths.
- **Requirements:** R6, R7, R10, R12.
- **Dependencies:** none.
- **Files:** `backend/osrm/docker-compose.yml` (new), `backend/osrm/profiles/car.lua` (new, copied from the pinned image), `backend/osrm/profiles/car-highway.lua` (new), `backend/osrm/Caddyfile` (new), `backend/osrm/README.md` (new), `scripts/osrm-profiles-smoke.sh` (new).
- **Approach:**
  1. Pin `osrm/osrm-backend` to one tag, copy that tag's `car.lua` into the repo, and compose two OSRM services (`osrm-car` with the copied stock profile, `osrm-highway` with the custom profile) plus the gateway. Each service runs `osrm-routed --algorithm mld` explicitly.
  2. `car-highway.lua` keeps motorway/trunk speeds and, for every other way, scales both direction rates by ¼ and sets `result.weight = duration × 4` after the stock weight handler, so the penalty survives preprocessing and does not alter duration.
  3. The gateway maps `/route/v1/car/*`, `/table/v1/car/*` to `osrm-car` and the `highway` paths to `osrm-highway`; it serves `GET /profiles` as `{"profiles":{"car":{"exclude":["motorway"]},"highway":{}}}` and returns 404 for unknown profiles.
  4. Runbook: fetch one extract, run `osrm-extract -p <profile>`, `osrm-partition`, and `osrm-customize --algorithm mld` for each profile, start compose, and run the smoke script from the repo root.
- **Execution note:** Keep the stock car service byte-for-byte the pinned image's profile; the Both regression depends on it.
- **Test scenarios:**
  - The smoke script asserts all three requests return `Ok`, that their distances or decoded geometries differ on the chosen corridor, and that a pure-motorway corridor's `duration` matches the car profile within 5 % while `weight` differs.
  - `/profiles` lists exactly `car` and `highway` when both services are up; a stopped service is absent or marked unhealthy.
  - The gateway rejects an unknown profile path with 404 rather than serving the default.
- **Verification:** `docker compose up` plus the smoke script passes from the repo root; the runbook reproduces it from a clean checkout.

### U2. Road mode in the routing contract

- **Goal:** Every route and table request can carry a mode, the client builds the right profile path and exclusion, and support is probed rather than assumed.
- **Requirements:** R5, R6, R7, R10, R11, AE1, AE6.
- **Dependencies:** none (backend contract from U1).
- **Files:** `app/src/main/java/com/mg4/routeplanner/route/RoadMode.kt` (new), `app/src/main/java/com/mg4/routeplanner/route/PlannerClients.kt`, `app/src/main/java/com/mg4/routeplanner/data/net/Clients.kt`, `app/src/test/java/com/mg4/routeplanner/data/net/OsrmClientTest.kt`, `app/src/test/java/com/mg4/routeplanner/route/RoadModeTest.kt` (new), `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`.
- **Approach:**
  1. Add `RoadMode` (Both, Highway, Normal) carrying only its profile segment and optional `exclude`; labels and persisted keys stay out of the routing type.
  2. Add `mode: RoadMode = RoadMode.BOTH` to `RouteFetcher.route` and `MatrixFetcher.table`; concrete clients and fakes use it.
  3. `OsrmClient` builds `/route/v1/<profile>/` and `/table/v1/<profile>/`, appending `exclude=motorway` for Normal.
  4. `OsrmClient` parses non-2xx OSRM bodies and throws a typed `OsrmRoutingException(code)`; HTTP/network errors keep their existing type.
  5. Add a `RoadModeSupport` seam implemented by the client: `GET /profiles` parsed into a mode set, cached process-wide per base URL, probed only for non-Both modes, and paced by `RateLimiter.shared`. Missing, malformed, non-200, or timeout responses mean only Both.
- **Patterns to follow:** existing `EnvStore`-configured base URL and `RateLimiter.shared`; `PlannerClients` read-side interfaces.
- **Test scenarios:**
  - Each mode produces the expected URL path and, for Normal, the `exclude=motorway` parameter; table uses the same profile.
  - Both keeps the exact pre-change URL shape apart from the profile segment already in use.
  - A 400 body with `NoRoute` raises `OsrmRoutingException("NoRoute")`; a 502 or gateway 404 keeps the existing transport error type and is not mode-attributable.
  - `/profiles` full, partial (car only), malformed, 404, and timeout each report the expected support set.
  - Existing `OsrmClientTest` call-count and body assertions stay green.
- **Verification:** `RoadModeTest` and `OsrmClientTest` green; a fake router records the mode passed by the planner.

### U3. Planner mode, cache keys, and Both fallback

- **Goal:** Plans use the selected mode for main legs, Both for charger access, and fall back once to Both with metadata only on mode-attributable failures.
- **Requirements:** R5–R9, R13, R14, AE1–AE4.
- **Dependencies:** U2.
- **Files:** `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`, `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`, `app/src/test/java/com/mg4/routeplanner/route/PlannerOracleTest.kt`, `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`.
- **Approach:**
  1. Add `roadMode` to `RoutePlanner` (default Both) and key `osrmCache` by mode plus coordinates.
  2. Use the mode for the initial route, onward legs, and table ranking; use Both for candidate legA detours only.
  3. Retry inside the same `plan()` call: only an unsupported mode or `OsrmRoutingException` with `NoRoute`/`NoSegment` on a non-Both route triggers one Both replan. Charger-coverage failures and `WinnerUnreachable`/`DeeperFailed` never trigger it.
  4. Emit one `plan-timing` line for the whole call with `mode=`, `used=`, and `fallback=` fields, re-marking stages for the retry; the OCM finder budget is shared across both attempts (≤ 6 calls total).
  5. Set `requestedRoadMode`, `usedRoadMode`, and `roadModeFallbackReason` on `PlanResult`; leave charging, consumption, and navigation math untouched.
- **Execution note:** Pin Both equivalence before adding the retry, so the regression line is measured on the untouched path.
- **Test scenarios:**
  - Both produces the same stops, targets, ETAs, and distance as the pre-change fixture.
  - The fake router records `Both` for legA detours and the selected mode for the initial/onward legs and table.
  - A router that raises `NoRoute` only for Highway yields a Both plan with `usedRoadMode=Both`, the requested mode, and a fallback reason, plus exactly one timing line marked `fallback=1`.
  - A charger-coverage failure under Highway does not produce a Both plan.
  - A router that fails for Both too propagates the existing failure, not a silent empty plan.
  - Cache keys differ by mode for identical coordinates; the fallback adds at most one route fetch and stays within 6 OCM calls.
- **Verification:** `RoutePlannerTest` and `PlannerOracleTest` green; oracle budget pins updated with the explicit fallback numbers.

### U4. Selector, persistence, re-plan, and fallback banner

- **Goal:** The driver can choose and keep a mode, sees the fallback on the post-plan surface, and the background re-plan uses the mode the active plan actually used.
- **Requirements:** R1–R4, R14, AE4, AE5.
- **Dependencies:** U3.
- **Files:** `app/src/main/java/com/mg4/routeplanner/RouteState.kt`, `app/src/main/java/com/mg4/routeplanner/ui/PlanViewModel.kt`, `app/src/main/java/com/mg4/routeplanner/ui/MapTab.kt`, `app/src/main/java/com/mg4/routeplanner/obd/ObdService.kt`, `app/src/main/java/com/mg4/routeplanner/data/RoadModeStore.kt` (new), `app/src/main/java/com/mg4/routeplanner/car/MapScreen.kt`, `app/src/test/java/com/mg4/routeplanner/route/RoadModeTest.kt`.
- **Approach:**
  1. Add `RoadModeStore` (SharedPreferences) owning the persisted key and label; default Both; the mode is loaded once at process start and written on change.
  2. Add the mode to `UiState`, `PlanRequest`, and the staleness check; changing it clears the plan without planning.
  3. Add a three-chip selector in the sheet controls, disabled while navigating or busy; label the modes plainly.
  4. Put `roadMode` on `RouteState`; initialise it from the store, and have `ObdService.triggerReplan` use `plan.usedRoadMode` so a fallback stays Both for the trip.
  5. Render the fallback notice in the stops drawer header (the visible post-plan surface) and as a line in the Android Auto summary; the sheet controls card is not enough.
- **Execution note:** Extract `roadModeNotice(requested, used)` and `replanRoadMode(plan, state)` as pure helpers so the JVM suite covers the decision; SharedPreferences and Compose are device-smoke only.
- **Test scenarios:**
  - Mode keys round-trip through the store codec; unknown values fall back to Both.
  - `roadModeNotice` returns a message naming the failed mode only when requested differs from used.
  - `replanRoadMode` returns the plan's used mode after a fallback and the selected mode otherwise.
  - Both result quality and stops stay unchanged by the metadata fields.
- **Verification:** emulator/phone smoke: selector visible, persists across restart, disabled during navigation, fallback notice visible in the stops drawer, AA summary line present.

### U5. Documentation and regression evidence

- **Goal:** Future sessions can run the backend, use the selector, and trust the Both regression line.
- **Requirements:** R5, R12, R14.
- **Dependencies:** U1–U4.
- **Files:** `AGENTS.md`, `backend/osrm/README.md`, `docs/plans/2026-10-26-1326-feat-road-type-selector-plan.md`.
- **Approach:**
  1. Record the profile contract, mode semantics, fallback rule, and backend runbook in `AGENTS.md`.
  2. Record the Both regression evidence and the profile smoke result with the pull request.
- **Test expectation:** none — documentation and evidence only.
- **Verification:** `AGENTS.md` answers how to start the backend and what each mode means without reading the code.

---

## Verification Contract

| Gate | Command | Done signal |
|---|---|---|
| Unit tests | `./gradlew :app:testDebugUnitTest` | Green; Both regression, mode plumbing, fallback, capability, cache-key tests pass |
| Build | `./gradlew :app:assembleDebug` | APK builds |
| Lint | `./gradlew :app:lintDebug` | Zero lint errors |
| Backend smoke | `docker compose -f backend/osrm/docker-compose.yml up -d` then `scripts/osrm-profiles-smoke.sh` | All three modes return `Ok`, geometries/distances differ, and pure-motorway duration matches car within 5 % |
| Both regression | Same backend and extract for the baseline and the change, JVM fixture plus phone/emulator plan | Identical stops, targets, ETAs, distance, and geometry; base URL and OSRM data version recorded |
| Selector smoke | Emulator/phone | Three modes visible, persisted across restart, plan cleared on change, selector disabled while navigating, Android Auto summary shows the mode/fallback |
| Fallback smoke | Force an unsupported mode or use the public demo as the backend | Both plan returned with the fallback flag, stops-drawer notice, and AA summary line; selector unchanged |

Optimization/behavior exit criterion: each mode is verified on the reference backend, Both is byte-for-byte the stock route, and no mode result is ever labelled with a mode the backend did not serve.

---

## Definition of Done

- The reference backend starts from the runbook and serves both profiles with the capability endpoint; the smoke script passes.
- Both reproduces the pre-change route and plan on the fixed scenario.
- Highway and Normal route requests use their profile and exclusion; charger detours use Both.
- A failed or unsupported mode returns a Both plan with metadata, one `plan-timing` line, and notices in the stops drawer and Android Auto summary.
- The selector persists across restarts, clears the plan on change, is disabled while navigating, and the background re-plan uses the active plan's used mode.
- The reference backend starts from the runbook, serves `/profiles`, and the smoke script proves the three modes differ without changing durations.
- `AGENTS.md` documents the modes, the backend runbook, the limiter pace, and the fallback rule.
- No dead experimental profile or client code remains in the diff.

