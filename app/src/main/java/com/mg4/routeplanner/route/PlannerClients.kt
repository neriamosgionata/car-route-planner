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
    suspend fun route(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        mode: RoadMode = RoadMode.BOTH,
    ): OsrmRoute
}

/**
 * OSRM `table` result (KTD2): rows = sources, columns = destinations; a null
 * cell means the pair is unreachable. Durations are seconds, distances meters.
 */
data class OsrmMatrix(
    val durationsSec: List<List<Double?>>,
    val distancesM: List<List<Double?>>,
)

/**
 * Read-side OSRM matrix collaborator, implemented by the concrete OSRM client
 * and faked in tests. One call returns real distances/durations for every
 * source→destination pair, replacing per-candidate route calls for ranking.
 */
interface MatrixFetcher {
    suspend fun table(
        sources: List<Pair<Double, Double>>,
        destinations: List<Pair<Double, Double>>,
        mode: RoadMode = RoadMode.BOTH,
    ): OsrmMatrix

    companion object {
        /** OSRM rejects table requests over 100 coordinates (101 → TooBig). */
        const val MAX_COORDINATES = 100
    }
}

/**
 * Which road modes the configured backend can serve (R11). Production reads
 * the gateway's `/profiles`; fakes default to serving everything.
 */
interface RoadModeSupport {
    suspend fun supportedModes(): Set<RoadMode>

    companion object {
        val ALL: Set<RoadMode> = RoadMode.entries.toSet()
    }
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

    /**
     * Live OCM calls this instance spent; read by the planner's timing summary
     * so a warm-cache plan is observable. Defaults to zero for fakes.
     */
    val remoteCalls: Int get() = 0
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
