package dev.jbrio.lightmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.designVerticalPxToDp
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.LightPlace
import dev.jbrio.lightmaps.backend.LocationStatus
import dev.jbrio.lightmaps.backend.PlanningPhase
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.RouteSummary
import dev.jbrio.lightmaps.backend.TransitLeg
import dev.jbrio.lightmaps.backend.formatDirectionsDistance
import dev.jbrio.lightmaps.backend.formatDirectionsDuration
import dev.jbrio.lightmaps.backend.formatDirectionsSummary
import androidx.compose.foundation.layout.Box
import dev.jbrio.lightmaps.backend.OrganicMapsBackend

// ---------------------------------------------------------- route form body

@Composable
internal fun ColumnScope.RouteFormContent(
    destination: LightPlace?,
    locationStatus: LocationStatus,
    locationAllowed: Boolean,
    travelProfile: RouteProfile,
    backendReady: Boolean,
    notice: String?,
    onAllowLocation: () -> Unit,
    onProfile: () -> Unit,
    onSearch: () -> Unit,
    onLocate: () -> Unit,
    onSettings: () -> Unit,
    onMap: () -> Unit,
    onRecents: () -> Unit,
    onStart: () -> Unit,
) {
    val positionLabel = when {
        locationStatus.hasPosition -> "Current location"
        locationStatus.active -> "Finding your location…"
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
        if (!locationAllowed) {
            Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
            DirectionsListRow(
                title = "Location is off",
                details = listOf("Tap to allow location access"),
                trailing = "Allow",
                onClick = onAllowLocation,
            )
            Spacer(Modifier.height(0.5f.verticalGridUnitsAsDp()))
        } else {
            Spacer(Modifier.height(1.5f.verticalGridUnitsAsDp()))
        }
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
            text = routeModeName(travelProfile),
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
                enabled = backendReady,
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
internal fun DirectionsFormField(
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

// ------------------------------------------------------- route build / error

@Composable
internal fun ColumnScope.RouteTextView(
    notice: String?,
    route: RouteState.Planning,
    imperial: Boolean,
    onMap: () -> Unit,
    onOpenOffline: () -> Unit,
) {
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
                        route.transitLegs.forEach { leg -> TransitLegRow(leg, imperial) }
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
                        text = route.errorHint.ifBlank {
                            "Check that your region is downloaded, then try again."
                        },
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
internal fun TransitLegRow(leg: TransitLeg, imperial: Boolean) {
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
            transitLegDetailLines(leg, imperial).forEachIndexed { index, line ->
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
internal fun RouteSummaryFacts(summary: RouteSummary, imperial: Boolean) {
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
internal fun SummaryFact(label: String, value: String, modifier: Modifier = Modifier) {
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
internal fun ColumnScope.NavigationTextView(
    notice: String?,
    route: RouteState.Navigating,
    imperial: Boolean,
    onMap: () -> Unit,
    onSteps: () -> Unit,
) {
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
            CenteredTurnInstruction(instruction = route.instruction, imperial = imperial)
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
                    imperial = imperial,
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
