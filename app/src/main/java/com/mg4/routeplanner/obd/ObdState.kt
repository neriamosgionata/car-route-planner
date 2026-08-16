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

    /** last live consumption factor computed for the active plan (display) */
    @Volatile
    var lastLiveFactor: Double? = null

    /** integrate one poll tick (1 s) of driving */
    fun accumulateTrip(speedKmh: Double, dtSec: Double) {
        tripKmDriven += speedKmh / 3600.0 * dtSec
        tripSeconds += dtSec
    }

    fun resetTripDistance() {
        tripKmDriven = 0.0
        tripSeconds = 0.0
        tripAnchorKm = 0.0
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
            Readings(connected = false)
        }
    }

    fun resetTripSoc() {
        _tripStartSoc.value = null
        tripSawCharge = false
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
