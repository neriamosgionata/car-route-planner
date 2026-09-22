package com.mg4.routeplanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoToolsTest {

    @Test
    fun `distance of identical points is zero`() {
        assertEquals(0.0, GeoTools.distanceKm(47.0, 8.0, 47.0, 8.0), 1e-12)
    }

    @Test
    fun `one degree of longitude at the equator is about 111 km`() {
        assertEquals(111.2, GeoTools.distanceKm(0.0, 0.0, 0.0, 1.0), 0.5)
    }

    @Test
    fun `distance crosses the antimeridian correctly`() {
        assertEquals(111.2, GeoTools.distanceKm(0.0, 179.5, 0.0, -179.5), 0.5)
    }

    @Test
    fun `distance from the pole to one degree south is about 111 km`() {
        assertEquals(111.2, GeoTools.distanceKm(90.0, 0.0, 89.0, 0.0), 0.5)
    }

    @Test
    fun `known city pair matches within a kilometre`() {
        // Zurich main station -> Genova Brignole, great-circle ~ 331 km
        assertEquals(331.0, GeoTools.distanceKm(47.3779, 8.5403, 44.4072, 8.9342), 1.0)
    }

    @Test
    fun `decodePolyline decodes the canonical precision-5 fixture`() {
        val pts = GeoTools.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@", precision = 5)
        assertEquals(3, pts.size)
        assertEquals(38.5, pts[0].first, 1e-5)
        assertEquals(-120.2, pts[0].second, 1e-5)
        assertEquals(40.7, pts[1].first, 1e-5)
        assertEquals(-120.95, pts[1].second, 1e-5)
        assertEquals(43.252, pts[2].first, 1e-5)
        assertEquals(-126.453, pts[2].second, 1e-5)
    }

    @Test
    fun `decodePolyline handles precision 6`() {
        val pts = GeoTools.decodePolyline("_{ssxA__hgN")
        assertEquals(listOf(47.0 to 8.0), pts)
    }

    @Test
    fun `decodePolyline returns empty for empty input`() {
        assertTrue(GeoTools.decodePolyline("").isEmpty())
    }

    @Test
    fun `decodePolyline returns the leading pairs of a truncated input`() {
        // canonical fixture truncated inside the second pair
        val pts = GeoTools.decodePolyline("_p~iF~ps|U_ulL", precision = 5)
        assertEquals(1, pts.size)
        assertEquals(38.5, pts[0].first, 1e-5)
    }

    @Test
    fun `decodePolyline returns empty when the first pair is truncated`() {
        val pts = GeoTools.decodePolyline("_{ssxA__h")
        assertTrue(pts.isEmpty())
    }

    @Test
    fun `bearingDeg returns cardinal bearings`() {
        assertEquals(0.0, GeoTools.bearingDeg(47.0, 8.0, 48.0, 8.0), 1e-9)   // north
        assertEquals(180.0, GeoTools.bearingDeg(48.0, 8.0, 47.0, 8.0), 1e-9) // south
        assertEquals(90.0, GeoTools.bearingDeg(47.0, 8.0, 47.0, 9.0), 0.5)   // east
        assertEquals(270.0, GeoTools.bearingDeg(47.0, 9.0, 47.0, 8.0), 0.5)  // west
    }

    @Test
    fun `bearingDeg matches a known diagonal pair`() {
        // Zurich main station -> Genova Brignole runs a little east of south
        assertEquals(174.6, GeoTools.bearingDeg(47.3779, 8.5403, 44.4072, 8.9342), 0.5)
    }

    @Test
    fun `bearingDeg stays within zero to 360 degrees`() {
        val b = GeoTools.bearingDeg(47.0, 8.0, 47.0, 8.0)
        assertTrue("bearing=$b", b >= 0.0 && b < 360.0)
    }
}
