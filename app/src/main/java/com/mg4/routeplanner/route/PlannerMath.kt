package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.GeoTools

/**
 * Pure, deterministic planner math extracted from [RoutePlanner] so it is
 * reachable from JVM tests (the planner itself needs network collaborators).
 * Behavior is unchanged; the planner calls these directly.
 */

/** one decimated route sample with its elevation */
internal data class LegSample(val lat: Double, val lon: Double, val elev: Double)

/**
 * SoC-independent leg data. Simulating a leg costs network calls
 * (elevation); caching by geometry turns repeated evaluation
 * (per charger x charge target) into arithmetic.
 */
internal data class LegProfile(
    val samples: List<LegSample>,
    val energyAt: DoubleArray,
    val gainAt: DoubleArray,
    val lossAt: DoubleArray,
    val cumKmAt: DoubleArray,
    val avgSpeedKmh: Double,
)

internal data class SimResult(
    val profile: LegProfile,
    val socAt: DoubleArray,
    val arrivalSoc: Double,
    val lowSoc: Double,
    val lowIndex: Int,
)

/** appends a leg's samples to the plan geometry, skipping a duplicated joint point */
internal fun appendSamples(
    target: MutableList<RoutePoint>,
    samples: List<LegSample>,
    socAt: DoubleArray,
    cumKmAt: DoubleArray,
    offsetKm: Double,
): Int {
    var appended = 0
    for (i in samples.indices) {
        if (i == 0 && target.isNotEmpty()) {
            val last = target.last()
            if (kotlin.math.abs(last.latitude - samples[i].lat) < 1e-7 &&
                kotlin.math.abs(last.longitude - samples[i].lon) < 1e-7
            ) continue
        }
        target.add(
            RoutePoint(
                latitude = samples[i].lat,
                longitude = samples[i].lon,
                elevationM = samples[i].elev,
                cumulativeKm = offsetKm + cumKmAt[i],
                soc = socAt[i],
            )
        )
        appended++
    }
    return appended
}

internal fun truncate(list: MutableList<RoutePoint>, newSize: Int) {
    if (list.size > newSize) list.subList(newSize, list.size).clear()
}

/** backtracking: charge LONGER at the same stop (+10% steps up to the cap) */
internal fun nextTargetAbove(current: Double, maxCharge: Double): Double? {
    if (current >= maxCharge - 0.001) return null
    val next = current + 0.10
    return if (next <= maxCharge + 0.001) next else maxCharge
}

/** pure SoC math over a cached profile */
internal fun simulateProfile(
    profile: LegProfile,
    startSoc: Double,
    usableKwh: Double,
    thresholdSoc: Double,
): SimResult {
    val n = profile.samples.size
    val socAt = DoubleArray(n)
    var lowSoc = startSoc
    var lowIndex = 0
    socAt[0] = startSoc
    for (i in 1 until n) {
        val soc = startSoc - profile.energyAt[i] / usableKwh
        socAt[i] = soc
        if (soc < lowSoc) {
            lowSoc = soc
            lowIndex = i
        }
    }
    // diversion point: FIRST sample at/below the charge threshold, so we
    // still have range to reach a charger. Fall back to the lowest point.
    val thresholdIndex = (0 until n).firstOrNull { socAt[it] <= thresholdSoc } ?: lowIndex
    return SimResult(
        profile = profile,
        socAt = socAt,
        arrivalSoc = socAt.last(),
        lowSoc = lowSoc,
        lowIndex = thresholdIndex,
    )
}

internal fun decimate(coords: List<Pair<Double, Double>>, stepMeters: Double): List<Pair<Double, Double>> {
    val out = mutableListOf(coords.first())
    var last = coords.first()
    var acc = 0.0
    for (i in 1 until coords.size) {
        val c = coords[i]
        acc += GeoTools.distanceKm(last.first, last.second, c.first, c.second) * 1000.0
        if (acc >= stepMeters) {
            out.add(c)
            last = c
            acc = 0.0
        }
    }
    if (out.last() != coords.last()) out.add(coords.last())
    return out
}

internal fun encodePolyline(coords: List<Pair<Double, Double>>, precision: Int = 6): String {
    val factor = if (precision == 6) 1e6 else 1e5
    val sb = StringBuilder()
    var prevLat = 0L
    var prevLon = 0L
    for ((lat, lon) in coords) {
        val lat5 = (lat * factor).toLong()
        val lon5 = (lon * factor).toLong()
        sb.append(encodeValue(lat5 - prevLat))
        sb.append(encodeValue(lon5 - prevLon))
        prevLat = lat5
        prevLon = lon5
    }
    return sb.toString()
}

internal fun encodeValue(v: Long): String {
    var value = if (v < 0) (v shl 1).inv() else v shl 1
    val sb = StringBuilder()
    while (value >= 0x20) {
        val b = ((value and 0x1f) + 0x20 + 63).toInt()
        sb.append(b.toChar())
        value = value shr 5
    }
    sb.append((value + 63).toInt().toChar())
    return sb.toString()
}
