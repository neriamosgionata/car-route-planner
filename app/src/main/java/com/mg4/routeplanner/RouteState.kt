package com.mg4.routeplanner

import com.mg4.routeplanner.route.PlanResult
import com.mg4.routeplanner.route.RoadMode

/**
 * Process-wide shared state between the phone UI and the Android Auto service
 * (both run in the same process).
 */
object RouteState {
    /** Production defaults, single-sourced so tests can pin behavior without restating literals. */
    const val DEFAULT_VEHICLE_ID: String = "mg4-xpower"
    const val DEFAULT_MAX_CHARGE_SOC: Double = 0.80
    const val DEFAULT_ARRIVAL_BUFFER_SOC: Double = 0.10
    const val DEFAULT_CHARGER_ARRIVAL_SOC: Double = 0.10

    @Volatile
    var plan: PlanResult? = null

    @Volatile
    var vehicleId: String = DEFAULT_VEHICLE_ID

    @Volatile
    var navigating: Boolean = false

    /** charging settings of the active plan (used by background re-plans) */
    @Volatile
    var maxChargeSoc: Double = DEFAULT_MAX_CHARGE_SOC

    @Volatile
    var arrivalBufferSoc: Double = DEFAULT_ARRIVAL_BUFFER_SOC

    /** min SoC the car should arrive at a charging stop with */
    @Volatile
    var chargerArrivalSoc: Double = DEFAULT_CHARGER_ARRIVAL_SOC

    /** selected road mode (Both/Highway/Normal); read by plans and re-plans */
    @Volatile
    var roadMode: RoadMode = RoadMode.BOTH

    /** latest navigation GPS fix (NaN when never received) */
    @Volatile
    var navLat: Double = Double.NaN

    @Volatile
    var navLon: Double = Double.NaN

    /** fix accuracy in meters, as reported by the provider */
    @Volatile
    var navAccuracyM: Float = Float.MAX_VALUE

    /** fix wall-clock time in ms; staleness is judged against this */
    @Volatile
    var navFixTimeMs: Long = 0L

    /** re-plan status for the driving card: idle, active, failed-<reason> */
    @Volatile
    var navReplanStatus: String = "idle"

    /** true while any re-plan (energy or deviation) is running */
    @Volatile
    var replanInFlight: Boolean = false

    /** trip km at the last plan swap; projection indexes new plans from zero */
    @Volatile
    var planKmOffset: Double = 0.0

    /** SoC at the last plan swap; null means use the trip anchor */
    @Volatile
    var planAnchorSoc: Double? = null
}
