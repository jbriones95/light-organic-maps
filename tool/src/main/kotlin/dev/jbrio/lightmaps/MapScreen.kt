package dev.jbrio.lightmaps

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.LightPlace
import dev.jbrio.lightmaps.backend.MapsSnapshot
import dev.jbrio.lightmaps.backend.OrganicMapHostHolder
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import dev.jbrio.lightmaps.backend.PlanningPhase
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.SearchState
import dev.jbrio.lightmaps.backend.formatDirectionsSummary
import dev.jbrio.lightmaps.backend.mapHostContainer
import dev.jbrio.lightmaps.backend.usesImperialUnits
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * The Organic Maps canvas as a secondary Directions-style page: top status
 * row with Back and locate, the map filling the screen with a small
 * attribution overlay, and one flat icon/text/icon bottom bar.
 */
class MapScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    private var resumeTick by mutableIntStateOf(0)

    override fun willShow() {
        resumeTick++
        OrganicMapsBackend.onUiShown()
        OrganicMapsBackend.onMapScreenShown()
    }

    override fun willHide() {
        OrganicMapsBackend.onMapScreenHidden()
    }

    override fun onAppPause() {
        OrganicMapsBackend.onUiHidden()
        OrganicMapsBackend.onMapScreenHidden()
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
        var pendingLocate by remember { mutableStateOf(false) }
        var pendingRoute by remember { mutableStateOf<LightPlace?>(null) }

        suspend fun readLocationPermission(): Boolean =
            checkPermission(Manifest.permission.ACCESS_FINE_LOCATION).asKotlinResult
                .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
                .getOrDefault(false)

        fun applyGranted() {
            hasLocationPermission = true
            OrganicMapsBackend.onLocationPermissionChanged(true)
            if (pendingLocate) {
                pendingLocate = false
                OrganicMapsBackend.locateWhenFixArrives()
            }
            pendingRoute?.let { place ->
                pendingRoute = null
                OrganicMapsBackend.requestRoute(
                    place,
                    OrganicMapsBackend.state.value.travelProfile,
                    autoStart = true,
                )
            }
        }

        fun locate() {
            if (hasLocationPermission) {
                if (!OrganicMapsBackend.locateMe()) {
                    OrganicMapsBackend.postNotice("Finding your location…")
                    OrganicMapsBackend.locateWhenFixArrives()
                }
            } else {
                pendingLocate = true
                OrganicMapsBackend.postNotice("Allow location to find where you are")
                permissionLauncher?.launch()
                permissionPoll++
            }
        }

        fun route(place: LightPlace) {
            if (hasLocationPermission) {
                OrganicMapsBackend.requestRoute(
                    place,
                    OrganicMapsBackend.state.value.travelProfile,
                    autoStart = true,
                )
            } else {
                pendingRoute = place
                OrganicMapsBackend.postNotice("Allow location to plan a route from here")
                permissionLauncher?.launch()
                permissionPoll++
            }
        }

        LaunchedEffect(resumeTick, snapshot.backendReady) {
            if (!snapshot.backendReady) return@LaunchedEffect
            val granted = readLocationPermission()
            if (granted) {
                applyGranted()
            } else {
                if (hasLocationPermission) {
                    hasLocationPermission = false
                    OrganicMapsBackend.onLocationPermissionChanged(false)
                }
            }
        }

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

        val searchActive = snapshot.search !is SearchState.Idle
        LaunchedEffect(searchActive) {
            if (searchActive) navigateTo(::SearchResultsScreen)
        }

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                val route = snapshot.route
                if (route is RouteState.Navigating) {
                    DirectionsTopBar(
                        leftButton = LightBarButton.LightIcon(
                            icon = LightIcons.BACK,
                            onClick = { goBack() },
                            contentDescription = "Back to navigation",
                        ),
                        rightButton = LightBarButton.LightIcon(
                            icon = LightIcons.CLOSE,
                            onClick = { OrganicMapsBackend.stopNavigation() },
                            contentDescription = "End navigation",
                        ),
                    )
                    TurnInstructionHeader(
                        instruction = route.instruction,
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
                            .fillMaxWidth(),
                    ) {
                        MapCanvas(snapshot)
                    }
                    val summary = route.summary?.let { formatDirectionsSummary(it, usesImperialUnits()) }
                        ?: route.profile.tag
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
                    return@Column
                }

                val planning = route as? RouteState.Planning
                val selected = snapshot.selectedPlace
                val favoriteTarget = planning?.destination ?: selected
                val favorite = favoriteTarget?.let { target -> snapshot.favorites.any { it.samePlaceAs(target) } } == true
                DirectionsTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    rightButton = if (favoriteTarget != null) {
                        LightBarButton.LightIcon(
                            icon = if (favorite) LightIcons.STAR else LightIcons.STAR_OUTLINE,
                            onClick = { OrganicMapsBackend.toggleFavorite(favoriteTarget) },
                            contentDescription = if (favorite) "Remove favorite" else "Add favorite",
                        )
                    } else null,
                )
                if (planning != null) {
                    val detail = when (planning.phase) {
                        PlanningPhase.Building -> "${planning.progress.coerceIn(0, 100)}%"
                        PlanningPhase.Ready -> planning.summary?.let {
                            formatDirectionsSummary(it, usesImperialUnits())
                        } ?: "Route ready"
                        PlanningPhase.NeedsMaps -> planning.message.ifBlank { "Download maps for this route" }
                        PlanningPhase.Error -> planning.message.ifBlank { "Could not build a route" }
                    }
                    MapInfoBand(title = planning.destination.title, details = listOf(detail))
                } else if (selected != null) {
                    MapInfoBand(title = selected.title, details = selected.detailLines)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    MapCanvas(snapshot)
                    val notice = snapshot.notice
                    if (!notice.isNullOrBlank()) {
                        LightText(
                            text = notice,
                            variant = LightTextVariant.Detail,
                            lighten = true,
                            align = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 1f.gridUnitsAsDp())
                                .padding(bottom = 0.55f.verticalGridUnitsAsDp())
                                .background(LightThemeTokens.colors.background.copy(alpha = 0.82f))
                                .padding(horizontal = 0.4f.gridUnitsAsDp(), vertical = 0.2f.verticalGridUnitsAsDp()),
                        )
                    }
                }
                when {
                    planning != null && planning.phase == PlanningPhase.Building -> LightBottomBar(
                        items = listOf(
                            LightBarButton.Text(
                                text = "CANCEL",
                                onClick = { OrganicMapsBackend.clearRoute() },
                            ),
                        ),
                    )
                    planning != null && planning.phase == PlanningPhase.Ready -> LightBottomBar(
                        items = if (planning.profile == RouteProfile.Transit) {
                            listOf(
                                LightBarButton.LightIcon(
                                    icon = LightIcons.CLOSE,
                                    onClick = { OrganicMapsBackend.clearRoute() },
                                    contentDescription = "Cancel route",
                                ),
                                LightBarButton.LightIcon(
                                    icon = LightIcons.SEARCH,
                                    onClick = { openSearch() },
                                    contentDescription = "Search",
                                ),
                            )
                        } else {
                            listOf(
                                LightBarButton.LightIcon(
                                    icon = LightIcons.CLOSE,
                                    onClick = { OrganicMapsBackend.clearRoute() },
                                    contentDescription = "Cancel route",
                                ),
                                LightBarButton.Text(
                                    text = "START",
                                    onClick = { OrganicMapsBackend.startNavigation() },
                                ),
                                LightBarButton.LightIcon(
                                    icon = LightIcons.SEARCH,
                                    onClick = { openSearch() },
                                    contentDescription = "Search",
                                ),
                            )
                        },
                    )
                    planning != null && planning.phase == PlanningPhase.NeedsMaps -> LightBottomBar(
                        items = listOf(
                            LightBarButton.LightIcon(
                                icon = LightIcons.DOWNLOAD_ARROW,
                                onClick = {
                                    OrganicMapsBackend.downloadMissingMaps()
                                    navigateTo(::OfflineMapsScreen)
                                },
                                contentDescription = "Download maps",
                            ),
                            LightBarButton.Text(
                                text = "RETRY",
                                onClick = { OrganicMapsBackend.requestRoute(planning.destination, planning.profile) },
                            ),
                            LightBarButton.LightIcon(
                                icon = LightIcons.CLOSE,
                                onClick = { OrganicMapsBackend.clearRoute() },
                                contentDescription = "Cancel route",
                            ),
                        ),
                    )
                    planning != null -> LightBottomBar(
                        items = listOf(
                            LightBarButton.LightIcon(
                                icon = LightIcons.CLOSE,
                                onClick = { OrganicMapsBackend.clearRoute() },
                                contentDescription = "Cancel route",
                            ),
                            LightBarButton.Text(
                                text = "RETRY",
                                onClick = { OrganicMapsBackend.requestRoute(planning.destination, planning.profile) },
                            ),
                            LightBarButton.LightIcon(
                                icon = LightIcons.SEARCH,
                                onClick = { openSearch() },
                                contentDescription = "Search",
                            ),
                        ),
                    )
                    selected != null -> LightBottomBar(
                        items = listOf(
                            LightBarButton.LightIcon(
                                icon = LightIcons.CLOSE,
                                onClick = { OrganicMapsBackend.clearSelection() },
                                contentDescription = "Clear selection",
                            ),
                            LightBarButton.Text(
                                text = "START",
                                onClick = { route(selected) },
                            ),
                            LightBarButton.LightIcon(
                                icon = LightIcons.SEARCH,
                                onClick = { openSearch() },
                                contentDescription = "Search",
                            ),
                        ),
                    )
                    else -> LightBottomBar(
                        items = listOf(
                            LightBarButton.LightIcon(
                                icon = LightIcons.CROSSHAIR,
                                onClick = { locate() },
                                contentDescription = "My location",
                                enabled = snapshot.backendReady,
                            ),
                            LightBarButton.Text(
                                text = "Search",
                                onClick = { openSearch() },
                                enabled = snapshot.backendReady,
                            ),
                            LightBarButton.LightIcon(
                                icon = LightIcons.LIST,
                                onClick = { navigateTo(::RecentsScreen) },
                                contentDescription = "Recents",
                            ),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun MapInfoBand(title: String, details: List<String>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 1f.gridUnitsAsDp(), vertical = 0.35f.verticalGridUnitsAsDp()),
    ) {
        LightText(
            text = title,
            variant = LightTextVariant.Copy,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        details.filter { it.isNotBlank() }.forEachIndexed { index, line ->
            LightText(
                text = line,
                variant = LightTextVariant.Copy,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = (if (index == 0) 0.08f else 0.04f).verticalGridUnitsAsDp()),
            )
        }
    }
}

@Composable
private fun BoxScope.MapCanvas(snapshot: MapsSnapshot) {
    if (snapshot.backendReady && !snapshot.carProjectionActive) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                // Organic Maps keeps one MapView for the process. Compose may
                // create a new AndroidViewHolder before the old MapScreen is
                // disposed; acquire the shared MapView and let the container
                // host it.
                mapHostContainer(viewContext, OrganicMapHostHolder.acquire(viewContext))
            },
        )
    } else {
        val error = snapshot.backendError
        LightText(
            text = error ?: "Loading maps…",
            variant = LightTextVariant.Paragraph,
            lighten = error == null,
            align = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 2f.gridUnitsAsDp()),
        )
    }
}
