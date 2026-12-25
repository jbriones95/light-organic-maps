package dev.jbrio.lightmaps.backend

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.OrganicMaps
import app.organicmaps.sdk.search.SearchEngine
import app.organicmaps.sdk.util.Config
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * Process-wide bridge between the Light Maps UI / Light Car endpoint and the
 * Organic Maps SDK. All public methods and callbacks run on the main thread:
 * Organic Maps requires it, as do Light's tool screens and the car service.
 */
object OrganicMapsBackend {
    private const val TAG = "LightMaps"
    private const val PREFS = "light_maps"
    private const val KEY_VOICE_GUIDANCE = "voice_guidance"

    private val _state = MutableStateFlow(MapsSnapshot())
    /** Full compatibility snapshot for the car endpoint and cross-cutting reads. */
    val state: StateFlow<MapsSnapshot> = _state.asStateFlow()

    // Narrow, distinct projections so screens only recompose for what they read.
    private val stateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private fun <T> narrow(select: (MapsSnapshot) -> T): StateFlow<T> = _state
        .map(select)
        .distinctUntilChanged()
        .stateIn(stateScope, SharingStarted.Eagerly, select(_state.value))

    val location: StateFlow<LocationSnapshot> = narrow { it.toLocationSnapshot() }
    val locationStatus: StateFlow<LocationStatus> = narrow { it.toLocationStatus() }
    val navigation: StateFlow<NavigationSnapshot> = narrow { it.toNavigationSnapshot() }
    val places: StateFlow<PlacesSnapshot> = narrow { it.toPlacesSnapshot() }
    val projection: StateFlow<ProjectionSnapshot> = narrow { it.toProjectionSnapshot() }
    val settings: StateFlow<SettingsSnapshot> = narrow { it.toSettingsSnapshot() }
    val searchState: StateFlow<SearchState> = narrow { it.search }
    val offlineState: StateFlow<OfflineState> = narrow { it.offline }
    val noticeState: StateFlow<String?> = narrow { it.notice }

    private var context: Context? = null
    private var prefs: SharedPreferences? = null
    private val placeStore = PlaceStore(
        read = { key -> prefs?.getString(key, null) },
        write = { key, value -> prefs?.edit()?.putString(key, value)?.apply() },
    )
    private var organicMaps: OrganicMaps? = null
    private var initializing = false
    private var uiVisible = false
    private var processLifecycleRegistered = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val locationController: LocationController = LocationController(object : LocationHost {
        override fun appContext(): Context? = context
        override fun maps(): OrganicMaps? = organicMaps
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) =
            this@OrganicMapsBackend.zoomTo(lat, lon, zoom)
        override fun onLocationFix(point: LatLon, moving: Boolean) {
            carProjection.followForLocation(point, moving)
            routeController.onLocationFix()
        }
    })

    private val voiceGuidance: VoiceGuidanceController = VoiceGuidanceController(
        readEnabled = { prefs?.getBoolean(KEY_VOICE_GUIDANCE, true) ?: true },
        writeEnabled = { enabled -> prefs?.edit()?.putBoolean(KEY_VOICE_GUIDANCE, enabled)?.apply() },
        updateSnapshot = { transform -> _state.update(transform) },
    )

    private val routeController: RouteController = RouteController(object : RouteHost {
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun locationPermitted(): Boolean = locationController.isPermitted
        override fun resumeLocation() = locationController.resumeIfPermitted()
        override fun pauseLocationForProbe() = locationController.pauseForProbe()
        override fun resumeLocationAfterProbe() = locationController.resumeAfterProbe()
        override fun speakGuidance() = voiceGuidance.speak()
        override fun stopVoiceGuidance() = voiceGuidance.stop()
        override fun onCarNavigating(value: Boolean) = carProjection.setNavigating(value)
        override fun onCarNavigationEnded() = carProjection.onNavigationEnded()
        override fun pulseCarProjector() = carProjection.pulse()
        override fun updateBackgroundService() = this@OrganicMapsBackend.updateBackgroundService()
        override fun stopLocationIfHiddenAndIdle() {
            if (!uiVisible && !carProjection.hasProjector && !carProjection.isWanted) {
                locationController.pause()
            }
        }
    })

    private val offlineRegions: OfflineRegionController = OfflineRegionController(object : OfflineRegionHost {
        override fun appContext(): Context? = context
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun refreshNavigationInfo() = routeController.refreshNavigationInfo()
    })

    private val mapStyle: MapStyleController = MapStyleController(object : MapStyleHost {
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun hasCarProjector(): Boolean = carProjection.hasProjector
        override fun pulseCarProjector() = carProjection.pulse()
    })

    private val carProjection: CarProjectionController = CarProjectionController(object : CarProjectionHost {
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun appContext(): Context? = context
        override fun maps(): OrganicMaps? = organicMaps
        override fun isUiVisible(): Boolean = uiVisible
        override fun resumeLocation() = locationController.resumeIfPossible()
        override fun prepareCarMapStyle() = mapStyle.prepareCarMapStyle()
        override fun applyPhoneMapStyle() = mapStyle.applyPhoneMapStyle()
        override fun updateBackgroundService() = this@OrganicMapsBackend.updateBackgroundService()
        override fun detachPhoneMapViews() {
            OrganicMapHostHolder.detachForProjection()
        }
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) =
            this@OrganicMapsBackend.zoomTo(lat, lon, zoom)
    })

    private val searchController: SearchController = SearchController(object : SearchHost {
        override fun appContext(): Context? = context
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun isLocationPermitted(): Boolean = locationController.isPermitted
        override fun savedPosition(): LatLon? = locationController.savedPosition()
        override fun rememberPlace(place: LightPlace) = this@OrganicMapsBackend.rememberPlace(place)
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) =
            this@OrganicMapsBackend.zoomTo(lat, lon, zoom)
        override fun stopNavigation() = routeController.stopNavigation()
        override fun cancelPlanning() = routeController.cancelPlanning()
        override fun clearPendingRoute() = routeController.clearPendingRoute()
        override fun requestRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) =
            routeController.requestRoute(destination, profile, autoStart)
    })

    private val backgroundService: BackgroundServiceController = BackgroundServiceController(object : BackgroundServiceHost {
        override fun appContext(): Context? = context
        override fun snapshot(): MapsSnapshot = _state.value
        override fun locationPermitted(): Boolean = locationController.isPermitted
        override fun carProjectionWanted(): Boolean = carProjection.isWanted
    })

    private val carCommands: CarCommandController = CarCommandController(object : CarCommandHost {
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun startCarProjection() = this@OrganicMapsBackend.startCarProjection()
        override fun stopCarProjection() = this@OrganicMapsBackend.stopCarProjection()
        override fun handleCarSelectResult(index: Int) = this@OrganicMapsBackend.handleCarSelectResult(index)
        override fun startNavigation(): Boolean = this@OrganicMapsBackend.startNavigation()
        override fun stopNavigation() = this@OrganicMapsBackend.stopNavigation()
        override fun requestRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) =
            this@OrganicMapsBackend.requestRoute(destination, profile, autoStart)
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) =
            this@OrganicMapsBackend.zoomTo(lat, lon, zoom)
    })

    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            onUiShown()
        }

        override fun onStop(owner: LifecycleOwner) {
            onUiHidden()
        }
    }

    // ------------------------------------------------------------- lifecycle

    /** Creates the Organic Maps framework and starts asynchronous map loading. Main thread only. */
    fun initialize(appContext: Context) {
        if (initializing || organicMaps != null) return
        initializing = true
        val ctx = appContext.applicationContext
        context = ctx
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // A headless start (Light Car binding the service first) still needs to
        // know whether location was already allowed by the user.
        locationController.loadPermission(ctx)
        if (!processLifecycleRegistered) {
            processLifecycleRegistered = true
            ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
        }
        voiceGuidance.load()
        placeStore.load()
        val restoredRecents = placeStore.recents()
        val restoredFavorites = placeStore.favorites()
        _state.update {
            it.copy(
                recents = restoredRecents,
                favorites = restoredFavorites,
            )
        }
        try {
            val (versionCode, versionName) = runCatching {
                val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                info.longVersionCode.toInt() to (info.versionName ?: "0.0.0")
            }.getOrDefault(1 to "0.0.0")
            val om = OrganicMaps(
                ctx,
                "lightmaps",
                ctx.packageName,
                versionCode,
                versionName,
            )
            organicMaps = om
            locationController.attach(om)
            om.init()
            om.mapsReadiness.runWhenReady {
                onMapsReady(om)
            }
        } catch (error: IOException) {
            initializing = false
            organicMaps = null
            Log.e(TAG, "Organic Maps init failed", error)
            _state.update {
                it.copy(
                    backendReady = false,
                    backendError = "Organic Maps could not start: ${error.message ?: "storage unavailable"}",
                )
            }
        } catch (error: RuntimeException) {
            initializing = false
            organicMaps = null
            Log.e(TAG, "Organic Maps init failed", error)
            _state.update {
                it.copy(
                    backendReady = false,
                    backendError = "Organic Maps could not start: ${error.message ?: "unexpected error"}",
                )
            }
        }
    }

    private fun onMapsReady(om: OrganicMaps) {
        Log.i(TAG, "Organic Maps maps ready")
        SearchEngine.INSTANCE.addListener(searchController.listener)
        SearchEngine.INSTANCE.addMapListener(offlineRegions.mapSearchListener)
        Config.TTS.setAnnounceStreets(true)
        voiceGuidance.applySetting()
        offlineRegions.subscribeToStorage()
        routeController.attach()
        _state.update {
            it.copy(
                backendReady = true,
                backendError = null,
                componentReady = true,
                mapTone = it.mapTone,
            )
        }
        offlineRegions.refreshAll()
        // A permission answer can arrive before Organic Maps finishes loading;
        // start location now that the backend is ready if the UI or car needs it.
        if (locationController.isPermitted && (uiVisible || carProjection.isWanted)) {
            locationController.resumeIfPossible()
        }
        // Pick up a route that was already planned before the UI attached.
        routeController.restoreAndSync()
        // Light Car may have opened the projected map page while Organic Maps
        // was still loading its map data.
        if (carProjection.isWanted) carProjection.ensureProjector()
        updateBackgroundService()
    }

    // ------------------------------------------------------- car map projection

    /** Light Car opened the Maps page: start rendering frames for the car screen. */
    fun startCarProjection() = carProjection.startProjection()

    /** Light Car left the Maps page. Keep the engine alive only while navigating. */
    fun stopCarProjection() = carProjection.stopProjection()

    /** Light Car unbound from the app service: stop projecting and release its resources. */
    fun onCarClientDisconnected() = carProjection.onClientDisconnected()

    /** Latest projected map frame for the Light Car state reply. */
    fun carMapFrame(): CarMapFrame? = carProjection.frame()

    private fun pulseCarProjector() = carProjection.pulse()

    /**
     * Visible map area as fractions of the projected frame, sent by Light Car
     * from its layout (guidance band / bottom bar excluded).
     */
    fun setCarViewport(left: Float, top: Float, right: Float, bottom: Float) =
        carProjection.setViewport(left, top, right, bottom)

    /** Pan the projected car map; deltas are fractions of the projected frame. */
    fun carMapScroll(dx: Float, dy: Float) = carProjection.scroll(dx, dy)

    /** Pinch-zoom the projected car map around a normalized focus point. */
    fun carMapScale(factor: Float, focusX: Float, focusY: Float) =
        carProjection.scale(factor, focusX, focusY)

    /**
     * Recenter/cycle the map location mode from the projected screen. Organic
     * Maps' Android Auto renderer uses LocationState.nativeSwitchToNextMode()
     * for its location button; double-tap on Light Car's map does the same.
     */
    fun carMapLocate() = carProjection.locate()

    /** The full phone map is about to attach its own surface; pause the car surface. */
    fun onMapScreenShown() = carProjection.onMapScreenShown()

    /** The phone map page is hidden; resume projected frames if the car asked. */
    fun onMapScreenHidden() = carProjection.onMapScreenHidden()

    /** First frame from the off-screen projector: phone map views now yield the surface. */
    fun onCarProjectorFramePublished() = carProjection.onProjectorFramePublished()

    /** Called when the off-screen car map has finished rendering initialization. */
    fun onCarProjectorReady() = carProjection.onProjectorReady()

    /** Map renderer was just created by [OrganicMapHost]. */
    fun onRendererCreated() {
        if (_state.value.rendererReady) {
            locationController.resumeIfPossible()
            return
        }
        _state.update { it.copy(rendererReady = true) }
        locationController.resumeIfPossible()
    }

    /** Called by the host before constructing a MapView so the preferred tone is used. */
    fun prepareMapStyle() = mapStyle.prepareMapStyle()

    fun setMapTone(tone: MapTone) = mapStyle.setTone(tone)

    fun setVoiceGuidanceEnabled(enabled: Boolean) = voiceGuidance.setEnabled(enabled)

    internal fun onBackgroundServiceStopped() = backgroundService.onServiceStopped()

    /** Keeps location and car projection alive when the app is in the background. */
    private fun updateBackgroundService() = backgroundService.update()

    internal fun organicMapsInstance(): OrganicMaps? = organicMaps

    /** Called once when rendering initialization has finished (safe to move the map). */
    fun onRendererInitialized() {
        val snapshot = _state.value
        if (snapshot.initialViewApplied) return
        val position = snapshot.myPosition ?: return
        _state.update { it.copy(initialViewApplied = true) }
        zoomTo(position.lat, position.lon, 14)
    }

    /** Keeps the visible phone screen's guidance fresh between location fixes. */
    fun refreshForPoll() {
        routeController.refreshForPoll()
    }

    // --------------------------------------------------------------- location

    /** Called by the UI after Light's permission proxy reports the location permission state. */
    fun onLocationPermissionChanged(granted: Boolean) {
        locationController.onPermissionChanged(granted)
        updateBackgroundService()
    }

    /** The Maps UI went to the background: stop GPS unless guidance or the car needs it. */
    fun onUiHidden() {
        uiVisible = false
        if (!_state.value.isNavigating && !carProjection.hasProjector) {
            locationController.pause()
        }
        updateBackgroundService()
        if (carProjection.isWanted) carProjection.ensureProjector()
    }

    /** The Maps UI came back to the foreground. */
    fun onUiShown() {
        uiVisible = true
        locationController.resumeIfPossible()
        updateBackgroundService()
    }

    /**
     * Centers the map on the user's position. Returns false when location is not
     * available yet; the caller can then animate its "locating" state.
     */
    fun locateMe(): Boolean = locationController.locateMe()

    /** Ask for one zoom when the first fix arrives. */
    fun locateWhenFixArrives() = locationController.locateWhenFixArrives()

    private fun zoomTo(lat: Double, lon: Double, zoom: Int = 15) {
        // Snap rather than animate: e-ink and car projection frame pacing make
        // animated flyovers during startup and selection look rough.
        runCatching { Framework.nativeZoomToPoint(lat, lon, zoom, false) }
            .onFailure { Log.w(TAG, "Could not move map: ${it.message}") }
        pulseCarProjector()
    }

    // ----------------------------------------------------------------- search

    /** Runs an offline place search using installed Organic Maps regions. */
    fun search(query: String) {
        searchController.search(query)
    }

    /** Search requested from the projected car screen (allowed while navigating). */
    fun handleCarSearch(query: String) {
        searchController.searchFromCar(query)
    }

    /** Light Car tapped a search result: select it, route from here, and start guidance. */
    fun handleCarSelectResult(index: Int) {
        searchController.handleCarSelectResult(index)
    }

    /** Leaves an in-progress search and returns the panel to its normal state. */
    fun clearSearch() {
        searchController.clear()
    }

    /** Refreshes the downloaded-region list; called when the Offline maps page opens. */
    fun refreshOffline() {
        offlineRegions.refreshAll()
    }

    /** Selects a result from the current search snapshot and moves the map to it. */
    fun selectSearchHit(hit: SearchHit) {
        searchController.selectSearchHit(hit)
    }

    /** Selects a recent destination without rerunning search. */
    fun selectRecent(place: LightPlace) {
        if (_state.value.isNavigating) return
        if (_state.value.isPlanning) routeController.cancelPlanning()
        routeController.clearPendingRoute()
        _state.update {
            it.copy(
                selectedPlace = place,
                search = SearchState.Idle,
                route = RouteState.None,
                sheet = Sheet.None,
                notice = null,
            )
        }
        zoomTo(place.lat, place.lon, 15)
        rememberPlace(place)
    }

    fun clearSelection() {
        if (_state.value.isNavigating) return
        if (_state.value.isPlanning) routeController.cancelPlanning()
        routeController.clearPendingRoute()
        _state.update {
            it.copy(
                selectedPlace = null,
                route = RouteState.None,
                search = SearchState.Idle,
                sheet = Sheet.None,
                notice = null,
            )
        }
    }

    // ---------------------------------------------------------------- recents

    fun openSheet(sheet: Sheet) {
        if (_state.value.isNavigating) return
        _state.update { it.copy(sheet = if (it.sheet == sheet) Sheet.None else sheet, notice = null) }
        if (sheet == Sheet.Offline) offlineRegions.refreshAll()
    }

    fun closeSheet() {
        _state.update { it.copy(sheet = Sheet.None) }
    }

    fun postNotice(message: String) {
        _state.update { it.copy(notice = message) }
    }

    fun zoomIn() {
        runCatching { if (Map.isEngineCreated()) Map.zoomIn() }
            .onFailure { Log.w(TAG, "Zoom in failed: ${it.message}") }
    }

    fun zoomOut() {
        runCatching { if (Map.isEngineCreated()) Map.zoomOut() }
            .onFailure { Log.w(TAG, "Zoom out failed: ${it.message}") }
    }

    fun dismissNotice() {
        _state.update { it.copy(notice = null) }
    }

    fun clearRecents() {
        val updated = placeStore.clearRecents()
        _state.update { it.copy(recents = updated) }
    }

    /** Pins [place] at the top of Favorites, or removes it if it is already saved. */
    fun toggleFavorite(place: LightPlace) {
        val updated = placeStore.toggleFavorite(place, placeId(place.lat, place.lon)) ?: return
        _state.update { it.copy(favorites = updated) }
    }

    private fun rememberPlace(place: LightPlace) {
        val updated = placeStore.remember(place, placeId(place.lat, place.lon))
        _state.update { it.copy(recents = updated) }
    }

    // ------------------------------------------------------------------ route

    /** Plans a route from the current position to [destination]; waits for a fix if needed. */
    fun requestRoute(destination: LightPlace, profile: RouteProfile = RouteProfile.Car, autoStart: Boolean = false) =
        routeController.requestRoute(destination, profile, autoStart)

    fun clearRoute() = routeController.clearRoute()

    fun cycleProfile() = routeController.cycleProfile()

    /** Remembers the travel mode picked on the Directions-style route form. */
    fun setTravelProfile(profile: RouteProfile) = routeController.setTravelProfile(profile)

    /** Switches the planned route profile and rebuilds. */
    fun setRouteProfile(profile: RouteProfile) = routeController.setRouteProfile(profile)

    /** Starts turn-by-turn following for the built route. */
    fun startNavigation(): Boolean = routeController.startNavigation()

    fun stopNavigation() = routeController.stopNavigation()

    fun toggleNavigation() = routeController.toggleNavigation()

    // --------------------------------------------------------------- offline

    fun searchRegions(query: String) = offlineRegions.searchRegions(query)

    fun clearRegionSearch() = offlineRegions.clearRegionSearch()

    fun downloadRegion(regionId: String) = offlineRegions.downloadRegion(regionId)

    fun downloadMissingMaps() = offlineRegions.downloadMissingMaps()

    fun cancelRegionDownload(regionId: String) = offlineRegions.cancelRegionDownload(regionId)

    // -------------------------------------------------------------- car input

    /**
     * Applies a Light Car protocol command. The mapping from state + command to
     * action is pure ([planCarAction]) and shared with the host unit tests.
     */
    fun handleCarCommand(command: String, itemIndex: Int = -1) = carCommands.handle(command, itemIndex)
}
