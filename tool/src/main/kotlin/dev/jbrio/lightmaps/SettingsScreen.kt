package dev.jbrio.lightmaps

import android.Manifest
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import kotlinx.coroutines.delay

class SettingsScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {
    private var resumeTick by mutableIntStateOf(0)

    override fun willShow() {
        resumeTick++
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val permissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.ACCESS_FINE_LOCATION)
        var locationAllowed by remember { mutableStateOf(false) }
        var locationPermissionChecked by remember { mutableStateOf(false) }
        var permissionPoll by remember { mutableIntStateOf(0) }

        LaunchedEffect(resumeTick) {
            val allowed = hasLocationPermission()
            locationAllowed = allowed
            locationPermissionChecked = true
            OrganicMapsBackend.onLocationPermissionChanged(allowed)
        }

        LaunchedEffect(permissionPoll) {
            if (permissionPoll == 0 || locationAllowed) return@LaunchedEffect
            repeat(40) {
                delay(750)
                if (hasLocationPermission()) {
                    locationAllowed = true
                    locationPermissionChecked = true
                    OrganicMapsBackend.onLocationPermissionChanged(true)
                    return@LaunchedEffect
                }
            }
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
                        title = "Location access",
                        details = listOf(
                            when {
                                !locationPermissionChecked -> "Checking…"
                                locationAllowed -> "Allowed"
                                else -> "Not allowed"
                            },
                        ),
                        trailing = if (locationPermissionChecked && !locationAllowed) "Allow" else "",
                        onClick = if (!locationPermissionChecked || locationAllowed) null else {
                            {
                                OrganicMapsBackend.postNotice("Allow location in the prompt")
                                permissionLauncher?.launch()
                                permissionPoll++
                            }
                        },
                    )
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
                        title = "Distance units",
                        onClick = { navigateTo(::DistanceUnitsScreen) },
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
