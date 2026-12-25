package dev.jbrio.lightmaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.OrganicMapsBackend

class RecentsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Boolean>(sealedActivity) {
    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val places by OrganicMapsBackend.places.collectAsState()
        val favorites = places.favorites
        val recents = places.recents.filterNot { place -> favorites.any { it.samePlaceAs(place) } }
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
