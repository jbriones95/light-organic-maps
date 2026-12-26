package dev.jbrio.lightmaps.backend

import android.os.Handler
import android.os.Looper
import android.util.Log
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.Router
import app.organicmaps.sdk.bookmarks.data.MapObject
import app.organicmaps.sdk.routing.ResultCodes
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.TransitRouteInfo
import app.organicmaps.sdk.routing.TransitStepInfo
import app.organicmaps.sdk.routing.TransitStepType

/** Backend services the routing controller needs. */
internal interface RouteHost {
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun locationPermitted(): Boolean
    fun resumeLocation()
    fun pauseLocationForProbe()
    fun resumeLocationAfterProbe()
    fun speakGuidance()
    fun stopVoiceGuidance()
    fun onCarNavigating(value: Boolean)
    fun onCarNavigationEnded()
    fun pulseCarProjector()
    fun updateBackgroundService()
    fun stopLocationIfHiddenAndIdle()
}

/**
 * Owns route planning, the native routing host callbacks, live navigation
 * guidance refresh and the hidden route-step probe.
 */
internal class RouteController(private val host: RouteHost) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var routeGeneration = 0
    private var pendingRoute: LightPlace? = null
    private var pendingProfile = RouteProfile.Car
    private var pendingAutoStart = false
    private var currentRouteProfile = RouteProfile.Car
    private var attachedRoutingHost = false

    private val stepProbe = RouteStepProbe(object : RouteStepProbeHost {
        override fun routeGeneration(): Int = this@RouteController.routeGeneration
        override fun planningRoute(): RouteState.Planning? = host.snapshot().route as? RouteState.Planning
        override fun currentPosition(): LatLon? = host.snapshot().myPosition
        override fun pauseLocation() = host.pauseLocationForProbe()
        override fun resumeLocation() = host.resumeLocationAfterProbe()
        override fun publishBuiltRoute(token: Int) = this@RouteController.publishBuiltRoute(token)
    })

    private val routingHost = object : RoutingController.Container {
        override fun showRoutePlan(show: Boolean) = Unit
        override fun showNavigation(show: Boolean) = Unit
        override fun updateMenu() = Unit

        override fun updateBuildProgress(progress: Int, router: Router) {
            // The probe and its internal rebuild are not user-visible planning
            // work. Once the route itself is built, keep the displayed result
            // at 100% instead of restarting the percentage from zero.
            if (stepProbe.isActive || stepProbe.isCompleteFor(routeGeneration)) return
            host.updateSnapshot { snapshot ->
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
            val route = host.snapshot().route as? RouteState.Planning ?: return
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
            host.updateSnapshot { snapshot ->
                val route = snapshot.route
                val destination = snapshot.destination ?: routeDestination(route) ?: return@updateSnapshot snapshot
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
            host.onCarNavigating(true)
            host.updateBackgroundService()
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
            host.updateSnapshot { snapshot ->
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
            val snapshot = host.snapshot()
            val route = snapshot.route
            if (route is RouteState.Navigating) {
                host.updateSnapshot {
                    it.copy(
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
    }

    fun attach() {
        if (attachedRoutingHost) return
        RoutingController.get().attach(routingHost)
        attachedRoutingHost = true
    }

    /** Restores a route that was already planned before the UI attached. */
    fun restoreAndSync() {
        try {
            RoutingController.get().restore()
            syncRoutingStateFromController()
        } catch (error: RuntimeException) {
            Log.w(TAG, "No route state to restore: ${error.message}")
        }
    }

    fun clearPendingRoute() {
        pendingRoute = null
        pendingAutoStart = false
    }

    /** Plans a route from the current position to [destination]; waits for a fix if needed. */
    fun requestRoute(destination: LightPlace, profile: RouteProfile = RouteProfile.Car, autoStart: Boolean = false) {
        val snapshot = host.snapshot()
        if (snapshot.isNavigating) return
        if (!snapshot.backendReady) {
            host.updateSnapshot { it.copy(notice = "Maps are still loading") }
            return
        }
        if (!host.locationPermitted()) {
            host.updateSnapshot {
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
            host.updateSnapshot {
                it.copy(
                    selectedPlace = destination,
                    sheet = Sheet.None,
                    notice = "Finding your location…",
                )
            }
            host.resumeLocation()
            return
        }
        prepareRoute(destination, profile, autoStart)
    }

    private fun prepareRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean) {
        val position = host.snapshot().myPosition ?: return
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
        host.updateSnapshot {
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
            host.resumeLocationAfterProbe()
        }
        prepared.onFailure { error ->
            Log.e(TAG, "Could not prepare route", error)
            pendingAutoStart = false
            host.updateSnapshot { snapshot ->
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

    fun cancelPlanning() {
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
        host.resumeLocationAfterProbe()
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
            host.resumeLocationAfterProbe()
        } else {
            stepProbe.deactivate()
        }
        host.stopVoiceGuidance()
        host.updateSnapshot {
            it.copy(
                route = RouteState.None,
                notice = null,
            )
        }
    }

    fun cycleProfile() {
        val route = host.snapshot().route as? RouteState.Planning ?: return
        setRouteProfile(route.profile.next())
    }

    /** Remembers the travel mode picked on the Directions-style route form. */
    fun setTravelProfile(profile: RouteProfile) {
        currentRouteProfile = profile
        host.updateSnapshot { it.copy(travelProfile = profile) }
    }

    /** Switches the planned route profile and rebuilds. */
    fun setRouteProfile(profile: RouteProfile) {
        val route = host.snapshot().route as? RouteState.Planning ?: return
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
        host.updateSnapshot {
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
        val route = host.snapshot().route
        if (route !is RouteState.Planning || route.phase != PlanningPhase.Ready) return false
        if (route.profile == RouteProfile.Transit) {
            host.updateSnapshot { it.copy(notice = "Transit routes are shown as steps") }
            return false
        }
        if (!Map.isEngineCreated()) {
            host.updateSnapshot { it.copy(notice = "Open Maps on your phone before starting navigation") }
            return false
        }
        // The car can start guidance while the Activity is in the background;
        // make sure location updates are running again before following.
        host.resumeLocation()
        val started = runCatching {
            RoutingController.get().start()
            true
        }.getOrElse { error ->
            Log.w(TAG, "Could not start navigation: ${error.message}")
            host.updateSnapshot { it.copy(notice = "Could not start navigation") }
            false
        }
        if (started) refreshNavigationInfo()
        return started
    }

    fun stopNavigation() {
        if (host.snapshot().isNavigating) {
            runCatching { RoutingController.get().cancel() }
            finishNavigation("Navigation ended")
        }
    }

    fun toggleNavigation() {
        if (host.snapshot().isNavigating) stopNavigation() else startNavigation()
    }

    private fun finishNavigation(notice: String?) {
        if (notice != "You have arrived") host.stopVoiceGuidance()
        host.updateSnapshot { snapshot ->
            snapshot.copy(
                route = RouteState.None,
                speedLimitMps = -1f,
                notice = notice,
            )
        }
        host.onCarNavigationEnded()
        host.updateBackgroundService()
        host.stopLocationIfHiddenAndIdle()
    }

    private fun markPlanningProgressComplete() {
        host.updateSnapshot { snapshot ->
            val route = snapshot.route
            if (route is RouteState.Planning && route.phase != PlanningPhase.Ready) {
                snapshot.copy(route = route.copy(phase = PlanningPhase.Building, progress = 100))
            } else snapshot
        }
    }

    private fun publishBuiltRoute(token: Int) {
        if (token != routeGeneration) return
        val route = host.snapshot().route as? RouteState.Planning ?: return
        if (route.phase == PlanningPhase.Ready && route.summary != null) return
        val isTransit = route.profile == RouteProfile.Transit
        val transitInfo = if (isTransit) readTransitInfo() else null
        val summary = if (isTransit) readTransitSummary(transitInfo) else readSummary()
        val transitLegs = if (isTransit) transitLegsFrom(transitInfo) else emptyList()
        host.updateSnapshot { snapshot ->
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
        host.pulseCarProjector()
        if (pendingAutoStart) {
            pendingAutoStart = false
            // Start after the routing callback returns; calling start()
            // re-entrantly from onBuiltRoute can be ignored by the router.
            mainHandler.postDelayed({
                val current = host.snapshot().route
                if (current is RouteState.Planning && current.phase == PlanningPhase.Ready) {
                    startNavigation()
                }
            }, 120L)
        }
    }

    /** Called after each location fix to resume waiting routes and refresh guidance. */
    fun onLocationFix() {
        val waitingFor = pendingRoute
        if (waitingFor != null) {
            pendingRoute = null
            prepareRoute(waitingFor, pendingProfile, pendingAutoStart)
        }
        if (host.snapshot().isNavigating) host.speakGuidance()
        refreshNavigationInfo()
    }

    /** Keeps the visible phone screen's guidance fresh between location fixes. */
    fun refreshForPoll() {
        // Keep this independent of locationActive: the provider can be marked
        // active while a stalled fix stream no longer refreshes guidance.
        if (host.snapshot().isNavigating) refreshNavigationInfo()
    }

    fun refreshNavigationInfo() {
        val snapshot = host.snapshot()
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
        host.updateSnapshot { current ->
            val currentRoute = current.route as? RouteState.Navigating ?: return@updateSnapshot current
            val nextRoute = currentRoute.copy(
                instruction = updated.instruction,
                nextInstruction = updated.nextInstruction,
                summary = updated.summary,
            )
            if (nextRoute == currentRoute && limit == current.speedLimitMps) current
            else current.copy(route = nextRoute, speedLimitMps = limit)
        }
    }

    private fun syncRoutingStateFromController() {
        val controller = RoutingController.get()
        val current = host.snapshot()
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
        app.organicmaps.sdk.downloader.CountryItem.fill(id).name.takeIf { it.isNotBlank() } ?: id
    }.getOrDefault(id)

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

    private companion object {
        const val TAG = "LightMaps"
    }
}
