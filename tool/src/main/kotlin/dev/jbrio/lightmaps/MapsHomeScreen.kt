package dev.jbrio.lightmaps

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightSdkApplication
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.designVerticalPxToDp
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.LightPlace
import dev.jbrio.lightmaps.backend.MapTone
import dev.jbrio.lightmaps.backend.MapsSnapshot
import dev.jbrio.lightmaps.backend.OfflineRegion
import dev.jbrio.lightmaps.backend.OfflineState
import dev.jbrio.lightmaps.backend.OrganicMapHostHolder
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import dev.jbrio.lightmaps.backend.PlanningPhase
import dev.jbrio.lightmaps.backend.RegionOption
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.RouteSummary
import dev.jbrio.lightmaps.backend.SearchState
import dev.jbrio.lightmaps.backend.TransitLeg
import dev.jbrio.lightmaps.backend.formatBytes
import dev.jbrio.lightmaps.backend.formatDirectionsDistance
import dev.jbrio.lightmaps.backend.formatDirectionsDuration
import dev.jbrio.lightmaps.backend.formatDirectionsSummary
import dev.jbrio.lightmaps.backend.formatDistanceMeters
import dev.jbrio.lightmaps.backend.mapHostContainer
import dev.jbrio.lightmaps.backend.usesImperialUnits
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.roundToInt

// ============================================================================
// Home: the Directions-style route form (From / To / Mode / START / MAP).
// ============================================================================

@InitialScreen
class MapsHomeScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    private var resumeTick by mutableIntStateOf(0)
    private var inlineMap by mutableStateOf(false)

    override fun goBack(result: Unit?) {
        if (inlineMap) {
            inlineMap = false
        } else {
            super.goBack(result)
        }
    }

    override fun willShow() {
        resumeTick++
        OrganicMapsBackend.onUiShown()
    }

    private fun openSearch() {
        editText(
            title = "SEARCH DESTINATION",
            text = "",
            singleLine = true,
            autoCapitalize = true,
            submitLabel = "SEARCH",
            submitIcon = LightIcons.SEARCH,
            showBackButton = true,
        ) { result ->
            if (result is LightTextEditResult.Submitted && result.text.isNotBlank()) {
                // Search state drives the transition to SearchResultsScreen below.
                OrganicMapsBackend.search(result.text)
            }
        }
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        val permissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.ACCESS_FINE_LOCATION)
        var hasLocationPermission by remember { mutableStateOf(false) }
        var permissionPoll by remember { mutableIntStateOf(0) }
        var pendingRoute by remember { mutableStateOf<LightPlace?>(null) }
        var pendingProfile by remember { mutableStateOf(RouteProfile.Car) }
        var pendingAutoStart by remember { mutableStateOf(false) }
        var mapArea by remember { mutableStateOf(Rect.Zero) }
        var rootBounds by remember { mutableStateOf(Rect.Zero) }
        val density = LocalDensity.current.density

        suspend fun readLocationPermission(): Boolean =
            checkPermission(Manifest.permission.ACCESS_FINE_LOCATION).asKotlinResult
                .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
                .getOrDefault(false)

        fun applyGranted() {
            hasLocationPermission = true
            OrganicMapsBackend.onLocationPermissionChanged(true)
            pendingRoute?.let { place ->
                pendingRoute = null
                OrganicMapsBackend.requestRoute(place, pendingProfile, autoStart = pendingAutoStart)
            }
        }

        fun startRoute(place: LightPlace, routeProfile: RouteProfile, autoStart: Boolean) {
            if (hasLocationPermission) {
                OrganicMapsBackend.requestRoute(place, routeProfile, autoStart = autoStart)
            } else {
                pendingRoute = place
                pendingProfile = routeProfile
                pendingAutoStart = autoStart
                OrganicMapsBackend.postNotice("Allow location to plan a route from here")
                permissionLauncher?.launch()
                permissionPoll++
            }
        }

        // Pick up Light's permission answer when returning to the tool.
        LaunchedEffect(resumeTick) {
            val granted = readLocationPermission()
            if (granted) {
                if (!hasLocationPermission) applyGranted() else OrganicMapsBackend.onLocationPermissionChanged(true)
            } else {
                hasLocationPermission = false
                OrganicMapsBackend.onLocationPermissionChanged(false)
            }
        }

        // Light's permission launcher has no result callback; poll briefly after opening it.
        LaunchedEffect(permissionPoll) {
            if (permissionPoll == 0 || hasLocationPermission) return@LaunchedEffect
            repeat(40) {
                delay(750)
                if (readLocationPermission()) {
                    applyGranted()
                    return@LaunchedEffect
                }
            }
        }

        LaunchedEffect(snapshot.rendererReady) {
            if (snapshot.rendererReady) {
                OrganicMapsBackend.onLocationPermissionChanged(hasLocationPermission)
            }
        }

        // Defensive fallback; location fixes normally refresh guidance directly.
        LaunchedEffect(snapshot.isNavigating) {
            if (!snapshot.isNavigating) return@LaunchedEffect
            while (isActive) {
                OrganicMapsBackend.refreshForPoll()
                delay(5_000)
            }
        }

        LaunchedEffect(snapshot.notice) {
            val notice = snapshot.notice ?: return@LaunchedEffect
            delay(5000)
            if (OrganicMapsBackend.state.value.notice == notice) OrganicMapsBackend.dismissNotice()
        }

        // State-driven transition: works even if the keyboard callback is dropped
        // while the Activity is resuming.
        val searchActive = snapshot.search !is SearchState.Idle
        LaunchedEffect(searchActive) {
            if (searchActive) navigateTo(::SearchResultsScreen)
        }

        LaunchedEffect(snapshot.isNavigating) {
            if (!snapshot.isNavigating && inlineMap) inlineMap = false
        }

        fun locate() {
            if (snapshot.myPosition != null) {
                OrganicMapsBackend.onLocationPermissionChanged(hasLocationPermission)
                if (!OrganicMapsBackend.locateMe()) OrganicMapsBackend.postNotice("Finding your location…")
            } else if (hasLocationPermission) {
                OrganicMapsBackend.postNotice("Finding your location…")
                OrganicMapsBackend.locateWhenFixArrives()
            } else {
                permissionPoll++
                permissionLauncher?.launch()
            }
        }

        LightTheme(colors = themeColors) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background)
                    .onGloballyPositioned { rootBounds = it.boundsInWindow() },
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    val routeState = snapshot.route
                    if (routeState is RouteState.Navigating) {
                        if (inlineMap) {
                            DirectionsTopBar(
                                leftButton = LightBarButton.LightIcon(
                                    icon = LightIcons.BACK,
                                    onClick = { inlineMap = false },
                                    contentDescription = "Back to navigation",
                                ),
                                rightButton = LightBarButton.LightIcon(
                                    icon = LightIcons.CLOSE,
                                    onClick = { OrganicMapsBackend.stopNavigation() },
                                    contentDescription = "End navigation",
                                ),
                            )
                            TurnInstructionHeader(
                                instruction = routeState.instruction,
                                iconSize = 2.3f,
                                titleVariant = LightTextVariant.Copy,
                                detailVariant = LightTextVariant.Copy,
                                modifier = Modifier.padding(
                                    horizontal = 1f.gridUnitsAsDp(),
                                    vertical = 0.35f.verticalGridUnitsAsDp(),
                                ),
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .onGloballyPositioned { mapArea = it.boundsInWindow() },
                            )
                            val summary = routeState.summary?.let {
                                formatDirectionsSummary(it, usesImperialUnits())
                            } ?: routeState.profile.tag
                            LightBottomBar(
                                items = listOf(
                                    LightBarButton.LightIcon(
                                        icon = LightIcons.CROSSHAIR,
                                        onClick = { locate() },
                                        contentDescription = "My location",
                                        enabled = snapshot.backendReady,
                                    ),
                                    LightBarButton.Text(text = summary, onClick = null),
                                    LightBarButton.LightIcon(
                                        icon = LightIcons.LIST,
                                        onClick = { navigateTo(::NavigationStepsScreen) },
                                        contentDescription = "Steps",
                                    ),
                                ),
                            )
                        } else {
                            DirectionsTopBar(
                                leftButton = LightBarButton.LightIcon(
                                    icon = LightIcons.CLOSE,
                                    onClick = { OrganicMapsBackend.stopNavigation() },
                                    contentDescription = "End navigation",
                                ),
                            )
                            NavigationTextView(
                                notice = snapshot.notice,
                                route = routeState,
                                onMap = { inlineMap = true },
                                onSteps = { navigateTo(::NavigationStepsScreen) },
                            )
                        }
                    } else if (routeState is RouteState.Planning) {
                        DirectionsTopBar()
                        RouteTextView(
                            notice = snapshot.notice,
                            route = routeState,
                            onMap = { navigateTo(::MapScreen) },
                            onOpenOffline = { navigateTo(::OfflineMapsScreen) },
                        )
                    } else {
                        DirectionsTopBar()
                        RouteFormContent(
                            snapshot = snapshot,
                            notice = snapshot.notice,
                            onProfile = { navigateTo(::TransportModeScreen) },
                            onSearch = { openSearch() },
                            onLocate = { locate() },
                            onSettings = { navigateTo(::SettingsScreen) },
                            onMap = { navigateTo(::MapScreen) },
                            onRecents = { navigateTo(::RecentsScreen) },
                            onStart = {
                                val destination = snapshot.selectedPlace
                                if (destination != null) {
                                    startRoute(destination, snapshot.travelProfile, autoStart = true)
                                } else {
                                    openSearch()
                                }
                            },
                        )
                    }
                }
                // Organic Maps needs a renderer surface before it can build
                // routes or follow GPS. Keep one shared MapView warm behind the
                // text form and grow it into the map area for the inline map
                // page; resizing keeps its surface alive so it opens instantly.
                if (snapshot.backendReady && !snapshot.carProjectionActive) {
                    val area = mapArea
                    val showInlineMap = inlineMap && area.width > 0f && area.height > 0f
                    val mapModifier = if (showInlineMap) {
                        val x = (area.left - rootBounds.left).roundToInt()
                        val y = (area.top - rootBounds.top).roundToInt()
                        Modifier
                            .offset { IntOffset(x, y) }
                            .size(
                                width = (area.width / density).dp,
                                height = (area.height / density).dp,
                            )
                    } else {
                        Modifier
                            .size(1.dp)
                            .align(Alignment.TopStart)
                    }
                    AndroidView(
                        modifier = mapModifier,
                        factory = { viewContext ->
                            mapHostContainer(viewContext, OrganicMapHostHolder.acquire(viewContext))
                        },
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------- route form body

@Composable
private fun ColumnScope.RouteFormContent(
    snapshot: MapsSnapshot,
    notice: String?,
    onProfile: () -> Unit,
    onSearch: () -> Unit,
    onLocate: () -> Unit,
    onSettings: () -> Unit,
    onMap: () -> Unit,
    onRecents: () -> Unit,
    onStart: () -> Unit,
) {
    val destination = snapshot.selectedPlace
    val positionLabel = when {
        snapshot.myPosition != null -> "Current location"
        snapshot.locationActive -> "Finding your location…"
        else -> "Current location"
    }
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 1f.gridUnitsAsDp()),
    ) {
        // Native Directions form rhythm: small labels, large underlined
        // values, a refresh icon with From and a Recents icon with To.
        Spacer(Modifier.height(1f.verticalGridUnitsAsDp()))
        DirectionsFormField(
            label = "From:",
            value = positionLabel,
            placeholder = "Current location",
            valueVariant = LightTextVariant.Heading,
            onClick = onLocate,
            trailingIcon = LightIcons.REFRESH,
            trailingDescription = "Refresh location",
            onTrailingClick = onLocate,
        )
        Spacer(Modifier.height(1.5f.verticalGridUnitsAsDp()))
        DirectionsFormField(
            label = "To:",
            value = destination?.title.orEmpty(),
            placeholder = "Search location",
            valueVariant = LightTextVariant.Heading,
            onClick = onSearch,
            trailingIcon = LightIcons.LIST,
            trailingDescription = "Recents",
            onTrailingClick = onRecents,
        )
        Spacer(Modifier.height(1.5f.verticalGridUnitsAsDp()))
        LightText(text = "Mode of Transportation", variant = LightTextVariant.Detail)
        LightText(
            text = routeModeName(snapshot.travelProfile),
            variant = LightTextVariant.Subtitle,
            modifier = Modifier
                .fillMaxWidth()
                .lightClickable(onClick = onProfile),
        )
        Spacer(Modifier.height(1f.verticalGridUnitsAsDp()))
        NoticeLine(notice)
        Spacer(Modifier.height(0.5f.verticalGridUnitsAsDp()))
    }
    LightBottomBar(
        items = listOf(
            LightBarButton.LightIcon(
                icon = LightIcons.SETTINGS,
                onClick = onSettings,
                contentDescription = "Settings",
            ),
            LightBarButton.Text(
                text = "START",
                enabled = snapshot.backendReady,
                onClick = onStart,
            ),
            LightBarButton.LightIcon(
                icon = LightIcons.MAP,
                onClick = onMap,
                contentDescription = "Map",
            ),
        ),
    )
}

/**
 * Light Directions-style editable field: small label, large value and the
 * LightOS 80%-width underline bar, with an optional trailing action icon.
 */
@Composable
private fun DirectionsFormField(
    label: String,
    value: String,
    placeholder: String,
    valueVariant: LightTextVariant,
    onClick: () -> Unit,
    trailingIcon: com.thelightphone.sdk.ui.LightIconConfiguration? = null,
    trailingDescription: String = "",
    onTrailingClick: (() -> Unit)? = null,
) {
    val colors = LightThemeTokens.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        LightText(text = label, variant = LightTextVariant.Detail)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 0.25f.gridUnitsAsDp()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .lightClickable(onClick = onClick),
            ) {
                LightText(
                    text = if (value.isBlank()) placeholder else value,
                    variant = valueVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(0.5f.gridUnitsAsDp()))
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth(0.8f)
                        .height(3f.designVerticalPxToDp())
                        .background(colors.content),
                )
            }
            if (trailingIcon != null) {
                LightIcon(
                    icon = trailingIcon,
                    size = 1.8f,
                    contentDescription = trailingDescription,
                    modifier = Modifier
                        .padding(start = 0.6f.gridUnitsAsDp())
                        .lightClickable(onClick = onTrailingClick ?: onClick),
                )
            }
        }
    }
}

// ------------------------------------------------------ transportation mode

class TransportModeScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    centerTitle = "Mode of Transportation",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
                    RouteProfile.entries.forEach { profile ->
                        val selected = profile == snapshot.travelProfile
                        DirectionsListRow(
                            title = routeModeName(profile),
                            trailingIcon = if (selected) LightIcons.SELECT_ON else LightIcons.SELECT_OFF,
                            titleVariant = if (selected) LightTextVariant.Heading else LightTextVariant.Copy,
                            onClick = {
                                OrganicMapsBackend.setTravelProfile(profile)
                                goBack()
                            },
                        )
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------- route build / error

@Composable
private fun ColumnScope.RouteTextView(
    notice: String?,
    route: RouteState.Planning,
    onMap: () -> Unit,
    onOpenOffline: () -> Unit,
) {
    val imperial = usesImperialUnits()
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        if (route.phase == PlanningPhase.Building) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
                contentAlignment = Alignment.Center,
            ) {
                LightText(
                    text = "${route.progress.coerceIn(0, 100)}%",
                    variant = LightTextVariant.Heading,
                    align = TextAlign.Center,
                )
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.Text(
                        text = "CANCEL",
                        onClick = { OrganicMapsBackend.clearRoute() },
                    ),
                ),
            )
            return
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 1f.gridUnitsAsDp()),
        ) {
            Spacer(Modifier.height(0.4f.verticalGridUnitsAsDp()))
            LightText(
                text = route.destination.title,
                variant = LightTextVariant.Copy,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            route.destination.detailLines.forEachIndexed { index, line ->
                LightText(
                    text = line,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = (if (index == 0) 0.15f else 0.05f).verticalGridUnitsAsDp()),
                )
            }
            Spacer(Modifier.height(0.85f.verticalGridUnitsAsDp()))
            when (route.phase) {
                PlanningPhase.Ready -> {
                    route.summary?.let { summary ->
                        RouteSummaryFacts(summary, imperial)
                    }
                    LightText(
                        text = if (route.profile == RouteProfile.Transit) "Transit route" else "Route ready",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.35f.verticalGridUnitsAsDp()),
                    )
                    if (route.profile == RouteProfile.Transit && route.transitLegs.isNotEmpty()) {
                        Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
                        route.transitLegs.forEach { leg -> TransitLegRow(leg) }
                    }
                }
                PlanningPhase.NeedsMaps -> {
                    LightText(
                        text = route.message.ifBlank { "Download maps for this route" },
                        variant = LightTextVariant.Copy,
                    )
                    LightText(
                        text = "Download the maps for this route, then retry.",
                        variant = LightTextVariant.Paragraph,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                    )
                }
                PlanningPhase.Error -> {
                    LightText(
                        text = route.message.ifBlank { "Could not build a route" },
                        variant = LightTextVariant.Copy,
                    )
                    LightText(
                        text = "Check that your region is downloaded, then try again.",
                        variant = LightTextVariant.Paragraph,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
                    )
                }
                PlanningPhase.Building -> Unit
            }
            NoticeLine(notice)
            Spacer(Modifier.height(0.5f.verticalGridUnitsAsDp()))
        }

        when (route.phase) {
            PlanningPhase.Ready -> if (route.profile == RouteProfile.Transit) {
                LightBottomBar(
                    items = listOf(
                        LightBarButton.LightIcon(
                            icon = LightIcons.MAP,
                            onClick = onMap,
                            contentDescription = "Map",
                        ),
                        LightBarButton.LightIcon(
                            icon = LightIcons.CLOSE,
                            onClick = { OrganicMapsBackend.clearRoute() },
                            contentDescription = "Cancel route",
                        ),
                    ),
                )
            } else {
                LightBottomBar(
                    items = listOf(
                        LightBarButton.LightIcon(
                            icon = LightIcons.MAP,
                            onClick = onMap,
                            contentDescription = "Map",
                        ),
                        LightBarButton.Text(
                            text = "START",
                            onClick = { OrganicMapsBackend.startNavigation() },
                        ),
                        LightBarButton.LightIcon(
                            icon = LightIcons.CLOSE,
                            onClick = { OrganicMapsBackend.clearRoute() },
                            contentDescription = "Cancel route",
                        ),
                    ),
                )
            }
            PlanningPhase.NeedsMaps -> LightBottomBar(
                items = listOf(
                    LightBarButton.LightIcon(
                        icon = LightIcons.DOWNLOAD_ARROW,
                        onClick = {
                            OrganicMapsBackend.downloadMissingMaps()
                            onOpenOffline()
                        },
                        contentDescription = "Download maps",
                    ),
                    LightBarButton.Text(
                        text = "RETRY",
                        onClick = { OrganicMapsBackend.requestRoute(route.destination, route.profile) },
                    ),
                    LightBarButton.LightIcon(
                        icon = LightIcons.CLOSE,
                        onClick = { OrganicMapsBackend.clearRoute() },
                        contentDescription = "Cancel route",
                    ),
                ),
            )
            else -> LightBottomBar(
                items = listOf(
                    LightBarButton.LightIcon(
                        icon = LightIcons.MAP,
                        onClick = onMap,
                        contentDescription = "Map",
                    ),
                    LightBarButton.Text(
                        text = "TRY AGAIN",
                        onClick = { OrganicMapsBackend.requestRoute(route.destination, route.profile) },
                    ),
                    LightBarButton.LightIcon(
                        icon = LightIcons.CLOSE,
                        onClick = { OrganicMapsBackend.clearRoute() },
                        contentDescription = "Cancel route",
                    ),
                ),
            )
        }
    }
}

/** One transit leg: mode icon, line or "Walk" heading, then stop and time details. */
@Composable
private fun TransitLegRow(leg: TransitLeg) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 0.55f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.Top,
    ) {
        LightIcon(
            icon = transitLegIcon(leg.mode),
            size = 2.0f,
            contentDescription = null,
            modifier = Modifier.padding(top = 0.12f.verticalGridUnitsAsDp(), end = 0.75f.gridUnitsAsDp()),
        )
        Column(modifier = Modifier.weight(1f)) {
            LightText(
                text = leg.title,
                variant = LightTextVariant.Copy,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            transitLegDetailLines(leg).forEachIndexed { index, line ->
                LightText(
                    text = line,
                    variant = LightTextVariant.Detail,
                    lighten = true,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = (if (index == 0) 0.08f else 0.04f).verticalGridUnitsAsDp()),
                )
            }
        }
    }
}

/** Route metrics as labelled columns, matching the small-label / big-value form fields. */
@Composable
private fun RouteSummaryFacts(summary: RouteSummary, imperial: Boolean) {
    Row(modifier = Modifier.fillMaxWidth()) {
        SummaryFact(
            label = "Time",
            value = formatDirectionsDuration(summary.durationSeconds),
            modifier = Modifier.weight(1f),
        )
        SummaryFact(
            label = "Distance",
            value = formatDirectionsDistance(summary.distanceMeters, imperial),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SummaryFact(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        LightText(text = label, variant = LightTextVariant.Detail, lighten = true)
        LightText(
            text = value,
            variant = LightTextVariant.Copy,
            modifier = Modifier.padding(top = 0.05f.verticalGridUnitsAsDp()),
        )
    }
}

// ----------------------------------------------------- navigation step page

@Composable
private fun ColumnScope.NavigationTextView(
    notice: String?,
    route: RouteState.Navigating,
    onMap: () -> Unit,
    onSteps: () -> Unit,
) {
    val imperial = usesImperialUnits()
    val summary = route.summary?.let { formatDirectionsSummary(it, imperial) } ?: route.profile.tag
    val upcoming = upcomingNavigationSteps(route, limit = 2)
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        // The current maneuver owns the empty upper half of the driving page.
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp()),
            contentAlignment = Alignment.Center,
        ) {
            CenteredTurnInstruction(instruction = route.instruction)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 1f.gridUnitsAsDp())
                .padding(bottom = 0.25f.verticalGridUnitsAsDp()),
        ) {
            upcoming.forEachIndexed { index, step ->
                if (index > 0) {
                    Spacer(Modifier.height(0.55f.verticalGridUnitsAsDp()))
                }
                TurnInstructionHeader(
                    instruction = step,
                    iconSize = 1.9f,
                    titleVariant = LightTextVariant.Paragraph,
                    detailVariant = LightTextVariant.Detail,
                    lighten = true,
                )
            }
            if (notice != null) {
                Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
                NoticeLine(notice)
            }
            LightText(
                text = "to ${route.destination.title}",
                variant = LightTextVariant.Detail,
                lighten = true,
                align = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 0.45f.verticalGridUnitsAsDp()),
            )
        }
        LightBottomBar(
            items = listOf(
                LightBarButton.LightIcon(
                    icon = LightIcons.MAP,
                    onClick = onMap,
                    contentDescription = "Map",
                ),
                LightBarButton.Text(
                    text = summary,
                    onClick = null,
                ),
                LightBarButton.LightIcon(
                    icon = LightIcons.LIST,
                    onClick = onSteps,
                    contentDescription = "Steps",
                ),
            ),
        )
    }
}

// ============================================================================
// Search results: a calm full-screen list, matching Directions' results page.
// ============================================================================

class SearchResultsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    override fun goBack(result: Unit?) {
        OrganicMapsBackend.clearSearch()
        super.goBack(result)
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        val search = snapshot.search
        val hits = (search as? SearchState.Results)?.hits.orEmpty()
        val emptyComplete = search is SearchState.Results && search.hits.isEmpty() && search.complete

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    centerTitle = "Search Results",
                )
                if (hits.isNotEmpty()) {
                    val imperial = usesImperialUnits()
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 1f.gridUnitsAsDp()),
                    ) {
                        Spacer(Modifier.height(0.2f.verticalGridUnitsAsDp()))
                        hits.forEach { hit ->
                            val favorite = snapshot.favorites.any { it.samePlaceAs(hit.place) }
                            DirectionsListRow(
                                title = hit.place.title,
                                details = hit.place.detailLines,
                                trailing = hit.place.distanceMeters?.let { formatDistanceMeters(it, imperial) }.orEmpty(),
                                trailingIcon = if (favorite) LightIcons.STAR else LightIcons.STAR_OUTLINE,
                                trailingDescription = if (favorite) "Remove favorite" else "Add favorite",
                                onTrailingClick = { OrganicMapsBackend.toggleFavorite(hit.place) },
                                onClick = {
                                    OrganicMapsBackend.selectSearchHit(hit)
                                    goBack()
                                },
                            )
                        }
                        Spacer(Modifier.height(0.8f.verticalGridUnitsAsDp()))
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 2f.gridUnitsAsDp()),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (search) {
                            SearchState.Idle -> LightText(
                                text = "Search for a destination",
                                variant = LightTextVariant.Paragraph,
                                lighten = true,
                                align = TextAlign.Center,
                            )
                            is SearchState.Searching -> LightText(
                                text = "loading...",
                                variant = LightTextVariant.Heading,
                                align = TextAlign.Center,
                            )
                            is SearchState.Results -> LightText(
                                text = if (search.complete) "No locations found" else "loading...",
                                variant = if (search.complete) LightTextVariant.Paragraph else LightTextVariant.Heading,
                                align = TextAlign.Center,
                            )
                        }
                    }
                    if (emptyComplete) {
                        LightBottomBar(
                            items = listOf(
                                LightBarButton.Text(
                                    text = "Offline maps",
                                    onClick = { navigateTo(::OfflineMapsScreen) },
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }
}

// ============================================================================
// Recents: reached from Settings.
// ============================================================================

class RecentsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Boolean>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        val favorites = snapshot.favorites
        val recents = snapshot.recents.filterNot { place -> favorites.any { it.samePlaceAs(place) } }
        val hasAny = favorites.isNotEmpty() || recents.isNotEmpty()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack(false) },
                        contentDescription = "Back",
                    ),
                    rightButton = LightBarButton.Text(
                        text = "Clear",
                        onClick = { OrganicMapsBackend.clearRecents() },
                        enabled = recents.isNotEmpty(),
                    ),
                    centerTitle = if (hasAny) null else "Recents",
                )
                if (!hasAny) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 2f.gridUnitsAsDp()),
                        contentAlignment = Alignment.Center,
                    ) {
                        LightText(
                            text = "No favorite or recent places",
                            variant = LightTextVariant.Paragraph,
                            lighten = true,
                            align = TextAlign.Center,
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 1f.gridUnitsAsDp()),
                    ) {
                        Spacer(Modifier.height(0.2f.verticalGridUnitsAsDp()))
                        if (favorites.isNotEmpty()) {
                            DirectionsSectionTitle("Favorites")
                            favorites.forEach { place ->
                                DirectionsListRow(
                                    title = place.title,
                                    details = place.detailLines.ifEmpty { listOf("Dropped pin") },
                                    trailingIcon = LightIcons.STAR,
                                    trailingDescription = "Remove favorite",
                                    onTrailingClick = { OrganicMapsBackend.toggleFavorite(place) },
                                    onClick = {
                                        OrganicMapsBackend.selectRecent(place)
                                        goBack(true)
                                    },
                                )
                            }
                        }
                        if (recents.isNotEmpty()) {
                            DirectionsSectionTitle("Recents")
                            recents.forEach { place ->
                                DirectionsListRow(
                                    title = place.title,
                                    details = place.detailLines.ifEmpty { listOf("Dropped pin") },
                                    trailingIcon = LightIcons.STAR_OUTLINE,
                                    trailingDescription = "Add favorite",
                                    onTrailingClick = { OrganicMapsBackend.toggleFavorite(place) },
                                    onClick = {
                                        OrganicMapsBackend.selectRecent(place)
                                        goBack(true)
                                    },
                                )
                            }
                        }
                        Spacer(Modifier.height(0.8f.verticalGridUnitsAsDp()))
                    }
                }
            }
        }
    }
}

// ============================================================================
// Offline maps: downloaded regions and region search.
// ============================================================================

class OfflineMapsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    private fun findRegion(initial: String) {
        editText(
            title = "FIND A REGION",
            text = initial,
            singleLine = true,
            autoCapitalize = true,
            submitLabel = "FIND",
            submitIcon = LightIcons.SEARCH,
            showBackButton = true,
        ) { result ->
            if (result is LightTextEditResult.Submitted && result.text.isNotBlank()) {
                OrganicMapsBackend.searchRegions(result.text)
            }
        }
    }

    override fun goBack(result: Unit?) {
        if (isSearching(OrganicMapsBackend.state.value.offline)) {
            OrganicMapsBackend.clearRegionSearch()
            return
        }
        super.goBack(result)
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        val offline = snapshot.offline
        val inSearch = isSearching(offline)

        LaunchedEffect(Unit) {
            OrganicMapsBackend.refreshOffline()
        }

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    rightButton = LightBarButton.Text(
                        text = "Find",
                        onClick = { findRegion(if (inSearch) offline.query else "") },
                        enabled = snapshot.backendReady,
                    ),
                    centerTitle = if (inSearch) "Regions" else "Offline maps",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Spacer(Modifier.height(0.25f.verticalGridUnitsAsDp()))
                    if (inSearch) RegionResults(offline) else DownloadedRegions(offline)
                    Spacer(Modifier.height(0.8f.verticalGridUnitsAsDp()))
                }
            }
        }
    }
}

private fun isSearching(offline: OfflineState): Boolean =
    offline.query.isNotBlank() || offline.searching || offline.searched || offline.matches.isNotEmpty()

@Composable
private fun DownloadedRegions(offline: OfflineState) {
    if (offline.downloaded.isEmpty()) {
        LightText(
            text = "No regions downloaded",
            variant = LightTextVariant.Paragraph,
            lighten = true,
        )
        return
    }
    offline.downloaded.forEach { region ->
        DownloadedRegionRow(region)
    }
}

@Composable
private fun DownloadedRegionRow(region: OfflineRegion) {
    val status = when (region.status) {
        5 -> "Update available"
        6 -> "Offline"
        else -> "Installed"
    }
    val details = buildList {
        add(status)
        formatBytes(region.sizeBytes).takeIf { it.isNotBlank() }?.let(::add)
    }
    DirectionsListRow(
        title = region.name,
        details = details,
        trailing = if (region.status == 5) "Update" else "",
        onClick = if (region.status == 5) {
            { OrganicMapsBackend.downloadRegion(region.id) }
        } else null,
    )
}

@Composable
private fun RegionResults(offline: OfflineState) {
    if (offline.query.isNotBlank()) {
        LightText(
            text = "“${offline.query}”",
            variant = LightTextVariant.Heading,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (offline.searching) {
        LightText(
            text = "loading...",
            variant = if (offline.matches.isEmpty()) LightTextVariant.Heading else LightTextVariant.Detail,
            lighten = offline.matches.isNotEmpty(),
            modifier = Modifier.padding(top = 0.25f.verticalGridUnitsAsDp()),
        )
    }
    if (offline.matches.isEmpty()) {
        if (offline.searched && !offline.searching) {
            LightText(
                text = "No regions found",
                variant = LightTextVariant.Paragraph,
                lighten = true,
                modifier = Modifier.padding(top = 0.3f.verticalGridUnitsAsDp()),
            )
        }
        return
    }
    Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
    offline.matches.forEach { region ->
        RegionResultRow(region)
    }
}

@Composable
private fun RegionResultRow(region: RegionOption) {
    val colors = LightThemeTokens.colors
    val active = region.status == 1 || region.status == 2 || region.status == 3
    val done = region.status == 6
    val updatable = region.status == 5
    val status = when (region.status) {
        1 -> "Downloading ${region.progress.toInt().coerceIn(0, 100)}%"
        2 -> "Preparing…"
        3 -> "Waiting…"
        4 -> "Download failed"
        5 -> "Update available"
        6 -> "Downloaded"
        else -> "Available"
    }
    val details = buildList {
        add(status)
        if (!done) formatBytes(region.sizeBytes).takeIf { it.isNotBlank() }?.let(::add)
    }
    val action = when {
        active -> "Stop"
        region.status == 4 -> "Retry"
        updatable -> "Update"
        !done -> "Download"
        else -> ""
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(enabled = !done) {
                when {
                    active -> OrganicMapsBackend.cancelRegionDownload(region.id)
                    done -> Unit
                    else -> OrganicMapsBackend.downloadRegion(region.id)
                }
            },
    ) {
        DirectionsListRow(
            title = region.name,
            details = details,
            trailing = action,
        )
        if (region.status == 1) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(colors.content.copy(alpha = 0.2f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((region.progress / 100f).coerceIn(0f, 1f))
                        .height(2.dp)
                        .background(colors.content),
                )
            }
            Spacer(Modifier.height(0.25f.verticalGridUnitsAsDp()))
        }
    }
}

// ============================================================================
// Settings: offline maps, recents, map tone and about (opened by SETTINGS).
// ============================================================================

class SettingsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    centerTitle = "Settings",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Spacer(Modifier.height(0.2f.verticalGridUnitsAsDp()))
                    DirectionsListRow(
                        title = "Offline maps",
                        onClick = { navigateTo(::OfflineMapsScreen) },
                    )
                    DirectionsListRow(
                        title = "Recents & favorites",
                        onClick = {
                            navigateTo(::RecentsScreen) { selected ->
                                if (selected) goBack()
                            }
                        },
                    )
                    DirectionsListRow(
                        title = "Voice guidance",
                        onClick = { navigateTo(::VoiceGuidanceScreen) },
                    )
                    DirectionsListRow(
                        title = "Map tone",
                        onClick = { navigateTo(::MapToneScreen) },
                    )
                    DirectionsListRow(
                        title = "About",
                        onClick = { navigateTo(::AboutScreen) },
                    )
                    Spacer(Modifier.height(0.8f.verticalGridUnitsAsDp()))
                }
            }
        }
    }
}

// ------------------------------------------------------------- map tone page

class MapToneScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    centerTitle = "Map tone",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Spacer(Modifier.height(0.2f.verticalGridUnitsAsDp()))
                    MapTone.entries.forEach { tone ->
                        val selected = tone == snapshot.mapTone
                        val label = when (tone) {
                            MapTone.Dark -> "Dark"
                            MapTone.Clear -> "Clear"
                        }
                        DirectionsListRow(
                            title = label,
                            trailingIcon = if (selected) LightIcons.SELECT_ON else LightIcons.SELECT_OFF,
                            titleVariant = if (selected) LightTextVariant.Heading else LightTextVariant.Copy,
                            onClick = {
                                OrganicMapsBackend.setMapTone(tone)
                                goBack()
                            },
                        )
                    }
                }
            }
        }
    }
}

// --------------------------------------------------------- voice guidance page

class VoiceGuidanceScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val snapshot by OrganicMapsBackend.state.collectAsState()
        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    centerTitle = "Voice guidance",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Spacer(Modifier.height(0.2f.verticalGridUnitsAsDp()))
                    listOf(true, false).forEach { enabled ->
                        val selected = enabled == snapshot.voiceGuidanceEnabled
                        DirectionsListRow(
                            title = if (enabled) "On" else "Off",
                            trailingIcon = if (selected) LightIcons.SELECT_ON else LightIcons.SELECT_OFF,
                            titleVariant = if (selected) LightTextVariant.Heading else LightTextVariant.Copy,
                            onClick = {
                                OrganicMapsBackend.setVoiceGuidanceEnabled(enabled)
                                goBack()
                            },
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- about page

class AboutScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val versionName = remember {
            val context = LightSdkApplication.appContext
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull() ?: "0.0.0"
        }
        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    centerTitle = "About",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    Spacer(Modifier.height(0.2f.verticalGridUnitsAsDp()))
                    LightText(text = "Maps", variant = LightTextVariant.Copy)
                    LightText(
                        text = "Version $versionName",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.1f.verticalGridUnitsAsDp()),
                    )
                    LightText(
                        text = "Maps and routing by Organic Maps.\nMap data © OpenStreetMap contributors.",
                        variant = LightTextVariant.Paragraph,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                    )
                    LightText(
                        text = "Organic Maps SDK 2026.12.23-1",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
                    )
                    LightText(
                        text = "Apache 2.0 license. Map data under ODbL.",
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(top = 0.1f.verticalGridUnitsAsDp()),
                    )
                    Spacer(Modifier.height(0.8f.verticalGridUnitsAsDp()))
                }
            }
        }
    }
}
