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
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.data.CalibrationStore
import com.mg4.routeplanner.data.EnvStore
import com.mg4.routeplanner.data.VehicleRegistry
import com.mg4.routeplanner.data.net.ElevationClient
import com.mg4.routeplanner.data.net.NetClient
import com.mg4.routeplanner.data.net.OcmClient
import com.mg4.routeplanner.data.net.OsrmClient
import com.mg4.routeplanner.data.net.WeatherClient
import com.mg4.routeplanner.route.LiveProjection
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
 * Foreground service polling OBD PIDs at ~1 Hz while connected.
 */
class ObdService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var elm: Elm327? = null
    private val calibration = CalibrationStore(this)

    /** background re-plan bookkeeping (non-interrupting; runs while navigating) */
    private var replanning = false
    private var lastReplanKm = 0.0
    private var lastReplanMs = 0L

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
            }
            if (navigating && ObdState.tripStartSoc.value == null) {
                ObdState.markTripStart()
            }
            // SoC rising while navigating = charging stop: the anchor must move,
            // and calibration (which compares whole-route prediction vs drop) is
            // only valid for one continuous drive
            val tripStart = ObdState.tripStartSoc.value
            if (navigating && tripStart != null && soc != null && soc > tripStart + 2.0) {
                ObdState.tripSawCharge = true
                ObdState.resetTripSoc()
                ObdState.markTripStart()
            }
            // real poll interval: PID reads + delay(1000) make the tick ~1.5-2.5 s,
            // so distance/avg-speed must use the measured dt, not a fixed 1 s
            val dtSec = ((tickStart - lastTickMs) / 1000.0).coerceIn(0.5, 3.0)
            lastTickMs = tickStart
            if (speed != null) ObdState.accumulateTrip(speed, dtSec)

            // live projection: rewrite the remaining plan from real car data
            if (navigating && tripStart != null && soc != null) {
                val plan = RouteState.plan
                if (plan != null) {
                    val projected = LiveProjection.project(
                        plan,
                        VehicleRegistry.byId(RouteState.vehicleId),
                        calibration,
                        soc,
                        tripStart,
                        ObdState.tripAnchorKm,
                        ObdState.tripKmDriven,
                        ObdState.tripAvgSpeedKmh,
                    )
                    if (projected != null) {
                        ObdState.lastLiveFactor = LiveProjection.liveFactor(
                            plan, tripStart, ObdState.tripAnchorKm, ObdState.tripKmDriven, soc
                        )
                        // identity guard: don't overwrite a plan the phone just re-planned
                        if (RouteState.plan === plan &&
                            abs(projected.arrivalSoc - plan.arrivalSoc) > 0.004
                        ) {
                            RouteState.plan = projected
                        }
                    }
                }
            }

            // background re-plan: every 50 km driven or 30 min, non-interrupting
            if (navigating && RouteState.plan != null && !replanning) {
                val kmSince = ObdState.tripKmDriven - lastReplanKm
                val minSince = (System.currentTimeMillis() - lastReplanMs) / 60000.0
                if (kmSince >= REPLAN_EVERY_KM || (lastReplanKm > 0.0 && minSince >= REPLAN_EVERY_MIN)) {
                    triggerReplan(soc)
                }
            }
            wasNavigating = navigating
            delay(1000)
        }
    }

    /**
     * Full re-plan in the background, non-interrupting: the current plan stays
     * active until the new one is ready, then it is swapped atomically.
     * Uses the current position (from the plan's own geometry at the driven
     * distance), the live SoC and the live consumption factor.
     */
    private fun triggerReplan(liveSocPercent: Double?) {
        if (replanning) return
        replanning = true
        // bookkeeping up front: a failed re-plan must not retrigger on the next poll
        lastReplanKm = ObdState.tripKmDriven
        lastReplanMs = System.currentTimeMillis()
        val capturedPlan = RouteState.plan
        if (capturedPlan == null) {
            replanning = false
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
                val factor = LiveProjection.liveFactor(
                    capturedPlan, tripStart, ObdState.tripAnchorKm, driven, socPct
                ) ?: 1.0

                val net = NetClient()
                val planner = RoutePlanner(
                    vehicle = VehicleRegistry.byId(RouteState.vehicleId),
                    calibration = calibration,
                    osrm = OsrmClient(net),
                    elevation = ElevationClient(net),
                    weatherClient = WeatherClient(net),
                    ocm = OcmClient(net, EnvStore.get(EnvStore.KEY_OCM_API_KEY)),
                )
                planner.setLiveConsumptionFactor(factor)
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
                if (RouteState.navigating && RouteState.plan?.points === capturedPlan.points) {
                    RouteState.plan = result
                }
                android.util.Log.d("Replan", "background re-plan OK: ${"%.0f".format(result.distanceKm)} km, " +
                    "${result.stops.size} stops, arrival ${"%.0f".format(result.arrivalSoc * 100)}%, factor ${"%.2f".format(factor)}")
            } catch (e: Exception) {
                android.util.Log.w("Replan", "background re-plan failed (keeping current plan): ${e.message}")
            } finally {
                replanning = false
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

        private const val CHANNEL_ID = "obd"
    }
}
