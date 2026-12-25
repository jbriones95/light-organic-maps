package dev.jbrio.lightmaps.backend

import android.content.Context
import android.content.Intent
import android.util.Log

/** Backend services the navigation foreground-service controller needs. */
internal interface BackgroundServiceHost {
    fun appContext(): Context?
    fun snapshot(): MapsSnapshot
    fun locationPermitted(): Boolean
    fun carProjectionWanted(): Boolean
}

/** Starts and stops the bounded foreground service that keeps guidance alive in the background. */
internal class BackgroundServiceController(private val host: BackgroundServiceHost) {
    private var active = false

    fun onServiceStopped() {
        active = false
    }

    fun update() {
        val ctx = host.appContext() ?: return
        val needed = host.locationPermitted() && (host.snapshot().isNavigating || host.carProjectionWanted())
        if (needed && !active) {
            runCatching {
                ctx.startForegroundService(Intent(ctx, MapsForegroundService::class.java))
                active = true
            }.onFailure { error ->
                active = false
                Log.w(TAG, "Could not start background service: ${error.message}")
            }
        } else if (!needed && active) {
            runCatching { ctx.stopService(Intent(ctx, MapsForegroundService::class.java)) }
            active = false
        }
    }

    private companion object {
        const val TAG = "LightMaps"
    }
}
