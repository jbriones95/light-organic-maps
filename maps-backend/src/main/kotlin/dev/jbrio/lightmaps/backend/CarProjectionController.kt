package dev.jbrio.lightmaps.backend

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.OrganicMaps
import kotlin.math.abs

/** Backend services the car projection controller needs. */
internal interface CarProjectionHost {
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun appContext(): Context?
    fun maps(): OrganicMaps?
    fun isUiVisible(): Boolean
    fun resumeLocation()
    fun prepareCarMapStyle()
    fun applyPhoneMapStyle()
    fun updateBackgroundService()
    fun detachPhoneMapViews()
    fun zoomTo(lat: Double, lon: Double, zoom: Int)
}

/**
 * Owns the off-screen car projector, its latest JPEG frame, viewport and
 * projected-map gestures. All methods run on the main thread except frame
 * publication, which arrives on the projector worker thread.
 */
internal class CarProjectionController(private val host: CarProjectionHost) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var projector: CarMapProjector? = null

    @Volatile
    private var wanted = false
    private var frameRevision = 0
    private val frameLock = Any()

    @Volatile
    private var latestFrame: CarMapFrame? = null
    private var lastPulseLat = Double.NaN
    private var lastPulseLon = Double.NaN
    private var deviceMapVisible = false
    private var viewportLeft = 0f
    private var viewportTop = 0f
    private var viewportRight = 1f
    private var viewportBottom = 1f
    private val startRunnable = Runnable {
        if (wanted && !deviceMapVisible) ensureProjector()
    }

    val isWanted: Boolean get() = wanted
    val hasProjector: Boolean get() = projector != null

    /** Light Car opened the Maps page: start rendering frames for the car screen. */
    fun startProjection() {
        wanted = true
        clearProjectionError()
        ensureProjector()
        host.updateBackgroundService()
    }

    /** Light Car left the Maps page. Keep the engine alive only while navigating. */
    fun stopProjection() {
        wanted = false
        clearProjectionError()
        projector?.setActive(false)
        clearFrame()
        if (!host.snapshot().isNavigating) stopProjectorNow()
        host.updateBackgroundService()
    }

    /** Light Car unbound from the app service: stop projecting and release its resources. */
    fun onClientDisconnected() {
        wanted = false
        clearProjectionError()
        stopProjectorNow()
        host.updateBackgroundService()
    }

    /** Latest projected map frame for the Light Car state reply. */
    fun frame(): CarMapFrame? = latestFrame

    /** Called by the worker thread. */
    private fun publishFrame(jpeg: ByteArray) {
        synchronized(frameLock) {
            // A frame encoded just as the car left the map page must not
            // repopulate the frame cleared by stopProjection().
            if (!wanted) return
            frameRevision += 1
            latestFrame = CarMapFrame(frameRevision, jpeg, CarMapProjector.MIME)
        }
    }

    private fun clearFrame() {
        synchronized(frameLock) {
            latestFrame = null
        }
    }

    private fun clearProjectionError() {
        host.updateSnapshot { snapshot ->
            if (snapshot.carProjectionError == null) snapshot else snapshot.copy(carProjectionError = null)
        }
    }

    private fun reportProjectionError(message: String) {
        host.updateSnapshot { snapshot ->
            if (snapshot.carProjectionError == message) snapshot else snapshot.copy(carProjectionError = message)
        }
    }

    fun pulse() {
        projector?.pulse()
    }

    /** Keeps live-follow cadence while location fixes show real movement. */
    fun followForLocation(point: LatLon, moving: Boolean) {
        val activeProjector = projector ?: return
        val movedEnough = lastPulseLat.isNaN() || lastPulseLon.isNaN() ||
            abs(point.lat - lastPulseLat) > CAR_REST_DEGREES ||
            abs(point.lon - lastPulseLon) > CAR_REST_DEGREES
        if (!moving && !movedEnough) return
        lastPulseLat = point.lat
        lastPulseLon = point.lon
        activeProjector.follow()
    }

    /**
     * Visible map area as fractions of the projected frame, sent by Light Car
     * from its layout (guidance band / bottom bar excluded).
     */
    fun setViewport(left: Float, top: Float, right: Float, bottom: Float) {
        val viewport = CarMapInputPolicy.viewport(left, top, right, bottom) ?: return
        viewportLeft = viewport.left
        viewportTop = viewport.top
        viewportRight = viewport.right
        viewportBottom = viewport.bottom
        projector?.setVisibleArea(viewport.left, viewport.top, viewport.right, viewport.bottom)
        pulse()
    }

    /** Pan the projected car map; deltas are fractions of the projected frame. */
    fun scroll(dx: Float, dy: Float) {
        val scroll = CarMapInputPolicy.scroll(dx, dy)
        if (scroll == null) {
            Log.w(TAG, "Ignored invalid car map scroll: $dx, $dy")
            return
        }
        if (!Map.isEngineCreated()) return
        runCatching {
            Map.onScroll(
                scroll.dx * CarMapProjector.WIDTH,
                scroll.dy * CarMapProjector.HEIGHT,
            )
        }.onFailure { Log.w(TAG, "Car map scroll failed: ${it.message}") }
        pulse()
    }

    /** Pinch-zoom the projected car map around a normalized focus point. */
    fun scale(factor: Float, focusX: Float, focusY: Float) {
        val scale = CarMapInputPolicy.scale(factor, focusX, focusY)
        if (scale == null) {
            Log.w(TAG, "Ignored invalid car map scale: $factor, $focusX, $focusY")
            return
        }
        if (!Map.isEngineCreated()) return
        val x = scale.focusX * CarMapProjector.WIDTH
        val y = scale.focusY * CarMapProjector.HEIGHT
        runCatching { Map.onScale(scale.factor.toDouble(), x.toDouble(), y.toDouble(), false) }
            .onFailure { Log.w(TAG, "Car map scale failed: ${it.message}") }
        pulse()
    }

    /**
     * Recenter/cycle the map location mode from the projected screen. Organic
     * Maps' Android Auto renderer uses LocationState.nativeSwitchToNextMode()
     * for its location button; double-tap on Light Car's map does the same.
     */
    fun locate() {
        if (!Map.isEngineCreated()) return
        host.resumeLocation()
        runCatching { app.organicmaps.sdk.location.LocationState.nativeSwitchToNextMode() }
            .onFailure { Log.w(TAG, "Car map locate failed: ${it.message}") }
        pulse()
    }

    /** The full phone map is about to attach its own surface; pause the car surface. */
    fun onMapScreenShown() {
        deviceMapVisible = true
        mainHandler.removeCallbacks(startRunnable)
        stopProjectorNow()
    }

    /** The phone map page is hidden; resume projected frames if the car asked. */
    fun onMapScreenHidden() {
        deviceMapVisible = false
        if (wanted) {
            // Let the phone MapView finish detaching and the home MapView settle
            // before the car surface switches the shared engine over.
            mainHandler.removeCallbacks(startRunnable)
            mainHandler.postDelayed(startRunnable, 1_200L)
        }
    }

    fun ensureProjector() {
        if (!wanted || !host.snapshot().backendReady) return
        // A backgrounded app has no phone map on screen; a missed hide callback
        // must not block the car projection for the rest of the session.
        if (!host.isUiVisible()) deviceMapVisible = false
        if (deviceMapVisible) return
        val maps = host.maps() ?: return
        val existing = projector
        if (existing != null) {
            existing.setActive(true)
            host.resumeLocation()
            return
        }
        val appContext = host.appContext() ?: return
        // Keep the phone MapView attached until the car surface has produced
        // its first frame: the engine switches surfaces cleanly only while the
        // previous window is still alive, and detaching it first leaves the
        // next surface unable to allocate. The phone MapView is hidden a
        // moment later by onProjectorFramePublished().
        host.prepareCarMapStyle()
        Map.setCarProjectionActive(true)
        clearProjectionError()
        lateinit var newProjector: CarMapProjector
        newProjector = CarMapProjector(
            context = appContext,
            onFrame = { jpeg -> publishFrame(jpeg) },
            onError = { message ->
                mainHandler.post { onProjectorError(newProjector, message) }
            },
        )
        projector = newProjector
        lastPulseLat = Double.NaN
        lastPulseLon = Double.NaN
        newProjector.setActive(true)
        newProjector.setVisibleArea(viewportLeft, viewportTop, viewportRight, viewportBottom)
        newProjector.start()
        newProjector.setNavigating(host.snapshot().isNavigating)
        host.resumeLocation()
    }

    /** Called on the main thread when the current projector reports a failure. */
    private fun onProjectorError(failed: CarMapProjector, message: String) {
        if (projector !== failed) return
        Log.w(TAG, "Car map projector: $message")
        // The failed projector closes itself. Drop it so reopening the car map
        // creates a fresh one instead of reactivating a dead instance.
        stopProjectorNow()
        if (wanted) reportProjectionError(message)
    }

    /** First frame from the off-screen projector: phone map views now yield the surface. */
    fun onProjectorFramePublished() {
        if (projector == null || !wanted) return
        clearProjectionError()
        host.detachPhoneMapViews()
        if (!host.snapshot().carProjectionActive) {
            host.updateSnapshot { it.copy(carProjectionActive = true) }
        }
    }

    fun stopProjectorNow() {
        mainHandler.removeCallbacks(startRunnable)
        val oldProjector = projector
        projector = null
        lastPulseLat = Double.NaN
        lastPulseLon = Double.NaN
        oldProjector?.stop()
        Map.setCarProjectionActive(false)
        clearFrame()
        if (host.snapshot().carProjectionActive) {
            host.updateSnapshot { it.copy(carProjectionActive = false) }
        }
        // The car renderer uses Organic Maps' vehicle style; hand the engine
        // back to the phone tone once the projector releases it.
        if (oldProjector != null && Map.isEngineCreated()) {
            host.applyPhoneMapStyle()
        }
        if (!host.snapshot().isNavigating && !host.isUiVisible()) {
            runCatching { host.maps()?.locationHelper?.stop() }
            host.updateSnapshot { it.copy(locationActive = false, speedMps = 0f) }
        }
    }

    /** Called when the off-screen car map has finished rendering initialization. */
    fun onProjectorReady() {
        if (!wanted) return
        projector?.setVisibleArea(viewportLeft, viewportTop, viewportRight, viewportBottom)
        projector?.pulse()
        val snapshot = host.snapshot()
        if (snapshot.route is RouteState.Navigating) return
        val focus = snapshot.destination ?: snapshot.selectedPlace
        if (focus != null) {
            host.zoomTo(focus.lat, focus.lon, 14)
        } else {
            snapshot.myPosition?.let { host.zoomTo(it.lat, it.lon, 13) }
        }
    }

    fun setNavigating(value: Boolean) {
        projector?.setNavigating(value)
    }

    fun onNavigationEnded() {
        projector?.setNavigating(false)
        if (projector != null) {
            if (wanted) projector?.setActive(true) else stopProjectorNow()
        }
    }

    private companion object {
        const val TAG = "LightMapsCar"
        const val CAR_REST_DEGREES = 0.00005
    }
}
