package com.mg4.routeplanner.route

import com.mg4.routeplanner.FakeCalibration
import com.mg4.routeplanner.FakeChargerFinder
import com.mg4.routeplanner.FakeElevationFetcher
import com.mg4.routeplanner.FakeLocalChargerLookup
import com.mg4.routeplanner.FakeMatrixFetcher
import com.mg4.routeplanner.FakeRouteFetcher
import com.mg4.routeplanner.ProductionCalibration
import com.mg4.routeplanner.data.Calibration
import com.mg4.routeplanner.data.ConsumptionModel
import com.mg4.routeplanner.data.GeoTools
import com.mg4.routeplanner.data.VehicleProfile
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.testCharger
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

class RoutePlannerTest {

    private val vehicle = VehicleRegistry.byId("mg4-64")

    private fun planner(
        routes: FakeRouteFetcher = FakeRouteFetcher(),
        elevation: FakeElevationFetcher = FakeElevationFetcher(),
        chargers: List<com.mg4.routeplanner.data.net.OcmClient.Charger> = emptyList(),
        finderMaxCalls: Int = Int.MAX_VALUE,
        calibration: Calibration = FakeCalibration(),
        finder: ChargerFinder = FakeChargerFinder(chargers, finderMaxCalls),
        vehicleProfile: VehicleProfile = vehicle,
        weather: com.mg4.routeplanner.FakeWeatherFetcher = com.mg4.routeplanner.FakeWeatherFetcher(),
        matrix: MatrixFetcher? = null,
        roadMode: com.mg4.routeplanner.route.RoadMode = com.mg4.routeplanner.route.RoadMode.BOTH,
        support: com.mg4.routeplanner.route.RoadModeSupport? = null,
    ): Pair<RoutePlanner, FakeRouteFetcher> {
        val p = RoutePlanner(
            vehicle = vehicleProfile,
            calibration = calibration,
            osrm = routes,
            elevation = elevation,
            weatherClient = weather,
            ocm = finder,
            matrix = matrix,
            roadMode = roadMode,
            support = support,
        )
        return p to routes
    }

    private suspend fun RoutePlanner.planSimple(
        startLat: Double,
        endLat: Double,
        startSoc: Double = 1.0,
        maxChargeSoc: Double = vehicle.maxChargeSoc,
        arrivalBufferSoc: Double = vehicle.arrivalBufferSoc,
    ) = plan(
        startLat, 8.0, endLat, 8.0, startSoc,
        tempC = 20.0, maxChargeSoc = maxChargeSoc, arrivalBufferSoc = arrivalBufferSoc,
    )

    @Test
    fun `a route that arrives above the buffer needs no stop`() = runTest {
        val (p, _) = planner()
        val plan = p.planSimple(47.0, 48.35)
        assertTrue(plan.stops.isEmpty())
        assertTrue("arrival ${plan.arrivalSoc}", plan.arrivalSoc in 0.6..0.75)
        assertEquals(150.1, plan.distanceKm, 5.0)
        for (i in 1 until plan.points.size) {
            assertTrue(plan.points[i].cumulativeKm >= plan.points[i - 1].cumulativeKm)
        }
        assertEquals(plan.arrivalSoc, plan.points.last().soc, 1e-9)
    }

    @Test
    fun `mixed step speeds change the arrival SoC versus the route-average profile`() = runTest {
        // same geometry and duration; only the speed distribution differs (40 then
        // 130 km/h vs the harmonic-mean route average). The quadratic aero term
        // makes the step-based profile consume more energy, so its arrival SoC
        // must sit strictly below the average-speed fake's.
        val (mixedPlanner, _) = planner(routes = FakeRouteFetcher(stepSpeedsKmh = listOf(40.0, 130.0)))
        val mixed = mixedPlanner.planSimple(47.0, 48.35)
        val avgSpeed = mixed.distanceKm / (mixed.durationMinutes / 60.0)
        val (avgPlanner, _) = planner(routes = FakeRouteFetcher(avgSpeedKmh = avgSpeed))
        val avg = avgPlanner.planSimple(47.0, 48.35)
        assertEquals(avg.distanceKm, mixed.distanceKm, 1e-9)
        assertEquals(avg.durationMinutes, mixed.durationMinutes, 1e-6)
        assertTrue(
            "mixed ${mixed.arrivalSoc} avg ${avg.arrivalSoc}",
            mixed.arrivalSoc < avg.arrivalSoc - 0.01,
        )
    }

    @Test
    fun `step speeds drive the energy profile exactly as the pure mapping says`() = runTest {
        val fetcher = FakeRouteFetcher(stepSpeedsKmh = listOf(40.0, 130.0))
        val (p, _) = planner(routes = fetcher)
        val plan = p.planSimple(47.0, 48.35)
        val route = fetcher.routes.first()
        val samples = decimate(GeoTools.decodePolyline(route.geometry, 6), stepMeters = 400.0)
        val steps = route.legs.flatMap { it.steps }
            .map { StepSpan(it.distance / 1000.0, it.duration) }
        val fallback = (route.distance / 1000.0) / (route.duration / 3600.0)
        val speeds = segmentSpeeds(samples, steps, route.distance / 1000.0, fallback)
        assertTrue("first interval ${speeds[1]}", kotlin.math.abs(speeds[1] - 40.0) < 0.5)
        assertTrue("last interval ${speeds[speeds.size - 1]}", kotlin.math.abs(speeds[speeds.size - 1] - 130.0) < 0.5)

        val model = ConsumptionModel(vehicle, FakeCalibration())
        var energy = 0.0
        for (i in 1 until samples.size) {
            val d = GeoTools.distanceKm(
                samples[i - 1].first, samples[i - 1].second,
                samples[i].first, samples[i].second,
            )
            energy += model.energyKwh(d, speeds[i], 0.0, 0.0, 20.0, 0.0)
        }
        assertEquals(energy, plan.totalEnergyKwh, 1e-9)
    }

    @Test
    fun `mismatched step distances fall back to the route average`() = runTest {
        // steps sum to 2x the route distance: the consistency check must drop
        // them per leg and keep the pre-step route-average energy (no throw)
        val (mismatchedPlanner, _) = planner(
            routes = FakeRouteFetcher(stepSpeedsKmh = listOf(40.0, 130.0), stepDistanceScale = 2.0),
        )
        val mismatched = mismatchedPlanner.planSimple(47.0, 48.35)
        val avgSpeed = mismatched.distanceKm / (mismatched.durationMinutes / 60.0)
        val (avgPlanner, _) = planner(routes = FakeRouteFetcher(avgSpeedKmh = avgSpeed))
        val avg = avgPlanner.planSimple(47.0, 48.35)
        assertEquals(avg.arrivalSoc, mismatched.arrivalSoc, 1e-9)
        assertEquals(avg.totalEnergyKwh, mismatched.totalEnergyKwh, 1e-9)
    }

    @Test
    fun `a step-carrying route still commits a charging stop`() = runTest {
        // smoke for the flat candidate-scoring profile on step-carrying routes
        val (p, _) = planner(
            routes = FakeRouteFetcher(stepSpeedsKmh = listOf(40.0, 130.0)),
            chargers = listOf(testCharger(id = 1, latitude = 48.8, longitude = 8.05)),
        )
        val plan = p.planSimple(47.0, 51.047)
        assertTrue("stops=${plan.stops}", plan.stops.isNotEmpty())
        assertTrue("arrival ${plan.arrivalSoc}", plan.arrivalSoc >= 0.10 - 1e-9)
    }

    @Test
    fun `a route below the buffer commits one stop at the exact target`() = runTest {
        val (p, _) = planner(chargers = listOf(testCharger(id = 1, name = "C1", latitude = 48.8, longitude = 8.2)))
        val plan = p.planSimple(47.0, 51.047)
        val stop = plan.stops.single()
        // exact target = straight-line leg-B estimate (x1.3 road factor) + buffer
        assertTrue("target ${stop.targetSoc}", stop.targetSoc in 0.72..0.85)
        assertTrue(stop.arrivalSoc < stop.targetSoc)
        assertTrue(stop.chargeKwh > 0.0)
        // correct detour math: legA + legB minus the route REMAINING from departure
        // (the old whole-leg subtraction clamps this to 0)
        // the coarse probe grid can absorb part of the lateral offset, but the
        // whole-leg subtraction bug would clamp this to exactly 0
        assertTrue("detour ${stop.detourKm}", stop.detourKm > 0.5)
        assertTrue("detour ${stop.detourKm}", stop.detourKm < 30.0)
        assertTrue(plan.arrivalSoc >= 0.10 - 1e-9)
    }

    @Test
    fun `a committed stop keeps the plan distance and cumulative km continuous`() = runTest {
        // the charger sits off the corridor, so the committed plan drives
        // dep -> charger -> destination: the plan distance must include that
        // legA detour, and the cumulative km timeline (navigation positioning)
        // must never step backwards at the stop
        val charger = testCharger(id = 1, name = "C1", latitude = 48.8, longitude = 8.2)
        val (p, _) = planner(chargers = listOf(charger))
        val direct = GeoTools.distanceKm(47.0, 8.0, 51.047, 8.0)
        val plan = p.planSimple(47.0, 51.047)
        val stop = plan.stops.single()

        assertEquals("distance", direct + stop.detourKm, plan.distanceKm, 1.0)
        // the sampled geometry's own cumulative km matches the plan distance
        // within the decimation sampling error (sub-metre per 450 km)
        assertEquals(plan.distanceKm, plan.points.last().cumulativeKm, 0.1)
        for (i in 1 until plan.points.size) {
            assertTrue(
                "cumulative km moved backwards at point $i: " +
                    "${plan.points[i - 1].cumulativeKm} -> ${plan.points[i].cumulativeKm}",
                plan.points[i].cumulativeKm >= plan.points[i - 1].cumulativeKm - 1e-9,
            )
        }
    }

    @Test
    fun `the commit charges for the real onward leg, not the flat estimate`() = runTest {
        // the onward leg climbs 2400 m: a target from the flat straight-line
        // estimate arrives below the buffer and the deeper stop search would
        // commit a micro-stop. The commit must charge for the profile it drives.
        val elevation = FakeElevationFetcher().apply {
            rampHeightM = 2400.0
            rampWhenFirstLonNear = 8.05
        }
        val (p, _) = planner(
            elevation = elevation,
            chargers = listOf(testCharger(id = 1, name = "C1", latitude = 48.8, longitude = 8.05)),
        )
        val stages = mutableListOf<String>()
        p.onProgress = { stages += it }
        val plan = p.planSimple(47.0, 51.15, arrivalBufferSoc = 0.02)
        val stop = plan.stops.single()
        // the real requirement exceeds the cap here, so the cap charge is right
        assertTrue("target ${stop.targetSoc}", stop.targetSoc > 0.75)
        assertTrue(plan.arrivalSoc >= 0.02 - 1e-9)
        assertTrue("stages=$stages", stages.none { it.contains("charging longer") })
    }

    @Test
    fun `a real-terrain onward leg does not chain micro-stops`() = runTest {
        // 666 km, a fast charger every ~22 km, and every onward leg climbs
        // 1200 m: a charge target from the flat estimate undercharges each leg
        // by ~13 % SoC and the deeper stop search commits a chain of micro-stops
        // (the device A1 corridor produced five). Charging for the real profile
        // keeps the plan at the two stops the physics needs.
        val elevation = FakeElevationFetcher().apply {
            rampHeightM = 1200.0
            rampWhenFirstLonNear = 8.05
        }
        val xpower = VehicleRegistry.byId("mg4-xpower")
        val chargers = (0..28).map { i ->
            testCharger(
                id = (i + 1).toLong(),
                name = "C$i",
                latitude = 47.3 + i * 0.2,
                longitude = 8.05,
                powerKw = 150.0,
            )
        }
        val (p, _) = planner(
            elevation = elevation,
            finder = com.mg4.routeplanner.RadiusChargerFinder(chargers),
            vehicleProfile = xpower,
        )

        val plan = p.planSimple(47.0, 53.0)

        assertEquals(
            "stops=" + plan.stops.joinToString { "${it.name}@${it.distanceFromStartKm.toInt()}km" },
            2,
            plan.stops.size,
        )
        assertTrue("arrival ${plan.arrivalSoc}", plan.arrivalSoc >= 0.10 - 1e-9)
    }

    @Test
    fun `an unreachable winner is excluded and another charger is picked`() = runTest {
        // c1's real detour climbs 4000 m -> arrival below 2% -> exclusion
        val elevation = FakeElevationFetcher().apply {
            rampHeightM = 4000.0
            rampWhenLastLonNear = 8.02
            lonTolerance = 0.01
        }
        val c1 = testCharger(id = 1, name = "C1", latitude = 50.82, longitude = 8.02)
        val c2 = testCharger(id = 2, name = "C2", latitude = 50.78, longitude = 8.4)
        val (p, routes) = planner(elevation = elevation, chargers = listOf(c1, c2))
        val stages = mutableListOf<String>()
        p.onProgress = { stages += it }
        val plan = p.planSimple(47.0, 51.047)
        assertEquals("stops=${plan.stops}", 50.78, plan.stops.single().latitude, 1e-9)
        assertTrue("stages=$stages", stages.any { it.contains("unreachable") })
        // the re-pick resumed the batch cursor: c1's legA was never re-evaluated
        // (initial + c1 + c2 shortlist + c2's committed onward leg)
        assertEquals("calls=${routes.calls}", 4, routes.calls.size)
    }

    @Test
    fun `an infeasible exact target charges to the cap rather than the minimum`() = runTest {
        // c1's leg to the destination cannot be done on one charge (exact
        // target > cap): the stop must charge to the cap so the second leg
        // starts with maximum reach, and a second stop finishes the route.
        // Charging the minimum instead commits a chain of micro-stops and
        // explodes the backtracking search (dense-pool regression below).
        val c1 = testCharger(id = 1, name = "C1", latitude = 50.15, longitude = 8.0)
        val c2 = testCharger(id = 2, name = "C2", latitude = 52.94, longitude = 8.0)
        val (p, _) = planner(chargers = listOf(c1, c2))
        val plan = p.planSimple(47.0, 55.687)
        assertEquals("stops=${plan.stops}", 2, plan.stops.size)
        val first = plan.stops[0]
        assertEquals("target ${first.targetSoc}", vehicle.maxChargeSoc, first.targetSoc, 1e-9)
        assertTrue("target ${first.targetSoc} arrival ${first.arrivalSoc}", first.targetSoc > first.arrivalSoc)
        assertTrue(plan.arrivalSoc >= 0.10 - 1e-9)
    }

    @Test
    fun `a long route with a dense charger pool plans without exhausting the search budget`() = runTest {
        // real-corridor shape: ~666 km at the fake's 90 km/h, a fast charger
        // every ~22 km, XPower consumption -> the first stop's exact target
        // exceeds the cap, so the plan needs a second stop
        val xpower = VehicleRegistry.byId("mg4-xpower")
        val chargers = (0..28).map { i ->
            testCharger(
                id = (i + 1).toLong(),
                name = "C$i",
                latitude = 47.3 + i * 0.2,
                longitude = 8.05,
                powerKw = 150.0,
            )
        }
        val routes = FakeRouteFetcher(avgSpeedKmh = 90.0)
        val (p, _) = planner(
            routes = routes,
            finder = com.mg4.routeplanner.RadiusChargerFinder(chargers),
            vehicleProfile = xpower,
        )

        val plan = p.planSimple(47.0, 53.0)

        // the physics forecast for this fixture: one stop where the 85 % window
        // ends (~358 km, charged towards the cap) and one more where the 65 %
        // window from the cap ends (~632 km) -> two stops, arrival at the buffer
        assertEquals(
            "stops=" + plan.stops.joinToString { "${it.name}@${it.distanceFromStartKm.toInt()}km" },
            2,
            plan.stops.size,
        )
        assertEquals(358.0, plan.stops[0].distanceFromStartKm, 40.0)
        assertTrue("arrival ${plan.arrivalSoc}", plan.arrivalSoc >= 0.10 - 1e-9)
    }

    @Test
    fun `planning scenario sweep stays feasible and inside the search budget`() = runTest {
        data class Scenario(
            val name: String,
            val vehicleId: String,
            val distanceKm: Double,
            val chargerCount: Int,
            val tempC: Double,
        )
        val scenarios = listOf(
            Scenario("xpower 400 km / 19 chargers", "mg4-xpower", 400.0, 19, 20.0),
            Scenario("xpower 666 km / 29 chargers", "mg4-xpower", 666.0, 29, 20.0),
            Scenario("xpower 666 km / 5 chargers", "mg4-xpower", 666.0, 5, 20.0),
            Scenario("xpower 900 km / 41 chargers", "mg4-xpower", 900.0, 41, 20.0),
            Scenario("xpower 900 km / 41 chargers, 0 C", "mg4-xpower", 900.0, 41, 0.0),
            Scenario("mg4-64 966 km / 44 chargers", "mg4-64", 966.0, 44, 20.0),
            Scenario("mg4-51 800 km / 37 chargers", "mg4-51", 800.0, 37, 20.0),
            Scenario("xpower 1100 km / 50 chargers", "mg4-xpower", 1100.0, 50, 20.0),
        )
        for (s in scenarios) {
            val profile = VehicleRegistry.byId(s.vehicleId)
            val endLat = 47.0 + s.distanceKm / 111.19
            val chargerStepDeg = (s.distanceKm / s.chargerCount) / 111.19
            val chargers = (1..s.chargerCount).map { i ->
                testCharger(
                    id = i.toLong(),
                    name = "C$i",
                    latitude = 47.0 + i * chargerStepDeg,
                    longitude = 8.05,
                    powerKw = 150.0,
                )
            }
            val routes = FakeRouteFetcher(avgSpeedKmh = 90.0)
            val (p, _) = planner(
                routes = routes,
                finder = com.mg4.routeplanner.RadiusChargerFinder(chargers),
                vehicleProfile = profile,
                weather = com.mg4.routeplanner.FakeWeatherFetcher(tempC = s.tempC),
            )

            val plan = p.plan(
                47.0, 8.0, endLat, 8.0, 1.0,
                tempC = s.tempC,
                maxChargeSoc = profile.maxChargeSoc,
                arrivalBufferSoc = profile.arrivalBufferSoc,
            )

            assertTrue(
                "${s.name}: arrival ${plan.arrivalSoc}",
                plan.arrivalSoc >= profile.arrivalBufferSoc - 1e-9,
            )
            assertTrue("${s.name}: no charging stop", plan.stops.isNotEmpty())
            var prevKm = -1.0
            for (stop in plan.stops) {
                assertTrue(
                    "${s.name}: stop order ${stop.distanceFromStartKm} after $prevKm",
                    stop.distanceFromStartKm > prevKm,
                )
                prevKm = stop.distanceFromStartKm
                assertTrue(
                    "${s.name}: ${stop.name} target ${stop.targetSoc} arrival ${stop.arrivalSoc}",
                    stop.targetSoc >= stop.arrivalSoc - 1e-9 &&
                        stop.targetSoc <= profile.maxChargeSoc + 1e-9,
                )
            }
            // one initial route + one onward route per committed leg + the
            // stage-2 evaluation budget per leg (the old policy blew through
            // this by re-running whole subtrees from every ladder rung)
            val budget = 1 + (plan.stops.size + 1) * (STAGE2_MAX_EVALUATIONS + 2)
            assertTrue("${s.name}: route calls ${routes.calls.size} > $budget", routes.calls.size <= budget)
            println(
                "SWEEP ${s.name}: stops=${plan.stops.size} calls=${routes.calls.size} " +
                    "arrival=${(plan.arrivalSoc * 100).toInt()}% duration=${plan.durationMinutes.toInt()}min"
            )
        }
    }

    @Test
    fun `progress stages are reported in order`() = runTest {
        val (p, _) = planner(chargers = listOf(testCharger(id = 1, latitude = 48.8, longitude = 8.05)))
        val stages = mutableListOf<String>()
        p.onProgress = { stages += it }
        p.planSimple(47.0, 51.047)
        val expected = listOf(
            "Fetching route & weather…",
            "Routing start → destination…",
            "Simulating battery drain…",
            "Searching chargers near the route…",
            "Verifying detour on real terrain…",
        )
        var lastIndex = -1
        for (stage in expected) {
            val index = stages.indexOf(stage)
            assertTrue("missing stage $stage in $stages", index > lastIndex)
            lastIndex = index
        }
    }

    @Test
    fun `osrm legs are fetched once per geometry and reused across retries`() = runTest {
        val (p, routes) = planner(chargers = listOf(testCharger(id = 1, latitude = 48.8, longitude = 8.05)))
        p.planSimple(47.0, 51.047)
        // start->destination, departure->charger, charger->destination
        assertEquals(3, routes.calls.size)
    }

    @Test
    fun `a pool larger than the old cap commits the candidate with the best real arrival`() = runTest {
        // six 350 kW decoys well off the corridor: the old power-sorted
        // `.take(6)` cut dropped the on-route winner entirely. Distinct
        // longitudes keep the geometry-keyed route cache from collapsing them.
        val decoys = (1..6).map { i ->
            testCharger(id = i.toLong(), name = "D$i", latitude = 49.0, longitude = 8.6 + i * 0.001, powerKw = 350.0)
        }
        val winner = testCharger(id = 7, name = "Winner", latitude = 49.0, longitude = 8.0, powerKw = 150.0)
        val (p, _) = planner(chargers = decoys + winner)

        val plan = p.planSimple(47.0, 51.047)

        assertEquals("stops=${plan.stops}", 1, plan.stops.size)
        assertEquals("Winner", plan.stops.single().name)
    }

    @Test
    fun `top-ranked candidates that fail real routing fall through to the next batch`() = runTest {
        // the table ranks the decoys first (short fake duration) but their legA
        // route is unavailable: stage 2 must continue down the pool to the winner
        val decoys = (1..6).map { i ->
            testCharger(id = i.toLong(), name = "D$i", latitude = 49.0, longitude = 8.6, powerKw = 350.0)
        }
        val winner = testCharger(id = 7, name = "Winner", latitude = 49.0, longitude = 8.0, powerKw = 150.0)
        val matrix = FakeMatrixFetcher().apply {
            override = { _, _, _, toLon -> if (abs(toLon - 8.6) < 0.01) 100.0 to 10.0 else null }
        }
        val routes = FakeRouteFetcher().apply {
            failWhen = { _, _, _, toLon -> abs(toLon - 8.6) < 0.01 }
        }
        val (p, _) = planner(routes = routes, chargers = decoys + winner, matrix = matrix)

        val plan = p.planSimple(47.0, 51.047)

        assertEquals(1, matrix.calls.size)
        assertEquals("stops=${plan.stops}", 1, plan.stops.size)
        assertEquals("Winner", plan.stops.single().name)
    }

    @Test
    fun `all candidates failing real routing fail the leg within the evaluation budget`() = runTest {
        val routes = FakeRouteFetcher().apply {
            failWhen = { fromLat, fromLon, _, _ -> fromLat != 47.0 || fromLon != 8.0 }
        }
        val chargers = (1..40).map { i ->
            testCharger(id = i.toLong(), name = "C$i", latitude = 47.1 + i * 0.05, longitude = 8.0)
        }
        val (p, _) = planner(routes = routes, chargers = chargers)

        val error = runCatching { p.planSimple(47.0, 51.047) }.exceptionOrNull()

        assertTrue("expected IllegalStateException, got $error", error is IllegalStateException)
        assertTrue("message=${error?.message}", error?.message?.contains("No reachable fast charger") == true)
        // the leg gives up after the stage-2 budget instead of trying the whole pool
        assertEquals(1 + STAGE2_MAX_EVALUATIONS, routes.calls.size)
    }

    @Test
    fun `an unreachable candidate is dropped in the rank stage without a route fetch`() = runTest {
        // the far charger is 900+ km off the corridor: its optimistic straight-line
        // estimate is unreachable, so stage 2 must never fetch a route for it
        val far = testCharger(id = 1, name = "Far", latitude = 47.0, longitude = 20.0)
        val near = testCharger(id = 2, name = "Near", latitude = 49.0, longitude = 8.0)
        val (p, routes) = planner(chargers = listOf(far, near))

        val plan = p.planSimple(47.0, 51.047)

        assertEquals("Near", plan.stops.single().name)
        assertTrue(
            "far route fetched: ${routes.calls}",
            routes.calls.none { it.endsWith("47.0000,20.0000") },
        )
    }

    @Test
    fun `a small pool skips the table and keeps the three-route-call shape`() = runTest {
        val matrix = FakeMatrixFetcher()
        val (p, routes) = planner(
            chargers = listOf(testCharger(id = 1, latitude = 49.0, longitude = 8.0)),
            matrix = matrix,
        )

        val plan = p.planSimple(47.0, 51.047)

        assertEquals(1, plan.stops.size)
        // start->destination, departure->charger, charger->destination
        assertEquals(3, routes.calls.size)
        assertEquals(0, matrix.calls.size)
    }

    @Test
    fun `a large pool ranks through one table call and stops after the first batch`() = runTest {
        // feasible chargers (legB within one charge) plus early chargers whose
        // exact target exceeds the cap: after the first all-feasible batch the
        // stop rule sees an estimated-infeasible candidate and ends the leg
        val feasible = (1..3).map { i ->
            testCharger(id = i.toLong(), name = "F$i", latitude = 49.0, longitude = 8.0 + i * 0.001)
        }
        val infeasible = (4..6).map { i ->
            testCharger(id = i.toLong(), name = "E$i", latitude = 47.2, longitude = 8.0)
        }
        val matrix = FakeMatrixFetcher()
        val (p, routes) = planner(chargers = feasible + infeasible, matrix = matrix)

        val plan = p.planSimple(47.0, 51.047)

        assertEquals("stops=${plan.stops}", 1, plan.stops.size)
        assertEquals(1, matrix.calls.size)
        val call = matrix.calls.single()
        assertEquals(51.047 to 8.0, call.destinations.last())
        assertTrue(
            "coords=${call.sources.size + call.destinations.size}",
            call.sources.size + call.destinations.size <= MatrixFetcher.MAX_COORDINATES,
        )
        // first batch evaluated (3 shortlist routes), then the stop rule fired
        assertEquals(1 + STAGE2_BATCH_SIZE + 1, routes.calls.size)
    }

    @Test
    fun `the table response drives the committed choice, not the stage-1 estimate`() = runTest {
        // four feasible candidates on one crossing: stage 1 ranks Mid1 first,
        // stage 2 stops after the first batch once the remaining estimates can
        // no longer beat the winner
        val fast = testCharger(id = 1, name = "Fast", latitude = 48.8, longitude = 8.3, powerKw = 350.0)
        val slow = testCharger(id = 2, name = "Slow", latitude = 48.8, longitude = 8.0, powerKw = 50.0)
        val mid1 = testCharger(id = 3, name = "Mid1", latitude = 48.8, longitude = 8.1, powerKw = 150.0)
        val mid2 = testCharger(id = 4, name = "Mid2", latitude = 48.8, longitude = 8.2, powerKw = 150.0)
        val pool = listOf(fast, slow, mid1, mid2)

        val (straightPlanner, _) = planner(chargers = pool, matrix = null)
        val straight = straightPlanner.planSimple(47.0, 50.9)
        // the table makes the stage-1 winner's approach 100x slower: the
        // refined ranking must drop it behind the stage-2 batch cut and commit
        // a different candidate. If the response is ignored, Mid1 wins both.
        val matrix = FakeMatrixFetcher().apply {
            override = { _, _, toLat, toLon ->
                if (abs(toLat - 48.8) < 0.01 && abs(toLon - 8.1) < 0.01) 1.0 to 100_000.0 else null
            }
        }
        val (refinedPlanner, _) = planner(chargers = pool, matrix = matrix)
        val refined = refinedPlanner.planSimple(47.0, 50.9)

        assertEquals(1, matrix.calls.size)
        assertEquals("straight stops=${straight.stops}", "Mid1", straight.stops.single().name)
        assertTrue(
            "refined stops=${refined.stops}",
            refined.stops.single().name in setOf("Fast", "Slow", "Mid2"),
        )
    }

    @Test
    fun `a table failure keeps the stage-1 ranking and still plans`() = runTest {
        val chargers = (1..6).map { i ->
            testCharger(
                id = i.toLong(),
                name = "C$i",
                latitude = if (i <= 3) 49.0 else 47.2,
                longitude = 8.0 + (i % 3) * 0.001,
            )
        }
        val matrix = FakeMatrixFetcher().apply {
            failWith = IllegalStateException("table unavailable")
        }
        val (p, _) = planner(chargers = chargers, matrix = matrix)

        val plan = p.planSimple(47.0, 51.047)

        assertTrue("stops=${plan.stops}", plan.stops.isNotEmpty())
        assertEquals(1, matrix.calls.size)
    }

    @Test
    fun `the seed set respects the table coordinate cap`() = runTest {
        // 50 on-route candidates exceed the stage-1 seed cap; the table request
        // must stay within the OSRM 100-coordinate limit by construction
        val chargers = (1..50).map { i ->
            testCharger(id = i.toLong(), name = "C$i", latitude = 47.05 + i * 0.04, longitude = 8.0)
        }
        val matrix = FakeMatrixFetcher()
        val (p, _) = planner(chargers = chargers, matrix = matrix)

        val plan = p.planSimple(47.0, 51.047)

        assertTrue("stops=${plan.stops}", plan.stops.isNotEmpty())
        val call = matrix.calls.single()
        assertTrue(
            "coords=${call.sources.size + call.destinations.size}",
            call.sources.size + call.destinations.size <= MatrixFetcher.MAX_COORDINATES,
        )
        assertTrue(
            "seeds=${call.destinations.size - 1}",
            call.destinations.size - 1 <= STAGE1_SEED_CAP,
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `cancellation between batches stops the plan promptly`() = runTest {
        val chargers = (1..8).map { i ->
            testCharger(id = i.toLong(), name = "C$i", latitude = 49.0, longitude = 8.0 + i * 0.001)
        }
        var job: Job? = null
        val routes = FakeRouteFetcher().apply {
            onCall = { n -> if (n == 2) job?.cancel() }
        }
        val summaries = mutableListOf<String>()
        var now = 0L
        val p = RoutePlanner(
            vehicle = vehicle,
            calibration = FakeCalibration(),
            osrm = routes,
            elevation = FakeElevationFetcher(),
            weatherClient = com.mg4.routeplanner.FakeWeatherFetcher(),
            ocm = FakeChargerFinder(chargers),
            nowMs = { now },
            onTiming = { summaries += it },
        )
        var result: PlanResult? = null

        job = launch { result = p.planSimple(47.0, 51.047) }
        advanceUntilIdle()

        // the first batch completed, the next batch never started
        assertEquals("calls=${routes.calls}", 1 + STAGE2_BATCH_SIZE, routes.calls.size)
        assertTrue("job not cancelled", job?.isCancelled == true)
        assertNull(result)
        assertEquals(1, summaries.size)
        assertTrue(summaries.single(), summaries.single().startsWith("plan-timing tag=plan"))
    }

    @Test
    fun `planning succeeds under a comma-decimal locale`() = runTest {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.ITALY)
        try {
            val (p, _) = planner(chargers = listOf(testCharger(id = 1, latitude = 48.8, longitude = 8.05)))
            val plan = p.planSimple(47.0, 51.047)
            assertEquals(1, plan.stops.size)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `a monotone ramp's elevation gain survives profile filtering`() = runTest {
        // the ramp fixture is the only elevation source: the plan's gain must
        // reflect it instead of being flattened by the noise filter
        val elevation = FakeElevationFetcher().apply {
            rampHeightM = 1200.0
            rampWhenFirstLonNear = 8.0
        }
        val (p, _) = planner(elevation = elevation)
        val plan = p.planSimple(47.0, 48.35)
        assertTrue("gain ${plan.elevationGainM}", plan.elevationGainM > 1200.0 * 0.95)
        assertEquals(0.0, plan.elevationLossM, 1e-9)
    }

    @Test
    fun `elevation failure degrades to a flat plan`() = runTest {
        val elevation = FakeElevationFetcher().apply { fail = true }
        val (p, _) = planner(
            elevation = elevation,
            chargers = listOf(testCharger(id = 1, latitude = 48.8, longitude = 8.05)),
        )
        val plan = p.planSimple(47.0, 51.047)
        assertEquals(1, plan.stops.size)
        assertTrue(elevation.calls.isNotEmpty())
    }

    @Test
    fun `no charger anywhere fails and reports the widening step`() = runTest {
        // threshold-crossing geometry with zero chargers: the whole search ladder
        // (whole-leg probe -> widening to 40 km) must be exhausted before failing
        val (p, _) = planner(chargers = emptyList())
        val stages = mutableListOf<String>()
        p.onProgress = { stages += it }
        val error = runCatching { p.planSimple(47.0, 51.047) }.exceptionOrNull()
        assertTrue("expected IllegalStateException, got $error", error is IllegalStateException)
        val message = error?.message ?: ""
        assertTrue("message=$message", message.contains("No reachable fast charger"))
        assertTrue("message=$message", message.contains("15% charger-arrival minimum"))
        val lowest = Regex("""\((\d+)% was the lowest the battery got\)""").find(message)
        assertTrue("message=$message", lowest != null)
        val lowestPct = lowest!!.groupValues[1].toInt()
        assertTrue("lowest=$lowestPct message=$message", lowestPct in 0..15)
        assertTrue("stages=$stages", stages.any { it.contains("Widening charger search to 40 km…") })
    }

    @Test
    fun `cached sourcing plans without any remote OCM call`() = runTest {
        // a charger at every decimated sample point: every probe area is a cache
        // hit, so the remote OCM source must never be touched
        val cached = (0..24).map { i ->
            testCharger(id = (i + 1).toLong(), name = "C$i", latitude = 47.0 + i * (4.047 / 24), longitude = 8.0)
        }
        val local = FakeLocalChargerLookup(cached)
        val remote = FakeChargerFinder(emptyList()).apply {
            failWith = IllegalStateException("Open Charge Map API key missing.")
        }
        val finder = com.mg4.routeplanner.data.CachedChargerFinder(
            local = local,
            remote = remote,
            merge = { local.merge(it) },
        )
        val (p, _) = planner(finder = finder)

        val plan = p.planSimple(47.0, 51.047)

        assertTrue("stops=${plan.stops}", plan.stops.isNotEmpty())
        assertEquals(0, remote.calls)
        assertEquals(0, finder.remoteCalls)
        assertTrue("localHits=${finder.localHits}", finder.localHits > 0)
    }

    @Test
    fun `empty cache plus unavailable OCM fails with the cache-OCM message`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(emptyList()).apply {
            failWith = IllegalStateException("Open Charge Map API key missing.")
        }
        val finder = com.mg4.routeplanner.data.CachedChargerFinder(local = local, remote = remote)
        val (p, _) = planner(finder = finder)

        val error = runCatching { p.planSimple(47.0, 51.047) }.exceptionOrNull()
        assertTrue("expected IllegalStateException, got $error", error is IllegalStateException)
        val message = error?.message ?: ""
        assertTrue("message=$message", message.contains("cache", ignoreCase = true))
        assertTrue("message=$message", message.contains("Config"))
        assertTrue("message=$message", message.contains("Open Charge Map"))
        assertTrue("message=$message", !message.contains("No reachable fast charger"))
        assertTrue("remote must have been tried", remote.calls > 0)
    }

    @Test
    fun `empty cache and empty OCM fail with the cache-empty message`() = runTest {
        val local = FakeLocalChargerLookup(emptyList())
        val remote = FakeChargerFinder(emptyList())
        val finder = com.mg4.routeplanner.data.CachedChargerFinder(local = local, remote = remote)
        val (p, _) = planner(finder = finder)

        val error = runCatching { p.planSimple(47.0, 51.047) }.exceptionOrNull()
        assertTrue("expected IllegalStateException, got $error", error is IllegalStateException)
        val message = error?.message ?: ""
        assertTrue("message=$message", message.contains("returned no chargers either"))
        assertTrue("message=$message", !message.contains("No reachable fast charger"))
    }

    @Test
    fun `production calibration scaling raises the commit charge target`() = runTest {
        // ProductionCalibration scales the physics model to 15.5 kWh/100 km, so
        // the predicted drop (and the exact charge target) must exceed the
        // unscaled FakeCalibration prediction for the same one-stop plan.
        // The charger sits at 49.35 so the exact target stays below the charge
        // cap under both calibrations — with a longer onward leg the production
        // target would exceed the cap and the commit would clamp to the
        // infeasible-branch cap charge instead of the scaled exact target.
        val charger = testCharger(id = 1, name = "C1", latitude = 49.35, longitude = 8.0)
        val (baselinePlanner, _) = planner(chargers = listOf(charger))
        val baseline = baselinePlanner.planSimple(47.0, 51.047)
        val (scaledPlanner, _) = planner(chargers = listOf(charger), calibration = ProductionCalibration())
        val scaled = scaledPlanner.planSimple(47.0, 51.047)
        assertEquals("stops=${scaled.stops}", 1, scaled.stops.size)
        assertEquals("stops=${baseline.stops}", 1, baseline.stops.size)
        val baseStop = baseline.stops.single()
        val scaledStop = scaled.stops.single()
        assertTrue(
            "scaled target ${scaledStop.targetSoc} baseline ${baseStop.targetSoc}",
            scaledStop.targetSoc > baseStop.targetSoc,
        )
    }

    @Test
    fun `charging setup shifts the plan duration and stop ETA by one constant`() = runTest {
        val charger = testCharger(id = 1, latitude = 48.8, longitude = 8.05)
        val withoutSetup = vehicle.copy(chargingSetupMinutes = 0.0)
        val (withPlanner, _) = planner(chargers = listOf(charger), vehicleProfile = vehicle)
        val (withoutPlanner, _) = planner(chargers = listOf(charger), vehicleProfile = withoutSetup)
        val withPlan = withPlanner.planSimple(47.0, 51.047)
        val withoutPlan = withoutPlanner.planSimple(47.0, 51.047)
        val withStop = withPlan.stops.single()
        val withoutStop = withoutPlan.stops.single()
        assertEquals(vehicle.chargingSetupMinutes, withStop.chargeMinutes - withoutStop.chargeMinutes, 1e-9)
        assertEquals(vehicle.chargingSetupMinutes, withPlan.durationMinutes - withoutPlan.durationMinutes, 1e-9)
        // arrivalMinutes stays drive-only: the setup lands in chargeMinutes, so the
        // stop's departure ETA (arrivalMinutes + chargeMinutes) moves by the constant too
        assertEquals(withStop.arrivalMinutes, withoutStop.arrivalMinutes, 1e-9)
        assertEquals(
            vehicle.chargingSetupMinutes,
            (withStop.arrivalMinutes + withStop.chargeMinutes) -
                (withoutStop.arrivalMinutes + withoutStop.chargeMinutes),
            1e-9,
        )
    }

    @Test
    fun `a 50 kW station yields a strictly later arrival than a 150 kW station`() = runTest {
        val fast = testCharger(id = 1, name = "Fast", latitude = 48.8, longitude = 8.05, powerKw = 150.0)
        val slow = testCharger(id = 2, name = "Slow", latitude = 48.8, longitude = 8.05, powerKw = 50.0)
        val (fastPlanner, _) = planner(chargers = listOf(fast))
        val (slowPlanner, _) = planner(chargers = listOf(slow))
        val fastPlan = fastPlanner.planSimple(47.0, 51.047)
        val slowPlan = slowPlanner.planSimple(47.0, 51.047)
        val fastStop = fastPlan.stops.single()
        val slowStop = slowPlan.stops.single()
        assertEquals(150.0, fastStop.powerKw, 1e-9)
        assertEquals(50.0, slowStop.powerKw, 1e-9)
        assertEquals(fastStop.targetSoc, slowStop.targetSoc, 1e-9)
        assertTrue(
            "slow=${slowStop.chargeMinutes} fast=${fastStop.chargeMinutes}",
            slowStop.chargeMinutes > fastStop.chargeMinutes,
        )
        assertTrue(
            "slow=${slowPlan.durationMinutes} fast=${fastPlan.durationMinutes}",
            slowPlan.durationMinutes > fastPlan.durationMinutes,
        )
    }

    @Test
    fun `the faster station ranks ahead when everything else is equal`() = runTest {
        // same coordinates: routing, detour and elevation identical; only the
        // station rating differs, so the arrival-time objective must prefer 150 kW
        val slow = testCharger(id = 1, name = "Slow", latitude = 48.8, longitude = 8.05, powerKw = 50.0)
        val fast = testCharger(id = 2, name = "Fast", latitude = 48.8, longitude = 8.05, powerKw = 150.0)
        val (p, _) = planner(chargers = listOf(slow, fast))
        val plan = p.planSimple(47.0, 51.047)
        assertEquals("stops=${plan.stops}", 1, plan.stops.size)
        assertEquals("Fast", plan.stops.single().name)
    }

    @Test
    fun `committed charge minutes match the station-limited model time plus setup`() = runTest {
        val charger = testCharger(id = 1, latitude = 48.8, longitude = 8.05, powerKw = 50.0)
        val (p, _) = planner(chargers = listOf(charger))
        val plan = p.planSimple(47.0, 51.047)
        val stop = plan.stops.single()
        val expected = ConsumptionModel(vehicle, FakeCalibration())
            .chargeTimeMinutes(stop.arrivalSoc, stop.targetSoc, 50.0) + vehicle.chargingSetupMinutes
        assertEquals(expected, stop.chargeMinutes, 1e-9)
    }

    /** tempC left null so the plan takes the real weather path instead of the scalar shortcut */
    private suspend fun RoutePlanner.planWeather(
        startLat: Double,
        endLat: Double,
        startSoc: Double = 1.0,
    ) = plan(startLat, 8.0, endLat, 8.0, startSoc)

    @Test
    fun `northbound route meets wind from the north as a headwind`() = runTest {
        // Anchored convention fixture (KTD7): Open-Meteo `wind_direction_10m` is
        // the direction the wind blows FROM. Wind from the north (0 deg) blows
        // toward the south, so a northbound car drives into it; wind from the
        // south (180 deg) pushes from behind. Headwind must burn more energy.
        val calm = planner(weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, 0.0))
        val head = planner(weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, 30.0, 0.0))
        val tail = planner(weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, 30.0, 180.0))
        val calmPlan = calm.first.planWeather(47.0, 48.35)
        val headPlan = head.first.planWeather(47.0, 48.35)
        val tailPlan = tail.first.planWeather(47.0, 48.35)
        assertTrue(
            "head=${headPlan.arrivalSoc} calm=${calmPlan.arrivalSoc}",
            headPlan.arrivalSoc < calmPlan.arrivalSoc,
        )
        assertTrue(
            "tail=${tailPlan.arrivalSoc} calm=${calmPlan.arrivalSoc}",
            tailPlan.arrivalSoc > calmPlan.arrivalSoc,
        )
        assertTrue(
            "head=${headPlan.totalEnergyKwh} tail=${tailPlan.totalEnergyKwh}",
            headPlan.totalEnergyKwh > tailPlan.totalEnergyKwh,
        )
    }

    @Test
    fun `crosswind raises energy without a sign flip`() = runTest {
        // northbound car, wind from the east (90 deg) / west (270 deg): pure
        // crosswind, same magnitude, so the two plans must match and both must
        // consume more than calm
        val calm = planner(weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, 0.0))
        val east = planner(weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, 30.0, 90.0))
        val west = planner(weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, 30.0, 270.0))
        val calmPlan = calm.first.planWeather(47.0, 48.35)
        val eastPlan = east.first.planWeather(47.0, 48.35)
        val westPlan = west.first.planWeather(47.0, 48.35)
        assertTrue(
            "east=${eastPlan.arrivalSoc} calm=${calmPlan.arrivalSoc}",
            eastPlan.arrivalSoc < calmPlan.arrivalSoc,
        )
        assertEquals(eastPlan.arrivalSoc, westPlan.arrivalSoc, 1e-9)
    }

    @Test
    fun `weather without a wind direction matches the explicit scalar plan`() = runTest {
        // Pinned equivalence (KTD7): a weather response with no
        // `wind_direction_10m` keeps today's scalar behavior EXACTLY
        // (surface wind x 0.5, positive = headwind)
        val windKmh = 10.0
        val (weatherPlanner, _) = planner(
            weather = com.mg4.routeplanner.FakeWeatherFetcher(20.0, windKmh),
        )
        val weatherPlan = weatherPlanner.planWeather(47.0, 48.35)
        val (scalarPlanner, _) = planner()
        val scalarPlan = scalarPlanner.plan(
            47.0, 8.0, 48.35, 8.0, 1.0,
            tempC = 20.0,
            headwindKmh = windKmh * 0.5,
        )
        assertEquals(scalarPlan.arrivalSoc, weatherPlan.arrivalSoc, 1e-9)
        assertEquals(scalarPlan.totalEnergyKwh, weatherPlan.totalEnergyKwh, 1e-9)
        assertEquals(scalarPlan.durationMinutes, weatherPlan.durationMinutes, 1e-9)
    }

    @Test
    fun `a plan emits one timing summary through the sink`() = runTest {
        var now = 0L
        val summaries = mutableListOf<String>()
        val routes = FakeRouteFetcher().apply { onCall = { now += 1_000 } }
        val p = RoutePlanner(
            vehicle = vehicle,
            calibration = FakeCalibration(),
            osrm = routes,
            elevation = FakeElevationFetcher(),
            weatherClient = com.mg4.routeplanner.FakeWeatherFetcher(),
            ocm = FakeChargerFinder(emptyList()),
            nowMs = { now },
            onTiming = { summaries += it },
        )

        p.planSimple(47.0, 48.35)

        assertEquals(1, summaries.size)
        val line = summaries.single()
        assertTrue(line, line.startsWith("plan-timing tag=plan"))
        assertTrue(line, line.contains("route=1000ms"))
        assertTrue(line, line.contains("simulate="))
        assertTrue(line, line.contains("ocm=0"))
    }

    @Test
    fun `a failed plan still emits its timing summary`() = runTest {
        var now = 0L
        val summaries = mutableListOf<String>()
        val p = RoutePlanner(
            vehicle = vehicle,
            calibration = FakeCalibration(),
            osrm = FakeRouteFetcher(),
            elevation = FakeElevationFetcher(),
            weatherClient = com.mg4.routeplanner.FakeWeatherFetcher(),
            ocm = FakeChargerFinder(emptyList()),
            nowMs = { now },
            onTiming = { summaries += it },
        )

        val error = runCatching { p.planSimple(47.0, 48.35, startSoc = 0.2) }.exceptionOrNull()

        assertTrue("plan should have failed", error != null)
        assertEquals(1, summaries.size)
        assertTrue(summaries.single(), summaries.single().startsWith("plan-timing tag=plan"))
    }

    @Test
    fun `a replan carries its tag and the run's OCM count`() = runTest {
        var now = 0L
        val summaries = mutableListOf<String>()
        val finder = object : ChargerFinder by FakeChargerFinder(emptyList()) {
            override val remoteCalls: Int = 7
        }
        val p = RoutePlanner(
            vehicle = vehicle,
            calibration = FakeCalibration(),
            osrm = FakeRouteFetcher(),
            elevation = FakeElevationFetcher(),
            weatherClient = com.mg4.routeplanner.FakeWeatherFetcher(),
            ocm = finder,
            nowMs = { now },
            label = "replan",
            onTiming = { summaries += it },
        )

        p.planSimple(47.0, 48.35)

        val line = summaries.single()
        assertTrue(line, line.startsWith("plan-timing tag=replan"))
        assertTrue(line, line.contains("ocm=7"))
    }

    @Test
    fun `a both plan carries no road-mode fallback metadata`() = runTest {
        val (p, _) = planner()
        val plan = p.planSimple(47.0, 48.35)

        assertEquals(com.mg4.routeplanner.route.RoadMode.BOTH, plan.requestedRoadMode)
        assertEquals(com.mg4.routeplanner.route.RoadMode.BOTH, plan.usedRoadMode)
        assertNull(plan.roadModeFallbackReason)
    }

    @Test
    fun `a highway plan uses the mode on main legs and both on charger detours`() = runTest {
        // same dense corridor as the search-budget fixture, plus a matrix so the
        // table path runs: the fake router ignores the mode, so the physics
        // must match the Both plan exactly while every call carries its leg role
        val xpower = VehicleRegistry.byId("mg4-xpower")
        val chargers = (0..28).map { i ->
            testCharger(
                id = (i + 1).toLong(),
                name = "C$i",
                latitude = 47.3 + i * 0.2,
                longitude = 8.05,
                powerKw = 150.0,
            )
        }
        val routes = FakeRouteFetcher(avgSpeedKmh = 90.0)
        val matrix = com.mg4.routeplanner.FakeMatrixFetcher()
        val (p, _) = planner(
            routes = routes,
            finder = com.mg4.routeplanner.RadiusChargerFinder(chargers),
            vehicleProfile = xpower,
            matrix = matrix,
            roadMode = com.mg4.routeplanner.route.RoadMode.HIGHWAY,
            support = com.mg4.routeplanner.FakeRoadModeSupport(),
        )

        val plan = p.planSimple(47.0, 53.0)

        assertEquals(2, plan.stops.size)
        assertEquals(com.mg4.routeplanner.route.RoadMode.HIGHWAY, plan.requestedRoadMode)
        assertEquals(com.mg4.routeplanner.route.RoadMode.HIGHWAY, plan.usedRoadMode)
        assertNull(plan.roadModeFallbackReason)
        // the initial route goes out with the mode; charger access detours use Both
        assertEquals(com.mg4.routeplanner.route.RoadMode.HIGHWAY, routes.modes.first())
        assertTrue("modes=${routes.modes}", com.mg4.routeplanner.route.RoadMode.BOTH in routes.modes)
        // the ranking table uses the mode profile
        assertTrue("matrix calls=${matrix.calls.size}", matrix.calls.isNotEmpty())
        assertTrue("matrix modes=${matrix.modes}", matrix.modes.all { it == com.mg4.routeplanner.route.RoadMode.HIGHWAY })
    }

    @Test
    fun `a highway routing failure falls back to both with metadata`() = runTest {
        val routes = FakeRouteFetcher().apply {
            failModes = setOf(com.mg4.routeplanner.route.RoadMode.HIGHWAY)
        }
        val support = com.mg4.routeplanner.FakeRoadModeSupport()
        val (p, _) = planner(
            routes = routes,
            roadMode = com.mg4.routeplanner.route.RoadMode.HIGHWAY,
            support = support,
        )

        val plan = p.planSimple(47.0, 48.35)

        assertEquals(com.mg4.routeplanner.route.RoadMode.HIGHWAY, plan.requestedRoadMode)
        assertEquals(com.mg4.routeplanner.route.RoadMode.BOTH, plan.usedRoadMode)
        assertEquals("NoRoute", plan.roadModeFallbackReason)
        // the same coordinates were fetched in both modes: no cross-mode cache aliasing
        assertEquals(com.mg4.routeplanner.route.RoadMode.HIGHWAY, routes.modes.first())
        assertTrue("modes=${routes.modes}", com.mg4.routeplanner.route.RoadMode.BOTH in routes.modes)
        assertTrue("support never probed", support.probes >= 1)
    }

    @Test
    fun `an unsupported mode plans both once and says why`() = runTest {
        val routes = FakeRouteFetcher()
        val (p, _) = planner(
            routes = routes,
            roadMode = com.mg4.routeplanner.route.RoadMode.HIGHWAY,
            support = com.mg4.routeplanner.FakeRoadModeSupport(
                setOf(com.mg4.routeplanner.route.RoadMode.BOTH),
            ),
        )

        val plan = p.planSimple(47.0, 48.35)

        assertEquals(com.mg4.routeplanner.route.RoadMode.HIGHWAY, plan.requestedRoadMode)
        assertEquals(com.mg4.routeplanner.route.RoadMode.BOTH, plan.usedRoadMode)
        assertEquals("unsupported", plan.roadModeFallbackReason)
        assertTrue("modes=${routes.modes}", routes.modes.all { it == com.mg4.routeplanner.route.RoadMode.BOTH })
    }

    @Test
    fun `a charger coverage failure under highway does not fall back`() = runTest {
        val (p, _) = planner(roadMode = com.mg4.routeplanner.route.RoadMode.HIGHWAY)

        val error = runCatching { p.planSimple(47.0, 55.687, startSoc = 0.2) }.exceptionOrNull()

        // no chargers in range: the coverage failure propagates instead of
        // silently becoming a Both plan
        assertTrue("expected no-charger failure, got $error", error is IllegalStateException)
    }
}