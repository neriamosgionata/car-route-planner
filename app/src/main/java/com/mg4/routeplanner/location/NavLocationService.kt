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
import android.os.IBinder
import android.os.Looper
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.mg4.routeplanner.NavFix
import com.mg4.routeplanner.RouteState
import com.mg4.routeplanner.ui.MainActivity

/**
 * Foreground GPS tracking, alive only while navigating (U1).
 */
class NavLocationService : Service() {

    private var fusedClient: FusedLocationProviderClient? = null
    private var fusedCallback: LocationCallback? = null
    private var platformManager: LocationManager? = null
    private val platformListener = LocationListener { publish(it) }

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

    private fun hasPermission(): Boolean = this.hasFineLocation()

    @android.annotation.SuppressLint("MissingPermission")
    private fun startTracking() {
        if (!hasPermission()) return
        stopTracking()
        if (tryStartFused()) return
        startPlatform()
    }

    /** Fused provider when Play Services is present; false when it is not usable. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun tryStartFused(): Boolean {
        return try {
            val availability = GoogleApiAvailability.getInstance()
                .isGooglePlayServicesAvailable(this)
            if (availability != ConnectionResult.SUCCESS) return false
            val client = LocationServices.getFusedLocationProviderClient(this)
            val request = LocationRequest.Builder(
                Priority.PRIORITY_HIGH_ACCURACY,
                UPDATE_INTERVAL_MS,
            ).setMinUpdateDistanceMeters(MIN_DISTANCE_M).build()
            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    result.lastLocation?.let(::publish)
                }
            }
            client.lastLocation.addOnSuccessListener { it?.let(::publish) }
            client.requestLocationUpdates(request, callback, Looper.getMainLooper())
            fusedClient = client
            fusedCallback = callback
            updateNotification("Tracking GPS")
            true
        } catch (_: Throwable) {
            // missing GMS classes on Play-less devices fall through to the platform path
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
        RouteState.navFix = NavFix(
            lat = location.latitude,
            lon = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy else Float.MAX_VALUE,
            fixTimeMs = System.currentTimeMillis(),
        )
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

/** shared fine-location gate for the tracker, the view model, and the map */
internal fun Context.hasFineLocation(): Boolean =
    androidx.core.content.ContextCompat.checkSelfPermission(
        this, android.Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED
