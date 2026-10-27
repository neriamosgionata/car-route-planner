package com.mg4.routeplanner.obd

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.mg4.routeplanner.NavReplanStatus
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.sanitizedReplanError
import com.mg4.routeplanner.data.CalibrationStore
import com.mg4.routeplanner.data.ChargerSourcing
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.data.net.ElevationClient
import com.mg4.routeplanner.data.net.NetClient
import com.mg4.routeplanner.data.net.OsrmClient
import com.mg4.routeplanner.data.net.WeatherClient
import com.mg4.routeplanner.route.LiveProjection
import com.mg4.routeplanner.route.PlanResult
import com.mg4.routeplanner.route.RoutePlanner
import com.mg4.routeplanner.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Poll-loop interval in seconds. Only an absurd gap (> 30 s = process
 * suspend) is discarded: clamping small is what under-integrated distance
 * and inflated the live consumption factor on slow clones.
 */
internal fun clampPollDt(rawSeconds: Double): Double = rawSeconds.coerceIn(0.0, 30.0)

/**
 * Charging-stop confirmation streak: increments while SoC sits clearly above
 * the trip anchor, resets on any other sample. A single UDS glitch must not
 * move the anchor (it would restart the factor window and poison calibration).
 */
internal fun nextChargeStreak(
    current: Int,
    socPercent: Double?,
    anchorSocPercent: Double?,
    navigating: Boolean,
): Int = if (navigating && anchorSocPercent != null && socPercent != null && socPercent > anchorSocPercent + 2.0) {
    current + 1
} else {
    0
}

/** minimum driven distance for an automatic calibration to be meaningful */
internal const val AUTO_CALIBRATE_MIN_KM = 20.0

/** the drive must cover this fraction of the planned distance to calibrate */
internal const val AUTO_CALIBRATE_MIN_FRACTION = 0.9

/**
 * True when a finished navigation trip is complete and continuous enough to
 * auto-calibrate against its plan (no charging stop, near-complete drive).
 */
internal fun isTripCalibratable(drivenKm: Double, planDistanceKm: Double, sawCharge: Boolean): Boolean =
    !sawCharge && planDistanceKm > 0.0 &&
        drivenKm >= AUTO_CALIBRATE_MIN_KM &&
        drivenKm >= planDistanceKm * AUTO_CALIBRATE_MIN_FRACTION

/**
 * HV energy integration (∫ V·I dt) is only trusted when it roughly agrees with
 * the SoC-derived estimate: the sign convention of the HV current PID is not
 * verified on the real car, so a negative or absurd value must be ignored.
 */
internal fun isHvEnergyPlausible(hvKwh: Double, socKwh: Double): Boolean =
    hvKwh > 0.0 && socKwh > 0.0 && hvKwh > socKwh * 0.4 && hvKwh < socKwh * 2.5

/**
 * Background re-plan trigger: every [ObdService.REPLAN_EVERY_KM] driven, at
 * least every [ObdService.REPLAN_EVERY_MIN] minutes (once a previous re-plan
 * exists), or when the live consumption factor has drifted more than
 * [ObdService.REPLAN_FACTOR_DRIFT] — the drift path needs
 * [ObdService.REPLAN_MIN_KM] and (after the first re-plan)
 * [ObdService.REPLAN_MIN_MIN] since the last attempt.
 */
internal fun shouldTriggerReplan(
    kmSinceReplan: Double,
    minutesSinceReplan: Double,
    hasPreviousReplan: Boolean,
    currentFactor: Double?,
    previousFactor: Double?,
): Boolean {
    val kmDue = kmSinceReplan >= ObdService.REPLAN_EVERY_KM
    val timeDue = hasPreviousReplan && minutesSinceReplan >= ObdService.REPLAN_EVERY_MIN
    val drifted = currentFactor != null && previousFactor != null &&
        abs(currentFactor - previousFactor) > ObdService.REPLAN_FACTOR_DRIFT &&
        kmSinceReplan >= ObdService.REPLAN_MIN_KM &&
        (!hasPreviousReplan || minutesSinceReplan >= ObdService.REPLAN_MIN_MIN)
    return kmDue || timeDue || drifted
}

/**
 * Foreground service polling OBD PIDs at ~1 Hz while connected.
 */
class ObdService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var elm: Elm327? = null
    private val calibration = CalibrationStore(this)

    /** background re-plan bookkeeping (non-interrupting; runs while navigating) */
    private var lastReplanKm = 0.0
    private var lastReplanMs = 0L
    private var lastReplanFactor: Double? = null

    /** plan captured at navigation start, for automatic trip calibration */
    private var tripPlan: PlanResult? = null

    /** consecutive polls with SoC above the trip start: confirms a charging stop */
    private var chargeStreak = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(1, buildNotification("Connecting…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> {
                val addr = intent.getStringExtra(EXTRA_ADDRESS)
                connect(addr)
            }
            ACTION_DISCONNECT -> {
                disconnect()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun connect(address: String?) {
        if (address == null) return
        // tear down a previous connection before opening a new one
        job?.cancel()
        elm?.disconnect()
        elm = null
        job = scope.launch {
            try {
                // BLUETOOTH_CONNECT checked before starting the service; guard anyway
                val device = BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(address)
                if (device == null) {
                    ObdState.setConnected(false)
                    stopSelf()
                    return@launch
                }
                val e = Elm327()
                elm = e
                withContext(Dispatchers.IO) { e.connect(device) }
                val deviceName = runCatching { device.name }.getOrNull() ?: address
                ObdState.setConnected(true, deviceName)
                updateNotification("$deviceName — reading data")
                poll(e)
            } catch (err: Exception) {
                ObdState.setConnected(false)
                elm?.disconnect()
                updateNotification("OBD connection failed: ${err.message}")
                stopSelf()
            }
        }
    }

    private suspend fun poll(e: Elm327) {
        var consecutiveFailures = 0
        var wasNavigating = false
        var lastTickMs = System.currentTimeMillis()
        while (e.isConnected) {
            val tickStart = System.currentTimeMillis()
            val soc = e.readPid(ObdPid.SOC_MG4_A)
                ?: e.readPid(ObdPid.SOC_MG4_B)
                ?: e.readPid(ObdPid.SOC_MG4_C)
                ?: e.readPid(ObdPid.FUEL_LEVEL)
            val speed = e.readPid(ObdPid.SPEED)
            val hvV = e.readPid(ObdPid.BATTERY_VOLTAGE)
            val hvA = e.readPid(ObdPid.BATTERY_CURRENT)
            val temp = e.readPid(ObdPid.BATTERY_TEMP)
            val v12 = e.readPid(ObdPid.VOLTAGE)

            val anyFresh = listOfNotNull(soc, speed, hvV, hvA, temp, v12).isNotEmpty()
            if (!anyFresh) {
                consecutiveFailures++
                // link dropped but socket still reports connected: give up after a while
                if (consecutiveFailures >= 5) {
                    ObdState.setConnected(false)
                    e.disconnect()
                    updateNotification("OBD connection lost")
                    stopSelf()
                    return
                }
            } else {
                consecutiveFailures = 0
            }

            ObdState.update {
                it.copy(
                    connected = true,
                    soc = soc ?: it.soc,
                    speedKmh = speed ?: it.speedKmh,
                    hvVoltageV = hvV ?: it.hvVoltageV,
                    hvCurrentA = hvA ?: it.hvCurrentA,
                    batteryTempC = temp ?: it.batteryTempC,
                    voltage12v = v12 ?: it.voltage12v,
                    lastUpdateMs = System.currentTimeMillis(),
                )
            }
            // one-shot test pass over all known PIDs (results shown in OBD tab)
            if (ObdState.pidTestRequested) {
                ObdState.pidTestRequested = false
                val results = linkedMapOf<String, String>()
                for (pid in ObdPid.entries) {
                    val v = e.readPid(pid, timeoutMs = 600)
                    results[pid.label] = if (v != null) {
                        if (pid.unit == "%") "%.1f %s".format(v, pid.unit) else "%.2f %s".format(v, pid.unit)
                    } else {
                        "no response"
                    }
                }
                ObdState.publishPidTest(results)
            }

            // auto-start calibration trip tracking when navigation is active.
            // on a fresh trip (navigating false -> true), reset the trip anchor so
            // calibration always measures the current trip's SoC drop.
            val navigating = RouteState.navigating
            if (navigating && !wasNavigating) {
                ObdState.resetTripSoc()
                ObdState.resetTripDistance()
                lastReplanKm = 0.0
                lastReplanMs = 0L
                lastReplanFactor = null
                chargeStreak = 0
                tripPlan = RouteState.plan
                RouteState.clearPlanFrame()
                RouteState.navReplanStatus = NavReplanStatus.IDLE
                RouteState.navReplanError = null
            }
            if (navigating && ObdState.tripStartSoc.value == null) {
                ObdState.markTripStart()
            }
            // SoC rising while navigating = charging stop: the anchor must move,
            // and calibration (which compares whole-route prediction vs drop) is
            // only valid for one continuous drive. A single UDS glitch must not
            // trigger this (it would reset the anchor and poison the trip), so
            // require CHARGE_CONFIRM_SAMPLES consecutive rising samples.
            val tripStart = ObdState.tripStartSoc.value
            chargeStreak = nextChargeStreak(chargeStreak, soc, tripStart, navigating)
            if (chargeStreak >= CHARGE_CONFIRM_SAMPLES) {
                ObdState.tripSawCharge = true
                ObdState.resetTripSoc()
                ObdState.markTripStart()
                chargeStreak = 0
            }
            // real poll interval: PID reads + delay(1000) make the tick ~1.5-2.5 s
            // (slower on clones / after PID timeouts), so distance and avg speed
            // must use the measured dt
            val rawDtSec = (tickStart - lastTickMs) / 1000.0
            lastTickMs = tickStart
            val dtSec = clampPollDt(rawDtSec)
            if (speed != null && dtSec > 0.0) ObdState.accumulateTrip(speed, dtSec)
            // net HV energy while driving: ∫ V·I dt (Tier 3 accuracy signal)
            if (speed != null && speed > ObdState.MOVING_SPEED_KMH &&
                hvV != null && hvA != null && dtSec > 0.0
            ) {
                ObdState.accumulateHvEnergy(hvV * hvA / 1000.0, dtSec)
            }

            // SoC sample for the windowed live factor (only during a trip)
            if (navigating && soc != null && ObdState.tripStartSoc.value != null) {
                ObdState.recordSocSample(ObdState.tripKmDriven, soc)
            }

            // live projection: rewrite the remaining plan from real car data
            var curFactor: Double? = null
            val anchorNow = ObdState.tripStartSoc.value
            if (navigating && anchorNow != null && soc != null) {
                val plan = RouteState.plan
                if (plan != null) {
                    val history = ObdState.socHistorySnapshot()
                    val kmOffset = RouteState.planKmOffset
                    val anchorSoc = RouteState.planAnchorSoc ?: anchorNow
                    val anchorKm = if (RouteState.planAnchorSoc != null) {
                        0.0
                    } else {
                        ObdState.tripAnchorKm
                    }
                    curFactor = LiveProjection.liveFactor(
                        plan, anchorSoc, anchorKm, ObdState.tripKmDriven, soc, history, kmOffset,
                    )
                    ObdState.lastLiveFactor = curFactor
                    val projected = LiveProjection.project(
                        plan,
                        VehicleRegistry.byId(RouteState.vehicleId),
                        calibration,
                        soc,
                        anchorSoc,
                        anchorKm,
                        ObdState.tripKmDriven,
                        ObdState.tripAvgSpeedKmh,
                        destBufferSoc = RouteState.arrivalBufferSoc,
                        chargerArrivalSoc = RouteState.chargerArrivalSoc,
                        maxChargeSoc = RouteState.maxChargeSoc,
                        history = history,
                        packTempC = ObdState.livePackTempC(),
                        kmOffset = kmOffset,
                    )
                    // identity guard: don't overwrite a plan the phone just re-planned
                    if (projected != null && RouteState.plan === plan &&
                        abs(projected.arrivalSoc - plan.arrivalSoc) > 0.004
                    ) {
                        RouteState.plan = projected
                    }
                }
            }

            // background re-plan: every 50 km driven, 30 min, or when the live
            // consumption factor has drifted (headwind/motorway/temperature)
            if (navigating && RouteState.plan != null && !RouteState.replanInFlight.get()) {
                val kmSince = ObdState.tripKmDriven - lastReplanKm
                val minSince = (System.currentTimeMillis() - lastReplanMs) / 60000.0
                if (shouldTriggerReplan(kmSince, minSince, lastReplanKm > 0.0, curFactor, lastReplanFactor)) {
                    lastReplanFactor = curFactor
                    triggerReplan(soc, curFactor)
                }
            }
            if (!navigating && wasNavigating) {
                tryAutoCalibrate(tripPlan)
                tripPlan = null
            }
            wasNavigating = navigating
            delay(1000)
        }
    }

    /**
     * Auto-calibration at the end of a navigation trip: compares the predicted
     * energy of the still-active plan with the actual battery drain measured
     * by OBD. Fires only for a near-complete, continuous drive on the SAME
     * route geometry (live projections preserve the points instance, a
     * mid-trip background re-plan does not), so partial drives and re-planned
     * legs cannot poison the learned bias. The OBD tab button stays as a
     * manual override.
     */
    private fun tryAutoCalibrate(tripPlan: PlanResult?) {
        val plan = RouteState.plan ?: return
        if (tripPlan == null || plan.points !== tripPlan.points) return
        val drop = ObdState.tripSocDropFraction() ?: return
        if (!isTripCalibratable(ObdState.tripKmDriven, plan.distanceKm, ObdState.tripSawCharge)) return
        val vehicle = VehicleRegistry.byId(RouteState.vehicleId)
        val predictedKwh = plan.totalEnergyKwh
        val socActualKwh = drop * vehicle.batteryUsableKwh
        // prefer the integrated V·I energy when it agrees with the SoC estimate
        val hvKwh = ObdState.tripHvEnergyKwh
        val actualKwh = if (isHvEnergyPlausible(hvKwh, socActualKwh)) hvKwh else socActualKwh
        calibration.observe(vehicle.id, predictedKwh, actualKwh)
        ObdState.resetTripSoc()
        ObdState.resetTripDistance()
        android.util.Log.d(
            "ObdCalibration",
            "auto-calibrated: predicted %.2f kWh, actual %.2f kWh (SoC %.2f, HV %.2f), bias %.3f".format(
                predictedKwh, actualKwh, socActualKwh, hvKwh, calibration.bias(vehicle.id),
            ),
        )
    }

    /**
     * Full re-plan in the background, non-interrupting: the current plan stays
     * active until the new one is ready, then it is swapped atomically.
     * Uses the current position (from the plan's own geometry at the driven
     * distance), the live SoC and the live consumption factor.
     */
    private fun triggerReplan(liveSocPercent: Double?, factorHint: Double?) {
        if (!RouteState.replanInFlight.compareAndSet(false, true)) return
        RouteState.navReplanStatus = NavReplanStatus.ACTIVE
        RouteState.navReplanError = null
        // bookkeeping up front: a failed re-plan must not retrigger on the next poll
        lastReplanKm = ObdState.tripKmDriven
        lastReplanMs = System.currentTimeMillis()
        val capturedPlan = RouteState.plan
        val capturedTrip = RouteState.navTripId
        if (capturedPlan == null) {
            RouteState.replanInFlight.set(false)
            RouteState.navReplanStatus = NavReplanStatus.IDLE
            return
        }
        scope.launch {
            try {
                val driven = ObdState.tripKmDriven
                var idx = capturedPlan.points.indexOfLast { it.cumulativeKm <= driven }
                if (idx < 0) idx = 0
                if (idx >= capturedPlan.points.size - 1) return@launch // arrived
                val pos = capturedPlan.points[idx]
                val tripStart = ObdState.tripStartSoc.value ?: return@launch
                val socPct = liveSocPercent ?: return@launch
                val kmOffset = RouteState.planKmOffset
                val anchorSocFb = RouteState.planAnchorSoc ?: tripStart
                val anchorKmFb = if (RouteState.planAnchorSoc != null) 0.0 else ObdState.tripAnchorKm
                val factor = factorHint ?: LiveProjection.liveFactor(
                    capturedPlan, anchorSocFb, anchorKmFb, driven, socPct,
                    ObdState.socHistorySnapshot(), kmOffset,
                ) ?: 1.0

                val net = NetClient()
                val planner = RoutePlanner(
                    vehicle = VehicleRegistry.byId(RouteState.vehicleId),
                    calibration = calibration,
                    osrm = OsrmClient(net),
                    elevation = ElevationClient(net),
                    weatherClient = WeatherClient(net),
                    ocm = ChargerSourcing.create(this@ObdService, net),
                    label = "replan",
                    // a plan that fell back to Both re-plans with Both for the trip (R14)
                    roadMode = capturedPlan.usedRoadMode,
                )
                planner.setLiveConsumptionFactor(factor)
                planner.setBatteryTempC(ObdState.livePackTempC())
                val result = planner.plan(
                    pos.latitude, pos.longitude,
                    capturedPlan.endLat, capturedPlan.endLon,
                    startSoc = (socPct / 100.0).coerceIn(0.0, 1.0),
                    maxChargeSoc = RouteState.maxChargeSoc,
                    arrivalBufferSoc = RouteState.arrivalBufferSoc,
                    chargerArrivalSoc = RouteState.chargerArrivalSoc,
                )
                // publish only if the plan wasn't replaced meanwhile (phone re-plan):
                // live projections preserve the points instance, a fresh plan doesn't
                if (RouteState.navigating && RouteState.navTripId == capturedTrip &&
                    RouteState.plan?.points === capturedPlan.points
                ) {
                    RouteState.plan = result
                    RouteState.rebasePlanFrame(driven, socPct)
                    RouteState.navReplanStatus = NavReplanStatus.IDLE
                    RouteState.navReplanError = null
                }
                android.util.Log.d("Replan", "background re-plan OK: ${"%.0f".format(result.distanceKm)} km, " +
                    "${result.stops.size} stops, arrival ${"%.0f".format(result.arrivalSoc * 100)}%, factor ${"%.2f".format(factor)}")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Replan", "background re-plan failed (keeping current plan): ${sanitizedReplanError(e)}")
                RouteState.navReplanStatus = NavReplanStatus.FAILED
                RouteState.navReplanError = sanitizedReplanError(e)
            } finally {
                RouteState.replanInFlight.set(false)
                if (RouteState.navReplanStatus == NavReplanStatus.ACTIVE) {
                    RouteState.navReplanStatus = NavReplanStatus.IDLE
                }
            }
        }
    }

    private fun disconnect() {
        job?.cancel()
        elm?.disconnect()
        elm = null
        stopSelf()
    }

    override fun onDestroy() {
        disconnect()
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "OBD telemetry", NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("MG4 Planner — OBD")
            .setContentText(text)
            .setContentIntent(pi)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java)
            .notify(1, buildNotification(text))
    }

    companion object {
        const val ACTION_CONNECT = "com.mg4.routeplanner.obd.CONNECT"
        const val ACTION_DISCONNECT = "com.mg4.routeplanner.obd.DISCONNECT"
        const val EXTRA_ADDRESS = "address"

        /** background re-plan trigger: every 50 km driven, or at least every 30 min */
        const val REPLAN_EVERY_KM = 50.0
        const val REPLAN_EVERY_MIN = 30.0

        /** drift-triggered re-plan: live factor moved this far from the last plan */
        const val REPLAN_FACTOR_DRIFT = 0.15
        const val REPLAN_MIN_KM = 10.0
        const val REPLAN_MIN_MIN = 5.0

        /** consecutive rising-SoC samples needed to accept a charging stop */
        const val CHARGE_CONFIRM_SAMPLES = 3

        private const val CHANNEL_ID = "obd"
    }
}
