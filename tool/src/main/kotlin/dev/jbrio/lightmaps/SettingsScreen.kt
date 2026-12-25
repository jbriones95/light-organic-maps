package dev.jbrio.lightmaps

import androidx.compose.foundation.background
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
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp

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
