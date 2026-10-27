package com.mg4.routeplanner

import com.mg4.routeplanner.data.Calibration
import com.mg4.routeplanner.data.GeoTools
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.data.net.OsrmRoute
import com.mg4.routeplanner.data.net.OsrmRoutingException
import com.mg4.routeplanner.data.net.WeatherResponse
import com.mg4.routeplanner.obd.ObdState
import com.mg4.routeplanner.route.ChargingStop
import com.mg4.routeplanner.route.ChargerFinder
import com.mg4.routeplanner.route.ElevationFetcher
import com.mg4.routeplanner.route.LocalChargerLookup
import com.mg4.routeplanner.route.MatrixFetcher
import com.mg4.routeplanner.route.OsrmMatrix
import com.mg4.routeplanner.route.PlanResult
import com.mg4.routeplanner.route.RouteFetcher
import com.mg4.routeplanner.route.RoutePoint
import com.mg4.routeplanner.route.WeatherFetcher
import com.mg4.routeplanner.route.encodePolyline
import java.util.Locale

/** Deterministic Calibration for unit tests (no Android Context needed). */
class FakeCalibration(
    private val biasValue: Double = 1.0,
    private val typical: Double? = null,
) : Calibration {
    override fun bias(vehicleId: String): Double = biasValue
    override fun typicalConsumptionKwhPer100km(vehicleId: String): Double? = typical
}

/** Mirrors what the real [com.mg4.routeplanner.data.CalibrationStore] returns when the user set nothing. */
class ProductionCalibration(
    private val biasValue: Double = 1.0,
) : Calibration {
    override fun bias(vehicleId: String): Double = biasValue
    override fun typicalConsumptionKwhPer100km(vehicleId: String): Double =
        com.mg4.routeplanner.data.CalibrationStore.DEFAULT_TYPICAL_KWH_PER_100KM
}

/** Reset process-wide singletons so tests do not leak state into each other. */
fun resetGlobals() {
    ObdState.setConnected(false)
    ObdState.resetTripDistance()
    ObdState.resetTripSoc()
    ObdState.pidTestRequested = false
    RouteState.plan = null
    RouteState.vehicleId = RouteState.DEFAULT_VEHICLE_ID
    RouteState.navigating = false
    RouteState.maxChargeSoc = RouteState.DEFAULT_MAX_CHARGE_SOC
    RouteState.arrivalBufferSoc = RouteState.DEFAULT_ARRIVAL_BUFFER_SOC
    RouteState.chargerArrivalSoc = RouteState.DEFAULT_CHARGER_ARRIVAL_SOC
}

fun routePoint(
    lat: Double = 47.0,
    lon: Double = 8.0,
    elevationM: Double = 0.0,
    cumulativeKm: Double = 0.0,
    soc: Double = 1.0,
) = RoutePoint(lat, lon, elevationM, cumulativeKm, soc)

fun testCharger(
    id: Long = 1L,
    name: String = "Test charger",
    latitude: Double = 47.0,
    longitude: Double = 8.0,
    powerKw: Double = 150.0,
    isOperational: Boolean = true,
    connector: String = "CCS",
) = OcmClient.Charger(id, name, latitude, longitude, powerKw, isOperational, connector)

/**
 * Planner collaborator fakes. Routes are straight lines encoded as real
 * polylines (geometry length == route distance) so the planner's
 * decode/decimate/energy path runs over a consistent leg.
 *
 * [stepSpeedsKmh] splits the leg into equal-distance OSRM steps at the given
 * speeds (the per-segment speed source, R6); when set the route duration is the
 * sum of the step durations. [stepDistanceScale] inflates the step distances
 * without touching durations — the step/geometry mismatch fixture.
 */
class FakeRouteFetcher(
    private val avgSpeedKmh: Double = 90.0,
    private val pointsPerLeg: Int = 24,
    private val stepSpeedsKmh: List<Double>? = null,
    private val stepDistanceScale: Double = 1.0,
) : RouteFetcher {
    val calls = mutableListOf<String>()
    /** the mode each recorded call carried, parallel to [calls] */
    val modes = mutableListOf<com.mg4.routeplanner.route.RoadMode>()
    /** every route returned, in fetch order (lets tests rebuild the profile) */
    val routes = mutableListOf<OsrmRoute>()

    /** routes matching this predicate throw — the stage-2 failure fixture */
    var failWhen: ((Double, Double, Double, Double) -> Boolean)? = null

    /** modes that answer NoRoute — the road-mode fallback fixture */
    var failModes: Set<com.mg4.routeplanner.route.RoadMode> = emptySet()

    /** invoked with the 1-based call number after each call is recorded */
    var onCall: ((Int) -> Unit)? = null

    override suspend fun route(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        mode: com.mg4.routeplanner.route.RoadMode,
    ): OsrmRoute {
        calls += String.format(Locale.US, "%.4f,%.4f->%.4f,%.4f", startLat, startLon, endLat, endLon)
        modes += mode
        if (mode in failModes) throw OsrmRoutingException("NoRoute")
        onCall?.invoke(calls.size)
        failWhen?.let { if (it(startLat, startLon, endLat, endLon)) throw IllegalStateException("route unavailable") }
        val distKm = GeoTools.distanceKm(startLat, startLon, endLat, endLon)
        val coords = (0..pointsPerLeg).map { i ->
            val t = i.toDouble() / pointsPerLeg
            (startLat + (endLat - startLat) * t) to (startLon + (endLon - startLon) * t)
        }
        val speeds = stepSpeedsKmh
        val shareKm = if (speeds != null) distKm / speeds.size else 0.0
        val steps = speeds.orEmpty().map { speed ->
            com.mg4.routeplanner.data.net.OsrmStep(
                distance = shareKm * stepDistanceScale * 1000.0,
                duration = shareKm / speed * 3600.0,
            )
        }
        val durationSec = if (steps.isNotEmpty()) {
            steps.sumOf { it.duration }
        } else {
            distKm / avgSpeedKmh * 3600.0
        }
        val route = OsrmRoute(
            distance = distKm * 1000.0,
            duration = durationSec,
            geometry = encodePolyline(coords),
            legs = listOf(
                com.mg4.routeplanner.data.net.OsrmLeg(
                    distance = distKm * 1000.0,
                    duration = durationSec,
                    steps = steps,
                ),
            ),
        )
        routes += route
        return route
    }
}

/**
 * OSRM `table` fake: straight-line pairs scaled by [roadFactor] at [speedKmh],
 * overridable per pair. Records every call so tests can pin the matrix traffic
 * and the probe/seed/destination coordinate shape.
 */
class FakeMatrixFetcher(
    // deliberately DIFFERENT from RoutePlanner.estimateLeg (1.3 / 95 km/h) so a
    // table refinement is never a numerical no-op: tests can prove the matrix
    // response actually drives the stage-2 order
    private val roadFactor: Double = 1.15,
    private val speedKmh: Double = 75.0,
) : MatrixFetcher {
    data class TableCall(
        val sources: List<Pair<Double, Double>>,
        val destinations: List<Pair<Double, Double>>,
    )

    val calls = mutableListOf<TableCall>()

    /** the mode each recorded call carried, parallel to [calls] */
    val modes = mutableListOf<com.mg4.routeplanner.route.RoadMode>()

    /** set to simulate a table outage (the planner must fall back to stage 1) */
    var failWith: Exception? = null

    /** per-pair (distanceM, durationSec) override; null = computed default */
    var override: ((Double, Double, Double, Double) -> Pair<Double, Double>?)? = null

    override suspend fun table(
        sources: List<Pair<Double, Double>>,
        destinations: List<Pair<Double, Double>>,
        mode: com.mg4.routeplanner.route.RoadMode,
    ): OsrmMatrix {
        calls += TableCall(sources, destinations)
        modes += mode
        failWith?.let { throw it }
        fun pair(s: Pair<Double, Double>, d: Pair<Double, Double>): Pair<Double, Double> {
            override?.invoke(s.first, s.second, d.first, d.second)?.let { return it }
            val km = GeoTools.distanceKm(s.first, s.second, d.first, d.second)
            val distM = km * roadFactor * 1000.0
            return distM to (km * roadFactor / speedKmh * 3600.0)
        }
        return OsrmMatrix(
            durationsSec = sources.map { s -> destinations.map { d -> pair(s, d).second } },
            distancesM = sources.map { s -> destinations.map { d -> pair(s, d).first } },
        )
    }
}

/** RoadModeSupport fake pinned to a fixed set. */
class FakeRoadModeSupport(
    private val modes: Set<com.mg4.routeplanner.route.RoadMode> =
        com.mg4.routeplanner.route.RoadMode.entries.toSet(),
) : com.mg4.routeplanner.route.RoadModeSupport {
    var probes = 0
    override suspend fun supportedModes(): Set<com.mg4.routeplanner.route.RoadMode> {
        probes++
        return modes
    }
}

/** flat by default; optionally ramps the elevation of legs matching a predicate */
class FakeElevationFetcher : ElevationFetcher {
    var fail: Boolean = false
    var rampHeightM: Double = 0.0
    var rampWhenLastLonNear: Double? = null
    var rampWhenFirstLonNear: Double? = null
    var lonTolerance: Double = 0.02
    val calls = mutableListOf<List<Pair<Double, Double>>>()

    override suspend fun elevations(points: List<Pair<Double, Double>>): List<Double> {
        calls += points
        if (fail) throw IllegalStateException("elevation service down")
        val applies =
            (rampWhenLastLonNear != null && kotlin.math.abs(points.last().second - rampWhenLastLonNear!!) <= lonTolerance) ||
                (rampWhenFirstLonNear != null && kotlin.math.abs(points.first().second - rampWhenFirstLonNear!!) <= lonTolerance)
        val h = if (applies) rampHeightM else 0.0
        val n = points.size
        return List(n) { i -> h * i / (n - 1).coerceAtLeast(1) }
    }
}

class FakeChargerFinder(
    private val chargers: List<OcmClient.Charger>,
    private val maxCalls: Int = Int.MAX_VALUE,
) : ChargerFinder {
    var calls = 0

    /** set to simulate blank key / 429 / network failure on every call */
    var failWith: Exception? = null

    override suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): OcmClient.NearbyResult {
        calls++
        failWith?.let { throw it }
        return if (calls <= maxCalls) {
            OcmClient.NearbyResult(chargers, chargers.size)
        } else {
            OcmClient.NearbyResult(emptyList(), 0)
        }
    }
}

/**
 * Radius-honoring charger finder fake. [FakeChargerFinder] returns the whole
 * pool for every probe, which lets the FIRST probe claim every charger and
 * collapses the departure point to the start of the leg; this fake mirrors the
 * production sourcing shape instead: only chargers inside the queried radius
 * (and above the power floor / fast-connector filter) are visible, so candidate
 * departure points follow the probe grid along the route.
 */
class RadiusChargerFinder(
    private val chargers: List<OcmClient.Charger>,
) : ChargerFinder {
    var calls = 0

    override suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): OcmClient.NearbyResult {
        calls++
        val visible = chargers.filter {
            GeoTools.distanceKm(lat, lon, it.latitude, it.longitude) <= radiusKm &&
                it.powerKw >= minPowerKw &&
                (!fastOnly || OcmClient.isFastConnector(it.connector))
        }.take(limit)
        return OcmClient.NearbyResult(
            chargers = visible.sortedWith(
                compareByDescending<OcmClient.Charger> { it.isOperational }
                    .thenByDescending { it.powerKw }
            ),
            rawCount = visible.size,
        )
    }
}

/**
 * Local charger lookup fake backing the cached-sourcing composite. Deliberately
 * ignores radius and limit: the composite must bound and qualify the rows.
 */
class FakeLocalChargerLookup(
    initial: List<OcmClient.Charger> = emptyList(),
) : LocalChargerLookup {
    val stored = initial.toMutableList()
    var calls = 0
        private set
    var lastLimit = -1
        private set

    /** mirrors the store's upsert-by-id merge */
    fun merge(chargers: List<OcmClient.Charger>) {
        for (c in chargers) {
            stored.removeAll { it.id == c.id }
            stored.add(c)
        }
    }

    override suspend fun findNear(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): List<OcmClient.Charger> {
        calls++
        lastLimit = limit
        return stored.toList()
    }
}

class FakeWeatherFetcher(
    private val tempC: Double = 20.0,
    private val windKmh: Double = 0.0,
    /** Open-Meteo `wind_direction_10m`: degrees the wind blows FROM; null = absent */
    private val windDirectionDeg: Double? = null,
) : WeatherFetcher {
    override suspend fun current(lat: Double, lon: Double): WeatherResponse =
        WeatherResponse(
            current = com.mg4.routeplanner.data.net.WeatherCurrent(tempC, windKmh, windDirectionDeg),
        )
}

fun testPlan(
    points: List<RoutePoint> = listOf(routePoint()),
    stops: List<ChargingStop> = emptyList(),
) = PlanResult(
    startLat = points.first().latitude,
    startLon = points.first().longitude,
    endLat = points.last().latitude,
    endLon = points.last().longitude,
    distanceKm = points.last().cumulativeKm,
    durationMinutes = 60.0,
    avgSpeedKmh = 90.0,
    elevationGainM = 0.0,
    elevationLossM = 0.0,
    startSoc = points.first().soc,
    arrivalSoc = points.last().soc,
    totalEnergyKwh = 10.0,
    geometryPolyline6 = "",
    points = points,
    stops = stops,
)
