package dev.jbrio.lightmaps

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIconConfiguration
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.RouteInstruction
import dev.jbrio.lightmaps.backend.RouteManeuver
import dev.jbrio.lightmaps.backend.RouteProfile
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.TransitLeg
import dev.jbrio.lightmaps.backend.TransitLegMode
import dev.jbrio.lightmaps.backend.formatDirectionsDuration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Shared pieces modelled on LightOS's native Directions tool
 * (`OptionalTools/Directions`): the big turn-arrow + instruction + distance
 * block, the driving/walking/bicycling names, and the derived step list.
 */

internal fun routeModeName(profile: RouteProfile): String = when (profile) {
    RouteProfile.Car -> "Driving"
    RouteProfile.Transit -> "Transit"
    RouteProfile.Walk -> "Walking"
    RouteProfile.Bicycle -> "Bicycling"
}

internal fun transitLegIcon(mode: TransitLegMode): LightIconConfiguration = when (mode) {
    TransitLegMode.Walk -> LightIcons.DIRECTIONS_PEDESTRIAN
    TransitLegMode.Bus, TransitLegMode.Trolleybus -> LightIcons.DIRECTIONS_BUS
    TransitLegMode.Subway -> LightIcons.DIRECTIONS_SUBWAY
    TransitLegMode.Ferry, TransitLegMode.WaterService -> LightIcons.DIRECTIONS_FERRY
    TransitLegMode.AirService, TransitLegMode.Other -> LightIcons.DIRECTIONS_BUS
    TransitLegMode.Train,
    TransitLegMode.LightRail,
    TransitLegMode.Monorail,
    TransitLegMode.Tram,
    TransitLegMode.CableTram,
    TransitLegMode.Funicular,
    TransitLegMode.AerialLift,
    -> LightIcons.DIRECTIONS_TRAIN
}

/** Supporting lines under a transit leg heading, one fact per line where possible. */
internal fun transitLegDetailLines(leg: TransitLeg): List<String> {
    val time = formatDirectionsDuration(leg.durationSeconds)
    if (leg.mode == TransitLegMode.Walk) {
        val summary = listOf(leg.distanceText.trim(), time)
            .filter { it.isNotBlank() }
            .joinToString(", ")
        return if (summary.isBlank()) emptyList() else listOf(summary)
    }
    return buildList {
        if (leg.fromStop.isNotBlank()) add("Board at ${leg.fromStop}")
        if (leg.toStop.isNotBlank()) add("Get off at ${leg.toStop}")
        val stops = if (leg.stopCount > 0) {
            "${leg.stopCount} stop" + if (leg.stopCount == 1) "" else "s"
        } else {
            ""
        }
        val summary = listOf(stops, time).filter { it.isNotBlank() }.joinToString(", ")
        if (summary.isNotBlank()) add(summary)
    }
}

internal fun maneuverIcon(maneuver: RouteManeuver): LightIconConfiguration = when (maneuver) {
    RouteManeuver.Straight -> LightIcons.DIRECTIONS_STRAIGHT
    RouteManeuver.SlightLeft -> LightIcons.DIRECTIONS_SLIGHT_LEFT
    RouteManeuver.Left, RouteManeuver.SharpLeft -> LightIcons.DIRECTIONS_LEFT
    RouteManeuver.SlightRight -> LightIcons.DIRECTIONS_SLIGHT_RIGHT
    RouteManeuver.Right, RouteManeuver.SharpRight -> LightIcons.DIRECTIONS_RIGHT
    RouteManeuver.UTurnLeft -> LightIcons.DIRECTIONS_U_TURN_LEFT
    RouteManeuver.UTurnRight -> LightIcons.DIRECTIONS_U_TURN_RIGHT
    RouteManeuver.Roundabout -> LightIcons.DIRECTIONS_ROUNDABOUT
    RouteManeuver.Arrival -> LightIcons.DIRECTIONS_ARRIVAL
    RouteManeuver.Ferry -> LightIcons.DIRECTIONS_FERRY
}

internal fun instructionIcon(
    instruction: RouteInstruction?,
    fallbackTitle: String = instruction?.title.orEmpty(),
): LightIconConfiguration {
    instruction?.maneuver?.let { return maneuverIcon(it) }
    return instructionIcon(fallbackTitle)
}

internal fun instructionIcon(title: String): LightIconConfiguration {
    val text = title.lowercase()
    return when {
        text.contains("arriv") -> LightIcons.DIRECTIONS_ARRIVAL
        text.contains("u-turn") || text.contains("u turn") -> LightIcons.DIRECTIONS_U_TURN_LEFT
        text.contains("roundabout") -> LightIcons.DIRECTIONS_ROUNDABOUT
        text.contains("ferry") -> LightIcons.DIRECTIONS_FERRY
        text.contains("slight left") || text.contains("keep left") || text.contains("exit left") ->
            LightIcons.DIRECTIONS_SLIGHT_LEFT
        text.contains("slight right") || text.contains("keep right") || text.contains("exit right") ->
            LightIcons.DIRECTIONS_SLIGHT_RIGHT
        text.contains("left") -> LightIcons.DIRECTIONS_LEFT
        text.contains("right") -> LightIcons.DIRECTIONS_RIGHT
        text.contains("straight") || text.contains("continue") || text.contains("head") ->
            LightIcons.DIRECTIONS_STRAIGHT
        else -> LightIcons.DIRECTIONS_STRAIGHT
    }
}

/** Converts Organic Maps "in 77 m" / "in 0.4 km" into the Directions-style "77 m". */
internal fun instructionDistanceLabel(instruction: RouteInstruction?): String {
    val detail = instruction?.detail?.trim().orEmpty()
    if (detail.isEmpty()) return ""
    return if (detail.startsWith("in ", ignoreCase = true)) detail.substring(3).trim() else detail
}

/** Full turn list captured from the native router while the route was built. */
internal fun navigationSteps(route: RouteState.Navigating): List<RouteInstruction> {
    if (route.steps.isNotEmpty()) return route.steps
    // Fallback for routes restored from an older session without a captured list.
    val steps = mutableListOf<RouteInstruction>()
    route.instruction?.takeIf { it.title.isNotBlank() }?.let { steps += it }
    route.nextInstruction?.takeIf { it.title.isNotBlank() }?.let { steps += it }
    val arrived = steps.firstOrNull()?.title?.contains("arriv", ignoreCase = true) == true
    if (!arrived) {
        steps += RouteInstruction(
            title = "Arrive at ${route.destination.title}",
            detail = "Destination reached",
        )
    }
    if (steps.isEmpty()) {
        steps += RouteInstruction("Following route", route.destination.title)
    }
    return steps
}

/**
 * Upcoming maneuvers after the live turn, taken from the full route step
 * list captured at build time so the driving page can show the next turn and
 * at least the one after that.
 */
internal fun upcomingNavigationSteps(
    route: RouteState.Navigating,
    limit: Int = 2,
): List<RouteInstruction> {
    val all = navigationSteps(route).filter { it.title.isNotBlank() }
    if (all.isEmpty()) return emptyList()
    val currentTitle = route.instruction?.title?.trim().orEmpty()
    if (currentTitle.contains("arriv", ignoreCase = true)) return emptyList()
    val currentNorm = normalizeNavigationTitle(currentTitle)
    val index = if (currentNorm.isEmpty()) {
        -1
    } else {
        all.indexOfFirst { normalizeNavigationTitle(it.title) == currentNorm }
    }
    val upcoming = when {
        index >= 0 -> all.drop(index + 1)
        route.steps.isNotEmpty() -> {
            val firstDifferent = all.indexOfFirst {
                normalizeNavigationTitle(it.title) != currentNorm
            }
            if (firstDifferent >= 0) all.drop(firstDifferent) else emptyList()
        }
        route.nextInstruction?.title?.isNotBlank() == true -> listOfNotNull(route.nextInstruction)
        else -> emptyList()
    }
    return upcoming.filterNot { it.title.equals("Following route", ignoreCase = true) }.take(limit)
}

private fun normalizeNavigationTitle(title: String): String =
    title.trim().lowercase().replace(Regex("\\s+"), " ")

internal fun currentClockText(): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date())

/**
 * The native Directions screens have a status-row-like top line: a large
 * close/back icon on the left, the time (or a screen title) centred, and an
 * optional action on the right. No app-name header or attribution strap.
 */
@Composable
internal fun DirectionsTopBar(
    leftButton: LightBarButton? = null,
    rightButton: LightBarButton? = null,
    centerTitle: String? = null,
) {
    var clock by remember { mutableStateOf(currentClockText()) }
    if (centerTitle == null) {
        LaunchedEffect(Unit) {
            while (isActive) {
                delay(15_000L)
                clock = currentClockText()
            }
        }
    }
    val barHeight = 3f.gridUnitsAsDp()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(barHeight)
            .padding(horizontal = 1f.gridUnitsAsDp()),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(barHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.height(barHeight),
                contentAlignment = Alignment.CenterStart,
            ) {
                DirectionsBarButton(leftButton)
            }
            Box(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.height(barHeight),
                contentAlignment = Alignment.CenterEnd,
            ) {
                DirectionsBarButton(rightButton)
            }
        }
        LightText(
            text = centerTitle ?: clock,
            variant = LightTextVariant.Copy,
            align = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
private fun DirectionsBarButton(button: LightBarButton?) {
    if (button == null) return
    val enabled = button.enabled
    val modifier = Modifier
        .height(3f.gridUnitsAsDp())
        .let { base ->
            if (button.onClick != null) base.lightClickable(enabled = enabled) { button.onClick?.invoke() } else base
        }
    when (button) {
        is LightBarButton.LightIcon -> LightIcon(
            icon = button.icon,
            size = 1.9f,
            modifier = modifier,
            contentDescription = button.contentDescription,
        )
        is LightBarButton.Text -> Box(
            modifier = modifier.padding(horizontal = 0.2f.gridUnitsAsDp()),
            contentAlignment = Alignment.Center,
        ) {
            LightText(
                text = button.text,
                variant = LightTextVariant.Fine,
                lighten = !enabled,
                maxLines = 1,
            )
        }
        is LightBarButton.Icon -> LightIcon(
            icon = LightIcons.SPACER,
            size = 1.9f,
            modifier = modifier,
            contentDescription = button.contentDescription,
        )
    }
}

@Composable
internal fun DirectionsIconAction(
    icon: LightIconConfiguration,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(2.4f.gridUnitsAsDp())
            .lightClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LightIcon(
            icon = icon,
            size = 1.8f,
            contentDescription = contentDescription,
        )
    }
}

/** Plain list row with no card, box or uppercase tag, used across Directions pages. */
@Composable
internal fun DirectionsListRow(
    title: String,
    details: List<String> = emptyList(),
    trailing: String = "",
    trailingIcon: LightIconConfiguration? = null,
    trailingDescription: String = "",
    onTrailingClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    titleVariant: LightTextVariant = LightTextVariant.Copy,
) {
    val shownDetails = details.filter { it.isNotBlank() }
    if (trailingIcon != null && onTrailingClick != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 0.75f.verticalGridUnitsAsDp()),
            verticalAlignment = Alignment.Top,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .let { base -> if (onClick != null) base.lightClickable(onClick = onClick) else base },
                verticalAlignment = Alignment.Top,
            ) {
                DirectionsRowText(title, shownDetails, trailing, titleVariant, Modifier.weight(1f))
            }
            Box(
                modifier = Modifier
                    .padding(start = 0.4f.gridUnitsAsDp())
                    .size(1.9f.gridUnitsAsDp())
                    .lightClickable(onClick = onTrailingClick),
                contentAlignment = Alignment.Center,
            ) {
                LightIcon(
                    icon = trailingIcon,
                    size = 1.5f,
                    contentDescription = trailingDescription.ifBlank { null },
                )
            }
        }
        return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { base -> if (onClick != null) base.lightClickable(onClick = onClick) else base }
            .padding(vertical = 0.75f.verticalGridUnitsAsDp()),
        verticalAlignment = Alignment.Top,
    ) {
        DirectionsRowText(title, shownDetails, trailing, titleVariant, Modifier.weight(1f))
        if (trailingIcon != null) {
            LightIcon(
                icon = trailingIcon,
                size = 1.5f,
                contentDescription = trailingDescription.ifBlank { null },
                modifier = Modifier.padding(start = 0.5f.gridUnitsAsDp(), top = 0.12f.verticalGridUnitsAsDp()),
            )
        }
    }
}

@Composable
private fun RowScope.DirectionsRowText(
    title: String,
    shownDetails: List<String>,
    trailing: String,
    titleVariant: LightTextVariant,
    modifier: Modifier,
) {
    Column(modifier = modifier) {
        LightText(
            text = title,
            variant = titleVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        shownDetails.forEachIndexed { index, line ->
            LightText(
                text = line,
                variant = LightTextVariant.Detail,
                lighten = true,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(
                    top = (if (index == 0) 0.08f else 0.04f).verticalGridUnitsAsDp(),
                ),
            )
        }
    }
    if (trailing.isNotBlank()) {
        LightText(
            text = trailing,
            variant = LightTextVariant.Detail,
            lighten = true,
            maxLines = 1,
            modifier = Modifier.padding(start = 0.7f.gridUnitsAsDp(), top = 0.16f.verticalGridUnitsAsDp()),
        )
    }
}

/** Left-aligned section heading used on settings/offline pages (mixed case, no mono tag). */
@Composable
internal fun DirectionsSectionTitle(text: String) {
    LightText(
        text = text,
        variant = LightTextVariant.Detail,
        lighten = true,
        modifier = Modifier.padding(top = 1.0f.verticalGridUnitsAsDp(), bottom = 0.15f.verticalGridUnitsAsDp()),
    )
}

/**
 * Large centered driving instruction: turn arrow, maneuver text and distance
 * stacked in the middle of the free space above the upcoming steps.
 */
@Composable
internal fun CenteredTurnInstruction(
    instruction: RouteInstruction?,
    modifier: Modifier = Modifier,
) {
    val title = instruction?.title?.takeIf { it.isNotBlank() } ?: "Following route"
    val distance = instructionDistanceLabel(instruction)
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LightIcon(
            icon = instructionIcon(instruction, title),
            size = 3.2f,
            contentDescription = null,
        )
        Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
        LightText(
            text = title,
            variant = LightTextVariant.Subtitle,
            align = androidx.compose.ui.text.style.TextAlign.Center,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (distance.isNotBlank()) {
            LightText(
                text = distance,
                variant = LightTextVariant.Heading,
                align = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.padding(top = 0.2f.verticalGridUnitsAsDp()),
            )
        }
    }
}

@Composable
internal fun TurnInstructionHeader(
    instruction: RouteInstruction?,
    modifier: Modifier = Modifier,
    iconSize: Float = 2.6f,
    titleVariant: LightTextVariant = LightTextVariant.Copy,
    detailVariant: LightTextVariant = LightTextVariant.Copy,
    lighten: Boolean = false,
) {
    val title = instruction?.title?.takeIf { it.isNotBlank() } ?: "Following route"
    val distance = instructionDistanceLabel(instruction)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        LightIcon(
            icon = instructionIcon(instruction, title),
            size = iconSize,
            contentDescription = null,
            modifier = Modifier.padding(end = 0.75f.gridUnitsAsDp()),
        )
        Column(modifier = Modifier.weight(1f)) {
            LightText(
                text = title,
                variant = titleVariant,
                lighten = lighten,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (distance.isNotBlank()) {
                LightText(
                    text = distance,
                    variant = detailVariant,
                    lighten = lighten,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 0.08f.verticalGridUnitsAsDp()),
                )
            }
        }
    }
}
