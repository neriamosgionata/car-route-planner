package com.mg4.routeplanner.ui

import com.mg4.routeplanner.route.PlanResult

/**
 * Pure map math extracted from the Compose map screen so it is reachable from
 * JVM tests. No Android or MapLibre types here; the caller converts the
 * results into camera positions.
 */

/** satnav car position + heading on the planned route */
data class CarPosition(val latitude: Double, val longitude: Double, val bearing: Double)

/** camera parameters the caller applies to the map */
internal data class FitCamera(val latitude: Double, val longitude: Double, val zoom: Double)

/** cluster cell size in km for a zoom: finer cells as you zoom in */
internal fun clusterCellKm(zoom: Double): Double = when {
    zoom < 5 -> 200.0
    zoom < 6 -> 130.0
    zoom < 7 -> 85.0
    zoom < 8 -> 55.0
    zoom < 9 -> 34.0
    zoom < 10 -> 20.0
    zoom < 11 -> 12.0
    zoom < 12 -> 7.0
    zoom < 13 -> 4.0
    else -> 2.2
}

internal fun clusterLabel(n: Int): String = when {
    n >= 100000 -> "%.0fM".format(n / 1_000_000.0)
    n >= 1000 -> "%.1fk".format(n / 1000.0)
    else -> "$n"
}

/**
 * Car position on the route at driven km: binary search the route points by
 * cumulativeKm, interpolate, bearing from the segment heading.
 */
internal fun carPositionAtKm(plan: PlanResult, km: Double): CarPosition? {
    val pts = plan.points
    if (pts.size < 2) return null
    val d = km.coerceIn(0.0, pts.last().cumulativeKm)
    var lo = 0
    var hi = pts.size - 1
    while (lo + 1 < hi) {
        val mid = (lo + hi) / 2
        if (pts[mid].cumulativeKm <= d) lo = mid else hi = mid
    }
    val a = pts[lo]
    val b = pts[hi]
    val segKm = (b.cumulativeKm - a.cumulativeKm).coerceAtLeast(1e-9)
    val t = ((d - a.cumulativeKm) / segKm).coerceIn(0.0, 1.0)
    // zero-length segment (duplicate points): pick the next distinct one for the heading
    var bi = hi
    while (bi < pts.size - 1 && pts[bi].latitude == pts[bi - 1].latitude && pts[bi].longitude == pts[bi - 1].longitude) {
        bi++
    }
    return CarPosition(
        latitude = a.latitude + (b.latitude - a.latitude) * t,
        longitude = a.longitude + (b.longitude - a.longitude) * t,
        bearing = bearingDeg(pts[bi - 1].latitude, pts[bi - 1].longitude, pts[bi].latitude, pts[bi].longitude),
    )
}

internal fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLon = Math.toRadians(lon2 - lon1)
    val y = Math.sin(dLon) * Math.cos(Math.toRadians(lat2))
    val x = Math.cos(Math.toRadians(lat1)) * Math.sin(Math.toRadians(lat2)) -
        Math.sin(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.cos(dLon)
    return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0
}

/** web-mercator y for a latitude in degrees */
internal fun mercY(latDeg: Double): Double =    Math.log(Math.tan(Math.PI / 4.0 + Math.toRadians(latDeg) / 2.0))

/** inverse of [mercY] */
internal fun invMercY(merc: Double): Double =
    Math.toDegrees(2.0 * Math.atan(Math.exp(merc)) - Math.PI / 2.0)

/**
 * Camera that fits the given (lat, lon) points into the VISIBLE band — between
 * the bottom of the top UI ([topUiPx]) and the top of the sheet ([sheetTopPx]),
 * with a pixel margin for the pin graphics. Everything is in MAP-VIEW-LOCAL
 * coordinates (the band values come from the scaffold layout, which shares its
 * origin with the map view; the camera target renders at `mapHeightPx / 2`).
 *
 * [density] is the display pixel ratio: MapLibre renders the world at
 * `512 * 2^zoom` LOGICAL px scaled by the ratio, while the band sizes are
 * device px. Omitting the factor made every fit log2(density) zoom units too
 * zoomed in (2.8x on the A34), so the trail overflowed the band and the pins
 * went off-screen.
 */
internal fun computeFitCamera(
    density: Double,
    topUiPx: Int,
    sheetTopPx: Int,
    mapWidthPx: Int,
    mapHeightPx: Int,
    pts: List<Pair<Double, Double>>,
): FitCamera? {
    if (pts.size < 2) return null
    var minLat = Double.MAX_VALUE
    var maxLat = -Double.MAX_VALUE
    var minLon = Double.MAX_VALUE
    var maxLon = -Double.MAX_VALUE
    for ((lat, lon) in pts) {
        if (lat < minLat) minLat = lat
        if (lat > maxLat) maxLat = lat
        if (lon < minLon) minLon = lon
        if (lon > maxLon) maxLon = lon
    }
    val d = density.toFloat()
    // margin on every side: room for the start/dest pin graphics + breathing
    // room. Proportional to the visible band (12%) so it scales with screen
    // size, clamped to a sane pixel range.
    val visibleH = (sheetTopPx - topUiPx).toFloat().coerceAtLeast(240f)
    val marginPx = (0.12f * visibleH).coerceIn(28f * d, 96f * d)
    val bandTop = topUiPx + marginPx
    val bandBottom = (sheetTopPx - marginPx)
        .coerceAtMost(mapHeightPx - marginPx)
    val bandH = (bandBottom - bandTop).coerceAtLeast(120f)
    val bandW = (mapWidthPx - 2f * marginPx).coerceAtLeast(120f)
    // zoom so the bbox fits the band: mercator for the vertical span (the
    // linear px/° formula overflows by 1/cos(φ) at high latitudes), linear
    // in longitude for the horizontal
    val mercSpan = (mercY(maxLat) - mercY(minLat)).coerceAtLeast(1e-6)
    val lonSpan = (maxLon - minLon).coerceAtLeast(1e-6)
    val zoomV = Math.log(bandH * 2.0 * Math.PI / (512.0 * density * mercSpan)) / Math.log(2.0)
    val zoomH = Math.log(bandW * 360.0 / (512.0 * density * lonSpan)) / Math.log(2.0)
    val zoom = minOf(zoomV, zoomH, 15.0).coerceAtLeast(2.5)
    // center the bbox in the band: the camera target renders at the map view's
    // center, so shift it by the mercator equivalent of (bandCenter - mapCenter)
    val worldSize = 512.0 * Math.pow(2.0, zoom) * density
    val bboxCenterLat = (minLat + maxLat) / 2.0
    val bandCenterY = (bandTop + bandBottom) / 2.0
    val mapCenterY = mapHeightPx / 2.0
    val targetMerc = mercY(bboxCenterLat) + (bandCenterY - mapCenterY) * 2.0 * Math.PI / worldSize
    return FitCamera(
        latitude = invMercY(targetMerc),
        longitude = (minLon + maxLon) / 2.0,
        zoom = zoom,
    )
}

/** off-route distance in meters that starts the sustained-deviation counter */
internal const val DEVIATION_THRESHOLD_M = 200.0

/** consecutive over-threshold fixes while moving that fire the trigger */
internal const val DEVIATION_CONSECUTIVE_FIXES = 3

/**
 * Perpendicular distance in meters from a fix to the nearest route segment,
 * or null when the route has fewer than two points. Equirectangular
 * projection per segment: exact enough at road-trip scales, cheap enough to
 * run on every GPS fix.
 */
internal fun distanceToRouteMeters(
    points: List<com.mg4.routeplanner.route.RoutePoint>,
    lat: Double,
    lon: Double,
): Double? {
    if (points.size < 2) return null
    val kx = Math.cos(Math.toRadians(lat)) * 111_320.0
    val ky = 110_540.0
    var best = Double.MAX_VALUE
    for (i in 0 until points.size - 1) {
        val ax = points[i].longitude * kx
        val ay = points[i].latitude * ky
        val bx = points[i + 1].longitude * kx
        val by = points[i + 1].latitude * ky
        val px = lon * kx
        val py = lat * ky
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        // zero-length segment (duplicate points): measure to the point itself
        val t = if (len2 < 1e-9) 0.0 else ((px - ax) * dx + (py - ay) * dy) / len2
        val cx = ax + dx * t.coerceIn(0.0, 1.0)
        val cy = ay + dy * t.coerceIn(0.0, 1.0)
        val d = Math.hypot(px - cx, py - cy)
        if (d < best) best = d
    }
    return best
}

/**
 * Sustained-deviation trigger: fires once after [DEVIATION_CONSECUTIVE_FIXES]
 * consecutive over-threshold fixes while moving, then stays quiet until
 * [reset]. Any return inside the corridor or standstill restarts the count,
 * so brief pull-offs and parking never fire it.
 */
internal class DeviationTrigger(
    private val thresholdM: Double = DEVIATION_THRESHOLD_M,
    private val requiredConsecutive: Int = DEVIATION_CONSECUTIVE_FIXES,
) {
    private var count = 0
    private var fired = false

    fun update(offRoute: Boolean, moving: Boolean): Boolean {
        if (!offRoute || !moving) {
            count = 0
            return false
        }
        count++
        if (count >= requiredConsecutive && !fired) {
            fired = true
            return true
        }
        return false
    }

    fun reset() {
        count = 0
        fired = false
    }
}

/**
 * Nearest point on the route to a fix, or null when the route has fewer than
 * two points. The arrow renders this inside the corridor; raw GPS outside it.
 */
internal fun nearestRoutePoint(
    points: List<com.mg4.routeplanner.route.RoutePoint>,
    lat: Double,
    lon: Double,
): Pair<Double, Double>? {
    if (points.size < 2) return null
    val kx = Math.cos(Math.toRadians(lat)) * 111_320.0
    val ky = 110_540.0
    var best: Pair<Double, Double>? = null
    var bestD = Double.MAX_VALUE
    for (i in 0 until points.size - 1) {
        val ax = points[i].longitude * kx
        val ay = points[i].latitude * ky
        val bx = points[i + 1].longitude * kx
        val by = points[i + 1].latitude * ky
        val px = lon * kx
        val py = lat * ky
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 < 1e-9) 0.0 else ((px - ax) * dx + (py - ay) * dy) / len2
        val tc = t.coerceIn(0.0, 1.0)
        val cx = ax + dx * tc
        val cy = ay + dy * tc
        val d = Math.hypot(px - cx, py - cy)
        if (d < bestD) {
            bestD = d
            best = Pair(cy / ky, cx / kx)
        }
    }
    return best
}

/** fixes worse than this are never treated as live */
internal const val GPS_MAX_ACCURACY_M = 50f

/** render snapped to the corridor inside this distance; raw GPS beyond it */
internal const val GPS_SNAP_M = 50.0

/**
 * Plan-predicted SoC at the route point nearest a fix, or null when the route
 * has no points. Seeds a GPS re-plan's start SoC when no live OBD reading
 * exists: it assumes the replaced plan was right so far.
 */
internal fun predictedSocAt(
    points: List<com.mg4.routeplanner.route.RoutePoint>,
    lat: Double,
    lon: Double,
): Double? {
    if (points.isEmpty()) return null
    val kx = Math.cos(Math.toRadians(lat)) * 111_320.0
    val ky = 110_540.0
    var best: com.mg4.routeplanner.route.RoutePoint? = null
    var bestD = Double.MAX_VALUE
    for (p in points) {
        val d = Math.hypot((p.longitude - lon) * kx, (p.latitude - lat) * ky)
        if (d < bestD) {
            bestD = d
            best = p
        }
    }
    return best?.soc
}
