package com.mg4.routeplanner

import com.mg4.routeplanner.data.Calibration
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.obd.ObdState
import com.mg4.routeplanner.route.ChargingStop
import com.mg4.routeplanner.route.PlanResult
import com.mg4.routeplanner.route.RoutePoint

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
