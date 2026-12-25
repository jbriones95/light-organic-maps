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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.OfflineRegion
import dev.jbrio.lightmaps.backend.OfflineState
import dev.jbrio.lightmaps.backend.OrganicMapsBackend
import dev.jbrio.lightmaps.backend.RegionOption
import dev.jbrio.lightmaps.backend.formatBytes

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
        if (isSearching(OrganicMapsBackend.offlineState.value)) {
            OrganicMapsBackend.clearRegionSearch()
            return
        }
        super.goBack(result)
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val offline by OrganicMapsBackend.offlineState.collectAsState()
        val projection by OrganicMapsBackend.projection.collectAsState()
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
                        enabled = projection.backendReady,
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
