package com.mg4.routeplanner.route

import com.mg4.routeplanner.FakeCalibration
import com.mg4.routeplanner.FakeChargerFinder
import com.mg4.routeplanner.FakeElevationFetcher
import com.mg4.routeplanner.FakeLocalChargerLookup
import com.mg4.routeplanner.FakeMatrixFetcher
import com.mg4.routeplanner.FakeRouteFetcher
import com.mg4.routeplanner.FakeWeatherFetcher
import com.mg4.routeplanner.data.CachedChargerFinder
import com.mg4.routeplanner.data.ConsumptionModel
import com.mg4.routeplanner.data.GeoTools
import com.mg4.routeplanner.data.OCM_GAP_FILL_BUDGET
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.testCharger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * Search-quality oracle + call-budget pins (U8, SC3, R10, KTD8).
 *
 * The oracle is NOT an independent physics model. Both the planner and the
 * reference run the same public math: the real fake-route legA, flat
 * per-interval energy at the leg's average speed via [ConsumptionModel], the
 * station-power exact charge target plus the per-stop setup, and the
 * straight-line x1.3 legB estimate. What the oracle does EXHAUSTIVELY is the
 * SEARCH: it scores every candidate in the full fixture pool (not only the
 * seeds stage 2 happened to reach), brute-forces the second stop over the
 * remaining candidates, and walks the same +10 % charge-target ladder the
 * backtracking uses. Its result is therefore the best plan the planner's own
 * objective could find over the pool, so the assertions catch
 * ranking/budget/stop-rule regressions rather than physics drift.
 */
class PlannerOracleTest {

    private val vehicle = VehicleRegistry.byId("mg4-64")

    /** must match the fake route fetcher's average speed */
    private val routeSpeedKmh = 90.0
    private val estimateSpeedKmh = 95.0
    private val roadFactor = 1.3
    private val pointsPerLeg = 24
    private val tempC = 20.0

    private fun planner(
        routes: FakeRouteFetcher = FakeRouteFetcher(avgSpeedKmh = routeSpeedKmh),
        elevation: FakeElevationFetcher = FakeElevationFetcher(),
        finder: ChargerFinder = FakeChargerFinder(emptyList()),
        matrix: MatrixFetcher? = null,
    ): RoutePlanner = RoutePlanner(
        vehicle = vehicle,
        calibration = FakeCalibration(),
        osrm = routes,
        elevation = elevation,
        weatherClient = FakeWeatherFetcher(),
        ocm = finder,
        matrix = matrix,
    )

    private suspend fun RoutePlanner.planRoute(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        startSoc: Double = 1.0,
    ) = plan(startLat, startLon, endLat, endLon, startSoc, tempC = tempC)

    private fun oracle(
        endLat: Double,
        endLon: Double,
        startLat: Double = 47.0,
        startLon: Double = 8.0,
        startSoc: Double = 1.0,
    ) = Oracle(startLat, startLon, startSoc, endLat, endLon)

    private fun assertOracleMatch(plan: PlanResult, oracle: OraclePlan, tolerance: Double = 0.05) {
        assertEquals(
            "first stop",
            oracle.stops.first().name,
            plan.stops.first().name,
        )
        assertEquals("stop count", oracle.stops.size, plan.stops.size)
        val error = abs(plan.durationMinutes - oracle.totalMinutes) / oracle.totalMinutes
        assertTrue(
            "planner ${plan.durationMinutes} min vs oracle ${oracle.totalMinutes} min",
            error <= tolerance,
        )
        assertTrue(
            "arrival ${plan.arrivalSoc} below the ${vehicle.arrivalBufferSoc} buffer",
            plan.arrivalSoc >= vehicle.arrivalBufferSoc - 1e-9,
        )
    }

    // ---------------------------------------------------------------- fixtures

    @Test
    fun `one-stop plan matches the exhaustive oracle over the full pool`() = runTest {
        // six 350 kW decoys off the corridor would win any power-sorted
        // truncation; only the exhaustive reference says which plan is fastest
        val decoys = (1..6).map { i ->
            testCharger(id = i.toLong(), name = "D$i", latitude = 49.0, longitude = 8.6 + i * 0.001, powerKw = 350.0)
        }
        val winner = testCharger(id = 7, name = "Winner", latitude = 49.0, longitude = 8.0, powerKw = 150.0)
        val pool = decoys + winner
        val p = planner(finder = FakeChargerFinder(pool))

        val plan = p.planRoute(47.0, 8.0, 51.047, 8.0)
        val reference = oracle(51.047, 8.0).best(pool)

        assertTrue("oracle found no plan", reference != null)
        assertOracleMatch(plan, reference!!)
        assertEquals("Winner", plan.stops.first().name)
    }

    @Test
    fun `multi-stop plan matches the exhaustive oracle`() = runTest {
        // the exact target at the first stop is infeasible on its own: both
        // sides must brute-force the second stop and walk the charge ladder
        val c1 = testCharger(id = 1, name = "C1", latitude = 50.15, longitude = 8.0)
        val c2 = testCharger(id = 2, name = "C2", latitude = 52.94, longitude = 8.0)
        val pool = listOf(c1, c2)
        val p = planner(finder = FakeChargerFinder(pool))

        val plan = p.planRoute(47.0, 8.0, 55.687, 8.0)
        val reference = oracle(55.687, 8.0).best(pool)

        assertTrue("oracle found no plan", reference != null)
        assertOracleMatch(plan, reference!!)
        assertEquals("C1", plan.stops.first().name)
    }

    @Test
    fun `an unreachable candidate is excluded by both sides`() = runTest {
        // 350 kW but 900+ km off the corridor: both the planner's rank stage and
        // the oracle's reachability gate drop it before scoring
        val far = testCharger(id = 1, name = "Far", latitude = 47.0, longitude = 20.0, powerKw = 350.0)
        val near = testCharger(id = 2, name = "Near", latitude = 49.0, longitude = 8.0)
        val pool = listOf(far, near)
        val p = planner(finder = FakeChargerFinder(pool))

        val plan = p.planRoute(47.0, 8.0, 51.047, 8.0)
        val reference = oracle(51.047, 8.0).best(pool)

        assertTrue("oracle found no plan", reference != null)
        assertOracleMatch(plan, reference!!)
        assertEquals("Near", plan.stops.single().name)
    }

    @Test
    fun `empty cache with unavailable OCM has no solution on either side`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(emptyList()).apply {
            failWith = IllegalStateException("Open Charge Map API key missing.")
        }
        val finder = CachedChargerFinder(local = local, remote = remote)
        val p = planner(finder = finder)

        val error = runCatching { p.planRoute(47.0, 8.0, 51.047, 8.0) }.exceptionOrNull()

        assertTrue("expected IllegalStateException, got $error", error is IllegalStateException)
        val message = error?.message ?: ""
        assertTrue("message=$message", message.contains("cache", ignoreCase = true))
        assertTrue("message=$message", message.contains("Open Charge Map"))
        assertNull(oracle(51.047, 8.0).best(emptyList()))
    }

    // ------------------------------------------------------------ call budgets

    @Test
    fun `cache hit spends zero OCM calls`() = runTest {
        // a charger at every decimated sample point: every probe area is a cache
        // hit, so the remote OCM source must never be touched (R1)
        val cached = (0..24).map { i ->
            testCharger(id = (i + 1).toLong(), name = "C$i", latitude = 47.0 + i * (4.047 / 24), longitude = 8.0)
        }
        val local = FakeLocalChargerLookup(cached)
        val remote = FakeChargerFinder(emptyList()).apply {
            failWith = IllegalStateException("OCM must not be touched on a cache hit")
        }
        val finder = CachedChargerFinder(local = local, remote = remote, merge = { local.merge(it) })
        val elevation = FakeElevationFetcher()
        val p = planner(elevation = elevation, finder = finder)

        val plan = p.planRoute(47.0, 8.0, 51.047, 8.0)

        assertTrue("stops=${plan.stops}", plan.stops.isNotEmpty())
        assertEquals("remote OCM calls", 0, remote.calls)
        assertEquals("finder remote calls", 0, finder.remoteCalls)
        assertTrue("localHits=${finder.localHits}", finder.localHits > 0)
        // elevation stays shortlist-bounded: initial leg + winner legA + onward
        assertEquals("elevation calls", 3, elevation.calls.size)
    }

    @Test
    fun `small pool keeps the three-route-call shape`() = runTest {
        val routes = FakeRouteFetcher(avgSpeedKmh = routeSpeedKmh)
        val elevation = FakeElevationFetcher()
        val matrix = FakeMatrixFetcher()
        val p = planner(
            routes = routes,
            elevation = elevation,
            finder = FakeChargerFinder(listOf(testCharger(id = 1, latitude = 49.0, longitude = 8.0))),
            matrix = matrix,
        )

        val plan = p.planRoute(47.0, 8.0, 51.047, 8.0)

        assertEquals(1, plan.stops.size)
        // start->destination, departure->charger, charger->destination
        assertEquals("OSRM route calls", 3, routes.calls.size)
        // a small pool keeps the direct shortlist shape: no table call
        assertEquals("table calls", 0, matrix.calls.size)
        assertEquals("elevation calls", 3, elevation.calls.size)
    }

    @Test
    fun `gap-fill plan stays inside the per-plan OCM budget`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(listOf(testCharger(id = 1, name = "Gap", latitude = 49.0, longitude = 8.0)))
        val finder = CachedChargerFinder(local = local, remote = remote, merge = { local.merge(it) })
        val p = planner(finder = finder)

        val plan = p.planRoute(47.0, 8.0, 51.047, 8.0)

        assertTrue("stops=${plan.stops}", plan.stops.isNotEmpty())
        assertTrue("remoteCalls=${finder.remoteCalls}", finder.remoteCalls in 1..OCM_GAP_FILL_BUDGET)
        assertTrue("remote.calls=${remote.calls}", remote.calls <= OCM_GAP_FILL_BUDGET)
    }

    @Test
    fun `large pool uses one table call and shortlist-bounded elevation`() = runTest {
        // feasible chargers plus early ones whose exact target exceeds the cap:
        // after the first all-feasible batch the stop rule ends the leg
        val feasible = (1..3).map { i ->
            testCharger(id = i.toLong(), name = "F$i", latitude = 49.0, longitude = 8.0 + i * 0.001)
        }
        val infeasible = (4..6).map { i ->
            testCharger(id = i.toLong(), name = "E$i", latitude = 47.2, longitude = 8.0)
        }
        val routes = FakeRouteFetcher(avgSpeedKmh = routeSpeedKmh)
        val elevation = FakeElevationFetcher()
        val matrix = FakeMatrixFetcher()
        val p = planner(
            routes = routes,
            elevation = elevation,
            finder = FakeChargerFinder(feasible + infeasible),
            matrix = matrix,
        )

        val plan = p.planRoute(47.0, 8.0, 51.047, 8.0)

        assertEquals(1, plan.stops.size)
        assertEquals("table calls", 1, matrix.calls.size)
        // 1 initial + one stage-2 batch (3 shortlist legs) + the committed onward leg
        assertEquals("OSRM route calls", 1 + STAGE2_BATCH_SIZE + 1, routes.calls.size)
        // stage-2 losers only build flat profiles: elevation stays at
        // initial leg + winner legA + onward leg
        assertEquals("elevation calls", 3, elevation.calls.size)
    }

    // ------------------------------------------------------------------ oracle

    private class OraclePlan(
        val stops: List<OcmClient.Charger>,
        val totalMinutes: Double,
        val arrivalSoc: Double,
    )

    private class StopEval(
        val charger: OcmClient.Charger,
        val arrivalSoc: Double,
        val baseTarget: Double,
        val legASec: Double,
        /** real straight-line distance charger -> destination (the estimate is x1.3) */
        val legBKm: Double,
    )

    private inner class Oracle(
        private val startLat: Double,
        private val startLon: Double,
        private val startSoc: Double,
        private val endLat: Double,
        private val endLon: Double,
    ) {
        private val model = ConsumptionModel(vehicle, FakeCalibration())
        private val usable = vehicle.batteryUsableKwh
        private val maxCharge = vehicle.maxChargeSoc
        private val buffer = vehicle.arrivalBufferSoc
        private val chargerArrival = vehicle.chargeThresholdSoc

        private fun energy(km: Double, speedKmh: Double = routeSpeedKmh) =
            model.energyKwh(km, speedKmh, 0.0, 0.0, tempC, 0.0)

        /** the fake route's geometry: interpolated points through the planner's decimation */
        private fun samples(
            fromLat: Double,
            fromLon: Double,
            toLat: Double,
            toLon: Double,
        ): List<Pair<Double, Double>> {
            val coords = (0..pointsPerLeg).map { i ->
                val t = i.toDouble() / pointsPerLeg
                (fromLat + (toLat - fromLat) * t) to (fromLon + (toLon - fromLon) * t)
            }
            return decimate(coords, stepMeters = 400.0)
        }

        /** flat profile built like the planner's no-step flatProfile */
        private fun flatSim(
            fromLat: Double,
            fromLon: Double,
            toLat: Double,
            toLon: Double,
            soc: Double,
        ): SimResult {
            val pts = samples(fromLat, fromLon, toLat, toLon)
            val n = pts.size
            if (n < 2) {
                val profile = LegProfile(
                    listOf(LegSample(fromLat, fromLon, 0.0)),
                    doubleArrayOf(0.0), doubleArrayOf(0.0), doubleArrayOf(0.0), doubleArrayOf(0.0),
                    routeSpeedKmh,
                )
                return simulateProfile(profile, soc, usable, chargerArrival)
            }
            val energyAt = DoubleArray(n)
            val gainAt = DoubleArray(n)
            val lossAt = DoubleArray(n)
            val cumKmAt = DoubleArray(n)
            for (i in 1 until n) {
                val stepKm = GeoTools.distanceKm(pts[i - 1].first, pts[i - 1].second, pts[i].first, pts[i].second)
                cumKmAt[i] = cumKmAt[i - 1] + stepKm
                energyAt[i] = energyAt[i - 1] + energy(stepKm)
            }
            val profile = LegProfile(
                pts.map { LegSample(it.first, it.second, 0.0) },
                energyAt, gainAt, lossAt, cumKmAt, routeSpeedKmh,
            )
            return simulateProfile(profile, soc, usable, chargerArrival)
        }

        /** first usable probe of the planner's collectChargers grid (every candidate departs there) */
        private fun firstProbeIndex(sim: SimResult): Int? {
            val n = sim.profile.samples.size
            val step = max(1, n / 12)
            val crossAdj = listOf(
                sim.lowIndex,
                (sim.lowIndex - step / 2).coerceIn(0, n - 1),
                (sim.lowIndex + step / 2).coerceIn(0, n - 1),
            )
            val probes = (1 until n).step(step).toMutableList()
                .apply { addAll(crossAdj) }
                .distinct()
                .sorted()
            return probes.firstOrNull { sim.socAt[it] >= chargerArrival }
        }

        private fun evaluate(
            charger: OcmClient.Charger,
            depLat: Double,
            depLon: Double,
            depSoc: Double,
        ): StopEval? {
            val legAKm = GeoTools.distanceKm(depLat, depLon, charger.latitude, charger.longitude)
            val arrival = depSoc - energy(legAKm) / usable
            if (arrival < 0.02) return null
            val legBKm = GeoTools.distanceKm(charger.latitude, charger.longitude, endLat, endLon)
            val socDropB = legBKm * roadFactor * energy(1.0) / usable
            val exact = socDropB + buffer
            val feasible = exact <= maxCharge + 0.001
            val minCharge = arrival + 0.005
            val target = if (feasible) maxOf(exact, minCharge) else minOf(minCharge, maxCharge)
            return StopEval(charger, arrival, target, legAKm / routeSpeedKmh * 3600.0, legBKm)
        }

        /** the backtracking's +10 % ladder (same helper the planner uses) */
        private fun ladder(base: Double): List<Double> {
            val out = mutableListOf(base)
            var t = base
            while (true) {
                val next = nextTargetAbove(t, maxCharge) ?: break
                out += next
                t = next
            }
            return out
        }

        private fun chargeMinutes(e: StopEval, target: Double): Double =
            model.chargeTimeMinutes(e.arrivalSoc, target, e.charger.powerKw) + vehicle.chargingSetupMinutes

        private fun consider(
            best: OraclePlan?,
            stops: List<OcmClient.Charger>,
            totalSec: Double,
            arrival: Double,
        ): OraclePlan? {
            val plan = OraclePlan(stops, totalSec / 60.0, arrival)
            return if (best == null || plan.totalMinutes < best.totalMinutes) plan else best
        }

        fun best(pool: List<OcmClient.Charger>): OraclePlan? {
            if (pool.isEmpty()) return null
            val firstSim = flatSim(startLat, startLon, endLat, endLon, startSoc)
            val depIdx = firstProbeIndex(firstSim) ?: return null
            val dep = firstSim.profile.samples[depIdx]
            val depSoc = firstSim.socAt[depIdx]
            val toDepSec = firstSim.profile.cumKmAt[depIdx] / routeSpeedKmh * 3600.0

            var bestPlan: OraclePlan? = null
            for (c1 in pool) {
                val first = evaluate(c1, dep.lat, dep.lon, depSoc) ?: continue
                for (t1 in ladder(first.baseTarget)) {
                    val continue1 = maxOf(first.arrivalSoc, minOf(t1, maxCharge))
                    val baseSec = toDepSec + first.legASec + chargeMinutes(first, t1) * 60.0
                    val onward = flatSim(c1.latitude, c1.longitude, endLat, endLon, continue1)
                    val directArrival = onward.socAt.last()
                    if (directArrival >= buffer) {
                        bestPlan = consider(
                            bestPlan, listOf(c1),
                            baseSec + first.legBKm / routeSpeedKmh * 3600.0,
                            directArrival,
                        )
                        break // later ladder rungs only charge more
                    }
                    val idx2 = firstProbeIndex(onward) ?: continue
                    val dep2 = onward.profile.samples[idx2]
                    val dep2Soc = onward.socAt[idx2]
                    val toDep2Sec = onward.profile.cumKmAt[idx2] / routeSpeedKmh * 3600.0
                    for (c2 in pool) {
                        if (c2.id == c1.id) continue
                        val second = evaluate(c2, dep2.lat, dep2.lon, dep2Soc) ?: continue
                        for (t2 in ladder(second.baseTarget)) {
                            val continue2 = maxOf(second.arrivalSoc, minOf(t2, maxCharge))
                            val finalLeg = flatSim(c2.latitude, c2.longitude, endLat, endLon, continue2)
                            val arrival = finalLeg.socAt.last()
                            if (arrival < buffer) continue
                            val sec = baseSec + toDep2Sec + second.legASec +
                                chargeMinutes(second, t2) * 60.0 +
                                finalLeg.profile.cumKmAt.last() / routeSpeedKmh * 3600.0
                            bestPlan = consider(bestPlan, listOf(c1, c2), sec, arrival)
                        }
                    }
                }
            }
            return bestPlan
        }
    }
}
