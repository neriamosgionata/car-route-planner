---
title: Planner precision and call-budget pass - Plan
type: perf
date: 2026-09-22
deepened: 2026-09-22
artifact_contract: ce-unified-plan/v1
product_contract_source: ce-plan-bootstrap
execution: code
---

# Planner precision and call-budget pass - Plan

## Goal Capsule

- **Objective:** A phone route plan is more accurate and materially cheaper in network traffic: predicted energy/ETA and charging-stop choices track reality more closely, and a typical plan completes within a small bounded request budget against OSRM, Open Charge Map (OCM), and Open-Meteo, provable by the JVM test harness and a device smoke run.
- **Means:** charger candidates from the local charger database with budgeted OCM gap-fill (KTD1), a matrix-based candidate prefilter under a shared rate limiter (KTD2), two-stage scoring over the full pool (KTD3), charge time bounded by station power plus stop overhead (KTD4), per-segment speed plus filtered elevation in the energy profile (KTD5, KTD6), and signed wind projection onto the route heading (KTD7).
- **Authority:** the Product Contract wins on product behavior; KTDs win on implementation mechanism within their cited requirements; unit bodies add unit-local detail only.
- **Stop conditions:** stop and report if DB-first sourcing cannot be delivered without a Room schema change (destructive migration wipes the cached chargers), if the OSRM table service proves unavailable in practice, or if a staged profile change cannot keep the live-projection and calibration contracts intact.
- **Execution profile:** `code`; production changes in the planner, consumption model, planner-side clients, and the charger store read path; tests and `AGENTS.md` updated with the code.
- **Finisher:** the implementer lands units in dependency order, runs the Verification Contract gate, updates `AGENTS.md`, and installs the debug build on the test device (repo workflow rule).

---

## Product Contract

### Summary

Improve the planner's accuracy and its network-call cost in one pass: source charger candidates from the locally cached charger database, rank the full candidate pool with cheap math and verify only the top few with real routing and elevation, feed the consumption model per-segment speeds, a filtered elevation profile, and direction-aware wind, and model charge time against the station's actual power. The existing search shape — diversion at the first SoC-threshold crossing, exact charge target, backtracking ladder — is preserved; a global re-optimizer stays out of scope.

### Problem Frame

The planner is network-bound and approximations stack up. Each leg probes OCM at up to ~13 route points with a radius ladder, and each of up to six candidates fetches a real OSRM leg in parallel — bursts against a public router whose published policy is one request per second. Onward legs are estimated as straight line × 1.3 at 95 km/h, so a charger behind a slow approach can be mis-ranked. Energy uses one average speed per leg even though aero drag is quadratic, elevation gain/loss accumulates from raw Copernicus DEM samples (a surface model whose canopy and building noise fabricates climb and regen), wind enters as a positive scalar from a single midpoint sample, and charge time is computed from the vehicle curve alone — a 50 kW station is modeled at 120+ kW. Meanwhile the ~124k-charger Room cache built for the map view sits unused by the planner. Plans are slower than they need to be, expose the app to rate limiting, and stay optimistic on ETA and wrong on station choice exactly where it matters.

### Requirements

**Candidate sourcing**

- R1. Charger candidates come from the locally cached charger store first; live OCM fills gaps only, within a per-plan call budget, and a plan completes from the cache alone when OCM is unavailable or unconfigured.
- R2. Candidate qualification is applied to cached records over the stored best-connector projection: minimum power and fast-connector text on the stored connector, operational chargers ranked ahead of non-operational ones rather than dropped, and no record-level age cutoff — coverage freshness governs fetching, not planner eligibility. Because the cache stores only the best connector per POI (map-grade), a POI whose stored connector is AC while its live CCS connector is non-operational can be dropped from the cache path where live OCM would keep it; that divergence is an accepted limitation of the no-schema-change constraint and is pinned by a mixed-connector test.

**Search and call budget**

- R3. Candidate scoring runs in two stages: a no-network ranking over the full candidate pool, then real routing/elevation for the top few in batches; a failed batch falls through to the next ranked batch instead of failing the leg, and every stage-2 rejection joins the exclusion set.
- R4. Planner OSRM traffic obeys the public demo policy of at most one request per second, and a matrix (table) call replaces per-candidate route calls wherever only distance and duration are needed.
- R5. Search invariants are preserved: divert at the first threshold crossing, exact charge target with the backtracking ladder, first infeasible candidate accepted as baseline, detour measured against the route remaining from the departure point, and a winner below the arrival floor excluded rather than re-charged.

**Consumption-model fidelity**

- R6. When the route client supplies per-segment speeds, the energy profile uses them; otherwise the profile falls back to route-average speed; non-positive or absurd segment speeds are clamped so energy stays finite.
- R7. Elevation gain and loss derive from a filtered profile that suppresses DEM sampling noise while preserving genuine monotone climbs.
- R8. Charge time and charger ranking use the minimum of the vehicle charge curve and the station's deliverable power, and per-stop time includes a fixed setup overhead.
- R9. Wind enters as a signed projection of the wind vector onto the route heading instead of a positive scalar.

**Verification and documentation**

- R10. New pure logic is covered by JVM tests through the existing seams (collaborator interfaces, fakes, internal helpers), including an exhaustive-reference oracle over the full fixture candidate pool and call-count/limiter assertions.
- R11. `AGENTS.md` records the drift found during planning and the new conventions: the OSRM demo's 1 req/s policy; the demo's verified support for `route` and `table` `annotations` while `steps` remains the chosen per-segment-speed source (already in the route response, aligned with the decoded geometry); charge time honoring station power; DB-first planner sourcing; and the charger-DB no-schema-change constraint.

**Failure handling**

- R12. When a leg has no candidate and the cause is an empty cache combined with an unavailable or unconfigured OCM, the plan failure message says so and points at the Config charger cache, distinct from the genuinely-unreachable-route message.

### Key Decisions

- KD1. This pass improves the existing greedy + backtracking planner; a global dynamic-programming re-optimizer is deferred. (session-settled: user-approved — chosen over a global DP rewrite: keeps the change bounded and low-risk while capturing most of the accuracy and latency win.) Governs R3, R5.

### Success Criteria

- SC1. Fake-driven call counts for a representative one-stop plan drop to at most three OSRM route calls — the initial route, one stage-2 shortlist leg, and the committed onward leg — plus one table call (baseline: one route per scored candidate), and to zero OCM calls when the cache has qualifying candidates (baseline: a per-probe radius ladder); stage 2 evaluates the ranked pool one candidate at a time so the bound holds, gap-fill plans spend at most six OCM calls, and elevation requests stay shortlist-bounded.
- SC2. No planner issues OSRM requests faster than one per second process-wide (including concurrent phone and background plans), asserted against a fake clock.
- SC3. On synthetic scenarios the planner's first stop and total arrival time are within 5% of the exhaustive best computed over the full qualified fixture candidate pool (not only the seed stage 2 saw), with identical feasibility.
- SC4. At an equal SoC window, a 50 kW station yields strictly longer modeled charge minutes than a 150 kW station, and both the plan ETA and the live-projection ETA reflect the difference.
- SC5. A zero-speed segment yields finite energy; a mixed-speed profile differs from the average-speed profile for the same route; a monotone ramp's net gain survives elevation filtering while a noisy flat profile's phantom gain shrinks.
- SC6. Device smoke: with a populated charger cache a plan succeeds with no OCM key configured; with an empty cache and no key the failure message names the cache/OCM cause.
- SC7. On the test device, a one-stop plan over the same route and SoC with a populated charger cache completes in at most half the pre-change wall-clock time (baseline captured before U1–U3 land).

### Scope Boundaries

In scope: the phone planner pipeline (`route/`), `data/ConsumptionModel.kt` and vehicle constants, planner-side network clients, the charger store's read path, planner tests, and `AGENTS.md`.

#### Deferred to Follow-Up Work

- Global DP / optimal charger-set selection.
- Self-hosted OSRM (would integrate DEM, removing the elevation API and the public rate limits).
- Persistent elevation caching, weather sampling along the route, traffic-aware speeds.
- OBD-log-derived regen/preconditioning thresholds and charger reliability (dead-station) weighting.
- A charger-corridor query for the map layer.

Outside this product's identity: user accounts, charger payments/price data, turn-by-turn voice guidance.

### Dependencies

- The Room charger cache may be empty on a fresh install; R1's OCM gap-fill keeps plans working and R12 makes the cause visible.
- The merged JVM test harness (fakes in `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`, collaborator interfaces in `route/PlannerClients.kt`) is the verification substrate.
- Public services: OSRM demo (`table` verified working, `annotations` verified available), Open-Meteo elevation (100 coordinates per request, 10,000/day free tier), OCM (900 requests/day budget already used by the bulk cache).

### Sources

- OSRM/FOSSGIS usage policy and demo limits (`routing.openstreetmap.de` about page, FOSSGIS usage terms); OSRM HTTP docs for `route`, `table`, `annotations`, and coordinate caps.
- Live verification during planning: `table` works at 10×10–100×100, 101 coordinates are rejected, `route` `annotations` (`distance`, `speed`) and `table` `annotations=distance,duration` both return their arrays on the demo, and `steps` carries per-step distance and duration.
- Open-Meteo elevation API and pricing pages for the 100-coordinate cap and free-tier quotas.
- OCM API docs for `polyline` corridor filtering and `distance`-as-cap semantics.
- HERE EV routing docs for station-power capping and charging setup duration as the production analogue.
- ABRP wind-influence data for head/tail/cross asymmetry; NREL `gradeit` and Wood et al. for DEM filtering; Copernicus DEM handbook for the DSM (not bare-earth) caveat; Fiori et al. for average-speed model limits.

---

## Planning Contract

### Key Technical Decisions

- KTD1. **Charger candidates come from the cached charger store behind a new read-side seam, with budgeted live-OCM gap-fill.** A composite implements the existing charger-finder seam; the Room-backed local read sits behind its own interface, queries bounded bounding boxes around each probe area (power-ordered LIMIT or ring queries, with a retained-candidate cap so dense corridors cannot materialize tens of thousands of rows), applies qualification locally (R2), and delegates to live OCM only when the cache yields nothing for that area, capped at six OCM calls per plan. Gap-fill results are merged into the cache as ordinary rows — never coverage records or tombstones — so a second plan in an area where gap-fill found chargers spends no OCM budget; an area where OCM has nothing qualifies as a gap again on each plan, bounded by the per-plan budget. The source carries an outcome reason (cache-empty, OCM-unavailable, no candidates) into the failure message (R12), and the Room-backed source owns charger-store and environment-store initialization so planner paths cannot hit an uninitialized database. The Room implementation stays out of the pure planner; the seam is faked in JVM tests. No Room schema or index change is made — `fallbackToDestructiveMigration` would wipe the ~124k-charger cache. (session-settled: user-approved — chosen over live OCM probing per route point: removes the dominant plan latency.)
- KTD2. **OSRM traffic is batched and rate-limited.** A process-wide token-bucket limiter (≤1 req/s, injectable clock), shared by every planner instance including concurrent phone and background plans, guards route and table calls. One `table` call over a bounded seed set (probe points ∪ stage-1 seed chargers ∪ destination, ≤100 coordinates) provides real distances/durations for reachability and detour ranking; a real `route` is fetched only for stage-2 shortlist entries and the committed leg. `steps=true` stays on the route request because step distances/durations are the per-segment speed source (KTD5). Semantics verified live during planning: `table` works and both `route` and `table` honor their `annotations` arrays; `steps` is chosen for per-segment speed because it is already in the route response and aligned with the decoded geometry.
- KTD3. **Two-stage candidate scoring over the full pool.** Stage 1 ranks every qualified candidate with no network calls (straight-line reachability with a conservative margin, straight-line detour and energy estimate); stage 2 fetches real routing/elevation for a batch of three candidates, continuing down the ranked pool on failure and recording every rejection in the per-leg exclusion set, so a backtracking re-pick resumes the batch cursor rather than restarting at rank zero. The current fixed six-candidate truncation and its sort key are replaced by a bounded seed cap for the table query and a stage-2 stop rule: stop when the best remaining stage-1 estimate can no longer beat the committed arrival within the SC3 margin, or when the batch budget is spent. (session-settled: user-approved — chosen over real-data-for-all or heuristics-for-all: bounded calls with better ranking.)
- KTD4. **Charge time is bounded by station power and includes stop overhead.** The charge-time integral runs on the minimum of the vehicle curve and the station's rating adjusted by a conservative delivery derate; a fixed per-stop setup constant joins the arrival-time objective. Ranking and ETA both use it.
- KTD5. **The energy profile uses per-segment speeds with safe fallback.** Step durations/distances from the already-fetched route response are mapped onto the decimated samples (length-weighted) and clamped to a floor; when steps are absent, mismatched, or degenerate, the leg falls back to route-average speed. (session-settled: user-approved — chosen over route-average speed + raw DEM: removes the average-speed bias in the quadratic aero term.)
- KTD6. **Elevation input is filtered before gain/loss accumulation.** A short median-then-moving-average filter runs on the sampled elevations, with a hysteresis threshold for sub-noise reversals; genuine monotone ramps keep their net gain (test-pinned).
- KTD7. **Wind is projected, not scalar.** The weather fetch adds wind direction, which Open-Meteo reports as the direction the wind blows FROM (meteorological convention); the model projects the wind vector onto the segment bearing (signed, car-height factor) so tailwinds and crosswinds are represented; missing direction degrades to the current scalar behavior. The convention is pinned by an externally anchored fixture (northbound route: direction 0 ⇒ headwind, direction 180 ⇒ tailwind).
- KTD8. **Verification rides the existing JVM seams.** Fakes gain steps, table matrices, and a local charger source; an oracle test compares planner choice against exhaustive scoring over the fixture candidate set; pure helpers (limiter, speed mapping, elevation filter, ranking, qualification) carry the precision-critical tests, while Room DAO behavior is covered by device smoke plus pure helper tests.

### High-Level Technical Design

Candidate pipeline (per leg):

```mermaid
flowchart TB
  A[Simulate drain to threshold crossing] --> B[Corridor probes + crossing region]
  B --> C{Local charger store<br/>has qualifying candidates?}
  C -- yes --> D[Stage 1: no-network rank<br/>reachability + detour estimate]
  C -- no --> E[OCM gap-fill within budget]
  E --> D
  D --> S[Bounded seed: top-M by stage-1 estimate]
  S --> F[OSRM table: probes + seeds + destination]
  F --> G[Top-K batch re-ranked with real distances]
  G --> H[Stage 2: real route + elevation]
  H --> I{Feasible and reachable?}
  I -- yes --> J[Commit stop at exact target]
  I -- no --> K[Exclude candidate, next batch]
  K --> G
  J --> L{Onward leg solvable?}
  L -- yes --> M[Solved]
  L -- no --> N[Backtrack: raise target, then re-pick]
```

Profile builder (per leg):

```mermaid
flowchart LR
  R[OSRM route<br/>geometry + steps] --> D[Decimate samples<br/>400 m cadence]
  D --> S[Attach per-segment speed<br/>from steps, clamp floor]
  S --> E[Fetch elevation<br/>chunks of 100]
  E --> F[Filter profile<br/>median + moving average]
  F --> G[Accumulate gain/loss<br/>and per-segment energy]
  G --> P[LegProfile cache<br/>keyed by geometry]
```

Call budget for a representative one-stop plan:

| Traffic | Today | Target |
| --- | --- | --- |
| OSRM route calls | 1 initial + up to 6 candidate legA + 1 onward | 1 initial + ≤1 table + ≤2 shortlist/onward |
| OSRM burst rate | up to 6 parallel | limited to 1/s process-wide |
| OCM calls | ~4–13 probe ladder | 0 with cache; ≤ budget without |
| Elevation calls | winner legA + onward | shortlist-limited, winner path unchanged |

### Assumptions

- The OCM `polyline` corridor parameter behaves as documented (docs-only; the repo has no key). Fallback: the existing probe pattern remains the gap-fill shape, so the plan does not depend on it.
- The FOSSGIS demo keeps `table` available; features may change at operator discretion. Fallback: per-candidate routes under the limiter.
- Step granularity is adequate for per-segment speed on the demo; absent or malformed step data falls back per leg.
- Bounding-box queries over ~124k charger rows are fast enough at plan-time call counts (≈12 probes × a few retries) without an index. If device smoke shows otherwise, an index needs a non-destructive migration and is deferred.
- Copernicus DEM canopy and building bias is reduced, not eliminated, by filtering; residual bias is accepted.
- The charger cache is a cache: planner reads never insert coverage records or tombstone rows; gap-fill results are merged as ordinary charger rows, and no record-level age cutoff applies to planner eligibility (R2).

### Alternative Approaches Considered

- **Keep live OCM probing, add an in-memory cache only.** Rejected: the dominant latency is the probe ladder itself, and the local DB already has Europe-wide coverage and freshness rules.
- **Use OSRM `annotations` for per-segment speed.** Rejected: supported on the demo (verified), but the route response already carries `steps` with per-step distance and duration aligned to the same geometry, so `steps` avoids a parallel numeric array with no accuracy gain.
- **Fetch real routes for all candidates behind the limiter.** Rejected: serializes candidate scoring and still spends calls; the table call gives exact distances/durations for ranking, and only the shortlist needs geometry and elevation.
- **Global DP over all stops.** Deferred per KD1.
- **Persistent elevation and route caches.** Deferred; this pass fixes correctness and the call shape first.

### System-Wide Impact

- `PlanResult.points` and its SoC curve become more accurate; live projection, background re-plan, and auto-calibration consume the same contracts and instances, but their pinned test values may shift. Projections stay idempotent and keyed on the points instance.
- The charger store gains a second reader (planner coroutines) with a different query shape than the map viewport path; tombstone and coverage write rules stay map-only.
- `PlanViewModel` and `ObdService` construct the new sourcing collaborator; both must keep working when the phone UI never initialized the store (lazy, idempotent init).
- `AGENTS.md` is the only institutional doc; it carries the corrections (R11).

### Risks & Mitigations

| Risk | Mitigation |
| --- | --- |
| Planner regressions in backtracking invariants | R5 pins them; existing tests stay green or are updated with explicit rationale; oracle test (U8) |
| Room schema change wiping the charger cache | No schema change in this pass; query-only DAO additions |
| OCM corridor or gap-fill unverified or rate-limited | Existing probe ladder retained as fallback; per-plan budget; plans complete from cache (R1) |
| Rate limiter slows plans | Batching keeps total OSRM calls few, so the limiter's added wait stays negligible |
| Rate limiter owned per client instance would allow 2 req/s across concurrent planners | Process-wide limiter shared by every planner instance, including the background re-plan path (KTD2) |
| Dense-corridor DB query materializing tens of thousands of rows | Power-ordered LIMIT or ring queries with a retained-candidate cap (KTD1) |
| Gap-fill without a cache write re-spends OCM budget on every later plan | Gap-fill results merge into the charger cache; coverage and tombstones stay map-only (KTD1) |
| Elevation quota burn from stage-2 verification | Shortlist-limited elevation; losers keep flat profiles; geometry-keyed caches preserved |
| Step-to-sample misalignment | Alignment validated; per-leg fallback to average speed when steps mismatch (R6) |
| Stage-1 mis-ranking hides the true winner beyond the seed cap | Conservative stage-1 margins; seed cap sized at several times the expected winner count; oracle tests (U8) expose it |
| Zero-speed segments producing infinite energy | Speed floor clamp; the pinned zero-speed test is updated deliberately |
| Cache data races under parallel scoring | Concurrent collections or single-writer discipline — the profile and route caches are written during stage 2 while other candidates score in parallel |
| Longer phases ignore cancellation | Cancellation checks between batches and before commit; background re-plan cancel path |
| Attempt or depth guards trip with a larger pool | Work budget scales with pool size; failure detail keeps the lowest-SoC report |
| Test pins on old call counts and stages | U8 enumerates the pinned tests and updates them deliberately |

---

## Implementation Units

### U1. Charger source seam and cached sourcing

- **Goal:** Candidates come from the local charger store first, with budgeted live-OCM gap-fill, behind a seam the planner can be tested against.
- **Requirements:** R1, R2, R12; KTD1.
- **Dependencies:** none.
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/route/PlannerClients.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/ChargerStore.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/ChargerSourcing.kt` (new)
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/main/java/com/mg4/routeplanner/ui/PlanViewModel.kt`
  - `app/src/main/java/com/mg4/routeplanner/obd/ObdService.kt`
  - `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/ChargerSourcingTest.kt` (new)
  - `app/src/test/java/com/mg4/routeplanner/data/ChargerStoreTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
- **Approach:**
  - Add a read-side interface for local charger lookup; the Room-backed implementation runs bounded bounding-box queries (power-ordered LIMIT or ring queries, retained-candidate cap) and applies R2 qualification through a pure helper.
  - The composite implements the existing charger-finder seam: local first per probe area, live OCM only when that area yields nothing, per-plan budget, and counters (local hits, remote calls) for tests; gap-fill results merge into the cache.
  - Store and environment initialization live with the Room-backed source (lazy, idempotent), so no planner path can hit an uninitialized database.
  - `collectChargers` consumes the source; the source's outcome reason flows into the plan failure message so cache-empty/OCM-unavailable reads differently from unreachable (R12).
  - Extract qualification, bbox ranking, and seed selection into pure functions so the DB path is JVM-testable without Room.
- **Patterns to follow:** collaborator interfaces and fakes (`route/PlannerClients.kt`, `TestFixtures.kt`); the map layer's DB usage (`ui/MapTab.kt` refresh path) for merge and coverage rules — planner gap-fill merges charger rows only; coverage and tombstone writes stay map-only.
- **Test scenarios:**
  - Cache has qualifying chargers: the source returns them with zero remote calls, visible in counters.
  - Cache empty for a probe area: the source falls back to OCM within the budget and stops calling once the budget is spent.
  - Cache rows below the power threshold, or whose stored best connector is not CCS/CHAdeMO, are excluded; non-operational rows rank below operational ones but stay candidates (legacy behavior preserved).
  - Mixed-connector POI: a cached row whose stored best connector is AC is excluded even where live OCM would return a fast non-operational connector — the accepted divergence from R2 is pinned.
  - Gap-fill merges into the cache: a second plan over the same probe area makes zero remote calls.
  - A dense-corridor query returns at most the retained-candidate cap, ordered by power, without loading the whole bounding box.
  - OCM throws (blank key, 429, network error — the fake gains a throw mode): the source degrades to cached results and the plan still succeeds when the cache had candidates.
  - Cache empty and OCM unavailable: the failure message names the cache/OCM cause and Config, distinct from the unreachable-route message.
  - Qualification helper: applies the power and connector filters, orders by the operational flag, respects the radius, and dedupes by charger id.
- **Verification:** fake-driven sourcing tests pass; device smoke plans successfully from a populated cache with no OCM key; test counters prove zero remote calls on a cache hit.

### U2. OSRM request budget: limiter and table prefilter

- **Goal:** Planner OSRM traffic obeys 1 req/s, and one matrix call replaces per-candidate routes wherever only distance and duration are needed.
- **Requirements:** R4; KTD2.
- **Dependencies:** none.
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/data/net/Clients.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/net/Dtos.kt` (table response)
  - `app/src/main/java/com/mg4/routeplanner/data/net/RateLimiter.kt` (new)
  - `app/src/main/java/com/mg4/routeplanner/route/PlannerClients.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/net/OsrmClientTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/net/RateLimiterTest.kt` (new)
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerMathTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`
- **Approach:**
  - A pure token-bucket limiter with an injectable clock is owned process-wide and injected into every OSRM client; route and table calls both traverse it.
  - Add a table call (sources/destinations, `annotations=distance,duration`) with a coordinate-cap guard; keep `steps=true` on route responses.
  - Stage-1 ranking selects a bounded seed set; the table call covers probes ∪ seeds ∪ destination and the refined ranking consumes its distances/durations. `osrmCache` and route calls remain for geometry-dependent paths.
  - Switch planner caches to concurrent structures — the profile and route caches are written during stage 2 while other candidates still score.
- **Patterns to follow:** `NetClient` retry semantics; existing `OsrmClient` DTO style; `PlannerMath` pure-helper extraction.
- **Test scenarios:**
  - Limiter: with a fake clock, N immediate acquisitions at a 1/s rate never exceed one per second, and acquisitions resume once time advances.
  - Limiter across instances: two planners sharing the limiter never exceed one request per second combined.
  - Seed selection: with more candidates than the table budget, the seed helper selects at most the cap ordered by stage-1 estimate, and the table request stays within the coordinate cap.
  - Table call: a wire-level test decodes a matrix response; a request over the coordinate cap is rejected before hitting the network.
  - Planner uses table distances/durations for ranking instead of fetching a route per candidate; the OSRM call-count test asserts the new expected counts.
  - Table failure falls back to the previous per-candidate route path without failing the leg.
- **Verification:** limiter and wire-level tests pass; the call-count test pins the reduced counts; a device plan completes with no visible stall from the limiter.

### U3. Two-stage candidate scoring over the full pool

- **Goal:** Rank every qualified candidate cheaply, then verify only the top batch with real routing and elevation, falling through on failure.
- **Requirements:** R3, R5; KD1, KTD3.
- **Dependencies:** U1, U2, U4 (ranking uses station-aware charge minutes).
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/PlannerMath.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerMathTest.kt`
- **Approach:**
  - Split candidate evaluation into a no-network rank stage (straight-line reachability with a conservative margin, straight-line detour and energy) and a real evaluation stage over a batch of the ranked pool seeded by the table-refined ordering.
  - Replace the fixed six-candidate truncation; iterate the ranked pool in batches with a resumable cursor until a winner is committed or the stop rule fires (no remaining estimate can beat the committed arrival within the SC3 margin, or the budget is spent); add each stage-2 rejection to the per-leg exclusion set.
  - Time-based assertions in this unit are provisional until U4–U7 land; prefer relative and ordering assertions here and let U8 pin absolute values.
  - Scale the attempts/depth guards with pool size so a bigger pool cannot trip the generic failure; add cancellation checks between batches.
  - Keep the exact-target, feasible-first, and backtracking logic on top of the new ordering.
- **Patterns to follow:** existing scoring math and `CommitOutcome` handling; `PlannerMath` pure helpers.
- **Test scenarios:**
  - A pool larger than the old cap: the best candidate by real arrival time wins, not merely the first six.
  - Top-ranked candidates all fail real routing/elevation: the next batch is evaluated and the plan still succeeds.
  - All candidates fail stage 2: the leg fails with the existing failure message and no infinite re-pick (exclusion set covers stage-2 rejections).
  - Backtracking re-pick resumes the batch cursor: after an unreachable winner, evaluation continues with the next ranked candidate rather than restarting at rank zero.
  - Rank stage: an unreachable candidate is rejected without a network call; a reachable one survives to stage 2.
  - Preserved invariants: first infeasible candidate baseline, detour versus remaining route, winner-below-floor exclusion, +10% ladder, unwind restores state.
  - Cancellation between batches stops the plan promptly.
- **Verification:** new and updated planner tests pass; a device plan with a populated cache picks a sane stop and progress stages remain ordered.

### U4. Charge time honors station power and stop overhead

- **Goal:** Charging minutes and charger ranking reflect the station's deliverable power plus per-stop setup time.
- **Requirements:** R8; KTD4.
- **Dependencies:** none (lands before U3, which consumes station-aware charge minutes).
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/data/ConsumptionModel.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/VehicleProfile.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/LiveProjection.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/ConsumptionModelTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/LiveProjectionTest.kt`
- **Approach:**
  - The charge-time integral takes the station rating as an input and uses the minimum of the vehicle curve and the derated rating; callers pass the candidate's power (still displayed as today).
  - Add a per-stop setup constant to the vehicle profile and place it inside the stop's charge minutes, so the plan ETA, the live projection, and the OBD projection card agree.
  - Live projection recomputes charge minutes with the stop's stored station power, so a 50 kW stop does not project faster mid-drive than it was planned.
  - Keep a single-argument path only for callers that genuinely lack station data; its output keeps the vehicle-curve behavior.
- **Patterns to follow:** `chargePowerKw` curve interpolation; vehicle-profile constants.
- **Test scenarios:**
  - Same SoC window at 50 kW versus 150 kW: strictly longer modeled minutes and a later ETA for the slower station.
  - A station above the vehicle's peak: time equals the vehicle-curve-only time.
  - Live projection recomputes charge minutes with the stop's station power and matches the plan's station-limited value.
  - A setup constant shifts a one-stop plan's duration and the stop ETA by exactly one constant.
- **Verification:** consumption-model and planner tests pass; in a two-charger scenario the faster station ranks ahead when everything else is equal.

### U5. Per-segment speed in the energy profile

- **Goal:** Energy uses per-segment speeds from route steps when available, with a safe fallback.
- **Requirements:** R6; KTD5.
- **Dependencies:** none (`steps=true` is already requested and decoded; the route holder drops the legs today).
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/PlannerMath.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/ConsumptionModel.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerMathTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/ConsumptionModelTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
- **Approach:**
  - Carry step distance and duration through the route holder; map them onto decimated samples length-weighted (pure helper), clamp to a speed floor, and feed the per-segment speed into energy accumulation; fall back to route-average when steps are absent or mismatched.
  - Guard the model's divide-by-speed path so stop and zero-speed segments stay finite; the pinned zero-speed test changes deliberately.
- **Patterns to follow:** `decimate` semantics and its pinned counts (do not change `decimate`); `LegProfile` construction loops.
- **Test scenarios:**
  - Mixed step speeds: the profile differs from the average-speed profile, and summed segment energy matches the pure helper's output.
  - Zero or very low step speed: energy is finite and the clamp value is visible in the test.
  - No steps (fake route): behavior matches the current average-speed result.
  - Step/geometry length mismatch: falls back per leg without throwing.
  - `decimate` pinned counts unchanged.
- **Verification:** math tests pass; a planner test with a step-carrying fake produces a different pinned arrival SoC than the average-speed fake.

### U6. Filtered elevation profiles

- **Goal:** Gain and loss come from a filtered elevation profile so DEM noise stops fabricating climb and regen.
- **Requirements:** R7; KTD6.
- **Dependencies:** none.
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/route/PlannerMath.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerMathTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
- **Approach:**
  - A pure filter (short median then moving average, plus a hysteresis threshold for sub-noise reversals) runs on sampled elevations before gain/loss accumulation; the flat-terrain path is unaffected.
  - Keep the elevation-fetch fallback (flat on failure) and the geometry-keyed profile cache unchanged.
- **Patterns to follow:** `LegProfile` accumulation; existing fake elevation ramps.
- **Test scenarios:**
  - Monotone ramp: net gain after filtering stays within a small tolerance of the raw ramp.
  - Noisy flat profile: phantom gain and loss are strictly smaller after filtering.
  - Empty or very short input: identity behavior, no crash.
  - Planner ramp tests still exercise the backtracking path (fixtures updated if filtering attenuates them).
- **Verification:** math tests pass; planner tests that depend on elevation ramps are green after a deliberate fixture or threshold decision.

### U7. Direction-aware wind

- **Goal:** Wind is projected onto the route heading and signed, so tailwinds and crosswinds are represented.
- **Requirements:** R9; KTD7.
- **Dependencies:** none.
- **Files:**
  - `app/src/main/java/com/mg4/routeplanner/data/net/Dtos.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/net/Clients.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/ConsumptionModel.kt`
  - `app/src/main/java/com/mg4/routeplanner/route/RoutePlanner.kt`
  - `app/src/main/java/com/mg4/routeplanner/data/GeoTools.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/net/NetDtosTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/net/WeatherClientTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/ConsumptionModelTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/data/GeoToolsTest.kt`
- **Approach:**
  - Extend the weather fetch and DTO with wind direction; add a bearing helper in `GeoTools`; the model projects the wind vector onto the segment bearing with a car-height factor, keeping the current magnitude convention where direction is unavailable.
  - Apply per segment where segments have bearings; coarse paths keep the leg-level behavior.
- **Patterns to follow:** `WeatherSample` plumbing; `GeoTools` pure helpers with tests.
- **Test scenarios:**
  - Pure headwind and pure tailwind produce energy above and below the no-wind baseline, including one fixture whose expected sign follows from the meteorological-FROM convention (northbound route: direction 0 ⇒ headwind, direction 180 ⇒ tailwind).
  - Crosswind produces a positive drag term without a sign flip.
  - Missing wind direction falls back to today's scalar behavior (pinned equivalence).
  - Bearing helper: known coordinate pairs produce expected cardinal bearings.
- **Verification:** model, DTO, and geo tests pass; a planner test with a tailwind fixture predicts lower consumption than the headwind fixture.

### U8. Oracle, call-budget verification, and documentation

- **Goal:** Pin choice quality and traffic budgets in tests and record the research drift in `AGENTS.md`.
- **Requirements:** R5, R10, R11; KTD8.
- **Dependencies:** U1, U2, U3 (U4–U7 extend it opportunistically).
- **Files:**
  - `app/src/test/java/com/mg4/routeplanner/route/PlannerOracleTest.kt` (new)
  - `app/src/test/java/com/mg4/routeplanner/route/RoutePlannerTest.kt`
  - `app/src/test/java/com/mg4/routeplanner/TestFixtures.kt`
  - `AGENTS.md`
- **Approach:**
  - Build a fixture scenario family (one-stop, multi-stop, unreachable winner, empty cache) where an exhaustive reference computes the best feasible candidate and total time over the full qualified fixture pool, independent of the seed stage 2 evaluated; assert the planner's choice and time stay within the pinned tolerance.
  - Assert call counters from the fake collaborators: OSRM route/table counts, OCM calls (at most six per plan, zero on cache hits), and elevation calls (shortlist-bounded, at most one chunk of 100 coordinates per shortlist leg).
  - Re-pin the tests whose expectations the pipeline intentionally changes, and list them here so the change is deliberate: the three-route-call count, the ordered progress stages, the failure-message text and widening stage, the zero-speed energy pin, the weather query parameters, and the cached-qualification pins added in U1.
  - Update `AGENTS.md`: OSRM demo policy (1 req/s), verified `route`/`table` `annotations` support on the demo alongside the `steps`-based per-segment speed choice, charge time honoring station power, DB-first sourcing and the no-schema-change constraint, and the new test inventory.
- **Patterns to follow:** the fake-driven `RoutePlannerTest` style; the `AGENTS.md` maintenance rule.
- **Test scenarios:**
  - Oracle: the planner's first stop equals the exhaustive best over the full fixture pool (or stays within tolerance) on the one-stop and multi-stop fixtures, with total times within the pinned tolerance.
  - Traffic: a cache-hit plan makes zero OCM calls and no more than the pinned OSRM route/table counts.
  - Regression: the previous failure, ladder, and unreachable-winner tests still pass against the new pipeline, updated deliberately where the call shape changed.
  - Documentation: `AGENTS.md` carries each drift item from R11 in the appropriate section.
- **Verification:** the full JVM suite plus build and lint gate passes; the `AGENTS.md` diff matches the R11 list.

---

## Verification Contract

| Check | Command | Applies to |
| --- | --- | --- |
| Unit suite | `./gradlew :app:testDebugUnitTest` | all units |
| Build | `./gradlew :app:assembleDebug` | all units; required after U1–U3 |
| Static analysis | `./gradlew :app:lintDebug` | all units |
| Device install and smoke | `./gradlew :app:installDebug`, then plan a route on the Map tab | U1, U2, U3, U8 |
| Plan latency comparison | time a one-stop plan on the device, three runs, versus the pre-change baseline | U1, U2, U3, U8 (SC7) |
| Cache-only plan smoke | plan with the OCM key cleared after populating the charger cache | U1, U8 |
| Call-budget assertions | inside the unit suite (fake counters) | U1, U2, U3, U8 |
| Oracle comparison | inside the unit suite (`PlannerOracleTest`) | U8 |

No instrumented test source set exists; Room DAO behavior is verified by device smoke plus pure helper tests.

---

## Definition of Done

- Requirements R1–R12 are covered by landed units; every feature-bearing unit's scenarios exist as tests.
- `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug` passes with zero failures and zero lint errors.
- A one-stop plan shows the reduced call counts and rate compliance in tests; a device smoke plan succeeds from the cache with no OCM key.
- Live-projection, background-replan, and auto-calibration contracts still hold (same points-instance semantics; projections stay idempotent).
- `AGENTS.md` carries the corrections and new conventions from R11.
- Cleanup criterion: no leftover experimental fetch paths, no dead caches, no duplicate fixtures; the old per-candidate route path survives only as the documented table-failure fallback.

---

## Appendix

### Research verification notes

- Verified live during planning: OSRM demo `table` works at 10×10–100×100 sizes; 101 coordinates are rejected; `route` `annotations` (`distance`, `speed`) and `table` `annotations=distance,duration` return their arrays on the demo; `steps` carries per-step distance and duration; Open-Meteo elevation rejects more than 100 coordinates per request.
- Not verified: OCM `polyline` corridor filtering (no API key available in the repo) and OCM's undocumented throttling; both are covered by the retained probe-ladder fallback.
- The pinning evidence for average-speed bias and DEM noise is external (Fiori et al.; NREL `gradeit`/Wood et al.; Copernicus DEM handbook); the plan treats the magnitudes as directional and pins only relative behavior in tests.
