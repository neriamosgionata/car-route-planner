package com.mg4.routeplanner

import com.mg4.routeplanner.route.PlanResult

/**
 * Process-wide shared state between the phone UI and the Android Auto service
 * (both run in the same process).
 */
object RouteState {
    @Volatile
    var plan: PlanResult? = null

    @Volatile
    var vehicleId: String = "mg4-xpower"

    @Volatile
    var navigating: Boolean = false

    /** charging settings of the active plan (used by background re-plans) */
    @Volatile
    var maxChargeSoc: Double = 0.80

    @Volatile
    var arrivalBufferSoc: Double = 0.10
}
