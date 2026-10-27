package com.mg4.routeplanner.location

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.ui.MainActivity

/**
 * Foreground GPS tracking, alive only while navigating (U1).
 *
 * Independent of the OBD connection: drivers navigating without a dongle get
 * fixes exactly like connected ones. Fixes flow into the shared
 * navigation-position state on [RouteState]; the follow loop, the deviation
 * trigger, and the re-plan path consume that state, never this service.
 */
class NavLocationService : Service() {

    private var fusedClient: com.google.android.gms.location.FusedLocationProviderClient? = null
    private var fusedCallback: com.google.android.gms.location.LocationCallback? = null
    private var platformManager: LocationManager? = null
    private val platformListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = publish(location)
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Acquiring GPS…"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTracking()
            ACTION_STOP -> {
                stopTracking()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopTracking()
        super.onDestroy()
    }

    private fun hasPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    @android.annotation.SuppressLint("MissingPermission")
    private fun startTracking() {
        if (!hasPermission()) return // denied: navigation stays on the OBD arrow path
        stopTracking()
        if (tryStartFused()) return
        startPlatform()
    }

    /** Fused provider when Play Services is present; false when it is not usable. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun tryStartFused(): Boolean {
        return try {
            val availability = com.google.android.gms.common.GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this)
            if (availability != com.google.android.gms.common.ConnectionResult.SUCCESS) return false
            val client = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(this)
            val request = com.google.android.gms.location.LocationRequest.Builder(
                com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY,
                UPDATE_INTERVAL_MS,
            ).setMinUpdateDistanceMeters(MIN_DISTANCE_M).build()
            val callback = object : com.google.android.gms.location.LocationCallback() {
                override fun onLocationResult(result: com.google.android.gms.location.LocationResult) {
                    result.lastLocation?.let(::publish)
                }
            }
            // seed from the last known fix so the arrow never waits on a cold start
            client.lastLocation.addOnSuccessListener { it?.let(::publish) }
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            fusedClient = client
            fusedCallback = callback
            updateNotification("Tracking GPS")
            true
        } catch (_: Exception) {
            // NoClassDefFoundError and friends on Play-less devices: platform path below
            false
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startPlatform() {
        val manager = getSystemService(LocationManager::class.java) ?: return
        val provider = when {
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> return
        }
        manager.getLastKnownLocation(provider)?.let(::publish)
        manager.requestLocationUpdates(provider, UPDATE_INTERVAL_MS, MIN_DISTANCE_M, platformListener)
        platformManager = manager
        updateNotification("Tracking GPS")
    }

    private fun stopTracking() {
        fusedCallback?.let { cb -> fusedClient?.removeLocationUpdates(cb) }
        fusedClient = null
        fusedCallback = null
        platformManager?.removeUpdates(platformListener)
        platformManager = null
    }

    private fun publish(location: Location) {
        RouteState.navLat = location.latitude
        RouteState.navLon = location.longitude
        RouteState.navAccuracyM = if (location.hasAccuracy()) location.accuracy else Float.MAX_VALUE
        RouteState.navFixTimeMs = System.currentTimeMillis()
    }

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "Navigation GPS", NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("MG4 Planner — navigation")
            .setContentText(text)
            .setContentIntent(pi)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "com.mg4.routeplanner.location.START"
        const val ACTION_STOP = "com.mg4.routeplanner.location.STOP"
        private const val CHANNEL_ID = "nav_location"
        private const val NOTIFICATION_ID = 2
        const val UPDATE_INTERVAL_MS = 2000L
        const val MIN_DISTANCE_M = 5f

        /** fixes older than this are never rendered as live */
        const val MAX_FIX_AGE_MS = 15_000L

        /** pure staleness gate over wall-clock ms (JVM-testable without Android) */
        fun isNavFixLive(nowMs: Long, fixTimeMs: Long, maxAgeMs: Long = MAX_FIX_AGE_MS): Boolean =
            fixTimeMs > 0 && nowMs - fixTimeMs <= maxAgeMs

        fun start(context: Context) {
            context.startForegroundService(Intent(context, NavLocationService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, NavLocationService::class.java).setAction(ACTION_STOP))
        }
    }
}
