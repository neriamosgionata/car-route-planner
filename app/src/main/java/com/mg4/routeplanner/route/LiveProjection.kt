package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.Calibration
import com.mg4.routeplanner.data.ConsumptionModel
import com.mg4.routeplanner.data.VehicleProfile
import com.mg4.routeplanner.obd.ObdState

/**
 * Live OBD projection: rewrites the REMAINING part of a plan from real car
 * data (actual SoC drop + driven distance + live speed) instead of the static
 * prediction, and raises the next stop's charge target if the projected
 * arrival falls below the buffer ("charge longer", ABRP-style).
 *
 * Idempotent by design: it always derives predictions from the ORIGINAL plan
 * geometry (RoutePoint.soc is never rewritten) and from the current trip
 * anchor — repeated calls cannot compound or drift.
 */
object LiveProjection {

    /** recent-half of the trip weighted first: how much of the driven distance
     *  the factor window covers (with hard min/max bounds) */
    const val FACTOR_WINDOW_FRACTION = 0.3
    const val FACTOR_WINDOW_MIN_KM = 5.0
    const val FACTOR_WINDOW_MAX_KM = 25.0

    /** a window shorter than this is too noisy to trust */
    const val FACTOR_WINDOW_MIN_SPAN_KM = 5.0

    /**
     * The live consumption factor (actual vs plan-predicted SoC drop).
     *
     * Prefers a RECENT window (last min(25, 30% of the driven distance) km,
     * at least 5 km) so a cold pack at trip start or a motorway stint does not
     * bias the whole remaining leg; falls back to the trip-wide factor
     * (current trip anchor to now) when the window has too little data.
     * Result always clamped to 0.6..1.6. Null when there is not enough data.
     */
    fun liveFactor(
        plan: PlanResult,
        anchorSocPercent: Double,
        anchorKm: Double,
        distanceDrivenKm: Double,
        socPercent: Double?,
        history: List<ObdState.SocSample> = emptyList(),
        kmOffset: Double = 0.0,
    ): Double? {
        val soc = socPercent ?: return null
        if (soc <= 0.0 || distanceDrivenKm <= 0.0) return null
        // plan-frame kilometres: a swapped-in plan restarts cumulativeKm at
        // zero while the trip odometer keeps counting (see planKmOffset)
        val drivenKm = distanceDrivenKm - kmOffset
        val fromKm = anchorKm - kmOffset
        val planHistory = if (kmOffset == 0.0) {
            history
        } else {
            history.mapNotNull {
                val shifted = it.km - kmOffset
                if (shifted < 0.0) null else it.copy(km = shifted)
            }
        }
        val pts = plan.points
        if (pts.size < 2) return null
        var nowIdx = pts.indexOfLast { it.cumulativeKm <= drivenKm }
        if (nowIdx < 0) nowIdx = 0
        if (nowIdx >= pts.size - 1) return null

        fun factorFrom(fromKm: Double, fromSocPercent: Double): Double? {
            var fromIdx = pts.indexOfLast { it.cumulativeKm <= fromKm }
            if (fromIdx < 0) fromIdx = 0
            val actualDrop = (fromSocPercent - soc) / 100.0
            val predictedDrop = pts[fromIdx].soc - pts[nowIdx].soc
            if (actualDrop < 0.01 || predictedDrop < 0.01) return null
            return actualDrop / predictedDrop
        }

        val tripFactor = factorFrom(fromKm, anchorSocPercent)
        val drivenFromAnchor = (drivenKm - fromKm).coerceAtLeast(0.0)
        val windowKm = (drivenFromAnchor * FACTOR_WINDOW_FRACTION)
            .coerceIn(FACTOR_WINDOW_MIN_KM, FACTOR_WINDOW_MAX_KM)
        val windowStart = maxOf(drivenKm - windowKm, fromKm)
        val windowSample = planHistory.firstOrNull {
            it.km >= windowStart && drivenKm - it.km >= FACTOR_WINDOW_MIN_SPAN_KM
        }
        val windowFactor = windowSample?.let { factorFrom(it.km, it.socPercent) }
        return (windowFactor ?: tripFactor)?.coerceIn(0.6, 1.6)
    }

    /**
     * Projects the remaining route. Returns a copy of [plan] with only the
     * stops ahead of the current position, their arrival SoC / charge times
     * recomputed from the live factor, charge targets bumped where needed,
     * and durationMinutes = remaining time from NOW. Null when there is not
     * enough data to project.
     */
    fun project(
        plan: PlanResult,
        vehicle: VehicleProfile,
        calibration: Calibration,
        socPercent: Double?,
        anchorSocPercent: Double,
        anchorKm: Double,
        distanceDrivenKm: Double,
        liveAvgSpeedKmh: Double?,
        destBufferSoc: Double = 0.10,
        chargerArrivalSoc: Double = 0.15,
        maxChargeSoc: Double = 0.80,
        history: List<ObdState.SocSample> = emptyList(),
        packTempC: Double? = null,
        kmOffset: Double = 0.0,
    ): PlanResult? {
        val factor = liveFactor(
            plan, anchorSocPercent, anchorKm, distanceDrivenKm, socPercent, history, kmOffset,
        ) ?: return null
        val soc = socPercent ?: return null
        val drivenKm = (distanceDrivenKm - kmOffset).coerceAtLeast(0.0)
        val pts = plan.points
        var nowIdx = pts.indexOfLast { it.cumulativeKm <= drivenKm }
        if (nowIdx < 0) nowIdx = 0
        if (nowIdx >= pts.size - 1) return null
        val predictedNow = pts[nowIdx].soc

        fun predictedSocAt(km: Double): Double {
            var i = pts.indexOfLast { it.cumulativeKm <= km }
            if (i < 0) i = 0
            return pts[i].soc
        }

        fun arrivalAt(km: Double): Double =
            (soc / 100.0 + (predictedSocAt(km) - predictedNow) * factor).coerceIn(0.0, 1.0)

        val model = ConsumptionModel(vehicle, calibration)
        model.batteryTempOverrideC = packTempC
        val speed = (liveAvgSpeedKmh ?: plan.avgSpeedKmh).coerceAtLeast(30.0)
        val remainingStops = plan.stops.filter { it.distanceFromStartKm > drivenKm }
        if (remainingStops.isEmpty()) {
            // no stops ahead: just project the final arrival and ETA
            val projectedFinal = arrivalAt(plan.distanceKm)
            val driveMin = (plan.distanceKm - drivenKm) / speed * 60.0
            return plan.copy(
                arrivalSoc = projectedFinal,
                durationMinutes = driveMin,
                avgSpeedKmh = speed,
                stops = emptyList(),
            )
        }

        // the plan's actual charging settings, passed in by the caller —
        // reading them from global RouteState here made this untestable and
        // racy against a concurrent UI edit
        val destBuffer = destBufferSoc
        val chargerBuffer = chargerArrivalSoc
        val maxTarget = maxChargeSoc
        var projectedFinal = arrivalAt(plan.distanceKm)
        val projectedStops = mutableListOf<ChargingStop>()
        var offset = 0.0 // cumulative target bumps: raises every later arrival

        for (i in remainingStops.indices) {
            val stop = remainingStops[i]
            val isLast = i + 1 >= remainingStops.size
            val nextAnchorArrival = if (!isLast) {
                arrivalAt(remainingStops[i + 1].distanceFromStartKm) + offset
            } else {
                projectedFinal + offset
            }
            var target = stop.targetSoc
            // can't reach the next anchor with its minimum arrival SoC?
            // charge longer here (ABRP-style): next stop -> charger min,
            // final destination -> destination min
            val anchorBuffer = if (isLast) destBuffer else chargerBuffer
            if (nextAnchorArrival < anchorBuffer) {
                val need = (anchorBuffer - nextAnchorArrival).coerceAtMost(maxTarget - target)
                if (need > 0.01) {
                    target += need
                    offset += need
                }
            }
            val arrival = (arrivalAt(stop.distanceFromStartKm) + offset).coerceIn(0.0, 1.0)
            projectedStops += stop.copy(
                arrivalSoc = arrival,
                targetSoc = target,
                chargeKwh = (target - arrival).coerceAtLeast(0.0) * vehicle.batteryUsableKwh,
                // same convention as the planner: station power caps the curve
                // and the per-stop setup is inside chargeMinutes
                chargeMinutes = model.chargeTimeMinutes(arrival, target, stop.powerKw) +
                    vehicle.chargingSetupMinutes,
                // drive time from NOW (passed stops are dropped from the list)
                arrivalMinutes = (stop.distanceFromStartKm - distanceDrivenKm) / speed * 60.0,
            )
        }
        projectedFinal += offset

        val driveMin = (plan.distanceKm - distanceDrivenKm) / speed * 60.0
        val durationMinutes = driveMin + projectedStops.sumOf { it.chargeMinutes }
        return plan.copy(
            arrivalSoc = projectedFinal.coerceIn(0.0, 1.0),
            durationMinutes = durationMinutes,
            avgSpeedKmh = speed,
            stops = projectedStops,
        )
    }
}
