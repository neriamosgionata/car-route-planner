package com.mg4.routeplanner.route

import com.mg4.routeplanner.FakeCalibration
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.obd.ObdState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProjectionTest {

    private val vehicle = VehicleRegistry.byId("mg4-64")
    private val cal = FakeCalibration()

    /** straight 100 km route, SoC 1.00 -> 0.10, one point every 5 km */
    private fun plan(stops: List<ChargingStop> = emptyList()): PlanResult {
        val points = (0..20).map { i ->
            val km = i * 5.0
            RoutePoint(
                latitude = 47.0 + i * 0.001,
                longitude = 8.0,
                elevationM = 400.0,
                cumulativeKm = km,
                soc = 1.0 - 0.9 * km / 100.0,
            )
        }
        return PlanResult(
            startLat = 47.0, startLon = 8.0, endLat = 48.0, endLon = 8.0,
            distanceKm = 100.0, durationMinutes = 60.0, avgSpeedKmh = 100.0,
            elevationGainM = 0.0, elevationLossM = 0.0, startSoc = 1.0,
            arrivalSoc = 0.10, totalEnergyKwh = 61.0 * 0.9,
            geometryPolyline6 = "", points = points, stops = stops,
        )
    }

    private fun stop(km: Double, target: Double = 0.5) = ChargingStop(
        name = "S", latitude = 47.5, longitude = 8.0, powerKw = 150.0,
        connector = "CCS", arrivalSoc = 0.4, targetSoc = target,
        chargeKwh = 1.0, chargeMinutes = 10.0, distanceFromStartKm = km,
        detourKm = 0.0, arrivalMinutes = 30.0,
    )

    // --- liveFactor ---

    @Test
    fun `factor compares actual drop against the plan prediction`() {
        // predicted 0.775 at 25 km, actual 0.80 -> 0.20 drop vs 0.225 predicted
        val f = LiveProjection.liveFactor(plan(), 100.0, 0.0, 25.0, 80.0)
        assertEquals(0.8888888888888888, f!!, 1e-9)
    }

    @Test
    fun `factor clamps to the physical envelope`() {
        // actual 0.90 vs predicted 0.225 -> 4.0
        assertEquals(1.6, LiveProjection.liveFactor(plan(), 100.0, 0.0, 25.0, 10.0)!!, 1e-9)
        // actual 0.01 vs predicted 0.54 -> 0.018
        assertEquals(0.6, LiveProjection.liveFactor(plan(), 100.0, 0.0, 60.0, 99.0)!!, 1e-9)
    }

    @Test
    fun `factor is null when there is nothing to compare`() {
        assertNull(LiveProjection.liveFactor(plan(), 100.0, 0.0, 2.0, 99.9))
        assertNull(LiveProjection.liveFactor(plan(), 100.0, 0.0, 100.0, 10.0))
        assertNull(LiveProjection.liveFactor(plan(), 100.0, 0.0, 25.0, null))
    }

    // --- project ---

    @Test
    fun `no stops left projects final arrival and ETA`() {
        val p = LiveProjection.project(plan(), vehicle, cal, 80.0, 100.0, 0.0, 25.0, 100.0)!!
        assertEquals(0.2, p.arrivalSoc, 1e-9)
        assertEquals(45.0, p.durationMinutes, 1e-9)
        assertEquals(100.0, p.avgSpeedKmh, 1e-9)
        assertTrue(p.stops.isEmpty())
    }

    @Test
    fun `stops already passed are dropped`() {
        val p = LiveProjection.project(
            plan(stops = listOf(stop(60.0))), vehicle, cal, 70.0, 100.0, 0.0, 65.0, 100.0,
        )!!
        assertTrue(p.stops.isEmpty())
        // raw factor 0.51 clamps to the 0.6 floor: 0.70 + (0.10 - 0.415) * 0.6
        assertEquals(0.511, p.arrivalSoc, 1e-9)
        assertEquals(21.0, p.durationMinutes, 1e-9)
    }

    @Test
    fun `destination buffer is taken from the caller and bumps the charge target`() {
        val p = LiveProjection.project(
            plan(stops = listOf(stop(60.0, target = 0.5))), vehicle, cal,
            socPercent = 70.0, anchorSocPercent = 100.0, anchorKm = 0.0,
            distanceDrivenKm = 25.0, liveAvgSpeedKmh = 100.0,
            destBufferSoc = 0.20,
        )!!
        val s = p.stops.single()
        // projected arrival at 60 km is 0.28, final would be 0.0 -> needs +0.20
        assertEquals(0.7, s.targetSoc, 1e-9)
        assertEquals(0.48, s.arrivalSoc, 1e-9)
        assertEquals((0.7 - 0.48) * vehicle.batteryUsableKwh, s.chargeKwh, 1e-9)
        assertEquals(0.2, p.arrivalSoc, 1e-9)
        assertEquals(45.0 + s.chargeMinutes, p.durationMinutes, 1e-9)
        assertTrue(s.chargeMinutes > 0.0)
    }

    @Test
    fun `charge target never exceeds the maximum charge SoC`() {
        val p = LiveProjection.project(
            plan(stops = listOf(stop(60.0, target = 0.8))), vehicle, cal,
            socPercent = 70.0, anchorSocPercent = 100.0, anchorKm = 0.0,
            distanceDrivenKm = 25.0, liveAvgSpeedKmh = 100.0,
            destBufferSoc = 0.20, maxChargeSoc = 0.8,
        )!!
        val s = p.stops.single()
        assertEquals(0.8, s.targetSoc, 1e-9)
        assertEquals(0.28, s.arrivalSoc, 1e-9)
    }

    @Test
    fun `charger buffer applies to intermediate stops with a caller value`() {
        val p = LiveProjection.project(
            plan(stops = listOf(stop(40.0, target = 0.5), stop(80.0, target = 0.5))), vehicle, cal,
            socPercent = 70.0, anchorSocPercent = 100.0, anchorKm = 0.0,
            distanceDrivenKm = 25.0, liveAvgSpeedKmh = 100.0,
            chargerArrivalSoc = 0.30, maxChargeSoc = 0.8,
        )!!
        assertEquals(2, p.stops.size)
        // first stop's projected arrival leaves the second stop below 0.30
        assertTrue(p.stops[0].targetSoc > 0.5)
    }

    @Test
    fun `project is null while factor is unavailable`() {
        assertNull(LiveProjection.project(plan(), vehicle, cal, 99.9, 100.0, 0.0, 2.0, 100.0))
    }

    // --- windowed factor ---

    @Test
    fun `factor prefers the recent window over the whole trip`() {
        val history = listOf(
            ObdState.SocSample(25.0, 76.0),
            ObdState.SocSample(45.0, 60.0),
            ObdState.SocSample(55.0, 52.0),
        )
        // window start = 60 - 18 = 42 -> sample at 45: (60-48) vs (59.5-46)
        val windowed = LiveProjection.liveFactor(plan(), 100.0, 0.0, 60.0, 48.0, history)
        assertEquals(0.8888888888888888, windowed!!, 1e-9)
        // trip-wide would be (100-48) / (100-46)
        val trip = LiveProjection.liveFactor(plan(), 100.0, 0.0, 60.0, 48.0)
        assertEquals(0.962962962962963, trip!!, 1e-9)
    }

    @Test
    fun `factor window never reaches behind the anchor`() {
        val postAnchor = listOf(
            ObdState.SocSample(20.0, 82.0),
            ObdState.SocSample(40.0, 68.0),
        )
        val f = LiveProjection.liveFactor(plan(), 73.0, 30.0, 45.0, 63.0, postAnchor)
        // window starts at max(45-5, 30) = 40 -> oldest valid sample is 40 km
        assertEquals(1.1111111111111112, f!!, 1e-9)
    }

    @Test
    fun `factor falls back to the trip when only pre-anchor samples exist`() {
        val preAnchor = listOf(ObdState.SocSample(20.0, 82.0))
        val f = LiveProjection.liveFactor(plan(), 73.0, 30.0, 45.0, 63.0, preAnchor)
        // trip-wide: (73-63) / (73-59.5)
        assertEquals(0.7407407407407408, f!!, 1e-9)
    }

    @Test
    fun `factor ignores history samples that are too close to now`() {
        val tooClose = listOf(ObdState.SocSample(58.0, 51.0))
        val f = LiveProjection.liveFactor(plan(), 100.0, 0.0, 60.0, 48.0, tooClose)
        assertEquals(0.962962962962963, f!!, 1e-9)
    }

    @Test
    fun `cold pack lengthens projected charge times`() {
        val warm = LiveProjection.project(
            plan(stops = listOf(stop(60.0, target = 0.5))), vehicle, cal,
            socPercent = 70.0, anchorSocPercent = 100.0, anchorKm = 0.0,
            distanceDrivenKm = 25.0, liveAvgSpeedKmh = 100.0,
            destBufferSoc = 0.20, packTempC = 20.0,
        )!!
        val cold = LiveProjection.project(
            plan(stops = listOf(stop(60.0, target = 0.5))), vehicle, cal,
            socPercent = 70.0, anchorSocPercent = 100.0, anchorKm = 0.0,
            distanceDrivenKm = 25.0, liveAvgSpeedKmh = 100.0,
            destBufferSoc = 0.20, packTempC = 0.0,
        )!!
        // same SoC math, but the 0.55x cold derate stretches the charge time
        assertEquals(warm.stops.single().arrivalSoc, cold.stops.single().arrivalSoc, 1e-12)
        assertEquals(warm.stops.single().targetSoc, cold.stops.single().targetSoc, 1e-12)
        assertEquals(
            warm.stops.single().chargeMinutes / 0.55,
            cold.stops.single().chargeMinutes,
            1e-9,
        )
    }
}
