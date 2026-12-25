package dev.jbrio.lightmaps

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp
import dev.jbrio.lightmaps.backend.OrganicMapHostHolder
import dev.jbrio.lightmaps.backend.ProjectionSnapshot
import dev.jbrio.lightmaps.backend.mapHostContainer
import androidx.compose.ui.text.style.TextAlign

@Composable
internal fun MapInfoBand(title: String, details: List<String>) {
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
internal fun BoxScope.MapCanvas(projection: ProjectionSnapshot) {
    if (projection.backendReady && !projection.carProjectionActive) {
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
        val error = projection.backendError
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
