package com.mg4.routeplanner.route

import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.data.net.OsrmRoute
import com.mg4.routeplanner.data.net.WeatherResponse

/**
 * Read-side collaborator interfaces for [RoutePlanner], implemented by the
 * concrete network clients and faked in tests (mirrors the `Calibration`
 * precedent). Defaults live on the interfaces so call sites keep working.
 */

interface RouteFetcher {
    suspend fun route(startLat: Double, startLon: Double, endLat: Double, endLon: Double): OsrmRoute
}

interface ElevationFetcher {
    suspend fun elevations(points: List<Pair<Double, Double>>): List<Double>
}

interface WeatherFetcher {
    suspend fun current(lat: Double, lon: Double): WeatherResponse
}

interface ChargerFinder {
    suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double = 50.0,
        limit: Int = 100,
        fastOnly: Boolean = true,
    ): OcmClient.NearbyResult
}
