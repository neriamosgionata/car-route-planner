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

/**
 * Why a charger source ended up with (or without) candidates. The planner
 * turns the cache/OCM causes into an actionable failure message (R12);
 * [OK] keeps the reachability message.
 */
enum class ChargerSourcingOutcome {
    /** candidates were found (cache or live OCM) */
    OK,

    /** no cached rows and the live OCM call returned none either */
    CACHE_EMPTY,

    /** no cached rows and the live OCM call failed or was not configured */
    OCM_UNAVAILABLE,

    /** rows existed but none passed power/connector/radius qualification */
    NO_CANDIDATES,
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

    /**
     * Aggregate sourcing outcome of this instance's lookups; read by the
     * planner on failure. Defaults to [ChargerSourcingOutcome.OK] so legacy
     * finders and fakes stay valid without changes.
     */
    val sourcingOutcome: ChargerSourcingOutcome get() = ChargerSourcingOutcome.OK
}

/**
 * Read-side local charger lookup (KTD1). The Room-backed implementation lives
 * in `data/ChargerSourcing.kt`; JVM tests fake it. Implementations must keep
 * every query bounded (bbox + limit) and must never write coverage records.
 */
interface LocalChargerLookup {
    suspend fun findNear(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): List<OcmClient.Charger>
}
