package dev.jbrio.lightmaps.backend

import android.util.Log
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.MapStyle

/** Backend services the map style controller needs. */
internal interface MapStyleHost {
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun hasCarProjector(): Boolean
    fun pulseCarProjector()
}

/** Applies the phone and projected-car tone palettes to the Organic Maps engine. */
internal class MapStyleController(private val host: MapStyleHost) {
    fun prepareMapStyle() {
        apply(styleFor(host.snapshot().mapTone))
    }

    fun prepareCarMapStyle() {
        apply(styleForCar(host.snapshot().mapTone))
    }

    fun applyPhoneMapStyle() {
        apply(styleFor(host.snapshot().mapTone))
    }

    fun setTone(tone: MapTone) {
        if (host.snapshot().mapTone == tone) return
        host.updateSnapshot { it.copy(mapTone = tone) }
        apply(if (host.hasCarProjector()) styleForCar(tone) else styleFor(tone))
        host.pulseCarProjector()
    }

    private fun apply(style: MapStyle) {
        runCatching {
            if (Map.isEngineCreated()) {
                if (MapStyle.get() != style) MapStyle.set(style)
            } else {
                MapStyle.mark(style)
            }
        }.onFailure { Log.w(TAG, "Could not apply map style: ${it.message}") }
    }

    private fun styleFor(tone: MapTone): MapStyle = when (tone) {
        MapTone.Dark -> MapStyle.Dark
        MapTone.Clear -> MapStyle.Clear
    }

    /**
     * Organic Maps/CoMaps' Android Auto theme uses VehicleDark/VehicleClear
     * (higher-contrast road styling) for the car display.
     */
    private fun styleForCar(tone: MapTone): MapStyle = when (tone) {
        MapTone.Dark -> MapStyle.VehicleDark
        MapTone.Clear -> MapStyle.VehicleClear
    }

    private companion object {
        const val TAG = "LightMaps"
    }
}
