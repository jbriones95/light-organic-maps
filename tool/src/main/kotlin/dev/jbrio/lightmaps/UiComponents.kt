package dev.jbrio.lightmaps

import android.Manifest
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.verticalGridUnitsAsDp

/** Reads whether LightOS has granted fine location to Maps. */
internal suspend fun hasLocationPermission(): Boolean =
    checkPermission(Manifest.permission.ACCESS_FINE_LOCATION).asKotlinResult
        .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
        .getOrDefault(false)

/** Short inline status line used by Directions pages when something needs saying. */
@Composable
internal fun NoticeLine(text: String?) {
    if (text.isNullOrBlank()) return
    LightText(
        text = text,
        variant = LightTextVariant.Detail,
        lighten = true,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 0.5f.verticalGridUnitsAsDp()),
    )
}
