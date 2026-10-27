package com.mg4.routeplanner.ui

import com.mg4.routeplanner.routePoint
import com.mg4.routeplanner.testPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MapMathTest {

    // --- cluster sizing ---

    @Test
    fun `cluster cell size follows the zoom ladder`() {
        assertEquals(200.0, clusterCellKm(4.9), 1e-9)
        assertEquals(130.0, clusterCellKm(5.0), 1e-9)
        assertEquals(130.0, clusterCellKm(5.99), 1e-9)
        assertEquals(85.0, clusterCellKm(6.0), 1e-9)
        assertEquals(55.0, clusterCellKm(7.0), 1e-9)
        assertEquals(34.0, clusterCellKm(8.0), 1e-9)
        assertEquals(20.0, clusterCellKm(9.0), 1e-9)
        assertEquals(12.0, clusterCellKm(10.0), 1e-9)
        assertEquals(7.0, clusterCellKm(11.0), 1e-9)
        assertEquals(4.0, clusterCellKm(12.0), 1e-9)
        assertEquals(2.2, clusterCellKm(13.0), 1e-9)
    }

    @Test
    fun `cluster labels format counts`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            assertEquals("0", clusterLabel(0))
            assertEquals("999", clusterLabel(999))
            assertEquals("1.0k", clusterLabel(1000))
            assertEquals("12.3k", clusterLabel(12345))
            assertEquals("1M", clusterLabel(1_000_000))
        } finally {
            Locale.setDefault(previous)
        }
    }

    // --- car position ---

    private fun straightPlan() = testPlan(
        points = listOf(
            routePoint(lat = 47.0, cumulativeKm = 0.0, soc = 1.0),
            routePoint(lat = 47.1, cumulativeKm = 10.0, soc = 0.9),
            routePoint(lat = 47.2, cumulativeKm = 20.0, soc = 0.8),
        ),
    )

    @Test
    fun `car position at zero km is the first point`() {
        val pos = carPositionAtKm(straightPlan(), 0.0)!!
        assertEquals(47.0, pos.latitude, 1e-9)
        assertEquals(8.0, pos.longitude, 1e-9)
    }

    @Test
    fun `car position interpolates within a segment`() {
        val pos = carPositionAtKm(straightPlan(), 5.0)!!
        assertEquals(47.05, pos.latitude, 1e-9)
        assertEquals(0.0, pos.bearing, 1e-6)
    }

    @Test
    fun `car position clamps beyond the route end`() {
        val pos = carPositionAtKm(straightPlan(), 999.0)!!
        assertEquals(47.2, pos.latitude, 1e-9)
    }

    @Test
    fun `car position needs at least two points`() {
        assertNull(carPositionAtKm(testPlan(points = listOf(routePoint())), 5.0))
    }

    @Test
    fun `car position uses the next distinct point for a duplicated segment heading`() {
        val plan = testPlan(
            points = listOf(
                routePoint(lat = 47.0, lon = 8.0, cumulativeKm = 0.0),
                routePoint(lat = 47.0, lon = 8.0, cumulativeKm = 5.0),
                routePoint(lat = 47.1, lon = 8.1, cumulativeKm = 10.0),
            ),
        )
        val pos = carPositionAtKm(plan, 5.0)!!
        // heading from (47.0,8.0) to (47.1,8.1) is north-east-ish, not zero
        assertTrue("bearing ${pos.bearing}", pos.bearing in 1.0..89.0)
    }

    // --- bearing ---

    @Test
    fun `bearing of the cardinal directions`() {
        assertEquals(0.0, bearingDeg(0.0, 0.0, 1.0, 0.0), 1e-6)
        assertEquals(90.0, bearingDeg(0.0, 0.0, 0.0, 1.0), 1e-6)
        assertEquals(180.0, bearingDeg(1.0, 0.0, 0.0, 0.0), 1e-6)
        assertEquals(270.0, bearingDeg(0.0, 1.0, 0.0, 0.0), 1e-6)
    }

    @Test
    fun `bearing crosses the antimeridian eastward`() {
        assertEquals(90.0, bearingDeg(0.0, 179.9, 0.0, -179.9), 1e-6)
    }

    // --- mercator ---

    @Test
    fun `mercator round-trips and is zero at the equator`() {
        assertEquals(0.0, mercY(0.0), 1e-12)
        for (lat in listOf(-60.0, -10.0, 47.5, 70.0)) {
            assertEquals(lat, invMercY(mercY(lat)), 1e-9)
        }
    }

    // --- camera fit ---

    private fun diagonal() = listOf(47.0 to 8.0, 48.0 to 9.0)

    @Test
    fun `camera fit produces a zoom inside the allowed range`() {
        val fit = computeFitCamera(
            density = 2.0, topUiPx = 200, sheetTopPx = 1600,
            mapWidthPx = 1080, mapHeightPx = 1900, pts = diagonal(),
        )!!
        assertTrue("zoom ${fit.zoom}", fit.zoom in 2.5..15.0)
        assertTrue("lat ${fit.latitude}", fit.latitude in 46.5..48.5)
        assertEquals(8.5, fit.longitude, 1e-9)
    }

    @Test
    fun `camera fit applies the density factor`() {
        val common = { d: Double ->
            computeFitCamera(
                density = d, topUiPx = 600, sheetTopPx = 1200,
                mapWidthPx = 1080, mapHeightPx = 1900, pts = diagonal(),
            )!!
        }
        // 600 px band keeps the 12% margin inside its clamp at both densities
        assertEquals(common(1.0).zoom - 1.0, common(2.0).zoom, 1e-9)
    }

    @Test
    fun `camera fit needs two points`() {
        assertNull(
            computeFitCamera(
                density = 2.0, topUiPx = 200, sheetTopPx = 1600,
                mapWidthPx = 1080, mapHeightPx = 1900, pts = listOf(47.0 to 8.0),
            ),
        )
    }

    @Test
    fun `camera fit survives a degenerate band`() {
        val fit = computeFitCamera(
            density = 2.0, topUiPx = 1800, sheetTopPx = 200,
            mapWidthPx = 1080, mapHeightPx = 1900, pts = diagonal(),
        )
        assertNotNull(fit)
    }

    // --- deviation ---

    private fun northRoute() = listOf(
        routePoint(lat = 47.0, lon = 8.0, cumulativeKm = 0.0, soc = 1.0),
        routePoint(lat = 47.1, lon = 8.0, cumulativeKm = 11.1, soc = 0.9),
    )

    @Test
    fun `a fix on the route measures zero`() {
        assertEquals(0.0, distanceToRouteMeters(northRoute(), 47.05, 8.0)!!, 1e-6)
    }

    @Test
    fun `a fix east of a northbound segment measures its offset`() {
        // 0.0025 deg lon at 47.05 N ≈ 190 m
        assertEquals(190.0, distanceToRouteMeters(northRoute(), 47.05, 8.0025)!!, 15.0)
    }

    @Test
    fun `distance needs at least two points`() {
        assertNull(distanceToRouteMeters(listOf(routePoint()), 47.0, 8.0))
        assertNull(distanceToRouteMeters(emptyList(), 47.0, 8.0))
    }

    @Test
    fun `nearest route point projects onto the segment`() {
        val p = nearestRoutePoint(northRoute(), 47.05, 8.0025)!!
        assertEquals(47.05, p.first, 1e-6)
        assertEquals(8.0, p.second, 1e-6)
    }

    @Test
    fun `nearest route point needs at least two points`() {
        assertNull(nearestRoutePoint(listOf(routePoint()), 47.0, 8.0))
    }

    @Test
    fun `rejoining re-arms the trigger for the next departure`() {
        val trigger = DeviationTrigger()
        repeat(3) { trigger.update(offRoute = true, moving = true) }
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = false, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(true, trigger.update(offRoute = true, moving = true))
    }

    @Test
    fun `nearest projection clamps to segment endpoints`() {
        val pts = listOf(
            routePoint(lat = 47.0, lon = 8.0, cumulativeKm = 0.0, soc = 1.0),
            routePoint(lat = 47.1, lon = 8.0, cumulativeKm = 11.1, soc = 0.9),
        )
        val before = nearestRoutePoint(pts, 46.9, 8.0)!!
        assertEquals(47.0, before.first, 1e-9)
        val after = nearestRoutePoint(pts, 47.2, 8.0)!!
        assertEquals(47.1, after.first, 1e-9)
        assertEquals(0.0, distanceToRouteMeters(pts, 47.05, 8.0)!!, 1e-6)
    }

    @Test
    fun `predicted soc comes from the nearest route point`() {
        val pts = listOf(
            routePoint(lat = 47.0, lon = 8.0, cumulativeKm = 0.0, soc = 0.9),
            routePoint(lat = 47.1, lon = 8.0, cumulativeKm = 11.1, soc = 0.8),
        )
        assertEquals(0.8, predictedSocAt(pts, 47.09, 8.001)!!, 1e-9)
        assertNull(predictedSocAt(emptyList(), 47.0, 8.0))
    }

    @Test
    fun `the trigger fires on sustained deviation while moving`() {
        val trigger = DeviationTrigger()
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(true, trigger.update(offRoute = true, moving = true))
    }

    @Test
    fun `a rejoining excursion never triggers`() {
        val trigger = DeviationTrigger()
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = false, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = false, moving = true))
    }

    @Test
    fun `a stationary car far off-route never triggers`() {
        val trigger = DeviationTrigger()
        repeat(10) {
            assertEquals(false, trigger.update(offRoute = true, moving = false))
        }
    }

    @Test
    fun `the trigger fires once until reset`() {
        val trigger = DeviationTrigger()
        trigger.update(offRoute = true, moving = true)
        trigger.update(offRoute = true, moving = true)
        assertEquals(true, trigger.update(offRoute = true, moving = true))
        assertEquals(false, trigger.update(offRoute = true, moving = true))
        trigger.reset()
        trigger.update(offRoute = true, moving = true)
        trigger.update(offRoute = true, moving = true)
        assertEquals(true, trigger.update(offRoute = true, moving = true))
    }
}
