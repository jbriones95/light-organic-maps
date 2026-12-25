package dev.jbrio.lightmaps.backend

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.util.Base64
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
import app.organicmaps.sdk.location.LocationState
import app.organicmaps.sdk.location.LocationUtils
import app.organicmaps.sdk.routing.CarDirection
import app.organicmaps.sdk.routing.JunctionInfo
import app.organicmaps.sdk.routing.PedestrianDirection
import app.organicmaps.sdk.routing.ResultCodes
import app.organicmaps.sdk.routing.RouteMarkData
import app.organicmaps.sdk.routing.RouteMarkType
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.RoutingInfo
import app.organicmaps.sdk.routing.TransitRouteInfo
import app.organicmaps.sdk.routing.TransitStepInfo
import app.organicmaps.sdk.routing.TransitStepType
import app.organicmaps.sdk.search.MapSearchListener
import app.organicmaps.sdk.search.SearchEngine
import app.organicmaps.sdk.search.SearchListener
import app.organicmaps.sdk.search.SearchResult
import app.organicmaps.sdk.sound.TtsPlayer
import app.organicmaps.sdk.util.Config
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide bridge between the Light Maps UI / Light Car endpoint and the
 * Organic Maps SDK. All public methods and callbacks run on the main thread:
 * Organic Maps requires it, as do Light's tool screens and the car service.
 */
object OrganicMapsBackend {
    private const val TAG = "LightMaps"
    private const val PREFS = "light_maps"
    private const val KEY_RECENTS = "recents"
    private const val KEY_FAVORITES = "favorites"
    private const val KEY_VOICE_GUIDANCE = "voice_guidance"
    private const val MAX_RECENTS = 8
    private const val MAX_FAVORITES = 20
    private const val PROBE_STEP_MS = 1L
    private const val PROBE_STEP_DELAY_MS = 0L
    private const val PROBE_RESET_DELAY_MS = 80L
    private const val MAX_PROBE_CACHE_ENTRIES = 8
    private const val SEARCH_VIEWPORT_ZOOM = 12
    private const val CAR_PULSE_DEGREES = 0.00003

    private val _state = MutableStateFlow(MapsSnapshot())
    val state: StateFlow<MapsSnapshot> = _state.asStateFlow()

    private val _recentPlaces = mutableListOf<LightPlace>()
    private val _favoritePlaces = mutableListOf<LightPlace>()
    private var context: Context? = null
    private var prefs: SharedPreferences? = null
    private var organicMaps: OrganicMaps? = null
    private var initializing = false
    private var searchTimestamp = 0L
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
    private var carProjector: CarMapProjector? = null
    private var carProjectionWanted = false
    private var carMapFrameRevision = 0
    private val carFrameLock = Any()
    @Volatile
    private var latestCarMapFrame: CarMapFrame? = null
    private var lastCarPulseLat = Double.NaN
    private var lastCarPulseLon = Double.NaN
    private var deviceMapVisible = false
    private var uiVisible = false
    private var processLifecycleRegistered = false
    private var carViewportLeft = 0f
    private var carViewportTop = 0f
    private var carViewportRight = 1f
    private var carViewportBottom = 1f
    private var routeGeneration = 0
    private var probedRouteGeneration = -1
    private var probedRouteSteps: List<RouteInstruction> = emptyList()
    private var nativeProbeActive = false
    private var probeGeneration = -1
    private var probeProfile = RouteProfile.Car
    private var probePoints: List<RoutePoint> = emptyList()
    private var probeCumulative: DoubleArray = DoubleArray(0)
    private var probeIndices: IntArray = IntArray(0)
    private var probeIndex = 0
    private var probeSteps = mutableListOf<RouteInstruction>()
    private var probeCurrentTitle = ""
    private var probeCurrentManeuver: RouteManeuver? = null
    private var probeCurrentSignature = ""
    private var probeLegStartMeters = 0.0
    private var probeBaseTime = 0L
    private var probeStartedAtMs = 0L
    private var probeLastInfo: RoutingInfo? = null
    private var probeLastInfoCum = 0.0
    private var pendingProbePoints: List<RoutePoint> = emptyList()
    private var pendingProbeCacheKey: ProbeCacheKey? = null
    private val probeCache = HashMap<ProbeCacheKey, List<RouteInstruction>>()

    private data class ProbeCacheKey(
        val profile: RouteProfile,
        val destination: String,
        val pointCount: Int,
        val geometryHash: Long,
    )
    private val mainHandler = Handler(Looper.getMainLooper())
    private val processLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) {
            onUiShown()
        }

        override fun onStop(owner: LifecycleOwner) {
            onUiHidden()
        }
    }
    private val startCarProjectorRunnable = Runnable {
        if (carProjectionWanted && !deviceMapVisible) ensureCarProjector()
    }

    private val routingHost = object : RoutingController.Container {
        override fun showRoutePlan(show: Boolean) = Unit
        override fun showNavigation(show: Boolean) = Unit
        override fun updateMenu() = Unit

        override fun updateBuildProgress(progress: Int, router: Router) {
            // The probe and its internal rebuild are not user-visible planning
            // work. Once the route itself is built, keep the displayed result
            // at 100% instead of restarting the percentage from zero.
            if (nativeProbeActive || probedRouteGeneration == routeGeneration) return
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
            if (nativeProbeActive) return
            val token = routeGeneration
            val route = _state.value.route as? RouteState.Planning ?: return
            if (route.profile == RouteProfile.Transit) {
                // Transit routes are shown as walking and riding legs, not
                // turn-by-turn steps, so no guidance probe is needed.
                probedRouteGeneration = token
                probedRouteSteps = emptyList()
                publishBuiltRoute(token)
                return
            }
            if (probedRouteGeneration != token) {
                val points = readProbePoints()
                val key = probeCacheKey(route.profile, route.destination.title, points)
                val cached = probeCache[key]
                if (cached != null) {
                    // Re-planning the same route (for example switching the
                    // profile back): its steps are already known, so skip the
                    // simulated walk and its follow-up rebuild entirely.
                    Log.d(TAG, "Route steps cache hit (${cached.size} steps)")
                    pendingProbeCacheKey = null
                    probedRouteSteps = cached
                    probedRouteGeneration = token
                    publishBuiltRoute(token)
                    return
                }
                pendingProbePoints = points
                pendingProbeCacheKey = key
                // The route itself is built; keep showing 100% while the hidden
                // probe collects the turn list instead of flashing back to 0%.
                markPlanningProgressComplete()
                // Keep the loading state while a hidden walk along the route
                // collects the complete turn list from the native router.
                mainHandler.post { startNativeStepProbe(token) }
                return
            }
            publishBuiltRoute(token)
        }

        override fun onNavigationStarted() {
            if (nativeProbeActive) return
            _state.update { snapshot ->
                val route = snapshot.route
                val destination = snapshot.destination ?: routeDestination(route) ?: return@update snapshot
                val profile = routeProfile(route) ?: currentRouteProfile
                val steps = (route as? RouteState.Planning)?.steps ?: probedRouteSteps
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
            carProjector?.setNavigating(true)
            updateBackgroundService()
        }

        override fun onNavigationCancelled() {
            if (nativeProbeActive) return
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
            if (nativeProbeActive) return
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

    private val searchListener = object : SearchListener {
        override fun onResultsUpdate(results: Array<SearchResult>, timestamp: Long) {
            if (timestamp != searchTimestamp) return
            val current = _state.value.search as? SearchState.Searching ?: return
            val hits = results.mapIndexedNotNull { index, result ->
                if (result.type != SearchResult.TYPE_RESULT) return@mapIndexedNotNull null
                val place = result.toLightPlace(result.name.ifBlank { result.getTitle(requireContext()) }, index)
                SearchHit(place, index)
            }
            Log.d(TAG, "Search results for \"${current.query}\": ${results.size} raw, ${hits.size} places")
            _state.update { snapshot ->
                if (snapshot.search !is SearchState.Searching) snapshot
                else snapshot.copy(search = SearchState.Results(current.query, hits, complete = false))
            }
        }

        override fun onResultsEnd(timestamp: Long) {
            if (timestamp != searchTimestamp) return
            _state.update { snapshot ->
                val search = snapshot.search
                when (search) {
                    is SearchState.Results -> snapshot.copy(search = search.copy(complete = true))
                    is SearchState.Searching -> snapshot.copy(search = SearchState.Results(search.query, emptyList(), complete = true))
                    SearchState.Idle -> snapshot
                }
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
        loadRecents()
        loadFavorites()
        _state.update {
            it.copy(
                recents = _recentPlaces.toList(),
                favorites = _favoritePlaces.toList(),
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
        SearchEngine.INSTANCE.addListener(searchListener)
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
        if (locationPermissionGranted && (uiVisible || carProjectionWanted)) {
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
        if (carProjectionWanted) ensureCarProjector()
        updateBackgroundService()
    }

    // ------------------------------------------------------- car map projection

    /** Light Car opened the Maps page: start rendering frames for the car screen. */
    fun startCarProjection() {
        carProjectionWanted = true
        ensureCarProjector()
        updateBackgroundService()
    }

    /** Light Car left the Maps page. Keep the engine alive only while navigating. */
    fun stopCarProjection() {
        carProjectionWanted = false
        carProjector?.setActive(false)
        clearCarMapFrame()
        if (!_state.value.isNavigating) stopCarProjectorNow()
        updateBackgroundService()
    }

    /** Light Car unbound from the app service: stop projecting and release its resources. */
    fun onCarClientDisconnected() {
        carProjectionWanted = false
        stopCarProjectorNow()
        updateBackgroundService()
    }

    /** Latest projected map frame for the Light Car state reply. */
    fun carMapFrame(): CarMapFrame? = latestCarMapFrame

    private fun publishCarMapFrame(jpeg: ByteArray) {
        synchronized(carFrameLock) {
            carMapFrameRevision += 1
            latestCarMapFrame = CarMapFrame(carMapFrameRevision, jpeg, CarMapProjector.MIME)
        }
    }

    private fun clearCarMapFrame() {
        synchronized(carFrameLock) {
            latestCarMapFrame = null
        }
    }

    private fun pulseCarProjector() {
        carProjector?.pulse()
    }

    private fun pulseCarProjectorForLocation(point: LatLon, moving: Boolean) {
        val projector = carProjector ?: return
        if (lastCarPulseLat.isNaN() || lastCarPulseLon.isNaN() || moving ||
            abs(point.lat - lastCarPulseLat) > CAR_PULSE_DEGREES ||
            abs(point.lon - lastCarPulseLon) > CAR_PULSE_DEGREES
        ) {
            lastCarPulseLat = point.lat
            lastCarPulseLon = point.lon
            projector.pulse()
        }
    }

    /**
     * Visible map area as fractions of the projected frame, sent by Light Car
     * from its layout (guidance band / bottom bar excluded).
     */
    fun setCarViewport(left: Float, top: Float, right: Float, bottom: Float) {
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return
        if (left < 0f || top < 0f || right > 1.001f || bottom > 1.001f) return
        if (right - left < 0.05f || bottom - top < 0.05f) return
        carViewportLeft = left
        carViewportTop = top
        carViewportRight = right
        carViewportBottom = bottom
        carProjector?.setVisibleArea(left, top, right, bottom)
        pulseCarProjector()
    }

    /** Pan the projected car map; deltas are fractions of the projected frame. */
    fun carMapScroll(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite() || !Map.isEngineCreated()) return
        runCatching {
            Map.onScroll(
                (dx * CarMapProjector.WIDTH).toDouble(),
                (dy * CarMapProjector.HEIGHT).toDouble(),
            )
        }.onFailure { Log.w(TAG, "Car map scroll failed: ${it.message}") }
        pulseCarProjector()
    }

    /** Pinch-zoom the projected car map around a normalized focus point. */
    fun carMapScale(factor: Float, focusX: Float, focusY: Float) {
        if (!factor.isFinite() || !focusX.isFinite() || !focusY.isFinite() || !Map.isEngineCreated()) return
        if (factor <= 0f || factor > 4f) return
        val x = focusX.coerceIn(0f, 1f) * CarMapProjector.WIDTH
        val y = focusY.coerceIn(0f, 1f) * CarMapProjector.HEIGHT
        runCatching { Map.onScale(factor.toDouble(), x.toDouble(), y.toDouble(), false) }
            .onFailure { Log.w(TAG, "Car map scale failed: ${it.message}") }
        pulseCarProjector()
    }

    /**
     * Recenter/cycle the map location mode from the projected screen. Organic
     * Maps' Android Auto renderer uses LocationState.nativeSwitchToNextMode()
     * for its location button; double-tap on Light Car's map does the same.
     */
    fun carMapLocate() {
        if (!Map.isEngineCreated()) return
        resumeLocationIfPossible()
        runCatching { LocationState.nativeSwitchToNextMode() }
            .onFailure { Log.w(TAG, "Car map locate failed: ${it.message}") }
        pulseCarProjector()
    }

    /** The full phone map is about to attach its own surface; pause the car surface. */
    fun onMapScreenShown() {
        deviceMapVisible = true
        mainHandler.removeCallbacks(startCarProjectorRunnable)
        stopCarProjectorNow()
    }

    /** The phone map page is hidden; resume projected frames if the car asked. */
    fun onMapScreenHidden() {
        deviceMapVisible = false
        if (carProjectionWanted) {
            // Let the phone MapView finish detaching and the home MapView settle
            // before the car surface switches the shared engine over.
            mainHandler.removeCallbacks(startCarProjectorRunnable)
            mainHandler.postDelayed(startCarProjectorRunnable, 1_200L)
        }
    }

    private fun ensureCarProjector() {
        if (!carProjectionWanted || !_state.value.backendReady) return
        // A backgrounded app has no phone map on screen; a missed hide callback
        // must not block the car projection for the rest of the session.
        if (!uiVisible) deviceMapVisible = false
        if (deviceMapVisible) return
        if (organicMaps == null) return
        val existing = carProjector
        if (existing != null) {
            existing.setActive(true)
            resumeLocationIfPossible()
            return
        }
        val appContext = context ?: return
        // Keep the phone MapView attached until the car surface has produced
        // its first frame: the engine switches surfaces cleanly only while the
        // previous window is still alive, and detaching it first leaves the
        // next surface unable to allocate. The phone MapView is hidden a
        // moment later by onCarProjectorFramePublished().
        prepareCarMapStyle()
        Map.setCarProjectionActive(true)
        val projector = CarMapProjector(
            context = appContext,
            onFrame = { jpeg -> publishCarMapFrame(jpeg) },
            onError = { message ->
                Log.w(TAG, "Car map projector: $message")
            },
        )
        carProjector = projector
        lastCarPulseLat = Double.NaN
        lastCarPulseLon = Double.NaN
        projector.setActive(true)
        projector.setVisibleArea(carViewportLeft, carViewportTop, carViewportRight, carViewportBottom)
        projector.start()
        projector.setNavigating(_state.value.isNavigating)
        resumeLocationIfPossible()
    }

    /** First frame from the off-screen projector: phone map views now yield the surface. */
    fun onCarProjectorFramePublished() {
        if (carProjector == null) return
        OrganicMapHostHolder.detachForProjection()
        if (!_state.value.carProjectionActive) {
            _state.update { it.copy(carProjectionActive = true) }
        }
    }

    private fun stopCarProjectorNow() {
        mainHandler.removeCallbacks(startCarProjectorRunnable)
        val projector = carProjector
        carProjector = null
        lastCarPulseLat = Double.NaN
        lastCarPulseLon = Double.NaN
        projector?.stop()
        Map.setCarProjectionActive(false)
        clearCarMapFrame()
        if (_state.value.carProjectionActive) {
            _state.update { it.copy(carProjectionActive = false) }
        }
        // The car renderer uses Organic Maps' vehicle style; hand the engine
        // back to the phone tone once the projector releases it.
        if (projector != null && Map.isEngineCreated()) {
            applyMapStyle(styleFor(_state.value.mapTone))
        }
        if (!_state.value.isNavigating && !uiVisible) {
            runCatching { organicMaps?.locationHelper?.stop() }
            _state.update { it.copy(locationActive = false, speedMps = 0f) }
        }
    }

    /** Called when the off-screen car map has finished rendering initialization. */
    fun onCarProjectorReady() {
        if (!carProjectionWanted) return
        carProjector?.setVisibleArea(carViewportLeft, carViewportTop, carViewportRight, carViewportBottom)
        carProjector?.pulse()
        val snapshot = _state.value
        if (snapshot.route is RouteState.Navigating) return
        val focus = snapshot.destination ?: snapshot.selectedPlace
        if (focus != null) {
            zoomTo(focus.lat, focus.lon, 14)
        } else {
            snapshot.myPosition?.let { zoomTo(it.lat, it.lon, 13) }
        }
    }

    /** Map renderer was just created by [OrganicMapHost]. */
    fun onRendererCreated() {
        if (_state.value.rendererReady) {
            resumeLocationIfPossible()
            return
        }
        _state.update { it.copy(rendererReady = true) }
        resumeLocationIfPossible()
    }

    @Deprecated("The renderer engine is process-wide; host recreation keeps it ready.")
    fun onRendererDestroyed() {
        // Intentionally does not clear rendererReady: Map.isEngineCreated() stays
        // true after a surface is detached, and the next host reuses that engine.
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
        applyMapStyle(if (carProjector != null) styleForCar(tone) else styleFor(tone))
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
        locationPermissionGranted && (_state.value.isNavigating || carProjectionWanted)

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
        if (_state.value.isNavigating) refreshNavigationInfo()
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
        if (!_state.value.isNavigating && carProjector == null) {
            runCatching { organicMaps?.locationHelper?.stop() }
            _state.update { it.copy(locationActive = false, speedMps = 0f) }
        }
        updateBackgroundService()
        if (carProjectionWanted) ensureCarProjector()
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
        _state.update { it.copy(notice = "Finding your location…") }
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
        runSearch(query, fromCar = false)
    }

    /** Search requested from the projected car screen (allowed while navigating). */
    fun handleCarSearch(query: String) {
        if (query.isBlank()) return
        val snapshot = _state.value
        if (snapshot.isNavigating) stopNavigation()
        runSearch(query, fromCar = true)
    }

    private fun runSearch(query: String, fromCar: Boolean): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return false
        val appContext = context ?: return false
        var snapshot = _state.value
        if (!snapshot.backendReady) {
            _state.update { it.copy(notice = "Maps are still loading") }
            return false
        }
        if (snapshot.isNavigating) {
            if (!fromCar) {
                _state.update { it.copy(notice = "End navigation before searching") }
                return false
            }
            stopNavigation()
            snapshot = _state.value
        }
        searchTimestamp = nextTimestamp(searchTimestamp)
        val livePosition = if (locationPermissionGranted) {
            runCatching { organicMaps?.locationHelper?.savedLocation }.getOrNull()
                ?.let { LatLon(it.latitude, it.longitude) }
        } else {
            null
        }
        val position = livePosition ?: snapshot.myPosition
        // A new search replaces any planned route.
        if (snapshot.isPlanning) cancelPlanning()
        pendingRoute = null
        pendingAutoStart = false
        _state.update {
            it.copy(
                sheet = Sheet.None,
                selectedPlace = null,
                route = RouteState.None,
                search = SearchState.Searching(text),
                notice = null,
            )
        }
        // Organic Maps ranks an everywhere search around its search viewport and
        // falls back to that viewport's centre when the framework position is
        // missing or off-screen. Anchor it on the user's current location so
        // nearby matches win even if the map was last left somewhere else.
        if (position != null) {
            runCatching { Framework.nativeSetSearchViewport(position.lat, position.lon, SEARCH_VIEWPORT_ZOOM) }
                .onFailure { Log.w(TAG, "Could not set search context: ${it.message}") }
        }
        Log.d(TAG, "Search started${if (fromCar) " (car)" else ""}: \"$text\"${if (position != null) " near ${position.lat},${position.lon}" else ""}")
        val started = SearchEngine.INSTANCE.search(
            appContext,
            text,
            false,
            searchTimestamp,
            position != null,
            position?.lat ?: 0.0,
            position?.lon ?: 0.0,
        )
        Log.d(TAG, "Search engine accepted \"$text\": $started")
        if (!started) {
            _state.update { it.copy(search = SearchState.Results(text, emptyList(), complete = true)) }
        } else {
            // Defensive fallback: if the engine never reports any snapshot, show
            // the empty state instead of an endless "Searching..." page.
            val requestId = searchTimestamp
            mainHandler.postDelayed({
                if (searchTimestamp == requestId && _state.value.search is SearchState.Searching) {
                    Log.w(TAG, "Search timed out for \"$text\"")
                    _state.update { it.copy(search = SearchState.Results(text, emptyList(), complete = true)) }
                }
            }, 7_000L)
        }
        return started
    }

    /** Light Car tapped a search result: select it, route from here, and start guidance. */
    fun handleCarSelectResult(index: Int) {
        val results = _state.value.search as? SearchState.Results ?: return
        val hit = results.hits.getOrNull(index) ?: return
        if (_state.value.isNavigating) stopNavigation()
        selectSearchHit(hit)
        requestRoute(hit.place, RouteProfile.Car, autoStart = true)
    }

    /** @return nothing; selection and routing are published through [state]. */

    /** Leaves an in-progress search and returns the panel to its normal state. */
    fun clearSearch() {
        searchTimestamp = 0L
        _state.update { it.copy(search = SearchState.Idle) }
    }

    /** Refreshes the downloaded-region list; called when the Offline maps page opens. */
    fun refreshOffline() {
        refreshDownloadedRegions()
        refreshRegionMatches()
    }

    /** Selects a result from the current search snapshot and moves the map to it. */
    fun selectSearchHit(hit: SearchHit) {
        if (_state.value.isNavigating) return
        if (_state.value.isPlanning) cancelPlanning()
        pendingRoute = null
        pendingAutoStart = false
        runCatching { SearchEngine.INSTANCE.showResult(hit.nativeIndex) }
            .onFailure { Log.w(TAG, "Could not show search result: ${it.message}") }
        _state.update {
            it.copy(
                selectedPlace = hit.place,
                search = SearchState.Idle,
                route = RouteState.None,
                sheet = Sheet.None,
                notice = null,
            )
        }
        rememberPlace(hit.place)
        zoomTo(hit.place.lat, hit.place.lon, 15)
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
        _recentPlaces.clear()
        persistRecents()
        _state.update { it.copy(recents = emptyList()) }
    }

    /** Pins [place] at the top of Favorites, or removes it if it is already saved. */
    fun toggleFavorite(place: LightPlace) {
        if (place.title.isBlank() && place.address.isBlank() && !place.hasCoordinates) return
        val normalized = place.copy(id = place.id.ifBlank { placeId(place.lat, place.lon) })
        val existing = _favoritePlaces.indexOfFirst { it.samePlaceAs(normalized) }
        if (existing >= 0) {
            _favoritePlaces.removeAt(existing)
        } else {
            _favoritePlaces.add(0, normalized)
            while (_favoritePlaces.size > MAX_FAVORITES) _favoritePlaces.removeAt(_favoritePlaces.lastIndex)
        }
        persistFavorites()
        _state.update { it.copy(favorites = _favoritePlaces.toList()) }
    }

    private fun rememberPlace(place: LightPlace) {
        _recentPlaces.removeAll { it.samePlaceAs(place) }
        _recentPlaces.add(0, place.copy(id = place.id.ifBlank { placeId(place.lat, place.lon) }))
        while (_recentPlaces.size > MAX_RECENTS) _recentPlaces.removeAt(_recentPlaces.lastIndex)
        persistRecents()
        _state.update { it.copy(recents = _recentPlaces.toList()) }
    }

    private fun loadRecents() {
        _recentPlaces.clear()
        _recentPlaces.addAll(decodePlaces(prefs?.getString(KEY_RECENTS, null), MAX_RECENTS))
    }

    private fun loadFavorites() {
        _favoritePlaces.clear()
        _favoritePlaces.addAll(decodePlaces(prefs?.getString(KEY_FAVORITES, null), MAX_FAVORITES))
    }

    private fun persistRecents() {
        prefs?.edit()?.putString(KEY_RECENTS, encodePlaces(_recentPlaces))?.apply()
    }

    private fun persistFavorites() {
        prefs?.edit()?.putString(KEY_FAVORITES, encodePlaces(_favoritePlaces))?.apply()
    }

    private fun encodePlaces(places: List<LightPlace>): String =
        places.joinToString("\n") { place ->
            listOf(place.title, place.subtitle, place.address, place.lat.toString(), place.lon.toString(), place.id)
                .joinToString("|") { value ->
                    Base64.encodeToString(value.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                }
        }

    private fun decodePlaces(raw: String?, limit: Int): List<LightPlace> {
        if (raw.isNullOrBlank() || limit <= 0) return emptyList()
        val places = ArrayList<LightPlace>()
        for (line in raw.lineSequence()) {
            if (places.size >= limit) break
            if (line.isBlank()) continue
            val fields = line.split("|").map { encoded ->
                runCatching { String(Base64.decode(encoded, Base64.NO_WRAP), Charsets.UTF_8) }.getOrNull()
            }
            if (fields.size >= 6 && fields.all { it != null }) {
                val lat = fields[3]!!.toDoubleOrNull() ?: continue
                val lon = fields[4]!!.toDoubleOrNull() ?: continue
                places += LightPlace(
                    id = fields[5]!!,
                    title = fields[0]!!,
                    subtitle = fields[1]!!,
                    address = fields[2]!!,
                    lat = lat,
                    lon = lon,
                )
            }
        }
        return places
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
                    notice = "Finding your location…",
                )
            }
            resumeLocationIfPossible()
            return
        }
        prepareRoute(destination, profile, autoStart)
    }

    /**
     * Drops the bookkeeping for the current probe attempt. Callers that are
     * interrupting a probe keep [nativeProbeActive] set while talking to the
     * controller so its transient NAVIGATION cancel callback is ignored.
     */
    private fun invalidateProbeState() {
        probeGeneration = -1
        probePoints = emptyList()
        probeCumulative = DoubleArray(0)
        probeIndices = IntArray(0)
        probeSteps = mutableListOf()
        pendingProbePoints = emptyList()
        pendingProbeCacheKey = null
    }

    /** Feeds the user's real fix back into the native pipeline after simulated probe points. */
    private fun restoreRealPositionAfterProbe() {
        val realPosition = _state.value.myPosition ?: return
        val restoreTime = maxOf(
            System.currentTimeMillis(),
            probeBaseTime + (probeIndex - 1).coerceAtLeast(0).toLong() * PROBE_STEP_MS,
        ) + 1L
        runCatching {
            LocationState.nativeLocationUpdatedForSimulation(
                restoreTime,
                realPosition.lat,
                realPosition.lon,
                5.0f,
                0.0,
                -1f,
                0f,
                0f,
            )
        }
    }

    private fun prepareRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) {
        val position = _state.value.myPosition ?: return
        val interruptedProbe = nativeProbeActive
        currentRouteProfile = profile
        pendingAutoStart = autoStart && profile != RouteProfile.Transit
        routeGeneration += 1
        probedRouteGeneration = -1
        probedRouteSteps = emptyList()
        invalidateProbeState()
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
            // prepare() cancelled the probe's temporary navigation while the
            // flag above was still set, so its cancel callback was ignored.
            // Release the probe and put the real fix back for the new route.
            nativeProbeActive = false
            restoreRealPositionAfterProbe()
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
        if (!nativeProbeActive) {
            runCatching { RoutingController.get().cancel() }
            return
        }
        routeGeneration += 1
        probedRouteGeneration = -1
        probedRouteSteps = emptyList()
        invalidateProbeState()
        // Keep nativeProbeActive set through cancel() so the probe's temporary
        // NAVIGATION session does not report a user-visible cancellation.
        runCatching { RoutingController.get().cancel() }
        nativeProbeActive = false
        restoreRealPositionAfterProbe()
        resumeLocationAfterProbe()
    }

    fun clearRoute() {
        pendingRoute = null
        pendingAutoStart = false
        routeGeneration += 1
        val wasProbing = nativeProbeActive
        probedRouteGeneration = -1
        probedRouteSteps = emptyList()
        invalidateProbeState()
        runCatching { RoutingController.get().cancel() }
        if (wasProbing) {
            nativeProbeActive = false
            restoreRealPositionAfterProbe()
            resumeLocationAfterProbe()
        } else {
            nativeProbeActive = false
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
        if (nativeProbeActive) {
            // The controller is temporarily navigating for the probe; a new
            // prepare() cleanly cancels it and builds the new profile's route.
            prepareRoute(route.destination, profile, autoStart = pendingAutoStart)
            return
        }
        routeGeneration += 1
        probedRouteGeneration = -1
        probedRouteSteps = emptyList()
        invalidateProbeState()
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
        carProjector?.setNavigating(false)
        if (carProjector != null) {
            if (carProjectionWanted) carProjector?.setActive(true) else stopCarProjectorNow()
        }
        updateBackgroundService()
        if (!uiVisible && carProjector == null && !carProjectionWanted) {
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
                        steps = if (isTransit) emptyList() else probedRouteSteps,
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

    /**
     * Briefly walks a freshly built route through the native router to read
     * every turn instruction (including street names) for the full steps list,
     * then returns the controller to planning and lets it rebuild the same
     * route before the UI is told the route is ready. The host callback is
     * suppressed while this probe is running, so it is invisible to the UI.
     */
    private fun startNativeStepProbe(token: Int) {
        if (token != routeGeneration || probedRouteGeneration == token) return
        val route = _state.value.route as? RouteState.Planning ?: return
        val points = pendingProbePoints.ifEmpty { readProbePoints() }
        pendingProbePoints = emptyList()
        if (!Map.isEngineCreated() || points.size < 2) {
            pendingProbeCacheKey = null
            completeProbeWithoutSteps(token)
            return
        }
        nativeProbeActive = true
        pauseLocationForProbe()
        val controller = RoutingController.get()
        val started = runCatching {
            controller.start()
            controller.isNavigating
        }.getOrDefault(false)
        val initial = if (started) {
            runCatching { Framework.nativeGetRouteFollowingInfo() }.getOrNull()
        } else null
        if (!started || initial == null) {
            nativeProbeActive = false
            pendingProbeCacheKey = null
            runCatching { controller.resetToPlanningStateIfNavigating() }
            resumeLocationAfterProbe()
            completeProbeWithoutSteps(token)
            return
        }
        probeGeneration = token
        probeProfile = route.profile
        probePoints = points
        probeCumulative = RouteProbeSampler.cumulativeDistances(points)
        probeIndices = RouteProbeSampler.selectProbeIndices(points, probeCumulative)
        probeStartedAtMs = System.currentTimeMillis()
        Log.d(TAG, "Native step probe: ${probeIndices.size}/${points.size} samples")
        probeIndex = 0
        probeSteps = mutableListOf()
        probeLegStartMeters = 0.0
        probeCurrentTitle = instructionTitle(initial, route.profile)
        probeCurrentManeuver = maneuverFor(initial, route.profile)
        probeCurrentSignature = instructionSignature(initial, probeCurrentTitle)
        probeLastInfo = initial
        probeLastInfoCum = 0.0
        probeBaseTime = System.currentTimeMillis() - (probeIndices.size + 1L) * PROBE_STEP_MS
        probeStep(token)
    }

    /**
     * One probe tick: read the guidance produced for the previously injected
     * point, then inject the next point and yield briefly. Yielding is required
     * because the native location extrapolator delivers updates to the GUI
     * thread; the real GPS provider is paused for the duration so its fixes
     * cannot interleave and reset route matching.
     */
    private fun probeStep(token: Int) {
        if (token != probeGeneration || token != routeGeneration || !nativeProbeActive) return
        val points = probePoints
        val indices = probeIndices
        if (points.isEmpty() || indices.isEmpty()) {
            finishNativeStepProbe(token, probeSteps.toList())
            return
        }
        val imperial = usesImperialUnits(Locale.getDefault())
        if (probeIndex > 0) {
            val observedIndex = indices[probeIndex - 1]
            val observedCum = probeCumulative[observedIndex]
            val info = runCatching { Framework.nativeGetRouteFollowingInfo() }.getOrNull()
            if (info != null) {
                val title = instructionTitle(info, probeProfile)
                val signature = instructionSignature(info, title)
                if (signature != probeCurrentSignature) {
                    val previousCum = probeLastInfoCum
                    val remaining = distanceToMeters(probeLastInfo?.distToTurn)
                    val turnCum = if (observedIndex > 0 && remaining != null) {
                        (previousCum + remaining).coerceIn(previousCum, observedCum)
                    } else {
                        observedCum
                    }
                    val leg = (turnCum - probeLegStartMeters).coerceAtLeast(0.0)
                    if (probeCurrentTitle.isNotBlank() && !isArrivalTitle(probeCurrentTitle)) {
                        probeSteps += RouteInstruction(
                            title = probeCurrentTitle,
                            detail = "in ${formatDistanceMeters(leg, imperial)}",
                            maneuver = probeCurrentManeuver,
                        )
                    }
                    probeLegStartMeters = turnCum
                    probeCurrentTitle = title
                    probeCurrentManeuver = maneuverFor(info, probeProfile)
                    probeCurrentSignature = signature
                    if (isArrivedInfo(info, probeProfile)) {
                        probeLastInfo = info
                        probeLastInfoCum = observedCum
                        finishNativeStepProbe(token, probeSteps.toList())
                        return
                    }
                }
                probeLastInfo = info
                probeLastInfoCum = observedCum
            }
        }
        if (probeIndex >= indices.size) {
            val total = probeCumulative.lastOrNull() ?: 0.0
            val leg = (total - probeLegStartMeters).coerceAtLeast(0.0)
            if (probeCurrentTitle.isNotBlank() && !isArrivalTitle(probeCurrentTitle)) {
                probeSteps += RouteInstruction(
                    title = probeCurrentTitle,
                    detail = "in ${formatDistanceMeters(leg, imperial)}",
                    maneuver = probeCurrentManeuver,
                )
            }
            finishNativeStepProbe(token, probeSteps.toList())
            return
        }
        val cursor = probeIndex
        val originalIndex = indices[cursor]
        val point = points[originalIndex]
        val bearing = if (originalIndex < points.lastIndex) {
            RouteProbeSampler.bearingDegrees(point, points[originalIndex + 1])
        } else {
            0f
        }
        val speed = if (cursor > 0) {
            val previousOriginal = indices[cursor - 1]
            (probeCumulative[originalIndex] - probeCumulative[previousOriginal])
                .toFloat()
                .coerceIn(0f, 60f)
        } else {
            0f
        }
        val injected = runCatching {
            LocationState.nativeLocationUpdatedForSimulation(
                probeBaseTime + cursor * PROBE_STEP_MS,
                point.lat,
                point.lon,
                2.0f,
                0.0,
                -1f,
                speed,
                bearing,
            )
        }.isSuccess
        if (!injected) {
            Log.w(TAG, "Native step probe failed while injecting point $originalIndex")
            finishNativeStepProbe(token, probeSteps.toList())
            return
        }
        probeIndex++
        mainHandler.postDelayed({ probeStep(token) }, PROBE_STEP_DELAY_MS)
    }

    /** Reads the deduplicated route geometry used to plan probe samples. */
    private fun readProbePoints(): List<RoutePoint> {
        if (!Map.isEngineCreated()) return emptyList()
        val raw = runCatching { Framework.nativeGetRouteJunctionPoints(1_000_000_000.0) }.getOrNull()
        return dedupeJunctions(raw)
    }

    private fun probeCacheKey(profile: RouteProfile, destination: String, points: List<RoutePoint>): ProbeCacheKey {
        var hash = 1_125_899_906_842_597L
        for (point in points) {
            hash = 31L * hash + point.lat.toRawBits()
            hash = 31L * hash + point.lon.toRawBits()
        }
        return ProbeCacheKey(profile, destination, points.size, hash)
    }

    private fun cacheProbedSteps(key: ProbeCacheKey?, steps: List<RouteInstruction>) {
        if (key == null || steps.isEmpty()) return
        if (probeCache.size >= MAX_PROBE_CACHE_ENTRIES) probeCache.clear()
        probeCache[key] = steps
    }

    private fun pauseLocationForProbe() {
        runCatching { organicMaps?.locationHelper?.stop() }
    }

    private fun resumeLocationAfterProbe() {
        if (locationPermissionGranted) resumeLocationIfPossible()
    }

    private fun finishNativeStepProbe(token: Int, turnSteps: List<RouteInstruction>) {
        val probeSampleCount = probeIndices.size
        val lastProbeTime = if (probeSampleCount == 0) {
            System.currentTimeMillis()
        } else {
            probeBaseTime + (probeSampleCount - 1).toLong() * PROBE_STEP_MS
        }
        probeGeneration = -1
        probePoints = emptyList()
        probeCumulative = DoubleArray(0)
        probeIndices = IntArray(0)
        if (token != routeGeneration) {
            pendingProbeCacheKey = null
            nativeProbeActive = false
            resumeLocationAfterProbe()
            return
        }
        val route = _state.value.route as? RouteState.Planning
        if (route == null) {
            pendingProbeCacheKey = null
            nativeProbeActive = false
            runCatching { RoutingController.get().cancel() }
            resumeLocationAfterProbe()
            return
        }
        val capturedSteps = if (turnSteps.isEmpty()) {
            emptyList()
        } else {
            turnSteps + RouteInstruction(
                title = "Arrive at ${route.destination.title}",
                detail = "Destination reached",
                maneuver = RouteManeuver.Arrival,
            )
        }
        probedRouteSteps = capturedSteps
        probedRouteGeneration = token
        cacheProbedSteps(pendingProbeCacheKey, capturedSteps)
        pendingProbeCacheKey = null
        Log.d(TAG, "Native step probe finished in ${System.currentTimeMillis() - probeStartedAtMs}ms (${capturedSteps.size} steps)")
        val realPosition = _state.value.myPosition
        if (realPosition != null) {
            runCatching {
                LocationState.nativeLocationUpdatedForSimulation(
                    maxOf(System.currentTimeMillis(), lastProbeTime) + 1L,
                    realPosition.lat,
                    realPosition.lon,
                    5.0f,
                    0.0,
                    -1f,
                    0f,
                    0f,
                )
            }
        }
        // Give the extrapolator's GUI task time to restore the native
        // My Position mark before the controller rebuilds the route, so the
        // "My location" start marker matches the user's real position again.
        mainHandler.postDelayed({
            if (token != routeGeneration) {
                // A newer route may already be probing; only release this
                // probe's own state and never restart GPS under a new probe.
                if (probeGeneration == -1 && nativeProbeActive) {
                    nativeProbeActive = false
                    resumeLocationAfterProbe()
                }
                return@postDelayed
            }
            val reset = runCatching {
                RoutingController.get().resetToPlanningStateIfNavigating()
            }.getOrDefault(false)
            nativeProbeActive = false
            resumeLocationAfterProbe()
            if (!reset) {
                val controller = RoutingController.get()
                val busy = runCatching { controller.isBuilding || controller.isNavigating }.getOrDefault(false)
                if (!busy) publishBuiltRoute(token)
            }
        }, PROBE_RESET_DELAY_MS)
    }

    private fun completeProbeWithoutSteps(token: Int) {
        if (token != routeGeneration) return
        probeGeneration = -1
        probePoints = emptyList()
        probeCumulative = DoubleArray(0)
        probeIndices = IntArray(0)
        pendingProbeCacheKey = null
        nativeProbeActive = false
        probedRouteGeneration = token
        probedRouteSteps = emptyList()
        val controller = RoutingController.get()
        val busy = runCatching { controller.isBuilding || controller.isNavigating }.getOrDefault(false)
        if (!busy) mainHandler.post { publishBuiltRoute(token) }
        resumeLocationAfterProbe()
    }

    private fun dedupeJunctions(raw: Array<JunctionInfo>?): List<RoutePoint> {
        if (raw == null) return emptyList()
        val result = ArrayList<RoutePoint>(raw.size)
        for (point in raw) {
            val last = result.lastOrNull()
            if (last == null || last.lat != point.mLat || last.lon != point.mLon) {
                result += RoutePoint(point.mLat, point.mLon)
            }
        }
        return result
    }

    private fun instructionSignature(info: RoutingInfo, title: String): String =
        "$title|${info.exitNum}"

    private fun isArrivalTitle(title: String): Boolean =
        title.contains("arriv", ignoreCase = true)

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
        val guidance = info?.let { guidanceFor(it, route.profile) }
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

    private fun instructionTitle(info: RoutingInfo, profile: RouteProfile): String {
        val lead: String
        val exit: Int = info.exitNum
        if (profile == RouteProfile.Walk) {
            lead = when (info.pedestrianDirection) {
                PedestrianDirection.NoTurn, PedestrianDirection.GoStraight -> "Continue straight"
                PedestrianDirection.TurnLeft -> "Turn left"
                PedestrianDirection.TurnRight -> "Turn right"
                PedestrianDirection.ReachedYourDestination -> "You have arrived"
            }
        } else {
            lead = carDirectionLabel(info.carDirection, exit)
        }
        val street = info.nextStreet?.trim().orEmpty()
        val arrived = isArrivedInfo(info, profile)
        return when {
            arrived -> "You have arrived"
            street.isNotEmpty() && !lead.startsWith("Enter ") && !lead.startsWith("Exit ") && !lead.startsWith("Stay ") ->
                "$lead onto $street"
            street.isNotEmpty() -> "$lead toward $street"
            else -> lead
        }
    }

    private fun isArrivedInfo(info: RoutingInfo, profile: RouteProfile): Boolean =
        if (profile == RouteProfile.Walk) {
            info.pedestrianDirection == PedestrianDirection.ReachedYourDestination
        } else {
            info.carDirection == CarDirection.ReachedYourDestination
        }

    private fun guidanceFor(info: RoutingInfo, profile: RouteProfile): Pair<RouteInstruction, RouteInstruction?> {
        val imperial = usesImperialUnits(Locale.getDefault())
        val arrived = isArrivedInfo(info, profile)
        val title = instructionTitle(info, profile)
        val distance = distanceToMeters(info.distToTurn) ?: -1.0
        val detail = when {
            arrived -> "Destination reached"
            distance >= 0 -> "in ${formatDistanceMeters(distance, imperial)}"
            else -> info.currentStreet.orEmpty()
        }
        val primary = RouteInstruction(title, detail, maneuverFor(info, profile))
        val next = if (info.hasNextNextTurn()) {
            val nextLead = carDirectionLabel(info.nextCarDirection, info.exitNum)
            val nextStreet = info.nextNextStreet?.trim().orEmpty()
            val nextTitle = if (nextStreet.isNotEmpty()) "$nextLead onto $nextStreet" else nextLead
            RouteInstruction(nextTitle, "", carManeuver(info.nextCarDirection))
        } else null
        return primary to next
    }

    private fun maneuverFor(info: RoutingInfo, profile: RouteProfile): RouteManeuver =
        if (profile == RouteProfile.Walk) {
            pedestrianManeuver(info.pedestrianDirection)
        } else {
            carManeuver(info.carDirection)
        }

    private fun carManeuver(direction: CarDirection): RouteManeuver = when (direction) {
        CarDirection.NoTurn,
        CarDirection.GoStraight,
        CarDirection.StartAtEndOfStreet,
        -> RouteManeuver.Straight
        CarDirection.TurnRight -> RouteManeuver.Right
        CarDirection.TurnSharpRight -> RouteManeuver.SharpRight
        CarDirection.TurnSlightRight -> RouteManeuver.SlightRight
        CarDirection.TurnLeft -> RouteManeuver.Left
        CarDirection.TurnSharpLeft -> RouteManeuver.SharpLeft
        CarDirection.TurnSlightLeft -> RouteManeuver.SlightLeft
        CarDirection.UTurnLeft -> RouteManeuver.UTurnLeft
        CarDirection.UTurnRight -> RouteManeuver.UTurnRight
        CarDirection.EnterRoundAbout,
        CarDirection.LeaveRoundAbout,
        CarDirection.StayOnRoundAbout,
        -> RouteManeuver.Roundabout
        CarDirection.ReachedYourDestination -> RouteManeuver.Arrival
        CarDirection.ExitHighwayToLeft -> RouteManeuver.SlightLeft
        CarDirection.ExitHighwayToRight -> RouteManeuver.SlightRight
    }

    private fun pedestrianManeuver(direction: PedestrianDirection): RouteManeuver = when (direction) {
        PedestrianDirection.NoTurn,
        PedestrianDirection.GoStraight,
        -> RouteManeuver.Straight
        PedestrianDirection.TurnLeft -> RouteManeuver.Left
        PedestrianDirection.TurnRight -> RouteManeuver.Right
        PedestrianDirection.ReachedYourDestination -> RouteManeuver.Arrival
    }

    private fun carDirectionLabel(direction: CarDirection, exitNum: Int): String = when (direction) {
        CarDirection.NoTurn -> "Continue"
        CarDirection.GoStraight -> "Continue straight"
        CarDirection.TurnRight -> "Turn right"
        CarDirection.TurnSharpRight -> "Sharp right"
        CarDirection.TurnSlightRight -> "Slight right"
        CarDirection.TurnLeft -> "Turn left"
        CarDirection.TurnSharpLeft -> "Sharp left"
        CarDirection.TurnSlightLeft -> "Slight left"
        CarDirection.UTurnLeft, CarDirection.UTurnRight -> "Make a U-turn"
        CarDirection.EnterRoundAbout -> "Enter the roundabout"
        CarDirection.LeaveRoundAbout -> if (exitNum > 0) "Exit the roundabout at exit $exitNum" else "Exit the roundabout"
        CarDirection.StayOnRoundAbout -> "Stay on the roundabout"
        CarDirection.StartAtEndOfStreet -> "Continue"
        CarDirection.ReachedYourDestination -> "You have arrived"
        CarDirection.ExitHighwayToLeft -> "Exit left"
        CarDirection.ExitHighwayToRight -> "Exit right"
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
        when (command) {
            "project_start" -> {
                startCarProjection()
                return
            }
            "project_stop" -> {
                stopCarProjection()
                return
            }
            "select_result" -> {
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
        val recents = _state.value.recents
        if (recents.isEmpty()) return
        val current = _state.value.selectedPlace
        val index = current?.let { place -> recents.indexOfFirst { it.samePlaceAs(place) } } ?: -1
        val nextIndex = if (index < 0) {
            if (delta >= 0) 0 else recents.lastIndex
        } else {
            ((index + delta) % recents.size + recents.size) % recents.size
        }
        val place = recents[nextIndex]
        _state.update { it.copy(selectedPlace = place, sheet = Sheet.None, search = SearchState.Idle, notice = null) }
        zoomTo(place.lat, place.lon, 15)
        if (_state.value.myPosition != null) {
            requestRoute(place, _state.value.travelProfile, autoStart)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun SearchResult.toLightPlace(title: String, index: Int): LightPlace {
        val desc = this.description
        val subtitle = desc?.localizedFeatureType.orEmpty().trim()
        val region = desc?.region.orEmpty().trim()
        val distance = distanceToMeters(desc?.distance)
        return LightPlace(
            id = placeId(lat, lon),
            title = title.ifBlank { subtitle.ifBlank { "Search result ${index + 1}" } },
            subtitle = subtitle,
            address = region,
            lat = lat,
            lon = lon,
            distanceMeters = distance,
        )
    }

    private fun placeId(lat: Double, lon: Double): String =
        String.format(Locale.US, "%.5f,%.5f", lat, lon)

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
