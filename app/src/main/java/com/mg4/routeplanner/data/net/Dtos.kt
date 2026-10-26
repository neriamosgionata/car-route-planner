package com.mg4.routeplanner.data.net

import kotlinx.serialization.Serializable

@Serializable
data class OsrmResponse(
    val code: String,
    val message: String? = null,
    val routes: List<OsrmRoute> = emptyList(),
    val waypoints: List<OsrmWaypoint> = emptyList(),
)

@Serializable
data class OsrmWaypoint(
    val location: List<Double> = emptyList(),
)

@Serializable
data class OsrmRoute(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val geometry: String = "",
    val legs: List<OsrmLeg> = emptyList(),
)

@Serializable
data class OsrmLeg(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val steps: List<OsrmStep> = emptyList(),
)

@Serializable
data class OsrmStep(
    val distance: Double = 0.0,
    val duration: Double = 0.0,
    val geometry: String = "",
    val maneuver: OsrmManeuver? = null,
    val name: String = "",
)

@Serializable
data class OsrmManeuver(
    val type: String? = null,
    val modifier: String? = null,
    val location: List<Double> = emptyList(),
)

/** OSRM `table` response; rows = sources, columns = destinations, null = unreachable. */
@Serializable
data class OsrmTableResponse(
    val code: String,
    val message: String? = null,
    val durations: List<List<Double?>> = emptyList(),
    val distances: List<List<Double?>> = emptyList(),
)

/** Gateway capability response: which profiles it serves and their exclusions. */
@Serializable
data class OsrmProfilesResponse(
    val profiles: Map<String, OsrmProfileInfo> = emptyMap(),
)

@Serializable
data class OsrmProfileInfo(
    val exclude: List<String> = emptyList(),
)

@Serializable
data class ElevationResponse(
    val elevation: List<Double> = emptyList(),
    val error: Boolean = false,
    val reason: String? = null,
)

@Serializable
data class WeatherResponse(
    val current: WeatherCurrent? = null,
)

@Serializable
data class WeatherCurrent(
    val temperature_2m: Double? = null,
    val wind_speed_10m: Double? = null,
    /** meteorological convention: degrees the wind blows FROM (0 = north) */
    val wind_direction_10m: Double? = null,
)

@Serializable
data class OcmPoi(
    val ID: Long = 0,
    val AddressInfo: OcmAddress? = null,
    val Connections: List<OcmConnection> = emptyList(),
)

@Serializable
data class OcmAddress(
    val Title: String = "",
    val Latitude: Double = 0.0,
    val Longitude: Double = 0.0,
)

@Serializable
data class OcmConnection(
    val ConnectionType: OcmConnectionType? = null,
    val PowerKW: Double? = null,
    val StatusType: OcmStatus? = null,
)

@Serializable
data class OcmConnectionType(
    val Title: String = "",
)

@Serializable
data class OcmStatus(
    val IsOperational: Boolean? = null,
)
