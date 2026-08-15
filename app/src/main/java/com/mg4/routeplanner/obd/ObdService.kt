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
import com.mg4.routeplanner.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service polling OBD PIDs at ~1 Hz while connected.
 */
class ObdService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var elm: Elm327? = null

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
        while (e.isConnected) {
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
            wasNavigating = navigating
            delay(1000)
        }
    }

    private fun disconnect() {
        job?.cancel()
        elm?.disconnect()
        elm = null
        ObdState.setConnected(false)
        updateNotification("Disconnected")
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
        private const val CHANNEL_ID = "obd"
    }
}
