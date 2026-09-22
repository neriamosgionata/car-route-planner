package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.GeoTools
import kotlin.math.abs

/**
 * Pure, deterministic planner math extracted from [RoutePlanner] so it is
 * reachable from JVM tests (the planner itself needs network collaborators).
 * Behavior is unchanged; the planner calls these directly.
 */

/** DEM sampling-noise floor (metres): sub-threshold reversals are not gain/loss */
private const val ELEVATION_HYSTERESIS_M = 2.0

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

/** one OSRM step's ground length and duration — the per-segment speed source (R6) */
internal data class StepSpan(val distanceKm: Double, val durationSec: Double)

/** interval speed floor, km/h (KTD5); also the fallback for a degenerate step */
internal const val SEGMENT_SPEED_FLOOR_KMH = 20.0

/** steps sum to the route distance within this fraction, else the leg falls back */
private const val STEP_DISTANCE_TOLERANCE = 0.25

/**
 * Maps OSRM step speeds onto the intervals between consecutive decimated route
 * samples (KTD5/R6). Returns one speed per interval: index `i` is the speed of
 * `samples[i-1] -> samples[i]` (index 0 mirrors the first interval; energy
 * accumulation iterates from 1). An interval's speed is length-weighted over
 * the step spans it covers (`distance / total time`), so a sample interval
 * straddling a step boundary gets the blended speed.
 *
 * Safeguards:
 *  - a step with a non-positive duration or distance, or a non-finite speed,
 *    contributes [floorKmh] instead of dividing by zero;
 *  - every mapped interval speed is clamped up to [floorKmh];
 *  - steps are used only when their summed distance matches the route distance
 *    within [STEP_DISTANCE_TOLERANCE] (25 %); absent, empty or inconsistent
 *    steps return the route-average [fallbackSpeedKmh] for every interval —
 *    exactly the pre-step behavior. The fallback is returned as-is (not
 *    floored), so routes slower than the floor keep their historical energy.
 */
internal fun segmentSpeeds(
    samples: List<Pair<Double, Double>>,
    steps: List<StepSpan>,
    routeDistanceKm: Double,
    fallbackSpeedKmh: Double,
    floorKmh: Double = SEGMENT_SPEED_FLOOR_KMH,
): DoubleArray {
    val n = samples.size
    if (n < 2) return DoubleArray(n) { fallbackSpeedKmh }
    val stepsKm = steps.sumOf { it.distanceKm.coerceAtLeast(0.0) }
    val stepsMatch = steps.isNotEmpty() && routeDistanceKm > 0.0 &&
        abs(stepsKm - routeDistanceKm) / routeDistanceKm <= STEP_DISTANCE_TOLERANCE
    if (!stepsMatch) return DoubleArray(n) { fallbackSpeedKmh }

    // step boundaries along the route and each step's mapped speed
    val stepEndKm = DoubleArray(steps.size)
    val stepSpeedKmh = DoubleArray(steps.size)
    var acc = 0.0
    for (i in steps.indices) {
        val km = steps[i].distanceKm.coerceAtLeast(0.0)
        acc += km
        stepEndKm[i] = acc
        val mapped = if (km > 0.0 && steps[i].durationSec > 0.0) {
            km / (steps[i].durationSec / 3600.0)
        } else {
            floorKmh
        }
        stepSpeedKmh[i] = if (mapped.isFinite()) maxOf(mapped, floorKmh) else floorKmh
    }

    val out = DoubleArray(n)
    // The step spans are ROAD distances while the samples carry great-circle
    // gaps; rescale the cumulative sample distance to the route's road distance
    // so the cursor advances in the same space as the spans (a sinuous route
    // otherwise lags behind its real position and mis-assigns later speeds).
    val gcKm = DoubleArray(n)
    for (i in 1 until n) {
        gcKm[i] = gcKm[i - 1] + GeoTools.distanceKm(
            samples[i - 1].first, samples[i - 1].second,
            samples[i].first, samples[i].second,
        )
    }
    val gcTotal = gcKm[n - 1]
    val scale = if (gcTotal > 0.0) routeDistanceKm / gcTotal else 1.0
    var stepIdx = 0
    for (i in 1 until n) {
        val intervalKm = gcKm[i] - gcKm[i - 1]
        if (intervalKm <= 0.0) {
            out[i] = fallbackSpeedKmh
            continue
        }
        // walk the step spans this interval covers, accumulating hours
        var posKm = gcKm[i - 1] * scale
        val intervalEndKm = gcKm[i] * scale
        val intervalRoadKm = intervalEndKm - posKm
        var hours = 0.0
        while (posKm < intervalEndKm - 1e-12) {
            while (stepIdx < steps.size - 1 && posKm >= stepEndKm[stepIdx] - 1e-9) stepIdx++
            val stepRemainingKm = (stepEndKm[stepIdx] - posKm).coerceAtLeast(0.0)
            val chunkKm = if (stepRemainingKm > 1e-9) minOf(intervalEndKm - posKm, stepRemainingKm)
            else intervalEndKm - posKm
            hours += chunkKm / stepSpeedKmh[stepIdx]
            posKm += chunkKm
        }
        // road-distance / time keeps the interval speed exact when the scaled
        // span crosses a step boundary by a rounding-scale amount
        out[i] = maxOf(floorKmh, intervalRoadKm / hours)
    }
    out[0] = out[1]
    return out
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

/**
 * Smooths a sampled elevation profile before gain/loss accumulation.
 *
 * DEM samples are a surface model (canopy, buildings), so raw consecutive
 * differences fabricate climb and regen. Three passes:
 *  1. 3-point median removes single-sample spikes;
 *  2. 3-point moving average removes remaining high-frequency jitter
 *     (edges pass through — a partial window would bias the endpoints and
 *     shave real gain off a ramp);
 *  3. hysteresis follows continued movement in the current direction (however
 *     small each step) and suppresses reversals smaller than the noise floor;
 *     opposite movement accumulates against the confirmed value until it
 *     exceeds [ELEVATION_HYSTERESIS_M], then the reversal is accepted whole.
 *
 * Inputs shorter than the filter window pass through unchanged. Pinned by
 * RoutePlannerMathTest (monotone ramp gain, noisy-flat phantom gain/loss).
 */
internal fun filterElevations(raw: List<Double>): List<Double> {
    if (raw.size < 3) return raw.toList()
    val n = raw.size

    val median = DoubleArray(n)
    for (i in 0 until n) {
        val a = raw[maxOf(0, i - 1)]
        val b = raw[i]
        val c = raw[minOf(n - 1, i + 1)]
        median[i] = maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }

    val smooth = DoubleArray(n)
    smooth[0] = median[0]
    smooth[n - 1] = median[n - 1]
    for (i in 1 until n - 1) {
        smooth[i] = (median[i - 1] + median[i] + median[i + 1]) / 3.0
    }

    val out = DoubleArray(n)
    out[0] = smooth[0]
    var confirmed = smooth[0]
    var trend = 0
    for (i in 1 until n) {
        val delta = smooth[i] - confirmed
        val accept = when {
            trend == 0 -> abs(delta) >= ELEVATION_HYSTERESIS_M
            trend > 0 -> delta >= 0.0 || delta <= -ELEVATION_HYSTERESIS_M
            else -> delta <= 0.0 || delta >= ELEVATION_HYSTERESIS_M
        }
        if (accept) {
            confirmed = smooth[i]
            if (delta > 0.0) trend = 1 else if (delta < 0.0) trend = -1
        }
        out[i] = confirmed
    }
    return out.toList()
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
