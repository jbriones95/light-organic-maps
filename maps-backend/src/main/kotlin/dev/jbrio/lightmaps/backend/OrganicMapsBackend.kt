package dev.jbrio.lightmaps.backend

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.MapStyle
import app.organicmaps.sdk.OrganicMaps
import app.organicmaps.sdk.Router
import app.organicmaps.sdk.bookmarks.data.MapObject
import app.organicmaps.sdk.downloader.CountryItem
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.location.LocationUtils
import app.organicmaps.sdk.routing.ResultCodes
import app.organicmaps.sdk.routing.RouteMarkData
import app.organicmaps.sdk.routing.RouteMarkType
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.TransitRouteInfo
import app.organicmaps.sdk.routing.TransitStepInfo
import app.organicmaps.sdk.routing.TransitStepType
import app.organicmaps.sdk.search.MapSearchListener
import app.organicmaps.sdk.search.SearchEngine
import app.organicmaps.sdk.sound.TtsPlayer
import app.organicmaps.sdk.util.Config
import java.io.IOException
import java.util.Locale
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
    private var regionTimestamp = 0L
    private var storageSlot = -1
    private var pendingRoute: LightPlace? = null
    private var pendingProfile = RouteProfile.Car
    private var pendingAutoStart = false
    private var pendingLocate = false
    private var locationPermissionGranted = false
    private var voiceGuidanceEnabled = true
    private var backgroundServiceActive = false
    private var attachedRoutingHost = false
    private var currentRouteProfile = RouteProfile.Car
    private var navPollToken = 0
    private var uiVisible = false
    private var processLifecycleRegistered = false
    private var routeGeneration = 0
    private val stepProbe = RouteStepProbe(object : RouteStepProbeHost {
        override fun routeGeneration(): Int = this@OrganicMapsBackend.routeGeneration
        override fun planningRoute(): RouteState.Planning? = _state.value.route as? RouteState.Planning
        override fun currentPosition(): LatLon? = _state.value.myPosition
        override fun pauseLocation() = pauseLocationForProbe()
        override fun resumeLocation() = resumeLocationAfterProbe()
        override fun publishBuiltRoute(token: Int) = this@OrganicMapsBackend.publishBuiltRoute(token)
    })

    private val mainHandler = Handler(Looper.getMainLooper())
    private val carProjection = CarProjectionController(object : CarProjectionHost {
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun appContext(): Context? = context
        override fun maps(): OrganicMaps? = organicMaps
        override fun isUiVisible(): Boolean = uiVisible
        override fun resumeLocation() = resumeLocationIfPossible()
        override fun prepareCarMapStyle() = this@OrganicMapsBackend.prepareCarMapStyle()
        override fun applyPhoneMapStyle() = applyMapStyle(styleFor(_state.value.mapTone))
        override fun updateBackgroundService() = this@OrganicMapsBackend.updateBackgroundService()
        override fun detachPhoneMapViews() {
            OrganicMapHostHolder.detachForProjection()
        }
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) =
            this@OrganicMapsBackend.zoomTo(lat, lon, zoom)
    })
    private val searchController = SearchController(object : SearchHost {
        override fun appContext(): Context? = context
        override fun snapshot(): MapsSnapshot = _state.value
        override fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot) {
            _state.update(transform)
        }
        override fun isLocationPermitted(): Boolean = locationPermissionGranted
        override fun savedPosition(): LatLon? =
            runCatching { organicMaps?.locationHelper?.savedLocation }.getOrNull()
                ?.let { LatLon(it.latitude, it.longitude) }
        override fun rememberPlace(place: LightPlace) = this@OrganicMapsBackend.rememberPlace(place)
        override fun zoomTo(lat: Double, lon: Double, zoom: Int) =
            this@OrganicMapsBackend.zoomTo(lat, lon, zoom)
        override fun stopNavigation() = this@OrganicMapsBackend.stopNavigation()
        override fun cancelPlanning() = this@OrganicMapsBackend.cancelPlanning()
        override fun clearPendingRoute() {
            pendingRoute = null
            pendingAutoStart = false
        }
        override fun requestRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) =
            this@OrganicMapsBackend.requestRoute(destination, profile, autoStart)
    })
    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            onUiShown()
        }

        override fun onStop(owner: LifecycleOwner) {
            onUiHidden()
        }
    }

    private val routingHost = object : RoutingController.Container {
        override fun showRoutePlan(show: Boolean) = Unit
        override fun showNavigation(show: Boolean) = Unit
        override fun updateMenu() = Unit

        override fun updateBuildProgress(progress: Int, router: Router) {
            // The probe and its internal rebuild are not user-visible planning
            // work. Once the route itself is built, keep the displayed result
            // at 100% instead of restarting the percentage from zero.
            if (stepProbe.isActive || stepProbe.isCompleteFor(routeGeneration)) return
            _state.update { snapshot ->
                val route = snapshot.route
                if (route is RouteState.Planning) {
                    snapshot.copy(
                        route = route.copy(
                            phase = if (route.phase == PlanningPhase.Ready) route.phase else PlanningPhase.Building,
                            progress = if (route.phase == PlanningPhase.Ready) 100 else progress.coerceIn(0, 100),
                            message = "",
                        ),
                    )
                } else snapshot
            }
        }

        override fun onBuiltRoute() {
            if (stepProbe.isActive) return
            val token = routeGeneration
            val route = _state.value.route as? RouteState.Planning ?: return
            if (route.profile == RouteProfile.Transit) {
                // Transit routes are shown as walking and riding legs, not
                // turn-by-turn steps, so no guidance probe is needed.
                stepProbe.useCached(token, emptyList())
                publishBuiltRoute(token)
                return
            }
            if (!stepProbe.isCompleteFor(token)) {
                val points = stepProbe.readPoints()
                val key = stepProbe.cacheKey(route.profile, route.destination.title, points)
                val cached = stepProbe.cached(key)
                if (cached != null) {
                    // Re-planning the same route (for example switching the
                    // profile back): its steps are already known, so skip the
                    // simulated walk and its follow-up rebuild entirely.
                    Log.d(TAG, "Route steps cache hit (${cached.size} steps)")
                    stepProbe.useCached(token, cached)
                    publishBuiltRoute(token)
                    return
                }
                // The route itself is built; keep showing 100% while the hidden
                // probe collects the complete turn list without flashing back.
                markPlanningProgressComplete()
                stepProbe.schedule(token, route.profile, route.destination.title, points)
                return
            }
            publishBuiltRoute(token)
        }

        override fun onNavigationStarted() {
            if (stepProbe.isActive) return
            _state.update { snapshot ->
                val route = snapshot.route
                val destination = snapshot.destination ?: routeDestination(route) ?: return@update snapshot
                val profile = routeProfile(route) ?: currentRouteProfile
                val steps = (route as? RouteState.Planning)?.steps ?: stepProbe.routeSteps
                snapshot.copy(
                    route = RouteState.Navigating(
                        destination = destination,
                        profile = profile,
                        steps = steps,
                    ),
                    sheet = Sheet.None,
                    search = SearchState.Idle,
                    notice = null,
                )
            }
            refreshNavigationInfo()
            carProjection.setNavigating(true)
            updateBackgroundService()
        }

        override fun onNavigationCancelled() {
            if (stepProbe.isActive) return
            finishNavigation("Navigation ended")
        }

        override fun onPlanningCancelled() {
            // clearRoute() and a new search/selection reset the state themselves.
        }

        override fun onCommonBuildError(lastResultCode: Int, lastMissingMaps: Array<String>) {
            val missing = lastMissingMaps.filter { it.isNotBlank() }
            val phase = if (lastResultCode == ResultCodes.NEED_MORE_MAPS || missing.isNotEmpty()) {
                PlanningPhase.NeedsMaps
            } else {
                PlanningPhase.Error
            }
            val message = describeRouteError(lastResultCode, missing)
            _state.update { snapshot ->
                val route = snapshot.route
                if (route is RouteState.Planning) {
                    snapshot.copy(
                        route = route.copy(
                            phase = phase,
                            summary = null,
                            message = message,
                            missingMaps = missing,
                        ),
                        notice = null,
                    )
                } else snapshot
            }
            pendingAutoStart = false
        }

        override fun onNavigationStartFailed() {
            if (stepProbe.isActive) return
            pendingAutoStart = false
            val snapshot = _state.value
            val route = snapshot.route
            if (route is RouteState.Navigating) {
                _state.value = snapshot.copy(
                    route = RouteState.Planning(
                        destination = route.destination,
                        profile = route.profile,
                        phase = PlanningPhase.Ready,
                        summary = route.summary,
                    ),
                    notice = "Navigation could not start",
                )
            }
        }
    }

    private val mapSearchListener = MapSearchListener { results, timestamp, isLast ->
        if (timestamp == regionTimestamp) {
            val options = results.map { result ->
                val item = CountryItem.fill(result.countryId())
                optionFor(result.countryId(), result.matchedString(), item)
            }
            _state.update { snapshot ->
                snapshot.copy(
                    offline = snapshot.offline.copy(
                        matches = options,
                        searching = !isLast,
                        searched = isLast,
                    ),
                )
            }
        }
    }

    private val storageCallback = object : MapManager.StorageCallback {
        override fun onStatusChanged(data: MutableList<MapManager.StorageCallbackData>) {
            refreshDownloadedRegions()
            refreshRegionMatches()
            refreshNavigationInfo()
        }

        override fun onProgress(countryId: String, progress: MapManager.Progress) {
            _state.update { snapshot ->
                val matches = snapshot.offline.matches.map { option ->
                    if (option.id == countryId) {
                        val downloaded = progress.downloadedBytes
                        val total = progress.totalBytes
                        option.copy(
                            downloadedBytes = downloaded,
                            totalBytes = total,
                            progress = if (total > 0) (downloaded * 95.0 / total).toFloat().coerceIn(0f, 95f) else option.progress,
                            status = if (option.status == CountryItem.STATUS_ENQUEUED ||
                                option.status == CountryItem.STATUS_DOWNLOADABLE ||
                                option.status == CountryItem.STATUS_UNKNOWN
                            ) {
                                CountryItem.STATUS_PROGRESS
                            } else {
                                option.status
                            },
                        )
                    } else option
                }
                snapshot.copy(offline = snapshot.offline.copy(matches = matches))
            }
        }
    }

    private val locationListener = LocationListener { location ->
        onLocation(location)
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
        locationPermissionGranted = hasOrganicMapsLocationPermission(ctx)
        if (!processLifecycleRegistered) {
            processLifecycleRegistered = true
            ProcessLifecycleOwner.get().lifecycle.addObserver(processLifecycleObserver)
        }
        voiceGuidanceEnabled = prefs?.getBoolean(KEY_VOICE_GUIDANCE, true) ?: true
        placeStore.load()
        val restoredRecents = placeStore.recents()
        val restoredFavorites = placeStore.favorites()
        _state.update {
            it.copy(
                recents = restoredRecents,
                favorites = restoredFavorites,
                voiceGuidanceEnabled = voiceGuidanceEnabled,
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
            om.locationHelper.addListener(locationListener)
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
        SearchEngine.INSTANCE.addMapListener(mapSearchListener)
        Config.TTS.setAnnounceStreets(true)
        applyVoiceGuidanceSetting()
        if (storageSlot < 0) storageSlot = MapManager.nativeSubscribe(storageCallback)
        if (!attachedRoutingHost) {
            RoutingController.get().attach(routingHost)
            attachedRoutingHost = true
        }
        _state.update {
            it.copy(
                backendReady = true,
                backendError = null,
                componentReady = true,
                mapTone = it.mapTone,
            )
        }
        refreshDownloadedRegions()
        // A permission answer can arrive before Organic Maps finishes loading;
        // start location now that the backend is ready if the UI or car needs it.
        if (locationPermissionGranted && (uiVisible || carProjection.isWanted)) {
            resumeLocationIfPossible()
        }
        // Pick up a route that was already planned before the UI attached.
        try {
            RoutingController.get().restore()
            syncRoutingStateFromController()
        } catch (error: RuntimeException) {
            Log.w(TAG, "No route state to restore: ${error.message}")
        }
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

    private fun pulseCarProjectorForLocation(point: LatLon, moving: Boolean) {
        carProjection.followForLocation(point, moving)
    }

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
            resumeLocationIfPossible()
            return
        }
        _state.update { it.copy(rendererReady = true) }
        resumeLocationIfPossible()
    }

    /** Called by the host before constructing a MapView so the preferred tone is used. */
    fun prepareMapStyle() {
        applyMapStyle(styleFor(_state.value.mapTone))
    }

    private fun applyMapStyle(style: MapStyle) {
        runCatching {
            if (Map.isEngineCreated()) {
                if (MapStyle.get() != style) MapStyle.set(style)
            } else {
                MapStyle.mark(style)
            }
        }.onFailure { Log.w(TAG, "Could not apply map style: ${it.message}") }
    }

    /**
     * Organic Maps/CoMaps' Android Auto theme uses VehicleDark/VehicleClear
     * (higher-contrast road styling) for the car display.
     */
    private fun prepareCarMapStyle() {
        applyMapStyle(styleForCar(_state.value.mapTone))
    }

    fun setMapTone(tone: MapTone) {
        if (_state.value.mapTone == tone) return
        _state.update { it.copy(mapTone = tone) }
        applyMapStyle(if (carProjection.hasProjector) styleForCar(tone) else styleFor(tone))
        pulseCarProjector()
    }

    fun setVoiceGuidanceEnabled(enabled: Boolean) {
        if (voiceGuidanceEnabled == enabled) return
        voiceGuidanceEnabled = enabled
        prefs?.edit()?.putBoolean(KEY_VOICE_GUIDANCE, enabled)?.apply()
        _state.update { it.copy(voiceGuidanceEnabled = enabled) }
        applyVoiceGuidanceSetting()
        if (!enabled) stopVoiceGuidance()
    }

    private fun applyVoiceGuidanceSetting() {
        runCatching { TtsPlayer.setEnabled(voiceGuidanceEnabled) }
            .onFailure { Log.w(TAG, "Could not update voice guidance: ${it.message}") }
    }

    private fun speakGuidance() {
        if (!voiceGuidanceEnabled) return
        val announcements = runCatching {
            Framework.nativeGenerateNotifications(Config.TTS.getAnnounceStreets())
        }.onFailure {
            Log.w(TAG, "Could not generate voice guidance: ${it.message}")
        }.getOrNull() ?: return
        if (announcements.isEmpty()) return
        Log.d(TAG, "Voice guidance (${TtsPlayer.getState()}): ${announcements.joinToString(" | ")}")
        runCatching { TtsPlayer.INSTANCE.playTurnNotifications(announcements) }
            .onFailure { Log.w(TAG, "Voice guidance failed: ${it.message}") }
    }

    private fun stopVoiceGuidance() {
        runCatching { TtsPlayer.INSTANCE.stop() }
    }

    internal fun onBackgroundServiceStopped() {
        backgroundServiceActive = false
    }

    private fun needsBackgroundService(): Boolean =
        locationPermissionGranted && (_state.value.isNavigating || carProjection.isWanted)

    /** Keeps location and car projection alive when the app is in the background. */
    private fun updateBackgroundService() {
        val ctx = context ?: return
        val needed = needsBackgroundService()
        if (needed && !backgroundServiceActive) {
            runCatching {
                ctx.startForegroundService(Intent(ctx, MapsForegroundService::class.java))
                backgroundServiceActive = true
            }.onFailure { error ->
                backgroundServiceActive = false
                Log.w(TAG, "Could not start background service: ${error.message}")
            }
        } else if (!needed && backgroundServiceActive) {
            runCatching { ctx.stopService(Intent(ctx, MapsForegroundService::class.java)) }
            backgroundServiceActive = false
        }
    }

    private fun styleFor(tone: MapTone): MapStyle = when (tone) {
        MapTone.Dark -> MapStyle.Dark
        MapTone.Clear -> MapStyle.Clear
    }

    private fun styleForCar(tone: MapTone): MapStyle = when (tone) {
        MapTone.Dark -> MapStyle.VehicleDark
        MapTone.Clear -> MapStyle.VehicleClear
    }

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
        val snapshot = _state.value
        if (snapshot.isNavigating && !snapshot.locationActive) refreshNavigationInfo()
    }

    // --------------------------------------------------------------- location

    /** Called by the UI after Light's permission proxy reports the location permission state. */
    fun onLocationPermissionChanged(granted: Boolean) {
        locationPermissionGranted = granted
        if (granted) {
            resumeLocationIfPossible()
        } else {
            runCatching { organicMaps?.locationHelper?.stop() }
            _state.update { it.copy(locationActive = false) }
        }
        updateBackgroundService()
    }

    /** The Maps UI went to the background: stop GPS unless guidance or the car needs it. */
    fun onUiHidden() {
        uiVisible = false
        if (!_state.value.isNavigating && !carProjection.hasProjector) {
            runCatching { organicMaps?.locationHelper?.stop() }
            _state.update { it.copy(locationActive = false, speedMps = 0f) }
        }
        updateBackgroundService()
        if (carProjection.isWanted) carProjection.ensureProjector()
    }

    /** The Maps UI came back to the foreground. */
    fun onUiShown() {
        uiVisible = true
        if (locationPermissionGranted) resumeLocationIfPossible()
        updateBackgroundService()
    }

    private fun resumeLocationIfPossible() {
        val om = organicMaps ?: return
        if (!locationPermissionGranted) return
        if (!_state.value.backendReady) return
        val ctx = context ?: return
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
            _state.update {
                it.copy(
                    locationActive = om.locationHelper.isActive,
                    myPosition = om.locationHelper.savedLocation?.let { location -> LatLon(location.latitude, location.longitude) }
                        ?: it.myPosition,
                )
            }
        }.onFailure { Log.w(TAG, "Could not resume location: ${it.message}") }
    }

    /**
     * Centers the map on the user's position. Returns false when location is not
     * available yet; the caller can then animate its "locating" state.
     */
    fun locateMe(): Boolean {
        val om = organicMaps ?: return false
        if (!locationPermissionGranted || !Map.isEngineCreated()) return false
        resumeLocationIfPossible()
        val position = om.locationHelper.savedLocation
        if (position == null) {
            val known = _state.value.myPosition ?: return false
            zoomTo(known.lat, known.lon, 15)
            pendingLocate = false
            return true
        }
        zoomTo(position.latitude, position.longitude, 15)
        pendingLocate = false
        _state.update { it.copy(notice = null) }
        return true
    }

    /** Ask for one zoom when the first fix arrives. */
    fun locateWhenFixArrives() {
        pendingLocate = true
        _state.update { it.copy(notice = "Finding your locationâ€¦") }
        resumeLocationIfPossible()
    }

    private fun onLocation(location: Location) {
        val point = LatLon(location.latitude, location.longitude)
        val hadFix = _state.value.myPosition != null
        _state.update {
            it.copy(
                myPosition = point,
                locationActive = organicMaps?.locationHelper?.isActive == true,
                initialViewApplied = it.initialViewApplied || (!hadFix && it.rendererReady),
                speedMps = if (location.hasSpeed()) location.speed.coerceAtLeast(0f) else 0f,
            )
        }
        pulseCarProjectorForLocation(
            point,
            moving = location.hasSpeed() && location.speed > 0.5f,
        )
        if (!hadFix && _state.value.rendererReady) {
            zoomTo(point.lat, point.lon, 14)
        }
        if (pendingLocate) {
            pendingLocate = false
            zoomTo(point.lat, point.lon, 15)
            _state.update { it.copy(notice = null) }
        }
        val waitingFor = pendingRoute
        if (waitingFor != null) {
            pendingRoute = null
            prepareRoute(waitingFor, pendingProfile, pendingAutoStart)
        }
        if (_state.value.isNavigating) speakGuidance()
        refreshNavigationInfo()
    }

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
        refreshDownloadedRegions()
        refreshRegionMatches()
    }

    /** Selects a result from the current search snapshot and moves the map to it. */
    fun selectSearchHit(hit: SearchHit) {
        searchController.selectSearchHit(hit)
    }

    /** Selects a recent destination without rerunning search. */
    fun selectRecent(place: LightPlace) {
        if (_state.value.isNavigating) return
        if (_state.value.isPlanning) cancelPlanning()
        pendingRoute = null
        pendingAutoStart = false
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
        if (_state.value.isPlanning) cancelPlanning()
        pendingRoute = null
        pendingAutoStart = false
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
        if (sheet == Sheet.Offline) refreshDownloadedRegions()
    }

    fun closeSheet() {
        _state.update { it.copy(sheet = Sheet.None) }
    }

    fun postNotice(message: String) {
        _state.update { it.copy(notice = message) }
    }

    fun zoomIn() {
        runCatching { if (Map.isEngineCreated()) app.organicmaps.sdk.Map.zoomIn() }
            .onFailure { Log.w(TAG, "Zoom in failed: ${it.message}") }
    }

    fun zoomOut() {
        runCatching { if (Map.isEngineCreated()) app.organicmaps.sdk.Map.zoomOut() }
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
    fun requestRoute(destination: LightPlace, profile: RouteProfile = RouteProfile.Car, autoStart: Boolean = false) {
        val snapshot = _state.value
        if (snapshot.isNavigating) return
        if (!snapshot.backendReady) {
            _state.update { it.copy(notice = "Maps are still loading") }
            return
        }
        if (!locationPermissionGranted) {
            _state.update {
                it.copy(
                    selectedPlace = destination,
                    notice = "Turn on location to plan a route",
                )
            }
            return
        }
        if (snapshot.myPosition == null) {
            pendingRoute = destination
            pendingProfile = profile
            pendingAutoStart = autoStart && profile != RouteProfile.Transit
            _state.update {
                it.copy(
                    selectedPlace = destination,
                    sheet = Sheet.None,
                    notice = "Finding your locationâ€¦",
                )
            }
            resumeLocationIfPossible()
            return
        }
        prepareRoute(destination, profile, autoStart)
    }

    private fun prepareRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) {
        val position = _state.value.myPosition ?: return
        val interruptedProbe = stepProbe.isActive
        currentRouteProfile = profile
        pendingAutoStart = autoStart && profile != RouteProfile.Transit
        routeGeneration += 1
        stepProbe.resetRoute()
        val start = MapObject.createMapObject(
            MapObject.MY_POSITION,
            "My location",
            "",
            position.lat,
            position.lon,
        )
        val end = MapObject.createMapObject(
            MapObject.POI,
            destination.title,
            destination.detailText,
            destination.lat,
            destination.lon,
        )
        _state.update {
            it.copy(
                selectedPlace = destination,
                sheet = Sheet.None,
                search = SearchState.Idle,
                route = RouteState.Planning(
                    destination = destination,
                    profile = profile,
                    phase = PlanningPhase.Building,
                    progress = 0,
                ),
                notice = null,
            )
        }
        val prepared = runCatching {
            RoutingController.get().prepare(start, end, routerFor(profile))
        }
        if (interruptedProbe) {
            // prepare() cancelled the probe's temporary navigation while its
            // active guard was still set, so its cancel callback was ignored.
            // Release the probe and put the real fix back for the new route.
            stepProbe.deactivate()
            stepProbe.restoreRealPosition()
            resumeLocationAfterProbe()
        }
        prepared.onFailure { error ->
            Log.e(TAG, "Could not prepare route", error)
            pendingAutoStart = false
            _state.update { snapshot ->
                val route = snapshot.route
                if (route is RouteState.Planning) {
                    snapshot.copy(
                        route = route.copy(
                            phase = PlanningPhase.Error,
                            message = "Could not start route planning: ${error.message ?: "unknown error"}",
                        ),
                    )
                } else snapshot
            }
        }
    }

    private fun cancelPlanning() {
        pendingRoute = null
        pendingAutoStart = false
        if (!stepProbe.isActive) {
            runCatching { RoutingController.get().cancel() }
            return
        }
        routeGeneration += 1
        stepProbe.resetRoute()
        // Keep the probe active through cancel() so its temporary NAVIGATION
        // session does not report a user-visible cancellation.
        runCatching { RoutingController.get().cancel() }
        stepProbe.deactivate()
        stepProbe.restoreRealPosition()
        resumeLocationAfterProbe()
    }

    fun clearRoute() {
        pendingRoute = null
        pendingAutoStart = false
        routeGeneration += 1
        val wasProbing = stepProbe.isActive
        stepProbe.resetRoute()
        runCatching { RoutingController.get().cancel() }
        if (wasProbing) {
            stepProbe.deactivate()
            stepProbe.restoreRealPosition()
            resumeLocationAfterProbe()
        } else {
            stepProbe.deactivate()
        }
        stopVoiceGuidance()
        _state.update {
            it.copy(
                route = RouteState.None,
                notice = null,
            )
        }
    }

    fun cycleProfile() {
        val route = _state.value.route as? RouteState.Planning ?: return
        setRouteProfile(route.profile.next())
    }

    /** Remembers the travel mode picked on the Directions-style route form. */
    fun setTravelProfile(profile: RouteProfile) {
        currentRouteProfile = profile
        _state.update { it.copy(travelProfile = profile) }
    }

    /** Switches the planned route profile and rebuilds. */
    fun setRouteProfile(profile: RouteProfile) {
        val route = _state.value.route as? RouteState.Planning ?: return
        if (route.profile == profile) return
        currentRouteProfile = profile
        if (stepProbe.isActive) {
            // The controller is temporarily navigating for the probe; a new
            // prepare() cleanly cancels it and builds the new profile's route.
            prepareRoute(route.destination, profile, autoStart = pendingAutoStart)
            return
        }
        routeGeneration += 1
        stepProbe.resetRoute()
        _state.update {
            it.copy(
                route = route.copy(
                    profile = profile,
                    phase = PlanningPhase.Building,
                    progress = 0,
                    summary = null,
                    message = "",
                    missingMaps = emptyList(),
                    steps = emptyList(),
                    transitLegs = emptyList(),
                ),
            )
        }
        runCatching { RoutingController.get().setRouterType(routerFor(profile)) }
            .onFailure { error ->
                Log.w(TAG, "Could not switch route profile: ${error.message}")
            }
    }

    /** Starts turn-by-turn following for the built route. */
    fun startNavigation(): Boolean {
        val route = _state.value.route
        if (route !is RouteState.Planning || route.phase != PlanningPhase.Ready) return false
        if (route.profile == RouteProfile.Transit) {
            _state.update { it.copy(notice = "Transit routes are shown as steps") }
            return false
        }
        if (!Map.isEngineCreated()) {
            _state.update { it.copy(notice = "Open Maps on your phone before starting navigation") }
            return false
        }
        // The car can start guidance while the Activity is in the background;
        // make sure location updates are running again before following.
        resumeLocationIfPossible()
        val started = runCatching {
            RoutingController.get().start()
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not start navigation: ${error.message}")
            _state.update { it.copy(notice = "Could not start navigation") }
            false
        }
        if (started) refreshNavigationInfo()
        return started
    }

    fun stopNavigation() {
        if (_state.value.isNavigating) {
            runCatching { RoutingController.get().cancel() }
            finishNavigation("Navigation ended")
        }
    }

    fun toggleNavigation() {
        if (_state.value.isNavigating) stopNavigation() else startNavigation()
    }

    private fun finishNavigation(notice: String?) {
        if (notice != "You have arrived") stopVoiceGuidance()
        _state.update { snapshot ->
            snapshot.copy(
                route = RouteState.None,
                speedLimitMps = -1f,
                notice = notice,
            )
        }
        carProjection.onNavigationEnded()
        updateBackgroundService()
        if (!uiVisible && !carProjection.hasProjector && !carProjection.isWanted) {
            runCatching { organicMaps?.locationHelper?.stop() }
            _state.update { it.copy(locationActive = false, speedMps = 0f) }
        }
    }

    private fun markPlanningProgressComplete() {
        _state.update { snapshot ->
            val route = snapshot.route
            if (route is RouteState.Planning && route.phase != PlanningPhase.Ready) {
                snapshot.copy(route = route.copy(phase = PlanningPhase.Building, progress = 100))
            } else snapshot
        }
    }

    private fun publishBuiltRoute(token: Int) {
        if (token != routeGeneration) return
        val route = _state.value.route as? RouteState.Planning ?: return
        if (route.phase == PlanningPhase.Ready && route.summary != null) return
        val isTransit = route.profile == RouteProfile.Transit
        val transitInfo = if (isTransit) readTransitInfo() else null
        val summary = if (isTransit) readTransitSummary(transitInfo) else readSummary()
        val transitLegs = if (isTransit) transitLegsFrom(transitInfo) else emptyList()
        _state.update { snapshot ->
            val current = snapshot.route
            if (current is RouteState.Planning) {
                snapshot.copy(
                    route = current.copy(
                        phase = PlanningPhase.Ready,
                        progress = 100,
                        summary = summary,
                        message = "",
                        missingMaps = emptyList(),
                        steps = if (isTransit) emptyList() else stepProbe.routeSteps,
                        transitLegs = transitLegs,
                    ),
                    notice = null,
                )
            } else snapshot
        }
        refreshNavigationInfo()
        pulseCarProjector()
        if (pendingAutoStart) {
            pendingAutoStart = false
            // Start after the routing callback returns; calling start()
            // re-entrantly from onBuiltRoute can be ignored by the router.
            mainHandler.postDelayed({
                val current = _state.value.route
                if (current is RouteState.Planning && current.phase == PlanningPhase.Ready) {
                    startNavigation()
                }
            }, 120L)
        }
    }

    private fun pauseLocationForProbe() {
        runCatching { organicMaps?.locationHelper?.stop() }
    }

    private fun resumeLocationAfterProbe() {
        if (locationPermissionGranted) resumeLocationIfPossible()
    }

    private fun refreshNavigationInfo() {
        val snapshot = _state.value
        val route = snapshot.route
        if (route !is RouteState.Navigating) return
        val controller = RoutingController.get()
        val stillNavigating = runCatching { controller.isNavigating }.getOrDefault(false)
        if (!stillNavigating) {
            finishNavigation("You have arrived")
            return
        }
        // Live guidance, not the snapshot cached when the route was built.
        val info = runCatching { Framework.nativeGetRouteFollowingInfo() }.getOrNull()
        val summary = info?.let {
            RouteSummary(distanceToMeters(it.distToTarget) ?: 0.0, it.totalTimeInSeconds)
        } ?: route.summary
        val guidance = info?.let { RouteGuidance.guidanceFor(it, route.profile) }
        val next = if (route.profile == RouteProfile.Car) guidance?.second else null
        val limit = info?.speedLimitMps?.takeIf { it > 0.0 }?.toFloat() ?: -1f
        val updated = route.copy(instruction = guidance?.first, nextInstruction = next, summary = summary)
        _state.update { snapshot ->
            val currentRoute = snapshot.route as? RouteState.Navigating ?: return@update snapshot
            val nextRoute = currentRoute.copy(
                instruction = updated.instruction,
                nextInstruction = updated.nextInstruction,
                summary = updated.summary,
            )
            if (nextRoute == currentRoute && limit == snapshot.speedLimitMps) snapshot
            else snapshot.copy(route = nextRoute, speedLimitMps = limit)
        }
    }

    private fun syncRoutingStateFromController() {
        val controller = RoutingController.get()
        val current = _state.value
        if (current.route is RouteState.None) return
        if (controller.isNavigating && current.route is RouteState.Planning) {
            routingHost.onNavigationStarted()
        } else if (controller.isBuilt && current.route is RouteState.Planning) {
            routingHost.onBuiltRoute()
        } else {
            refreshNavigationInfo()
        }
    }

    private fun readSummary(): RouteSummary? =
        runCatching {
            RoutingController.get().cachedRoutingInfo?.let {
                RouteSummary(distanceToMeters(it.distToTarget) ?: 0.0, it.totalTimeInSeconds)
            }
        }.getOrNull()

    private fun readTransitInfo(): TransitRouteInfo? =
        runCatching {
            RoutingController.get().cachedTransitInfo ?: Framework.nativeGetTransitRouteInfo()
        }.getOrNull()

    private fun readTransitSummary(info: TransitRouteInfo?): RouteSummary? {
        if (info == null) return readSummary()
        val cached = readSummary()
        val duration = info.totalTime.takeIf { it > 0 } ?: cached?.durationSeconds ?: 0
        val distance = cached?.distanceMeters?.takeIf { it > 0.0 }
            ?: parseTransitDistanceMeters(info.totalDistance, info.totalDistanceUnits)
            ?: transitDistanceFromSteps(info)
            ?: 0.0
        if (duration <= 0 && distance <= 0.0) return null
        return RouteSummary(distance, duration)
    }

    private fun transitDistanceFromSteps(info: TransitRouteInfo): Double? =
        info.transitSteps
            .mapNotNull { parseTransitDistanceMeters(it.distance, it.distanceUnits) }
            .takeIf { it.isNotEmpty() }
            ?.sum()

    private fun transitLegsFrom(info: TransitRouteInfo?): List<TransitLeg> {
        val steps = info?.transitSteps ?: return emptyList()
        return steps.mapNotNull { step -> step.toTransitLeg() }
    }

    private fun TransitStepInfo.toTransitLeg(): TransitLeg? = when (type) {
        TransitStepType.PEDESTRIAN -> TransitLeg(
            mode = TransitLegMode.Walk,
            distanceText = formatTransitDistance(distance, distanceUnits),
            durationSeconds = timeInSec,
        )
        TransitStepType.INTERMEDIATE_POINT, TransitStepType.RULER -> null
        else -> TransitLeg(
            mode = transitLegMode(type),
            line = lineNumber?.takeIf { it.isNotBlank() }
                ?: number?.takeIf { it.isNotBlank() }
                ?: "",
            fromStop = startStopName?.takeIf { it.isNotBlank() }.orEmpty(),
            toStop = endStopName?.takeIf { it.isNotBlank() }.orEmpty(),
            durationSeconds = timeInSec,
            stopCount = stopCount,
        )
    }

    private fun transitLegMode(type: TransitStepType): TransitLegMode = when (type) {
        TransitStepType.SUBWAY -> TransitLegMode.Subway
        TransitStepType.TRAIN -> TransitLegMode.Train
        TransitStepType.LIGHT_RAIL -> TransitLegMode.LightRail
        TransitStepType.MONORAIL -> TransitLegMode.Monorail
        TransitStepType.TRAM -> TransitLegMode.Tram
        TransitStepType.BUS -> TransitLegMode.Bus
        TransitStepType.FERRY -> TransitLegMode.Ferry
        TransitStepType.CABLE_TRAM -> TransitLegMode.CableTram
        TransitStepType.AERIAL_LIFT -> TransitLegMode.AerialLift
        TransitStepType.FUNICULAR -> TransitLegMode.Funicular
        TransitStepType.TROLLEYBUS -> TransitLegMode.Trolleybus
        TransitStepType.AIR_SERVICE -> TransitLegMode.AirService
        TransitStepType.WATER_SERVICE -> TransitLegMode.WaterService
        else -> TransitLegMode.Other
    }

    private fun describeRouteError(code: Int, missing: List<String>): String = when (code) {
        ResultCodes.NO_POSITION -> "Your location is not available yet"
        ResultCodes.START_POINT_NOT_FOUND -> "Could not find the start of the route"
        ResultCodes.END_POINT_NOT_FOUND -> "Could not find that destination"
        ResultCodes.DIFFERENT_MWM -> "Download the maps between here and your destination"
        ResultCodes.ROUTE_NOT_FOUND -> "No route found for this profile"
        ResultCodes.NEED_MORE_MAPS -> if (missing.isEmpty()) "Download more detailed maps" else {
            val names = missing.take(3).joinToString(", ") { regionName(it) }
            "Download ${if (missing.size > 3) "maps including $names" else "the map for $names"}"
        }
        ResultCodes.FILE_TOO_OLD -> "Your offline maps need an update"
        ResultCodes.INTERMEDIATE_POINT_NOT_FOUND -> "A stop on this route could not be found"
        ResultCodes.TRANSIT_ROUTE_NOT_FOUND_NO_NETWORK -> "Transit routing needs a network connection"
        ResultCodes.TRANSIT_ROUTE_NOT_FOUND_TOO_LONG_PEDESTRIAN -> "That transit route has too much walking"
        ResultCodes.ROUTE_NOT_FOUND_REDRESS_ROUTE_ERROR -> "No route found for this profile"
        else -> "Could not build a route (code $code)"
    }

    private fun regionName(id: String): String = runCatching {
        CountryItem.fill(id).name.takeIf { it.isNotBlank() } ?: id
    }.getOrDefault(id)

    // --------------------------------------------------------------- offline

    fun searchRegions(query: String) {
        val text = query.trim()
        if (text.isEmpty()) {
            _state.update { it.copy(offline = it.offline.copy(query = "", matches = emptyList(), searching = false, searched = false)) }
            return
        }
        val appContext = context ?: return
        if (!_state.value.backendReady) {
            _state.update { it.copy(notice = "Maps are still loading") }
            return
        }
        regionTimestamp = nextTimestamp(regionTimestamp)
        _state.update {
            it.copy(
                offline = it.offline.copy(query = text, matches = emptyList(), searching = true, searched = false),
            )
        }
        SearchEngine.searchMaps(appContext, text, regionTimestamp)
    }

    fun clearRegionSearch() {
        regionTimestamp = 0L
        _state.update {
            it.copy(offline = it.offline.copy(query = "", matches = emptyList(), searching = false, searched = false))
        }
    }

    fun downloadRegion(regionId: String) {
        if (regionId.isBlank()) return
        runCatching { MapManager.startDownload(regionId) }
            .onFailure { Log.w(TAG, "Could not start map download: ${it.message}") }
        _state.update { snapshot ->
            val matches = snapshot.offline.matches.map {
                if (it.id == regionId && it.status == CountryItem.STATUS_DOWNLOADABLE) {
                    it.copy(status = CountryItem.STATUS_ENQUEUED)
                } else it
            }
            snapshot.copy(offline = snapshot.offline.copy(matches = matches))
        }
        refreshRegionMatches()
    }

    fun downloadMissingMaps() {
        val route = _state.value.route as? RouteState.Planning ?: return
        if (route.missingMaps.isEmpty()) return
        val options = route.missingMaps.map { id ->
            val item = runCatching { CountryItem.fill(id) }.getOrNull()
            RegionOption(
                id = id,
                name = item?.name?.takeIf { it.isNotBlank() } ?: regionName(id),
                status = CountryItem.STATUS_ENQUEUED,
                sizeBytes = item?.size ?: 0L,
            )
        }
        _state.update {
            it.copy(
                offline = it.offline.copy(
                    query = "Needed for this route",
                    matches = options,
                    searching = false,
                    searched = true,
                ),
            )
        }
        runCatching { MapManager.startDownload(route.missingMaps.toTypedArray(), false) }
            .onFailure { Log.w(TAG, "Could not download missing maps: ${it.message}") }
    }

    fun cancelRegionDownload(regionId: String) {
        runCatching { MapManager.cancel(regionId) }
        refreshRegionMatches()
        refreshDownloadedRegions()
    }

    private fun refreshDownloadedRegions() {
        if (!_state.value.backendReady) return
        val items = mutableListOf<CountryItem>()
        runCatching { MapManager.nativeListItems(null, 0.0, 0.0, false, true, items) }
            .onFailure { Log.w(TAG, "Could not read downloaded maps: ${it.message}"); return }
        val regions = items
            .filter { it.id.isNotBlank() && it.status != CountryItem.STATUS_UNKNOWN }
            .map { item ->
                OfflineRegion(
                    id = item.id,
                    name = item.name.ifBlank { item.id },
                    sizeBytes = if (item.size > 0) item.size else item.downloadSize,
                    status = item.status,
                    progress = if (item.status == CountryItem.STATUS_PROGRESS) item.progress else if (item.status == CountryItem.STATUS_DONE || item.status == CountryItem.STATUS_UPDATABLE) 100f else 0f,
                )
            }
            .sortedBy { it.name.lowercase(Locale.getDefault()) }
        _state.update { snapshot ->
            if (snapshot.offline.downloaded == regions) snapshot else snapshot.copy(offline = snapshot.offline.copy(downloaded = regions))
        }
    }

    private fun refreshRegionMatches() {
        val ids = _state.value.offline.matches.map { it.id }
        if (ids.isEmpty()) return
        val updated = _state.value.offline.matches.map { option ->
            val item = runCatching { CountryItem.fill(option.id) }.getOrNull() ?: return@map option
            optionFor(option.id, option.name, item)
        }
        _state.update { it.copy(offline = it.offline.copy(matches = updated)) }
    }

    private fun optionFor(id: String, matchedName: String, item: CountryItem): RegionOption {
        val current = _state.value.offline.matches.firstOrNull { it.id == id }
        val total = maxOf(item.downloadSize, current?.totalBytes ?: 0L)
        val downloaded = if (current != null && current.status == item.status) {
            maxOf(item.downloadedBytes, current.downloadedBytes)
        } else item.downloadedBytes
        return RegionOption(
            id = id,
            name = item.name.ifBlank { matchedName.ifBlank { id } },
            status = item.status,
            progress = when (item.status) {
                CountryItem.STATUS_DONE, CountryItem.STATUS_UPDATABLE -> 100f
                CountryItem.STATUS_PROGRESS -> if (total > 0) (downloaded * 95.0 / total).toFloat().coerceIn(0f, 95f) else item.progress
                else -> 0f
            },
            sizeBytes = maxOf(item.size, item.downloadSize),
            downloadedBytes = downloaded,
            totalBytes = total,
        )
    }

    // -------------------------------------------------------------- car input

    /**
     * Applies a Light Car protocol command. The mapping from state + command to
     * action is pure ([planCarAction]) and shared with the host unit tests.
     */
    fun handleCarCommand(command: String, itemIndex: Int = -1) {
        if (command !in CarProtocolCommands.supported) {
            Log.w(TAG, "Ignoring unsupported Light Car command: ${command.take(48)}")
            return
        }
        when (command) {
            CarProtocolCommands.PROJECT_START -> {
                startCarProjection()
                return
            }
            CarProtocolCommands.PROJECT_STOP -> {
                stopCarProjection()
                return
            }
            CarProtocolCommands.SELECT_RESULT -> {
                handleCarSelectResult(itemIndex)
                return
            }
        }
        when (val action = planCarAction(_state.value, command)) {
            CarAction.None -> Unit
            CarAction.StartNavigation -> startNavigation()
            CarAction.StopNavigation -> stopNavigation()
            is CarAction.PlanSelected -> requestRoute(action.destination, action.profile, autoStart = true)
            is CarAction.CycleRecent -> cycleRecent(action.delta, autoStart = false)
        }
    }

    private fun cycleRecent(delta: Int, autoStart: Boolean) {
        val snapshot = _state.value
        val place = PlaceCollections.nextRecent(snapshot.selectedPlace, snapshot.recents, delta) ?: return
        _state.update { it.copy(selectedPlace = place, sheet = Sheet.None, search = SearchState.Idle, notice = null) }
        zoomTo(place.lat, place.lon, 15)
        if (_state.value.myPosition != null) {
            requestRoute(place, _state.value.travelProfile, autoStart)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun nextTimestamp(previous: Long): Long {
        val candidate = System.nanoTime()
        return if (candidate > previous) candidate else previous + 1
    }

    private fun routerFor(profile: RouteProfile): Router = when (profile) {
        RouteProfile.Car -> Router.Vehicle
        RouteProfile.Transit -> Router.Transit
        RouteProfile.Walk -> Router.Pedestrian
        RouteProfile.Bicycle -> Router.Bicycle
    }

    private fun routeDestination(route: RouteState): LightPlace? = when (route) {
        is RouteState.Planning -> route.destination
        is RouteState.Navigating -> route.destination
        RouteState.None -> null
    }

    private fun routeProfile(route: RouteState): RouteProfile? = when (route) {
        is RouteState.Planning -> route.profile
        is RouteState.Navigating -> route.profile
        RouteState.None -> null
    }

    private fun requireContext(): Context = requireNotNull(context) { "Maps backend is not initialized" }
}

/** Returns whether Organic Maps has a coarse or fine location permission in this process. */
internal fun hasOrganicMapsLocationPermission(context: Context): Boolean =
    LocationUtils.checkLocationPermission(context)
