package dev.jbrio.lightmaps

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.LightPlace
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.SearchState
import dev.jbrio.lightmaps.backend.mapHostContainer
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import com.thelightphone.sdk.ui.LightTextVariant
import dev.jbrio.lightmaps.backend.formatDirectionsSummary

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

    override fun willHide() {
        if (inlineMap) {
            inlineMap = false
            OrganicMapsBackend.onMapScreenHidden()
        }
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
        val projection by OrganicMapsBackend.projection.collectAsState()
        val navigation by OrganicMapsBackend.navigation.collectAsState()
        val search by OrganicMapsBackend.searchState.collectAsState()
        val notice by OrganicMapsBackend.noticeState.collectAsState()
        val locationStatus by OrganicMapsBackend.locationStatus.collectAsState()
        val settings by OrganicMapsBackend.settings.collectAsState()
        val permissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.ACCESS_FINE_LOCATION)
        var hasLocationPermission by remember { mutableStateOf(false) }
        var locationPermissionChecked by remember { mutableStateOf(false) }
        var permissionPoll by remember { mutableIntStateOf(0) }
        var pendingRoute by remember { mutableStateOf<LightPlace?>(null) }
        var pendingProfile by remember { mutableStateOf(RouteProfile.Car) }
        var pendingAutoStart by remember { mutableStateOf(false) }
        var mapArea by remember { mutableStateOf(Rect.Zero) }
        var rootBounds by remember { mutableStateOf(Rect.Zero) }
        val density = LocalDensity.current.density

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
            val granted = hasLocationPermission()
            locationPermissionChecked = true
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
                if (hasLocationPermission()) {
                    locationPermissionChecked = true
                    applyGranted()
                    return@LaunchedEffect
                }
            }
        }

        LaunchedEffect(projection.rendererReady) {
            if (projection.rendererReady) {
                OrganicMapsBackend.onLocationPermissionChanged(hasLocationPermission)
            }
        }

        LaunchedEffect(notice) {
            val activeNotice = notice ?: return@LaunchedEffect
            delay(5000)
            if (OrganicMapsBackend.noticeState.value == activeNotice) OrganicMapsBackend.dismissNotice()
        }

        // State-driven transition: works even if the keyboard callback is dropped
        // while the Activity is resuming.
        val searchActive = search !is SearchState.Idle
        LaunchedEffect(searchActive) {
            if (searchActive) navigateTo(::SearchResultsScreen)
        }

        LaunchedEffect(navigation.isNavigating) {
            if (!navigation.isNavigating && inlineMap) inlineMap = false
        }

        // The inline map is a real Organic Maps surface just like MapScreen;
        // tell the car projector so two surfaces never compete for the engine.
        val area = mapArea
        val showInlineMap = inlineMap && area.width > 0f && area.height > 0f &&
            projection.backendReady && !projection.carProjectionActive
        LaunchedEffect(showInlineMap) {
            if (showInlineMap) OrganicMapsBackend.onMapScreenShown()
            else OrganicMapsBackend.onMapScreenHidden()
        }

        fun requestLocationPermission(message: String = "Allow location in the prompt") {
            OrganicMapsBackend.postNotice(message)
            val launcher = permissionLauncher
            if (launcher != null) {
                launcher.launch()
                permissionPoll++
            }
        }

        fun locate() {
            if (locationStatus.hasPosition) {
                OrganicMapsBackend.onLocationPermissionChanged(hasLocationPermission)
                if (!OrganicMapsBackend.locateMe()) OrganicMapsBackend.postNotice("Finding your location…")
            } else if (hasLocationPermission) {
                OrganicMapsBackend.postNotice("Finding your location…")
                OrganicMapsBackend.locateWhenFixArrives()
            } else {
                requestLocationPermission("Allow location to find where you are")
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
                    val routeState = navigation.route
                    val imperial = settings.distanceUnit.imperial
                    if (routeState is RouteState.Navigating) {
                        if (inlineMap && showInlineMap) {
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
                                imperial = imperial,
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .onGloballyPositioned { mapArea = it.boundsInWindow() },
                            )
                            val summary = routeState.summary?.let {
                                formatDirectionsSummary(it, imperial)
                            } ?: routeState.profile.tag
                            LightBottomBar(
                                items = listOf(
                                    LightBarButton.LightIcon(
                                        icon = LightIcons.CROSSHAIR,
                                        onClick = { locate() },
                                        contentDescription = "My location",
                                        enabled = projection.backendReady,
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
                                notice = notice,
                                route = routeState,
                                imperial = imperial,
                                onMap = { inlineMap = true },
                                onSteps = { navigateTo(::NavigationStepsScreen) },
                            )
                        }
                    } else if (routeState is RouteState.Planning) {
                        DirectionsTopBar()
                        RouteTextView(
                            notice = notice,
                            route = routeState,
                            imperial = imperial,
                            onMap = { navigateTo(::MapScreen) },
                            onOpenOffline = { navigateTo(::OfflineMapsScreen) },
                        )
                    } else {
                        DirectionsTopBar()
                        RouteFormContent(
                            destination = navigation.selectedPlace,
                            locationStatus = locationStatus,
                            locationAllowed = !locationPermissionChecked || hasLocationPermission,
                            travelProfile = settings.travelProfile,
                            backendReady = projection.backendReady,
                            notice = notice,
                            onAllowLocation = { requestLocationPermission() },
                            onProfile = { navigateTo(::TransportModeScreen) },
                            onSearch = { openSearch() },
                            onLocate = { locate() },
                            onSettings = { navigateTo(::SettingsScreen) },
                            onMap = { navigateTo(::MapScreen) },
                            onRecents = { navigateTo(::RecentsScreen) },
                            onStart = {
                                val destination = navigation.selectedPlace
                                if (destination != null) {
                                    startRoute(destination, settings.travelProfile, autoStart = true)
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
                if (projection.backendReady && !projection.carProjectionActive) {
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
                            mapHostContainer(viewContext)
                        },
                    )
                }
            }
        }
    }
}
