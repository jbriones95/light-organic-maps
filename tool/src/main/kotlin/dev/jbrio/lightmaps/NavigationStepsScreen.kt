package dev.jbrio.lightmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import dev.jbrio.lightmaps.backend.RouteInstruction
import dev.jbrio.lightmaps.backend.RouteState
import dev.jbrio.lightmaps.backend.formatDirectionsSummary
import dev.jbrio.lightmaps.backend.usesImperialUnits

/**
 * Light Directions-style steps list: turn icon + instruction text per row,
 * remaining time/distance in the bottom bar, map icon on the right.
 */
class NavigationStepsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val navigation by OrganicMapsBackend.navigation.collectAsState()
        val route = navigation.route as? RouteState.Navigating
        val imperial = usesImperialUnits()
        val summary = route?.summary?.let { formatDirectionsSummary(it, imperial) } ?: ""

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
                        contentDescription = "Back to navigation",
                    ),
                    rightButton = LightBarButton.LightIcon(
                        icon = LightIcons.CLOSE,
                        onClick = {
                            OrganicMapsBackend.stopNavigation()
                            goBack()
                        },
                        contentDescription = "End navigation",
                        enabled = route != null,
                    ),
                )
                if (route == null) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 2f.gridUnitsAsDp()),
                        contentAlignment = Alignment.Center,
                    ) {
                        LightText(
                            text = "No active route.",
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
                        Spacer(Modifier.height(0.35f.verticalGridUnitsAsDp()))
                        navigationSteps(route).forEach { step ->
                            StepRow(step)
                        }
                        Spacer(Modifier.height(0.8f.verticalGridUnitsAsDp()))
                    }
                    LightBottomBar(
                        items = listOf(
                            null,
                            LightBarButton.Text(text = summary, onClick = null),
                            LightBarButton.LightIcon(
                                icon = LightIcons.MAP,
                                onClick = { navigateTo(::MapScreen) },
                                contentDescription = "Map",
                            ),
                        ),
                    )
                }
            }
        }
    }

    @Composable
    private fun StepRow(step: RouteInstruction) {
        val detail = instructionDistanceLabel(step)
        val text = when {
            detail.isBlank() -> step.title
            detail.equals("Destination reached", ignoreCase = true) -> step.title
            else -> "${step.title.trimEnd('.')}. Go for $detail"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 0.7f.verticalGridUnitsAsDp()),
            verticalAlignment = Alignment.Top,
        ) {
            LightIcon(
                icon = instructionIcon(step, step.title),
                size = 2.2f,
                contentDescription = null,
                modifier = Modifier.padding(end = 0.85f.gridUnitsAsDp()),
            )
            LightText(
                text = text,
                variant = LightTextVariant.Copy,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
