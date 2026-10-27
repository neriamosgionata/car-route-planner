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

    /** latest navigation GPS fix (null when never received) */
    @Volatile
    var navFix: NavFix? = null

    /** re-plan status for the driving card */
    @Volatile
    var navReplanStatus: NavReplanStatus = NavReplanStatus.IDLE

    /** re-plan failure reason, set alongside FAILED */
    @Volatile
    var navReplanError: String? = null

    /** true while any re-plan (energy or deviation) is running */
    val replanInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    /** trip id bumped on every navigation start; stale re-plans never commit */
    @Volatile
    var navTripId: Long = 0L

    /** trip km at the last plan swap; projection indexes new plans from zero */
    @Volatile
    var planKmOffset: Double = 0.0

    /** SoC at the last plan swap; null means use the trip anchor */
    @Volatile
    var planAnchorSoc: Double? = null

    /** frame the projection indexes a swapped plan with, or null pre-swap */
    fun rebasePlanFrame(tripKm: Double, anchorSocPercent: Double) {
        planKmOffset = tripKm
        planAnchorSoc = anchorSocPercent
    }

    /** fresh trip: projection indexes the plan from zero again */
    fun clearPlanFrame() {
        planKmOffset = 0.0
        planAnchorSoc = null
    }
}

/** one navigation GPS fix as published by the tracker */
data class NavFix(
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val fixTimeMs: Long,
)

/** re-plan lifecycle state shown on the driving card */
enum class NavReplanStatus {
    IDLE,
    ACTIVE,
    FAILED,
}

/**
 * Re-plan failure text safe for the driving card and logcat: exception
 * messages embed the request URL, and OCM URLs carry `?key=...`. Stripping
 * the query keeps the user's API key off the screen.
 */
internal fun sanitizedReplanError(e: Throwable?): String? =
    e?.message?.substringBefore('?')?.take(80)
