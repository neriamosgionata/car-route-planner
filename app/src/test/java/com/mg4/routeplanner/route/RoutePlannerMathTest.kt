package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.GeoTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutePlannerMathTest {

    private fun profile(energyAt: DoubleArray, avgSpeedKmh: Double = 90.0): LegProfile {
        val n = energyAt.size
        val samples = (0 until n).map { LegSample(47.0 + it * 0.004, 8.0, 400.0) }
        val cumKmAt = DoubleArray(n) { it * 0.4 }
        return LegProfile(samples, energyAt, DoubleArray(n), DoubleArray(n), cumKmAt, avgSpeedKmh)
    }

    // --- decimation ---

    @Test
    fun `decimation preserves the endpoints`() {
        val coords = (0..50).map { 47.0 + it * 0.001 to 8.0 + it * 0.001 }
        val out = decimate(coords, stepMeters = 400.0)
        assertEquals(coords.first(), out.first())
        assertEquals(coords.last(), out.last())
        assertTrue(out.size < coords.size)
    }

    @Test
    fun `decimation over-accumulates the span from the last emitted point`() {
        val coords = (0..50).map { 47.0 + it * 0.001 to 8.0 } // ~111 m per step
        val out = decimate(coords, stepMeters = 400.0)
        // the accumulator adds the FULL span from the last emitted point on every
        // iteration (never the incremental gap), so the same span is counted
        // multiple times: it over-accumulates and fires every 3rd 111 m point,
        // i.e. ~333 m emitted segments -- coarser than one sample per stepMeters.
        // Pinned by the count and the per-segment bounds below.
        assertEquals(18, out.size)
        for (i in 1 until out.size - 1) {
            val d = GeoTools.distanceKm(out[i - 1].first, out[i - 1].second, out[i].first, out[i].second)
            assertTrue("segment $i is ${d * 1000} m", d * 1000.0 >= 400.0 * 0.8)
            assertTrue("segment $i is ${d * 1000} m", d * 1000.0 <= 400.0 * 2.0)
        }
    }

    @Test
    fun `decimation of dense input emits shorter-than-step segments`() {
        // ~55.6 m per point: the over-accumulation above makes the cadence
        // coarser in POINTS but the emitted segments SHORTER in meters
        // (every 4th point -> ~222 m, well below stepMeters). Real OSRM
        // vertex spacing (20-100 m) lands in this regime. Count pinned.
        val coords = (0..100).map { 47.0 + it * 0.0005 to 8.0 }
        val out = decimate(coords, stepMeters = 400.0)
        assertEquals(26, out.size)
        val spacingM = GeoTools.distanceKm(coords[0].first, coords[0].second, coords[1].first, coords[1].second) * 1000.0
        for (i in 1 until out.size - 1) {
            val d = GeoTools.distanceKm(out[i - 1].first, out[i - 1].second, out[i].first, out[i].second)
            assertTrue("segment $i is ${d * 1000} m", d * 1000.0 >= 4.0 * spacingM * 0.8)
            assertTrue("segment $i is ${d * 1000} m", d * 1000.0 < 400.0)
        }
    }

    @Test
    fun `decimation of a route shorter than one step keeps both points`() {
        val a = 47.0 to 8.0
        val b = 47.0005 to 8.0 // ~55 m
        assertEquals(listOf(a, b), decimate(listOf(a, b), stepMeters = 400.0))
    }

    @Test
    fun `decimation tolerates duplicate coordinates`() {
        val a = 47.0 to 8.0
        val b = 47.001 to 8.0
        val out = decimate(listOf(a, a, b), stepMeters = 400.0)
        assertEquals(a, out.first())
        assertEquals(b, out.last())
    }

    // --- per-segment speeds (steps) ---

    /** meridian point ~[km] north of 47 N; haversine distance is proportional to the offset */
    private fun atKm(km: Double) = (47.0 + km / 111.195) to 8.0

    @Test
    fun `segment speeds follow each step speed per interval`() {
        val samples = listOf(atKm(0.0), atKm(10.0), atKm(20.0))
        val steps = listOf(
            StepSpan(10.0, 10.0 / 100.0 * 3600.0),
            StepSpan(10.0, 10.0 / 50.0 * 3600.0),
        )
        val speeds = segmentSpeeds(samples, steps, routeDistanceKm = 20.0, fallbackSpeedKmh = 90.0)
        assertEquals(100.0, speeds[1], 0.5)
        assertEquals(50.0, speeds[2], 0.5)
        // index 0 mirrors the first interval; accumulation iterates from 1
        assertEquals(speeds[1], speeds[0], 0.0)
    }

    @Test
    fun `segment speeds are length-weighted across a step boundary`() {
        val samples = listOf(atKm(0.0), atKm(7.5), atKm(10.0))
        val steps = listOf(
            StepSpan(5.0, 5.0 / 100.0 * 3600.0),
            StepSpan(5.0, 5.0 / 25.0 * 3600.0),
        )
        val speeds = segmentSpeeds(samples, steps, routeDistanceKm = 10.0, fallbackSpeedKmh = 90.0)
        // 5 km at 100 + 2.5 km at 25 = 0.15 h for 7.5 km
        assertEquals(50.0, speeds[1], 0.5)
        assertEquals(25.0, speeds[2], 0.5)
    }

    @Test
    fun `segment speeds clamp crawling and zero-duration steps to the floor`() {
        val samples = listOf(atKm(0.0), atKm(10.0), atKm(20.0))
        val steps = listOf(
            StepSpan(10.0, 10.0 / 1.0 * 3600.0), // 1 km/h crawl
            StepSpan(10.0, 0.0),                 // degenerate duration
        )
        val speeds = segmentSpeeds(samples, steps, routeDistanceKm = 20.0, fallbackSpeedKmh = 90.0)
        assertEquals(SEGMENT_SPEED_FLOOR_KMH, speeds[1], 1e-9)
        assertEquals(SEGMENT_SPEED_FLOOR_KMH, speeds[2], 1e-9)
    }

    @Test
    fun `segment speeds map sinuous routes in road-distance space`() {
        // two legs at a right angle: ~31.7 km great-circle, 60 km of road
        val samples = listOf(47.0 to 8.0, 47.0 to 8.2, 47.15 to 8.2)
        val steps = listOf(
            StepSpan(30.0, 30.0 / 100.0 * 3600.0), // fast half
            StepSpan(30.0, 30.0 / 20.0 * 3600.0),  // slow half
        )
        val speeds = segmentSpeeds(samples, steps, routeDistanceKm = 60.0, fallbackSpeedKmh = 90.0)

        // the first interval ends before the 30 km boundary in road space
        assertEquals(100.0, speeds[1], 1e-6)
        // the second is mostly the slow half; a crow-flight cursor would score
        // it ~69 km/h and understate the energy
        assertTrue("speeds=${speeds.toList()}", speeds[2] < 30.0)
    }

    @Test
    fun `segment speeds fall back to the route average without matching steps`() {
        val samples = listOf(atKm(0.0), atKm(10.0), atKm(20.0))
        val fallback = 61.0
        // absent / empty steps
        assertEquals(
            listOf(fallback, fallback, fallback),
            segmentSpeeds(samples, emptyList(), routeDistanceKm = 20.0, fallbackSpeedKmh = fallback).toList(),
        )
        // step distance beyond the ~25% tolerance (here +100%)
        val mismatched = listOf(
            StepSpan(20.0, 20.0 / 80.0 * 3600.0),
            StepSpan(20.0, 20.0 / 80.0 * 3600.0),
        )
        assertEquals(
            listOf(fallback, fallback, fallback),
            segmentSpeeds(samples, mismatched, routeDistanceKm = 20.0, fallbackSpeedKmh = fallback).toList(),
        )
        // the fallback is returned as-is: the floor applies to mapped intervals only
        val slowFallback = 12.0
        assertEquals(
            listOf(slowFallback, slowFallback, slowFallback),
            segmentSpeeds(samples, emptyList(), routeDistanceKm = 20.0, fallbackSpeedKmh = slowFallback).toList(),
        )
        // a deviation inside the tolerance still maps the step speeds
        val close = listOf(
            StepSpan(10.4, 10.4 / 80.0 * 3600.0),
            StepSpan(10.4, 10.4 / 80.0 * 3600.0),
        )
        assertEquals(80.0, segmentSpeeds(samples, close, routeDistanceKm = 20.0, fallbackSpeedKmh = fallback)[1], 0.5)
    }

    // --- polyline encoding ---

    @Test
    fun `polyline encoding round-trips through the decoder`() {
        val coords = listOf(47.0 to 8.0, 47.123456 to 8.654321, -33.9 to 151.2)
        val decoded = GeoTools.decodePolyline(encodePolyline(coords))
        assertEquals(coords.size, decoded.size)
        for (i in coords.indices) {
            assertEquals(coords[i].first, decoded[i].first, 1e-5)
            assertEquals(coords[i].second, decoded[i].second, 1e-5)
        }
    }

    @Test
    fun `polyline encoding of an empty list is empty`() {
        assertEquals("", encodePolyline(emptyList()))
    }

    // --- charge target ladder ---

    @Test
    fun `charge target ladder adds ten percent`() {
        assertEquals(0.6, nextTargetAbove(0.5, maxCharge = 0.8)!!, 1e-12)
    }

    @Test
    fun `charge target ladder clamps an overshoot to the cap`() {
        assertEquals(0.8, nextTargetAbove(0.75, maxCharge = 0.8)!!, 1e-12)
        assertEquals(0.8, nextTargetAbove(0.78, maxCharge = 0.8)!!, 1e-12)
    }

    @Test
    fun `charge target ladder returns null at or above the cap`() {
        assertNull(nextTargetAbove(0.8, maxCharge = 0.8))
        assertNull(nextTargetAbove(0.799, maxCharge = 0.8))
        assertNull(nextTargetAbove(0.9, maxCharge = 0.8))
    }

    // --- drain simulation ---

    @Test
    fun `drain simulation diverts at the first threshold crossing not the lowest point`() {
        val sim = simulateProfile(
            profile(energyAt = doubleArrayOf(0.0, 1.0, 1.2, 2.0)),
            startSoc = 1.0,
            usableKwh = 10.0,
            thresholdSoc = 0.9,
        )
        // first sample at/below 0.9 is index 1; the lowest SoC is at index 3
        assertEquals(1, sim.lowIndex)
        assertEquals(0.8, sim.lowSoc, 1e-12)
        assertEquals(0.8, sim.arrivalSoc, 1e-12)
    }

    @Test
    fun `drain simulation without a crossing reports the lowest sample`() {
        val sim = simulateProfile(
            profile(energyAt = doubleArrayOf(0.0, 1.0, 1.2, 2.0)),
            startSoc = 1.0,
            usableKwh = 10.0,
            thresholdSoc = 0.5,
        )
        assertEquals(3, sim.lowIndex)
        assertEquals(0.8, sim.lowSoc, 1e-12)
    }

    @Test
    fun `drain simulation scales energy by usable battery capacity`() {
        val sim = simulateProfile(
            profile(energyAt = doubleArrayOf(0.0, 1.0, 1.2, 2.0)),
            startSoc = 1.0,
            usableKwh = 20.0,
            thresholdSoc = 0.5,
        )
        assertEquals(0.9, sim.arrivalSoc, 1e-12)
        assertEquals(0.95, sim.socAt[1], 1e-12)
        assertEquals(0.94, sim.socAt[2], 1e-12)
    }

    // --- geometry append ---

    @Test
    fun `appendSamples skips a duplicated joint point`() {
        val target = mutableListOf(RoutePoint(47.0, 8.0, 400.0, 0.0, 1.0))
        val samples = listOf(
            LegSample(47.0, 8.0, 400.0),
            LegSample(47.1, 8.1, 410.0),
        )
        val appended = appendSamples(
            target, samples,
            socAt = doubleArrayOf(1.0, 0.9),
            cumKmAt = doubleArrayOf(0.0, 12.0),
            offsetKm = 0.0,
        )
        assertEquals(1, appended)
        assertEquals(2, target.size)
        assertEquals(0.9, target.last().soc, 1e-12)
    }

    // --- elevation filtering ---

    @Test
    fun `elevation filter keeps a monotone climb's net gain`() {
        // 1 m steps sit BELOW the noise threshold: an implementation that gates
        // every single step on the threshold would flatten the whole climb
        val raw = (0..40).map { 100.0 + it * 1.0 }
        val filtered = filterElevations(raw)
        val rawGain = raw.last() - raw.first()
        val filteredGain = filtered.last() - filtered.first()
        assertEquals("filtered=$filtered", rawGain, filteredGain, rawGain * 0.02)
        assertTrue(
            "filtered=$filtered",
            filtered.zipWithNext().all { (a, b) -> b >= a },
        )
    }

    @Test
    fun `elevation filter shrinks a noisy flat profile's phantom gain and loss`() {
        val raw = (0 until 60).map { if (it % 2 == 0) 300.0 else 304.0 }
        val filtered = filterElevations(raw)
        fun gain(list: List<Double>) = list.zipWithNext().sumOf { (a, b) -> maxOf(0.0, b - a) }
        fun loss(list: List<Double>) = list.zipWithNext().sumOf { (a, b) -> maxOf(0.0, a - b) }
        assertTrue("gain ${gain(filtered)} vs ${gain(raw)}", gain(filtered) < gain(raw))
        assertTrue("loss ${loss(filtered)} vs ${loss(raw)}", loss(filtered) < loss(raw))
        // the residual must be sub-noise, not merely smaller
        assertTrue("gain ${gain(filtered)}", gain(filtered) < gain(raw) / 10.0)
        assertTrue("loss ${loss(filtered)}", loss(filtered) < loss(raw) / 10.0)
    }

    @Test
    fun `elevation filter accepts a sustained reversal beyond the hysteresis`() {
        val up = (0..20).map { it * 5.0 }
        val down = (1..20).map { 100.0 - it * 5.0 }
        val filtered = filterElevations(up + down)
        val rawLoss = (up + down).zipWithNext().sumOf { (a, b) -> maxOf(0.0, a - b) }
        val loss = filtered.zipWithNext().sumOf { (a, b) -> maxOf(0.0, a - b) }
        // the median clips the single-sample peak by at most half a step and the
        // hysteresis by at most the noise threshold; a frozen reversal would
        // lose nearly the whole 100 m descent
        assertEquals(rawLoss, loss, 6.0)
        assertEquals(0.0, filtered.last(), 1e-9)
    }

    @Test
    fun `elevation filter leaves empty, short and flat inputs unchanged`() {
        assertEquals(emptyList<Double>(), filterElevations(emptyList()))
        assertEquals(listOf(312.0), filterElevations(listOf(312.0)))
        assertEquals(listOf(312.0, 318.0), filterElevations(listOf(312.0, 318.0)))
        assertEquals(List(10) { 400.0 }, filterElevations(List(10) { 400.0 }))
    }

    @Test
    fun `truncate shortens a list and ignores a no-op size`() {
        val list = mutableListOf(
            RoutePoint(47.0, 8.0, 0.0, 0.0, 1.0),
            RoutePoint(47.1, 8.0, 0.0, 1.0, 0.9),
            RoutePoint(47.2, 8.0, 0.0, 2.0, 0.8),
        )
        truncate(list, 5)
        assertEquals(3, list.size)
        truncate(list, 2)
        assertEquals(2, list.size)
    }
}
