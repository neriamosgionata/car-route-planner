package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.CalibrationStore
import com.mg4.routeplanner.data.ConsumptionModel
import com.mg4.routeplanner.data.VehicleProfile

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

    /**
     * The live consumption factor (actual vs plan-predicted SoC drop) since
     * the trip anchor, or null when there is not enough data yet.
     */
    fun liveFactor(
        plan: PlanResult,
        anchorSocPercent: Double,
        anchorKm: Double,
        distanceDrivenKm: Double,
        socPercent: Double?,
    ): Double? {
        val soc = socPercent ?: return null
        if (soc <= 0.0 || distanceDrivenKm <= 0.0) return null
        val pts = plan.points
        if (pts.size < 2) return null
        var nowIdx = pts.indexOfLast { it.cumulativeKm <= distanceDrivenKm }
        if (nowIdx < 0) nowIdx = 0
        if (nowIdx >= pts.size - 1) return null
        var anchorIdx = pts.indexOfLast { it.cumulativeKm <= anchorKm }
        if (anchorIdx < 0) anchorIdx = 0
        val actualDrop = (anchorSocPercent - soc) / 100.0
        val predictedDrop = pts[anchorIdx].soc - pts[nowIdx].soc
        if (actualDrop < 0.01 || predictedDrop < 0.01) return null // too early / no measurable drop
        return (actualDrop / predictedDrop).coerceIn(0.6, 1.6)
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
        calibration: CalibrationStore,
        socPercent: Double?,
        anchorSocPercent: Double,
        anchorKm: Double,
        distanceDrivenKm: Double,
        liveAvgSpeedKmh: Double?,
    ): PlanResult? {
        val factor = liveFactor(plan, anchorSocPercent, anchorKm, distanceDrivenKm, socPercent) ?: return null
        val soc = socPercent ?: return null
        val pts = plan.points
        var nowIdx = pts.indexOfLast { it.cumulativeKm <= distanceDrivenKm }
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
        val speed = (liveAvgSpeedKmh ?: plan.avgSpeedKmh).coerceAtLeast(30.0)
        val remainingStops = plan.stops.filter { it.distanceFromStartKm > distanceDrivenKm }
        if (remainingStops.isEmpty()) {
            // no stops ahead: just project the final arrival and ETA
            val projectedFinal = arrivalAt(plan.distanceKm)
            val driveMin = (plan.distanceKm - distanceDrivenKm) / speed * 60.0
            return plan.copy(
                arrivalSoc = projectedFinal,
                durationMinutes = driveMin,
                avgSpeedKmh = speed,
                stops = emptyList(),
            )
        }

        // the plan's actual charging settings (what the user set in the UI)
        val destBuffer = com.mg4.routeplanner.RouteState.arrivalBufferSoc
        val chargerBuffer = com.mg4.routeplanner.RouteState.chargerArrivalSoc
        val maxTarget = com.mg4.routeplanner.RouteState.maxChargeSoc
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
                chargeMinutes = model.chargeTimeMinutes(arrival, target),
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
