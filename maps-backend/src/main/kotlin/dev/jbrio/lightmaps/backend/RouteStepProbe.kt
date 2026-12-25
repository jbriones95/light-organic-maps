package dev.jbrio.lightmaps.backend

import android.os.Handler
import android.os.Looper
import android.util.Log
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.Map
import app.organicmaps.sdk.location.LocationState
import app.organicmaps.sdk.routing.JunctionInfo
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.RoutingInfo
import java.util.Locale

/** Backend services the hidden route-step probe needs. */
internal interface RouteStepProbeHost {
    fun routeGeneration(): Int
    fun planningRoute(): RouteState.Planning?
    fun currentPosition(): LatLon?
    fun pauseLocation()
    fun resumeLocation()
    fun publishBuiltRoute(token: Int)
}

/**
 * Walks a freshly built route through the native router to read every turn
 * instruction, then lets the controller rebuild the same route before the UI
 * is told the route is ready. The host callback is suppressed while
 * [isActive] is true, so the temporary navigation stays invisible.
 */
internal class RouteStepProbe(private val host: RouteStepProbeHost) {
    private val handler = Handler(Looper.getMainLooper())
    private val cache = RouteProbeCache()

    private var completedGeneration = -1
    private var completedSteps: List<RouteInstruction> = emptyList()

    private var active = false
    private var generation = -1
    private var profile = RouteProfile.Car
    private var points: List<RoutePoint> = emptyList()
    private var cumulative = DoubleArray(0)
    private var indices = IntArray(0)
    private var index = 0
    private var steps = mutableListOf<RouteInstruction>()
    private var currentTitle = ""
    private var currentManeuver: RouteManeuver? = null
    private var currentSignature = ""
    private var legStartMeters = 0.0
    private var baseTime = 0L
    private var startedAtMs = 0L
    private var lastInfo: RoutingInfo? = null
    private var lastInfoCum = 0.0

    private var pendingPoints: List<RoutePoint> = emptyList()
    private var pendingProfile = RouteProfile.Car
    private var pendingCacheKey: ProbeCacheKey? = null

    val isActive: Boolean get() = active

    val routeSteps: List<RouteInstruction> get() = completedSteps

    fun isCompleteFor(token: Int): Boolean = completedGeneration == token

    fun clearResults() {
        completedGeneration = -1
        completedSteps = emptyList()
    }

    /** Drops the in-flight attempt while keeping any active cancellation guard. */
    fun resetAttempt() {
        generation = -1
        points = emptyList()
        cumulative = DoubleArray(0)
        indices = IntArray(0)
        steps = mutableListOf()
        pendingPoints = emptyList()
        pendingCacheKey = null
        pendingProfile = RouteProfile.Car
    }

    fun resetRoute() {
        clearResults()
        resetAttempt()
    }

    fun deactivate() {
        active = false
    }

    /** Feeds the user's real fix back into the native pipeline after simulated points. */
    fun restoreRealPosition() {
        val realPosition = host.currentPosition() ?: return
        val restoreTime = maxOf(
            System.currentTimeMillis(),
            baseTime + (index - 1).coerceAtLeast(0).toLong() * PROBE_STEP_MS,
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

    /** Reads the deduplicated route geometry used to plan probe samples. */
    fun readPoints(): List<RoutePoint> {
        if (!Map.isEngineCreated()) return emptyList()
        val raw = runCatching { Framework.nativeGetRouteJunctionPoints(1_000_000_000.0) }.getOrNull()
        return dedupeJunctions(raw)
    }

    fun cacheKey(profile: RouteProfile, destination: String, points: List<RoutePoint>): ProbeCacheKey =
        cache.key(profile, destination, points)

    fun cached(key: ProbeCacheKey): List<RouteInstruction>? = cache.get(key)

    fun useCached(token: Int, cached: List<RouteInstruction>) {
        pendingCacheKey = null
        completedSteps = cached
        completedGeneration = token
    }

    fun schedule(
        token: Int,
        profile: RouteProfile,
        destination: String,
        points: List<RoutePoint>,
    ) {
        pendingPoints = points
        pendingProfile = profile
        pendingCacheKey = cacheKey(profile, destination, points)
        handler.post { start(token) }
    }

    private fun start(token: Int) {
        if (token != host.routeGeneration() || completedGeneration == token) return
        val route = host.planningRoute() ?: return
        val probePoints = pendingPoints.ifEmpty { readPoints() }
        pendingPoints = emptyList()
        if (!Map.isEngineCreated() || probePoints.size < 2) {
            pendingCacheKey = null
            completeWithoutSteps(token)
            return
        }
        active = true
        host.pauseLocation()
        val controller = RoutingController.get()
        val started = runCatching {
            controller.start()
            controller.isNavigating
        }.getOrDefault(false)
        val initial = if (started) {
            runCatching { Framework.nativeGetRouteFollowingInfo() }.getOrNull()
        } else null
        if (!started || initial == null) {
            active = false
            pendingCacheKey = null
            runCatching { controller.resetToPlanningStateIfNavigating() }
            host.resumeLocation()
            completeWithoutSteps(token)
            return
        }
        generation = token
        profile = pendingProfile
        points = probePoints
        cumulative = RouteProbeSampler.cumulativeDistances(probePoints)
        indices = RouteProbeSampler.selectProbeIndices(probePoints, cumulative)
        startedAtMs = System.currentTimeMillis()
        Log.d(TAG, "Native step probe: ${indices.size}/${probePoints.size} samples")
        index = 0
        steps = mutableListOf()
        legStartMeters = 0.0
        currentTitle = RouteGuidance.instructionTitle(initial, profile)
        currentManeuver = RouteGuidance.maneuverFor(initial, profile)
        currentSignature = RouteGuidance.instructionSignature(initial, currentTitle)
        lastInfo = initial
        lastInfoCum = 0.0
        baseTime = System.currentTimeMillis() - (indices.size + 1L) * PROBE_STEP_MS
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
        if (token != generation || token != host.routeGeneration() || !active) return
        val probePoints = points
        val probeIndices = indices
        if (probePoints.isEmpty() || probeIndices.isEmpty()) {
            finish(token, steps.toList(), complete = false)
            return
        }
        val imperial = usesImperialUnits(Locale.getDefault())
        if (index > 0) {
            val observedIndex = probeIndices[index - 1]
            val observedCum = cumulative[observedIndex]
            val info = runCatching { Framework.nativeGetRouteFollowingInfo() }.getOrNull()
            if (info != null) {
                val title = RouteGuidance.instructionTitle(info, profile)
                val signature = RouteGuidance.instructionSignature(info, title)
                if (signature != currentSignature) {
                    val previousCum = lastInfoCum
                    val remaining = distanceToMeters(lastInfo?.distToTurn)
                    val turnCum = if (observedIndex > 0 && remaining != null) {
                        (previousCum + remaining).coerceIn(previousCum, observedCum)
                    } else {
                        observedCum
                    }
                    val leg = (turnCum - legStartMeters).coerceAtLeast(0.0)
                    if (currentTitle.isNotBlank() && !RouteGuidance.isArrivalTitle(currentTitle)) {
                        steps += RouteInstruction(
                            title = currentTitle,
                            detail = "in ${formatDistanceMeters(leg, imperial)}",
                            maneuver = currentManeuver,
                        )
                    }
                    legStartMeters = turnCum
                    currentTitle = title
                    currentManeuver = RouteGuidance.maneuverFor(info, profile)
                    currentSignature = signature
                    if (RouteGuidance.isArrivedInfo(info, profile)) {
                        lastInfo = info
                        lastInfoCum = observedCum
                        finish(token, steps.toList())
                        return
                    }
                }
                lastInfo = info
                lastInfoCum = observedCum
            }
        }
        if (index >= probeIndices.size) {
            val total = cumulative.lastOrNull() ?: 0.0
            val leg = (total - legStartMeters).coerceAtLeast(0.0)
            if (currentTitle.isNotBlank() && !RouteGuidance.isArrivalTitle(currentTitle)) {
                steps += RouteInstruction(
                    title = currentTitle,
                    detail = "in ${formatDistanceMeters(leg, imperial)}",
                    maneuver = currentManeuver,
                )
            }
            finish(token, steps.toList())
            return
        }
        val cursor = index
        val originalIndex = probeIndices[cursor]
        val point = probePoints[originalIndex]
        val bearing = if (originalIndex < probePoints.lastIndex) {
            RouteProbeSampler.bearingDegrees(point, probePoints[originalIndex + 1])
        } else {
            0f
        }
        val speed = if (cursor > 0) {
            val previousOriginal = probeIndices[cursor - 1]
            (cumulative[originalIndex] - cumulative[previousOriginal])
                .toFloat()
                .coerceIn(0f, 60f)
        } else {
            0f
        }
        val injected = runCatching {
            LocationState.nativeLocationUpdatedForSimulation(
                baseTime + cursor * PROBE_STEP_MS,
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
            finish(token, steps.toList(), complete = false)
            return
        }
        index++
        handler.postDelayed({ probeStep(token) }, PROBE_STEP_DELAY_MS)
    }

    private fun finish(
        token: Int,
        turnSteps: List<RouteInstruction>,
        complete: Boolean = true,
    ) {
        val probeSampleCount = indices.size
        val lastProbeTime = if (probeSampleCount == 0) {
            System.currentTimeMillis()
        } else {
            baseTime + (probeSampleCount - 1).toLong() * PROBE_STEP_MS
        }
        generation = -1
        points = emptyList()
        cumulative = DoubleArray(0)
        indices = IntArray(0)
        if (token != host.routeGeneration()) {
            pendingCacheKey = null
            active = false
            host.resumeLocation()
            return
        }
        val route = host.planningRoute()
        if (route == null) {
            pendingCacheKey = null
            active = false
            runCatching { RoutingController.get().cancel() }
            host.resumeLocation()
            return
        }
        val capturedSteps = RouteProbeResultPolicy.assembleSteps(
            turnSteps,
            route.destination.title,
            complete,
        )
        completedSteps = capturedSteps
        completedGeneration = token
        if (RouteProbeResultPolicy.shouldCache(complete, capturedSteps)) {
            cache.put(pendingCacheKey, capturedSteps)
        }
        pendingCacheKey = null
        Log.d(TAG, "Native step probe finished in ${System.currentTimeMillis() - startedAtMs}ms (${capturedSteps.size} steps)")
        val realPosition = host.currentPosition()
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
        handler.postDelayed({
            if (token != host.routeGeneration()) {
                // A newer route may already be probing; only release this
                // probe's own state and never restart GPS under a new probe.
                if (generation == -1 && active) {
                    active = false
                    host.resumeLocation()
                }
                return@postDelayed
            }
            val reset = runCatching {
                RoutingController.get().resetToPlanningStateIfNavigating()
            }.getOrDefault(false)
            active = false
            host.resumeLocation()
            if (!reset) {
                val controller = RoutingController.get()
                val busy = runCatching { controller.isBuilding || controller.isNavigating }.getOrDefault(false)
                if (!busy) host.publishBuiltRoute(token)
            }
        }, PROBE_RESET_DELAY_MS)
    }

    private fun completeWithoutSteps(token: Int) {
        if (token != host.routeGeneration()) return
        generation = -1
        points = emptyList()
        cumulative = DoubleArray(0)
        indices = IntArray(0)
        pendingCacheKey = null
        active = false
        completedGeneration = token
        completedSteps = emptyList()
        val controller = RoutingController.get()
        val busy = runCatching { controller.isBuilding || controller.isNavigating }.getOrDefault(false)
        if (!busy) handler.post { host.publishBuiltRoute(token) }
        host.resumeLocation()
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

    private companion object {
        const val TAG = "LightMapsProbe"
        const val PROBE_STEP_MS = 1L
        const val PROBE_STEP_DELAY_MS = 0L
        const val PROBE_RESET_DELAY_MS = 80L
    }
}
