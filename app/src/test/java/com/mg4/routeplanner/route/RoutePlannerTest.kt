package com.mg4.routeplanner.route

import com.mg4.routeplanner.FakeCalibration
import com.mg4.routeplanner.FakeChargerFinder
import com.mg4.routeplanner.FakeElevationFetcher
import com.mg4.routeplanner.FakeRouteFetcher
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.testCharger
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class RoutePlannerTest {

    private val vehicle = VehicleRegistry.byId("mg4-64")

    private fun planner(
        routes: FakeRouteFetcher = FakeRouteFetcher(),
        elevation: FakeElevationFetcher = FakeElevationFetcher(),
        chargers: List<com.mg4.routeplanner.data.net.OcmClient.Charger> = emptyList(),
        finderMaxCalls: Int = Int.MAX_VALUE,
    ): Pair<RoutePlanner, FakeRouteFetcher> {
        val p = RoutePlanner(
            vehicle = vehicle,
            calibration = FakeCalibration(),
            osrm = routes,
            elevation = elevation,
            weatherClient = com.mg4.routeplanner.FakeWeatherFetcher(),
            ocm = FakeChargerFinder(chargers, finderMaxCalls),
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
    fun `a deeper leg failure unwinds and retries the same stop with a higher target`() = runTest {
        // real elevation on the onward leg adds ~0.15 SoC of energy, so the
        // exact target lands below the buffer and the +10% ladder must fire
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
        // the +10% raise clamps at the max charge, which is enough here
        assertTrue("target ${stop.targetSoc}", stop.targetSoc > 0.75)
        assertTrue(plan.arrivalSoc >= 0.02 - 1e-9)
        assertTrue("stages=$stages", stages.any { it.contains("charging longer") })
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
        val (p, _) = planner(elevation = elevation, chargers = listOf(c1, c2))
        val stages = mutableListOf<String>()
        p.onProgress = { stages += it }
        val plan = p.planSimple(47.0, 51.047)
        assertEquals("stops=${plan.stops}", 50.78, plan.stops.single().latitude, 1e-9)
        assertTrue("stages=$stages", stages.any { it.contains("unreachable") })
    }

    @Test
    fun `an infeasible exact target commits the minimum charge`() = runTest {
        // c1's leg to the destination cannot be done on one charge (exact
        // target > cap), so it charges the minimum and a second stop solves it
        val c1 = testCharger(id = 1, name = "C1", latitude = 50.15, longitude = 8.0)
        val c2 = testCharger(id = 2, name = "C2", latitude = 52.94, longitude = 8.0)
        val (p, _) = planner(chargers = listOf(c1, c2))
        val plan = p.planSimple(47.0, 55.687)
        assertEquals("stops=${plan.stops}", 2, plan.stops.size)
        val first = plan.stops[0]
        // charging to the cap here would overshoot downstream; the infeasible
        // candidate charges the minimum and the ladder converges just enough
        assertTrue("target ${first.targetSoc}", first.targetSoc < 0.79)
        assertTrue("target ${first.targetSoc} arrival ${first.arrivalSoc}", first.targetSoc > first.arrivalSoc)
        assertTrue(plan.arrivalSoc >= 0.10 - 1e-9)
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
}
