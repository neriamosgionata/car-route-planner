package com.mg4.routeplanner

import com.mg4.routeplanner.data.Calibration
import com.mg4.routeplanner.data.GeoTools
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.data.net.OsrmRoute
import com.mg4.routeplanner.data.net.WeatherResponse
import com.mg4.routeplanner.obd.ObdState
import com.mg4.routeplanner.route.ChargingStop
import com.mg4.routeplanner.route.ChargerFinder
import com.mg4.routeplanner.route.ElevationFetcher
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
    RouteState.vehicleId = "mg4-xpower"
    RouteState.navigating = false
    RouteState.maxChargeSoc = 0.80
    RouteState.arrivalBufferSoc = 0.10
    RouteState.chargerArrivalSoc = 0.15
}

fun routePoint(
    lat: Double = 47.0,
    lon: Double = 8.0,
    elevationM: Double = 0.0,
    cumulativeKm: Double = 0.0,
    soc: Double = 1.0,
) = RoutePoint(lat, lon, elevationM, cumulativeKm, soc)

fun chargingStop(
    km: Double = 100.0,
    targetSoc: Double = 0.5,
    arrivalSoc: Double = 0.15,
    chargeMinutes: Double = 20.0,
) = ChargingStop(
    name = "Test charger",
    latitude = 47.0,
    longitude = 8.0,
    powerKw = 150.0,
    connector = "CCS",
    arrivalSoc = arrivalSoc,
    targetSoc = targetSoc,
    chargeKwh = (targetSoc - arrivalSoc) * 60.0,
    chargeMinutes = chargeMinutes,
    distanceFromStartKm = km,
    detourKm = 0.0,
    arrivalMinutes = 60.0,
)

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
 */
class FakeRouteFetcher(
    private val avgSpeedKmh: Double = 90.0,
    private val pointsPerLeg: Int = 24,
) : RouteFetcher {
    val calls = mutableListOf<String>()

    override suspend fun route(startLat: Double, startLon: Double, endLat: Double, endLon: Double): OsrmRoute {
        calls += String.format(Locale.US, "%.4f,%.4f->%.4f,%.4f", startLat, startLon, endLat, endLon)
        val distKm = GeoTools.distanceKm(startLat, startLon, endLat, endLon)
        val coords = (0..pointsPerLeg).map { i ->
            val t = i.toDouble() / pointsPerLeg
            (startLat + (endLat - startLat) * t) to (startLon + (endLon - startLon) * t)
        }
        return OsrmRoute(
            distance = distKm * 1000.0,
            duration = distKm / avgSpeedKmh * 3600.0,
            geometry = encodePolyline(coords),
        )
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

    override suspend fun nearby(
        lat: Double,
        lon: Double,
        radiusKm: Double,
        minPowerKw: Double,
        limit: Int,
        fastOnly: Boolean,
    ): OcmClient.NearbyResult {
        calls++
        return if (calls <= maxCalls) {
            OcmClient.NearbyResult(chargers, chargers.size)
        } else {
            OcmClient.NearbyResult(emptyList(), 0)
        }
    }
}

class FakeWeatherFetcher(private val tempC: Double = 20.0, private val windKmh: Double = 0.0) : WeatherFetcher {
    override suspend fun current(lat: Double, lon: Double): WeatherResponse =
        WeatherResponse(current = com.mg4.routeplanner.data.net.WeatherCurrent(tempC, windKmh))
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
