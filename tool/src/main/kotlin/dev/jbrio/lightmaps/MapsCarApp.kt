package dev.jbrio.lightmaps

import com.thelightphone.sdk.car.LightCarAppHandler
import com.thelightphone.sdk.car.LightCarAppState
import dev.jbrio.lightmaps.backend.MapsSnapshot
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import dev.jbrio.lightmaps.backend.PlanningPhase
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.SearchState
import dev.jbrio.lightmaps.backend.formatDirectionsSummary
import dev.jbrio.lightmaps.backend.usesImperialUnits

private const val MAX_CAR_ITEMS = 8

/**
 * Pure projection of the Maps snapshot onto Light Car's app protocol v1.
 *
 * Navigation apps use title/subtitle/status for guidance, `playing` for
 * "route is active", and receive generic transport commands:
 * toggle/play = start or stop, pause = stop, next/previous = cycle recents.
 *
 * Light Car extensions used here:
 * - `mapImage` / `mapRevision` / `mapMime`: JPEG frames of the Organic Maps
 *   canvas for the projected map page.
 * - `itemIds` / `itemTitles` / `itemSubtitles`: address search results shown on
 *   the car screen while a search is active.
 */
fun MapsSnapshot.toCarState(
    imperial: Boolean = usesImperialUnits(),
    carMapImage: ByteArray? = null,
    carMapRevision: Int = 0,
    carMapMime: String = "",
): LightCarAppState {
    val error = backendError
    if (error != null) {
        return LightCarAppState(
            ready = false,
            status = "Maps unavailable",
            title = "MAPS",
            subtitle = "",
            error = error,
        )
    }
    if (!backendReady) {
        return LightCarAppState(
            ready = false,
            status = "Starting maps…",
            title = "MAPS",
            subtitle = "Organic Maps is loading offline maps",
        )
    }

    val base = when (val route = this.route) {
        is RouteState.Navigating -> {
            val summary = route.summary?.let { formatDirectionsSummary(it, imperial) }.orEmpty()
            val primary = route.instruction?.title?.takeIf { it.isNotBlank() }
                ?: "To ${route.destination.title}"
            val detail = route.instruction?.detail?.takeIf { it.isNotBlank() }.orEmpty()
            LightCarAppState(
                ready = true,
                status = "Navigating",
                title = primary,
                subtitle = detail,
                album = summary,
                playing = true,
                hasQueue = false,
                maneuver = route.instruction?.maneuver?.iconKey.orEmpty(),
            )
        }

        is RouteState.Planning -> {
            val summary = route.summary?.let { formatDirectionsSummary(it, imperial) }.orEmpty()
            val status = when (route.phase) {
                PlanningPhase.Building -> "Planning route"
                PlanningPhase.Ready -> if (route.profile == RouteProfile.Transit) "Transit route" else "Route ready"
                PlanningPhase.NeedsMaps -> "Maps needed"
                PlanningPhase.Error -> "No route"
            }
            val subtitle = when (route.phase) {
                PlanningPhase.Building -> "Finding a ${route.profile.label.lowercase()} route (${route.progress}%)"
                PlanningPhase.Ready -> when {
                    route.profile == RouteProfile.Transit -> "View transit steps on your phone"
                    rendererReady -> "Press Start to navigate"
                    else -> "Open Maps on your phone, then press Start"
                }
                PlanningPhase.NeedsMaps -> route.message.ifBlank { "Download maps for this route" }
                PlanningPhase.Error -> route.message.ifBlank { "Could not build a route" }
            }
            LightCarAppState(
                ready = true,
                status = status,
                title = route.destination.title,
                subtitle = subtitle,
                album = summary,
                playing = false,
                hasQueue = false,
            )
        }

        RouteState.None -> {
            val search = this.search
            val selected = selectedPlace
            when {
                search is SearchState.Searching -> LightCarAppState(
                    ready = true,
                    status = "Searching",
                    title = "“${search.query}”",
                    subtitle = "Searching offline maps",
                    album = "",
                    playing = false,
                    hasQueue = false,
                )

                search is SearchState.Results && search.hits.isNotEmpty() -> LightCarAppState(
                    ready = true,
                    status = "Search results",
                    title = "“${search.query}”",
                    subtitle = "${search.hits.size} place" + if (search.hits.size == 1) "" else "s",
                    album = "",
                    playing = false,
                    hasQueue = false,
                )

                search is SearchState.Results && search.complete -> LightCarAppState(
                    ready = true,
                    status = "No places found",
                    title = "“${search.query}”",
                    subtitle = "Try another address",
                    album = "",
                    playing = false,
                    hasQueue = false,
                )

                selected != null -> LightCarAppState(
                    ready = true,
                    status = "Place selected",
                    title = selected.title,
                    subtitle = if (rendererReady) {
                        selected.detailText.ifBlank { "Destination on your map" }
                    } else {
                        "Open Maps on your phone to route"
                    },
                    album = "",
                    playing = false,
                    hasQueue = false,
                )

                else -> {
                    val recent = recents.firstOrNull()
                    LightCarAppState(
                        ready = true,
                        status = "Ready offline",
                        title = "MAPS",
                        subtitle = when {
                            recent != null -> "Recent: ${recent.title}"
                            else -> "Pick a destination on your phone"
                        },
                        album = "",
                        playing = false,
                        hasQueue = false,
                    )
                }
            }
        }
    }

    val hits = (search as? SearchState.Results)?.hits.orEmpty().take(MAX_CAR_ITEMS)
    return base.copy(
        itemIds = hits.map { it.place.id },
        itemTitles = hits.map { it.place.title },
        itemSubtitles = hits.map { it.place.detailText },
        activeItem = -1,
        shuffle = false,
        mapImage = carMapImage,
        mapRevision = carMapRevision,
        mapMime = carMapMime,
        speedMps = speedMps,
        speedLimitMps = speedLimitMps,
        error = carProjectionError ?: base.error,
    )
}

/** Light Car endpoint registered in the tool entry point. */
object MapsCarApp : LightCarAppHandler {
    override fun onServiceCreated() {
        runCatching { OrganicMapsBackend.initialize(com.thelightphone.sdk.LightSdkApplication.appContext) }
    }

    override fun state(): LightCarAppState {
        val snapshot = OrganicMapsBackend.state.value
        val frame = OrganicMapsBackend.carMapFrame()
        return snapshot.toCarState(
            carMapImage = frame?.image,
            carMapRevision = frame?.revision ?: 0,
            carMapMime = frame?.mime.orEmpty(),
        )
    }

    override fun onCommand(command: String, itemIndex: Int) {
        OrganicMapsBackend.handleCarCommand(command, itemIndex)
    }

    override fun onSearch(query: String) {
        OrganicMapsBackend.handleCarSearch(query)
    }

    override fun onClientDisconnected() {
        OrganicMapsBackend.onCarClientDisconnected()
    }

    override fun onMapScroll(dx: Float, dy: Float) {
        OrganicMapsBackend.carMapScroll(dx, dy)
    }

    override fun onMapScale(factor: Float, focusX: Float, focusY: Float) {
        OrganicMapsBackend.carMapScale(factor, focusX, focusY)
    }

    override fun onMapViewport(left: Float, top: Float, right: Float, bottom: Float) {
        OrganicMapsBackend.setCarViewport(left, top, right, bottom)
    }

    override fun onMapViewport(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        mapLeft: Float,
        mapTop: Float,
        mapRight: Float,
        mapBottom: Float,
    ) {
        OrganicMapsBackend.setCarViewport(mapLeft, mapTop, mapRight, mapBottom)
    }

    override fun onMapLocate() {
        OrganicMapsBackend.carMapLocate()
    }
}
