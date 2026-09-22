package com.mg4.routeplanner.obd

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live OBD readings shared between service and UI.
 */
object ObdState {

    data class Readings(
        val connected: Boolean = false,
        val deviceName: String = "",
        val soc: Double? = null,
        val speedKmh: Double? = null,
        val hvVoltageV: Double? = null,
        val hvCurrentA: Double? = null,
        val batteryTempC: Double? = null,
        val voltage12v: Double? = null,
        val lastUpdateMs: Long = 0,
    )

    private val _readings = MutableStateFlow(Readings())
    val readings: StateFlow<Readings> = _readings.asStateFlow()

    /** readings older than this are stale: live data stops taking priority */
    const val LIVE_SOC_FRESH_MS = 15_000L

    /** speed above which a poll tick counts as "moving" for the avg speed */
    const val MOVING_SPEED_KMH = 3.0

    /**
     * Current live battery SoC as a fraction (0..1) when the OBD link is
     * connected AND the reading is fresh, else null. Callers (planner, UI)
     * must prefer this over any user-provided value.
     */
    fun liveSocFraction(): Double? {
        val r = _readings.value
        if (!r.connected || r.soc == null) return null
        if (System.currentTimeMillis() - r.lastUpdateMs > LIVE_SOC_FRESH_MS) return null
        return r.soc / 100.0
    }

    /**
     * Fresh live HV pack temperature (°C), or null when disconnected/stale.
     * Feeds the model's battery thermal load and cold-efficiency derate.
     */
    fun livePackTempC(): Double? {
        val r = _readings.value
        if (!r.connected || r.batteryTempC == null) return null
        if (System.currentTimeMillis() - r.lastUpdateMs > LIVE_SOC_FRESH_MS) return null
        return r.batteryTempC
    }

    /** one (distance, SoC) pair of the trip: drives the windowed live factor */
    data class SocSample(val km: Double, val socPercent: Double)

    /** history older than this behind the current position is never needed */
    const val SOC_HISTORY_KEEP_KM = 60.0

    private val socHistory = ArrayDeque<SocSample>()

    /** record a poll sample while navigating (cleared on trip/anchor reset) */
    fun recordSocSample(km: Double, socPercent: Double) {
        synchronized(socHistory) {
            socHistory.addLast(SocSample(km, socPercent))
            while (socHistory.size > 2 && km - socHistory.first().km > SOC_HISTORY_KEEP_KM) {
                socHistory.removeFirst()
            }
            while (socHistory.size > 2400) socHistory.removeFirst()
        }
    }

    fun socHistorySnapshot(): List<SocSample> = synchronized(socHistory) { socHistory.toList() }

    fun clearSocHistory() = synchronized(socHistory) { socHistory.clear() }

    /** start-of-trip SoC captured when navigation begins */
    private val _tripStartSoc = MutableStateFlow<Double?>(null)
    val tripStartSoc: StateFlow<Double?> = _tripStartSoc.asStateFlow()

    /** true if the SoC rose mid-trip (charging stop) — calibration only valid for one continuous drive */
    @Volatile
    var tripSawCharge: Boolean = false

    // --- live trip trackers (distance from OBD speed integration) ---

    /** km driven since the trip started (resets on navigating false→true) */
    @Volatile
    var tripKmDriven: Double = 0.0

    /** seconds of accumulated driving since the trip started (for avg speed) */
    @Volatile
    var tripSeconds: Double = 0.0

    /** km at which the current SoC anchor was captured (trip start or last charging stop) */
    @Volatile
    var tripAnchorKm: Double = 0.0

    /**
     * Net HV energy integrated while driving (kWh): ∫ V·I dt from the HV
     * voltage/current PIDs. Sign convention is NOT verified on the real car,
     * so consumers must gate it against the SoC-derived estimate
     * (see `isHvEnergyPlausible`).
     */
    @Volatile
    var tripHvEnergyKwh: Double = 0.0

    fun accumulateHvEnergy(kw: Double, dtSec: Double) {
        tripHvEnergyKwh += kw * dtSec / 3600.0
    }

    /** last live consumption factor computed for the active plan (display) */
    @Volatile
    var lastLiveFactor: Double? = null

    /**
     * Integrate one poll tick of driving. Seconds only accrue while the car is
     * moving, so charge stops and long traffic pauses cannot drag the live
     * average speed (and therefore the projected ETA) down.
     */
    fun accumulateTrip(speedKmh: Double, dtSec: Double) {
        tripKmDriven += speedKmh / 3600.0 * dtSec
        if (speedKmh > MOVING_SPEED_KMH) tripSeconds += dtSec
    }

    fun resetTripDistance() {
        tripKmDriven = 0.0
        tripSeconds = 0.0
        tripAnchorKm = 0.0
        tripHvEnergyKwh = 0.0
        lastLiveFactor = null
    }

    /** average speed over the trip, null until a few seconds of data */
    val tripAvgSpeedKmh: Double?
        get() = if (tripSeconds > 5.0) tripKmDriven / (tripSeconds / 3600.0) else null

    fun update(block: (Readings) -> Readings) {
        _readings.value = block(_readings.value)
    }

    fun setConnected(connected: Boolean, deviceName: String = "") {
        _readings.value = if (connected) {
            _readings.value.copy(
                connected = true,
                deviceName = deviceName,
                lastUpdateMs = System.currentTimeMillis(),
            )
        } else {
            // drop stale readings so the UI never shows dead data as live
            clearSocHistory()
            Readings(connected = false)
        }
    }

    fun resetTripSoc() {
        _tripStartSoc.value = null
        tripSawCharge = false
        // a new trip or a new charge anchor: old SoC samples would mix
        // pre/post-charge levels into the windowed factor
        clearSocHistory()
    }

    fun markTripStart() {
        val soc = _readings.value.soc
        if (soc != null) {
            _tripStartSoc.value = soc
            tripAnchorKm = tripKmDriven
        }
    }

    /** current SoC drop of the active trip (fraction), or null */
    fun tripSocDropFraction(): Double? {
        val start = _tripStartSoc.value ?: return null
        val now = _readings.value.soc ?: return null
        return ((start - now) / 100.0).takeIf { it > 0.001 }
    }

    /** set to true to ask the service to test all PIDs once (results in pidTestResults) */
    @Volatile
    var pidTestRequested: Boolean = false

    private val _pidTestResults = MutableStateFlow<Map<String, String>?>(null)
    val pidTestResults: StateFlow<Map<String, String>?> = _pidTestResults.asStateFlow()

    fun publishPidTest(results: Map<String, String>) {
        _pidTestResults.value = results
    }
}
