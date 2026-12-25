package dev.jbrio.lightmaps.backend

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.util.Log
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.OrganicMaps
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.location.LocationUtils

/** Backend services the location lifecycle controller needs. */
internal interface LocationHost {
    fun appContext(): Context?
    fun maps(): OrganicMaps?
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun zoomTo(lat: Double, lon: Double, zoom: Int)
    fun onLocationFix(point: LatLon, moving: Boolean)
}

/** Owns GPS permission state, location start/stop and first-fix handling. */
internal class LocationController(private val host: LocationHost) {
    private var permissionGranted = false
    private var pendingLocate = false

    val isPermitted: Boolean get() = permissionGranted

    private val locationListener = LocationListener { location -> onLocation(location) }

    fun loadPermission(context: Context) {
        permissionGranted = hasOrganicMapsLocationPermission(context)
    }

    fun attach(organicMaps: OrganicMaps) {
        organicMaps.locationHelper.addListener(locationListener)
    }

    fun onPermissionChanged(granted: Boolean) {
        permissionGranted = granted
        if (granted) {
            resumeIfPossible()
        } else {
            pause(clearSpeed = false)
        }
    }

    fun resumeIfPermitted() {
        if (permissionGranted) resumeIfPossible()
    }

    fun resumeIfPossible() {
        val om = host.maps() ?: return
        if (!permissionGranted) return
        if (!host.snapshot().backendReady) return
        val ctx = host.appContext() ?: return
        val fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return
        runCatching {
            if (Map.isEngineCreated()) {
                om.locationHelper.resumeLocationInForeground()
            } else {
                // The route form needs a GPS fix before any map surface is
                // opened. LocationHelper.start() handles the no-engine case
                // (NOT_FOLLOW_NO_POSITION); resumeLocationInForeground() would
                // return early until the MapView exists.
                om.locationHelper.start()
            }
            host.updateSnapshot {
                it.copy(
                    locationActive = om.locationHelper.isActive,
                    myPosition = om.locationHelper.savedLocation?.let { location -> LatLon(location.latitude, location.longitude) }
                        ?: it.myPosition,
                )
            }
        }.onFailure { Log.w(TAG, "Could not resume location: ${it.message}") }
    }

    fun pause(clearSpeed: Boolean = true) {
        runCatching { host.maps()?.locationHelper?.stop() }
        host.updateSnapshot {
            if (clearSpeed) it.copy(locationActive = false, speedMps = 0f)
            else it.copy(locationActive = false)
        }
    }

    fun pauseForProbe() {
        runCatching { host.maps()?.locationHelper?.stop() }
    }

    fun resumeAfterProbe() {
        if (permissionGranted) resumeIfPossible()
    }

    fun savedPosition(): LatLon? =
        runCatching { host.maps()?.locationHelper?.savedLocation }.getOrNull()
            ?.let { LatLon(it.latitude, it.longitude) }

    /**
     * Centers the map on the user's position. Returns false when location is not
     * available yet; the caller can then animate its "locating" state.
     */
    fun locateMe(): Boolean {
        val om = host.maps() ?: return false
        if (!permissionGranted || !Map.isEngineCreated()) return false
        resumeIfPossible()
        val position = om.locationHelper.savedLocation
        if (position == null) {
            val known = host.snapshot().myPosition ?: return false
            host.zoomTo(known.lat, known.lon, 15)
            pendingLocate = false
            return true
        }
        host.zoomTo(position.latitude, position.longitude, 15)
        pendingLocate = false
        host.updateSnapshot { it.copy(notice = null) }
        return true
    }

    /** Ask for one zoom when the first fix arrives. */
    fun locateWhenFixArrives() {
        pendingLocate = true
        host.updateSnapshot { it.copy(notice = "Finding your location…") }
        resumeIfPossible()
    }

    private fun onLocation(location: Location) {
        val point = LatLon(location.latitude, location.longitude)
        val hadFix = host.snapshot().myPosition != null
        val active = host.maps()?.locationHelper?.isActive == true
        host.updateSnapshot {
            it.copy(
                myPosition = point,
                locationActive = active,
                initialViewApplied = it.initialViewApplied || (!hadFix && it.rendererReady),
                speedMps = if (location.hasSpeed()) location.speed.coerceAtLeast(0f) else 0f,
            )
        }
        if (!hadFix && host.snapshot().rendererReady) {
            host.zoomTo(point.lat, point.lon, 14)
        }
        if (pendingLocate) {
            pendingLocate = false
            host.zoomTo(point.lat, point.lon, 15)
            host.updateSnapshot { it.copy(notice = null) }
        }
        host.onLocationFix(point, location.hasSpeed() && location.speed > 0.5f)
    }

    private companion object {
        const val TAG = "LightMaps"
    }
}

/** Returns whether Organic Maps has a coarse or fine location permission in this process. */
internal fun hasOrganicMapsLocationPermission(context: Context): Boolean =
    LocationUtils.checkLocationPermission(context)
