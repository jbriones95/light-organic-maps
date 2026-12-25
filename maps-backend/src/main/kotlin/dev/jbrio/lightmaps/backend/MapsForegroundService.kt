package dev.jbrio.lightmaps.backend

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log

/**
 * Keeps location, guidance and the Light Car map stream alive while the Maps
 * UI is in the background or the phone screen is off.
 */
class MapsForegroundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private val renewWakeLock = Runnable { acquireWakeLock() }

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Navigation",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Navigation and car map status"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    // Held only for a bounded window and renewed while the service is alive,
    // so a stuck foreground service cannot keep the CPU awake indefinitely.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_maps_notification)
            .setContentTitle("Light Organic Maps")
            .setContentText("Navigation or car map active")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_NAVIGATION)
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch != null) {
            val pending = PendingIntent.getActivity(
                this,
                0,
                launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.setContentIntent(pending)
        }
        try {
            startForeground(
                NOTIFICATION_ID,
                builder.build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (error: Throwable) {
            Log.w(TAG, "Could not enter foreground: ${error.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        acquireWakeLock()
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        try {
            val power = getSystemService(PowerManager::class.java)
            val lock = wakeLock ?: power.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "LightOrganicMaps:navigation",
            ).apply {
                setReferenceCounted(false)
            }.also { wakeLock = it }
            if (lock.isHeld) lock.release()
            lock.acquire(WAKELOCK_TIMEOUT_MS)
            handler.removeCallbacks(renewWakeLock)
            handler.postDelayed(renewWakeLock, WAKELOCK_RENEW_MS)
        } catch (error: Throwable) {
            Log.w(TAG, "Could not hold navigation wake lock: ${error.message}")
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(renewWakeLock)
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        OrganicMapsBackend.onBackgroundServiceStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "LightMapsService"
        private const val CHANNEL_ID = "light_maps_navigation"
        private const val NOTIFICATION_ID = 1201
        private const val WAKELOCK_TIMEOUT_MS = 10 * 60 * 1000L
        private const val WAKELOCK_RENEW_MS = 5 * 60 * 1000L
    }
}
