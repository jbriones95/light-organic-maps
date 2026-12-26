package dev.jbrio.lightmaps.backend

import app.organicmaps.sdk.util.Distance
import app.organicmaps.sdk.util.Distance.Units
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A WGS84 position in degrees. */
data class LatLon(val lat: Double, val lon: Double)

/** Stable display id for a place without a provider id. */
internal fun placeId(lat: Double, lon: Double): String =
    String.format(Locale.US, "%.5f,%.5f", lat, lon)

/** A place that can be shown on the map, saved to recents, or used as a destination. */
data class LightPlace(
    val id: String,
    val title: String,
    val subtitle: String = "",
    val address: String = "",
    val lat: Double,
    val lon: Double,
    val distanceMeters: Double? = null,
) {
    /** Secondary facts (feature type, address) shown on separate lines under the title. */
    val detailLines: List<String>
        get() = listOf(subtitle, address)
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(title.trim(), ignoreCase = true) }
            .distinct()

    /** Single-string form for native descriptions and compact protocol fields. */
    val detailText: String
        get() = detailLines.joinToString(", ")

    val hasCoordinates: Boolean
        get() = !lat.isNaN() && !lon.isNaN() && (lat != 0.0 || lon != 0.0)

    fun samePlaceAs(other: LightPlace): Boolean =
        id == other.id ||
            (title.equals(other.title, ignoreCase = true) &&
                abs(lat - other.lat) < 1e-5 &&
                abs(lon - other.lon) < 1e-5)
}

/** A search hit keeps the native result index Organic Maps needs to select it. */
data class SearchHit(val place: LightPlace, val nativeIndex: Int)

enum class RouteProfile(val label: String, val tag: String) {
    Car("Drive", "CAR"),
    Transit("Transit", "TRANSIT"),
    Walk("Walk", "WALK"),
    Bicycle("Cycle", "CYCLE"),
    ;

    fun next(): RouteProfile = entries[(ordinal + 1) % entries.size]
}

/** Kinds of transit legs carried by a planned route. */
enum class TransitLegMode(val label: String) {
    Walk("Walk"),
    Bus("Bus"),
    Trolleybus("Trolleybus"),
    Tram("Tram"),
    Subway("Subway"),
    Train("Train"),
    LightRail("Light rail"),
    Monorail("Monorail"),
    CableTram("Cable tram"),
    Funicular("Funicular"),
    AerialLift("Aerial lift"),
    Ferry("Ferry"),
    AirService("Air service"),
    WaterService("Water service"),
    Other("Transit"),
}

/** One walking or riding leg of a planned transit route. */
data class TransitLeg(
    val mode: TransitLegMode,
    val line: String = "",
    val fromStop: String = "",
    val toStop: String = "",
    val distanceText: String = "",
    val durationSeconds: Int = 0,
    val stopCount: Int = 0,
) {
    /** Heading for the leg: "Walk", "Bus 720", etc. */
    val title: String
        get() = when {
            mode == TransitLegMode.Walk -> mode.label
            line.isNotBlank() -> "${mode.label} $line"
            else -> mode.label
        }
}

data class RouteSummary(val distanceMeters: Double, val durationSeconds: Int)

/** One guidance line shown in navigation and on the car screen. */
/** Structured turn direction from the native router, independent of street names. */
enum class RouteManeuver(val iconKey: String) {
    Straight("straight"),
    SlightLeft("slight_left"),
    Left("left"),
    SharpLeft("sharp_left"),
    SlightRight("slight_right"),
    Right("right"),
    SharpRight("sharp_right"),
    UTurnLeft("uturn_left"),
    UTurnRight("uturn_right"),
    Roundabout("roundabout"),
    Arrival("arrival"),
    Ferry("ferry"),
}

data class RouteInstruction(
    val title: String,
    val detail: String = "",
    val maneuver: RouteManeuver? = null,
)

enum class PlanningPhase { Building, Ready, NeedsMaps, Error }

sealed interface RouteState {
    data object None : RouteState

    data class Planning(
        val destination: LightPlace,
        val profile: RouteProfile,
        val phase: PlanningPhase,
        val progress: Int = 0,
        val summary: RouteSummary? = null,
        val message: String = "",
        val missingMaps: List<String> = emptyList(),
        /** Complete turn list captured from the native router for the steps page. */
        val steps: List<RouteInstruction> = emptyList(),
        /** Walking and riding legs for a transit route. */
        val transitLegs: List<TransitLeg> = emptyList(),
    ) : RouteState

    data class Navigating(
        val destination: LightPlace,
        val profile: RouteProfile,
        val instruction: RouteInstruction? = null,
        val nextInstruction: RouteInstruction? = null,
        val summary: RouteSummary? = null,
        /** Complete turn list for the steps page (including the final arrival). */
        val steps: List<RouteInstruction> = emptyList(),
    ) : RouteState
}

sealed interface SearchState {
    data object Idle : SearchState
    data class Searching(val query: String) : SearchState
    data class Results(
        val query: String,
        val hits: List<SearchHit>,
        val complete: Boolean = false,
    ) : SearchState
}

enum class Sheet { None, Recents, Offline, About }

data class OfflineRegion(
    val id: String,
    val name: String,
    val sizeBytes: Long = 0L,
    val status: Int = 0,
    val progress: Float = 0f,
)

data class RegionOption(
    val id: String,
    val name: String,
    val status: Int = 0,
    val progress: Float = 0f,
    val sizeBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
)

data class OfflineState(
    val downloaded: List<OfflineRegion> = emptyList(),
    val matches: List<RegionOption> = emptyList(),
    val query: String = "",
    val searching: Boolean = false,
    val searched: Boolean = false,
)

enum class MapTone { Dark, Clear }

/** Everything the Maps screen and the car endpoint draw from. */
data class MapsSnapshot(
    val backendReady: Boolean = false,
    val backendError: String? = null,
    val rendererReady: Boolean = false,
    val componentReady: Boolean = false,
    val myPosition: LatLon? = null,
    val locationActive: Boolean = false,
    val selectedPlace: LightPlace? = null,
    val search: SearchState = SearchState.Idle,
    val route: RouteState = RouteState.None,
    val sheet: Sheet = Sheet.None,
    val recents: List<LightPlace> = emptyList(),
    val offline: OfflineState = OfflineState(),
    val notice: String? = null,
    val mapTone: MapTone = MapTone.Dark,
    /** Whether turn-by-turn voice prompts are spoken while navigating. */
    val voiceGuidanceEnabled: Boolean = true,
    val initialViewApplied: Boolean = false,
    /** Preferred travel mode chosen on the route form / mode screen. */
    val travelProfile: RouteProfile = RouteProfile.Car,
    /** Current GPS speed and road speed limit (m/s, limit < 0 when unknown). */
    val speedMps: Float = 0f,
    val speedLimitMps: Float = -1f,
    /** The off-screen car projector owns the map surface; phone map views must stay detached. */
    val carProjectionActive: Boolean = false,
    /** Last projected-map failure for the Light Car page, cleared on retry or first frame. */
    val carProjectionError: String? = null,
    /** Saved places pinned at the top of the Recents list. */
    val favorites: List<LightPlace> = emptyList(),
) {
    val isNavigating: Boolean get() = route is RouteState.Navigating
    val isPlanning: Boolean get() = route is RouteState.Planning
    val destination: LightPlace?
        get() = when (val r = route) {
            is RouteState.Navigating -> r.destination
            is RouteState.Planning -> r.destination
            RouteState.None -> null
        }
}

/** Fast-changing device location and vehicle data, kept apart from route UI state. */
data class LocationSnapshot(
    val position: LatLon? = null,
    val active: Boolean = false,
    val speedMps: Float = 0f,
    val speedLimitMps: Float = -1f,
)

/** Coarse location state for screens that only show whether a fix is available. */
data class LocationStatus(
    val hasPosition: Boolean = false,
    val active: Boolean = false,
)

/** Route, destination selection and initial map framing. */
data class NavigationSnapshot(
    val route: RouteState = RouteState.None,
    val selectedPlace: LightPlace? = null,
    val initialViewApplied: Boolean = false,
) {
    val isNavigating: Boolean get() = route is RouteState.Navigating
    val isPlanning: Boolean get() = route is RouteState.Planning
}

/** Saved and recent places. */
data class PlacesSnapshot(
    val recents: List<LightPlace> = emptyList(),
    val favorites: List<LightPlace> = emptyList(),
)

/** Map engine readiness and projected-car surface ownership. */
data class ProjectionSnapshot(
    val backendReady: Boolean = false,
    val backendError: String? = null,
    val rendererReady: Boolean = false,
    val componentReady: Boolean = false,
    val carProjectionActive: Boolean = false,
)

/** User preferences that change rarely and are shared by settings pages. */
data class SettingsSnapshot(
    val mapTone: MapTone = MapTone.Dark,
    val voiceGuidanceEnabled: Boolean = true,
    val travelProfile: RouteProfile = RouteProfile.Car,
)

internal fun MapsSnapshot.toLocationSnapshot(): LocationSnapshot =
    LocationSnapshot(myPosition, locationActive, speedMps, speedLimitMps)

internal fun MapsSnapshot.toLocationStatus(): LocationStatus =
    LocationStatus(hasPosition = myPosition != null, active = locationActive)

internal fun MapsSnapshot.toNavigationSnapshot(): NavigationSnapshot =
    NavigationSnapshot(route, selectedPlace, initialViewApplied)

internal fun MapsSnapshot.toPlacesSnapshot(): PlacesSnapshot =
    PlacesSnapshot(recents, favorites)

internal fun MapsSnapshot.toProjectionSnapshot(): ProjectionSnapshot =
    ProjectionSnapshot(backendReady, backendError, rendererReady, componentReady, carProjectionActive)

internal fun MapsSnapshot.toSettingsSnapshot(): SettingsSnapshot =
    SettingsSnapshot(mapTone, voiceGuidanceEnabled, travelProfile)

/** Latest rendered map frame for Light Car's projected screen (JPEG). */
data class CarMapFrame(
    val revision: Int,
    val image: ByteArray,
    val mime: String,
)

sealed interface CarAction {
    data object None : CarAction
    data object StartNavigation : CarAction
    data object StopNavigation : CarAction
    data class PlanSelected(val destination: LightPlace, val profile: RouteProfile = RouteProfile.Car) : CarAction
    data class CycleRecent(val delta: Int) : CarAction
}

/** Light Car protocol v1 commands as understood by the navigation endpoint. */
object CarProtocolCommands {
    const val TOGGLE = "toggle"
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val NEXT = "next"
    const val PREVIOUS = "previous"
    const val SELECT_RESULT = "select_result"
    const val PROJECT_START = "project_start"
    const val PROJECT_STOP = "project_stop"

    val supported: Set<String> = setOf(
        TOGGLE,
        PLAY,
        PAUSE,
        NEXT,
        PREVIOUS,
        SELECT_RESULT,
        PROJECT_START,
        PROJECT_STOP,
    )
}

/**
 * Decides what a car button (or steering-wheel key) means in the current
 * snapshot. Pure so it can be unit tested on the host.
 */
fun planCarAction(snapshot: MapsSnapshot, command: String): CarAction {
    if (!snapshot.backendReady || snapshot.backendError != null) return CarAction.None
    val route = snapshot.route
    val hasLocation = snapshot.myPosition != null
    return when (command) {
        CarProtocolCommands.TOGGLE, CarProtocolCommands.PLAY -> when {
            route is RouteState.Navigating -> {
                if (command == CarProtocolCommands.PLAY) CarAction.None else CarAction.StopNavigation
            }
            route is RouteState.Planning && route.phase == PlanningPhase.Ready &&
                route.profile != RouteProfile.Transit -> CarAction.StartNavigation
            route is RouteState.Planning -> CarAction.None
            snapshot.selectedPlace != null && hasLocation -> CarAction.PlanSelected(snapshot.selectedPlace)
            snapshot.recents.isNotEmpty() && hasLocation -> CarAction.CycleRecent(1)
            else -> CarAction.None
        }
        CarProtocolCommands.PAUSE -> if (route is RouteState.Navigating) CarAction.StopNavigation else CarAction.None
        CarProtocolCommands.NEXT -> when {
            route is RouteState.Navigating || snapshot.recents.isEmpty() -> CarAction.None
            else -> CarAction.CycleRecent(1)
        }
        CarProtocolCommands.PREVIOUS -> when {
            route is RouteState.Navigating || snapshot.recents.isEmpty() -> CarAction.None
            else -> CarAction.CycleRecent(-1)
        }
        else -> CarAction.None
    }
}

// ---------------------------------------------------------------- formatting

/**
 * Organic Maps `Distance.mDistance` is already expressed in the display units
 * in `mUnits` (and rounded by `CreateFormatted`), not always metres. Convert
 * it back to metres before doing any of our own formatting or arithmetic.
 */
fun distanceToMeters(distance: Distance?): Double? {
    if (distance == null) return null
    val value = distance.mDistance
    if (!value.isFinite() || value < 0.0) return null
    return when (distance.mUnits) {
        Units.Meters -> value
        Units.Kilometers -> value * 1000.0
        Units.Feet -> value * 0.3048
        Units.Miles -> value * 1609.344
        else -> null
    }
}

fun usesImperialUnits(locale: Locale = Locale.getDefault()): Boolean =
    locale.country.equals("US", ignoreCase = true) ||
        locale.country.equals("LR", ignoreCase = true) ||
        locale.country.equals("MM", ignoreCase = true) ||
        locale.country.equals("GB", ignoreCase = true)

fun formatDistanceMeters(meters: Double, imperial: Boolean = usesImperialUnits()): String {
    if (meters.isNaN() || meters < 0.0) return ""
    return if (imperial) {
        val feet = meters * 3.28084
        when {
            feet < 1000.0 -> "${((feet / 10.0).roundToInt() * 10).coerceAtLeast(10)} ft"
            else -> {
                val miles = meters / 1609.344
                if (miles >= 100.0) "${miles.roundToInt()} mi" else "${oneDecimal(miles)} mi"
            }
        }
    } else {
        when {
            meters < 1000.0 -> "${meters.roundToInt()} m"
            else -> "${oneDecimal(meters / 1000.0)} km"
        }
    }
}

/**
 * LightOS Directions-style summary used by the phone navigation pages:
 * "4 mins / 1.0 km" (matching Light's native Directions tool).
 */
fun formatDirectionsSummary(summary: RouteSummary, imperial: Boolean = usesImperialUnits()): String {
    val duration = formatDirectionsDuration(summary.durationSeconds)
    val distance = formatDirectionsDistance(summary.distanceMeters, imperial)
    return if (duration.isBlank()) distance else "$duration / $distance"
}

fun formatDirectionsDuration(seconds: Int): String {
    if (seconds < 0) return ""
    val totalMinutes = (seconds + 30) / 60
    return when {
        totalMinutes < 1 -> "<1 min"
        totalMinutes == 1 -> "1 min"
        totalMinutes < 60 -> "$totalMinutes mins"
        else -> {
            val hours = totalMinutes / 60
            val minutes = totalMinutes % 60
            val hourPart = if (hours == 1) "1 h" else "$hours h"
            if (minutes == 0) hourPart else "$hourPart $minutes mins"
        }
    }
}

fun formatDirectionsDistance(meters: Double, imperial: Boolean = usesImperialUnits()): String {
    if (meters.isNaN() || meters < 0.0) return ""
    if (!imperial && meters >= 1000.0) {
        return String.format(Locale.US, "%.1f km", meters / 1000.0)
    }
    return formatDistanceMeters(meters, imperial)
}

/** Combines Organic Maps' formatted transit distance value and unit suffix. */
fun formatTransitDistance(distance: String?, units: String?): String {
    val value = distance?.trim().orEmpty()
    val suffix = units?.trim().orEmpty()
    return when {
        value.isEmpty() -> ""
        suffix.isEmpty() -> value
        value.endsWith(suffix, ignoreCase = true) -> value
        else -> "$value $suffix"
    }
}

/** Parses Organic Maps' formatted transit distance back into metres when possible. */
fun parseTransitDistanceMeters(distance: String?, units: String?): Double? {
    val value = distance?.trim()?.replace(',', '.')?.toDoubleOrNull() ?: return null
    val unit = units?.trim()?.lowercase(Locale.US).orEmpty()
    val factor = when {
        unit.startsWith("km") -> 1000.0
        unit.startsWith("mi") -> 1609.344
        unit.startsWith("ft") || unit.startsWith("feet") -> 0.3048
        unit.startsWith("m") -> 1.0
        else -> null
    } ?: return null
    return value * factor
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) "${oneDecimal(mb / 1024.0)} GB" else {
        val rounded = (mb * 10).roundToInt() / 10.0
        if (rounded >= 100.0) "${rounded.roundToInt()} MB" else "${oneDecimal(rounded)} MB"
    }
}

fun formatCoordinates(lat: Double, lon: Double): String =
    String.format(Locale.US, "%.4f, %.4f", lat, lon)

private fun oneDecimal(value: Double): String {
    val rounded = (value * 10.0).roundToInt() / 10.0
    return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else String.format(Locale.US, "%.1f", rounded)
}
