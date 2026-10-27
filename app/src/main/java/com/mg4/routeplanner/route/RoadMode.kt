package com.mg4.routeplanner.route

/**
 * Road-type routing mode (R5–R8).
 *
 * [profile] is the OSRM profile path segment the gateway routes on; [exclude]
 * is the request-time OSRM exclusion. Labels and persisted keys live in the UI
 * and `RoadModeStore`, not here.
 */
enum class RoadMode(val profile: String, val exclude: String? = null) {
    BOTH("car"),
    HIGHWAY("highway"),
    NORMAL("car", "motorway"),
}
