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
    var vehicleId: String = "mg4-64"

    @Volatile
    var navigating: Boolean = false
}
