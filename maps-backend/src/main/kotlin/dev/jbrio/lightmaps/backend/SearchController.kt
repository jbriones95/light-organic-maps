package dev.jbrio.lightmaps.backend

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.search.SearchEngine
import app.organicmaps.sdk.search.SearchListener
import app.organicmaps.sdk.search.SearchResult

/** Backend services the offline place search controller needs. */
internal interface SearchHost {
    fun appContext(): Context?
    fun snapshot(): MapsSnapshot
    fun updateSnapshot(transform: (MapsSnapshot) -> MapsSnapshot)
    fun isLocationPermitted(): Boolean
    fun savedPosition(): LatLon?
    fun rememberPlace(place: LightPlace)
    fun zoomTo(lat: Double, lon: Double, zoom: Int)
    fun stopNavigation()
    fun cancelPlanning()
    fun clearPendingRoute()
    fun requestRoute(destination: LightPlace, profile: RouteProfile, autoStart: Boolean)
}

/** Runs offline place search and maps native results to [SearchState]. */
internal class SearchController(private val host: SearchHost) {
    private val handler = Handler(Looper.getMainLooper())
    private var timestamp = 0L
    private var timeout: Runnable? = null

    val listener = object : SearchListener {
        override fun onResultsUpdate(results: Array<SearchResult>, timestamp: Long) {
            if (timestamp != this@SearchController.timestamp) return
            val current = host.snapshot().search as? SearchState.Searching ?: return
            val hits = results.mapIndexedNotNull { index, result ->
                if (result.type != SearchResult.TYPE_RESULT) return@mapIndexedNotNull null
                val context = host.appContext() ?: return@mapIndexedNotNull null
                val place = result.toLightPlace(result.name.ifBlank { result.getTitle(context) }, index)
                SearchHit(place, index)
            }
            Log.d(TAG, "Search results for \"${current.query}\": ${results.size} raw, ${hits.size} places")
            host.updateSnapshot { snapshot ->
                if (snapshot.search !is SearchState.Searching) snapshot
                else snapshot.copy(search = SearchState.Results(current.query, hits, complete = false))
            }
        }

        override fun onResultsEnd(timestamp: Long) {
            if (timestamp != this@SearchController.timestamp) return
            host.updateSnapshot { snapshot ->
                val search = snapshot.search
                when (search) {
                    is SearchState.Results -> snapshot.copy(search = search.copy(complete = true))
                    is SearchState.Searching -> snapshot.copy(search = SearchState.Results(search.query, emptyList(), complete = true))
                    SearchState.Idle -> snapshot
                }
            }
        }
    }

    /** Runs an offline place search using installed Organic Maps regions. */
    fun search(query: String, fromCar: Boolean = false): Boolean {
        val text = query.trim()
        if (text.isEmpty()) return false
        val appContext = host.appContext() ?: return false
        var snapshot = host.snapshot()
        if (!snapshot.backendReady) {
            host.updateSnapshot { it.copy(notice = "Maps are still loading") }
            return false
        }
        if (snapshot.isNavigating) {
            if (!fromCar) {
                host.updateSnapshot { it.copy(notice = "End navigation before searching") }
                return false
            }
            host.stopNavigation()
            snapshot = host.snapshot()
        }
        cancelTimeout()
        timestamp = nextTimestamp(timestamp)
        val livePosition = if (host.isLocationPermitted()) host.savedPosition() else null
        val position = livePosition ?: snapshot.myPosition
        // A new search replaces any planned route.
        if (snapshot.isPlanning) host.cancelPlanning()
        host.clearPendingRoute()
        host.updateSnapshot {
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
            timestamp,
            position != null,
            position?.lat ?: 0.0,
            position?.lon ?: 0.0,
        )
        Log.d(TAG, "Search engine accepted \"$text\": $started")
        if (!started) {
            host.updateSnapshot { it.copy(search = SearchState.Results(text, emptyList(), complete = true)) }
        } else {
            // Defensive fallback: if the engine never reports any snapshot, show
            // the empty state instead of an endless "Searching..." page.
            val requestId = timestamp
            val runnable = object : Runnable {
                override fun run() {
                    if (timeout !== this) return
                    timeout = null
                    if (timestamp == requestId && host.snapshot().search is SearchState.Searching) {
                        Log.w(TAG, "Search timed out for \"$text\"")
                        host.updateSnapshot { it.copy(search = SearchState.Results(text, emptyList(), complete = true)) }
                    }
                }
            }
            timeout = runnable
            handler.postDelayed(runnable, SEARCH_TIMEOUT_MS)
        }
        return started
    }

    /** Search requested from the projected car screen (allowed while navigating). */
    fun searchFromCar(query: String) {
        if (query.isBlank()) return
        if (host.snapshot().isNavigating) host.stopNavigation()
        search(query, fromCar = true)
    }

    /** Light Car tapped a search result: select it, route from here, and start guidance. */
    fun handleCarSelectResult(index: Int) {
        val results = host.snapshot().search as? SearchState.Results ?: return
        val hit = results.hits.getOrNull(index) ?: return
        if (host.snapshot().isNavigating) host.stopNavigation()
        selectSearchHit(hit)
        host.requestRoute(hit.place, RouteProfile.Car, autoStart = true)
    }

    /** Leaves an in-progress search and returns the panel to its normal state. */
    fun clear() {
        timestamp = 0L
        cancelTimeout()
        host.updateSnapshot { it.copy(search = SearchState.Idle) }
    }

    /** Selects a result from the current search snapshot and moves the map to it. */
    fun selectSearchHit(hit: SearchHit) {
        if (host.snapshot().isNavigating) return
        if (host.snapshot().isPlanning) host.cancelPlanning()
        host.clearPendingRoute()
        runCatching { SearchEngine.INSTANCE.showResult(hit.nativeIndex) }
            .onFailure { Log.w(TAG, "Could not show search result: ${it.message}") }
        host.updateSnapshot {
            it.copy(
                selectedPlace = hit.place,
                search = SearchState.Idle,
                route = RouteState.None,
                sheet = Sheet.None,
                notice = null,
            )
        }
        host.rememberPlace(hit.place)
        host.zoomTo(hit.place.lat, hit.place.lon, 15)
    }

    private fun cancelTimeout() {
        timeout?.let { handler.removeCallbacks(it) }
        timeout = null
    }

    private fun nextTimestamp(previous: Long): Long {
        val candidate = System.nanoTime()
        return if (candidate > previous) candidate else previous + 1
    }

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

    private companion object {
        const val TAG = "LightMapsSearch"
        const val SEARCH_VIEWPORT_ZOOM = 12
        const val SEARCH_TIMEOUT_MS = 7_000L
    }
}
