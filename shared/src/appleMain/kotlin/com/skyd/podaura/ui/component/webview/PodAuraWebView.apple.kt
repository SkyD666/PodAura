package com.skyd.podaura.ui.component.webview

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LocalAbsoluteTonalElevation
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import com.skyd.podaura.ext.safeOpenUri

@Composable
actual fun PodAuraWebView(
    modifier: Modifier,
    content: String,
    baseUrl: String?,
    refererDomain: String?,
    styleMode: HtmlStyleMode,
    horizontalPadding: Float,
    readerFontSize: Float?,
    lineHeightMultiplier: Float?,
    containerColor: Color,
    onImageClick: ((imageUrl: String, alt: String) -> Unit)?,
    onTimestampClick: ((positionSeconds: Long) -> Unit)?,
) {
    val uriHandler = LocalUriHandler.current
    val density = LocalDensity.current
    val documentSpec = rememberWebViewDocument(
        content = content,
        baseUrl = baseUrl,
        styleMode = styleMode,
        horizontalPadding = horizontalPadding,
        readerFontSize = readerFontSize,
        hasImageClick = onImageClick != null,
    )
    val pageZoom = if (readerFontSize != null) {
        (density.fontScale * readerFontSize / documentSpec.baseSize).toDouble()
    } else {
        density.fontScale.toDouble()
    }.coerceIn(0.5, 4.0)

    val surfaceColor = MaterialTheme.colorScheme.surface
    val defaultContainerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(
        LocalAbsoluteTonalElevation.current
    )
    val backingColor = remember(containerColor, defaultContainerColor, surfaceColor) {
        val target = if (containerColor.isSpecified) containerColor else defaultContainerColor
        val opaque = if (target.alpha < 1f) target.compositeOver(surfaceColor) else target
        opaque.convert(ColorSpaces.Srgb)
    }

    val controller = remember { AppleWebViewController() }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    AppleWebViewHost(
        controller = controller,
        backingColor = backingColor,
        modifier = modifier
            .fillMaxWidth()
            .height(controller.contentHeightDp),
        onUpdate = {
            controller.update(
                document = documentSpec.document,
                lineHeightMultiplier = lineHeightMultiplier,
                pageZoom = pageZoom,
                refererDomain = refererDomain,
                onOpenLink = { url -> uriHandler.safeOpenUri(url) },
                onImageClick = onImageClick,
                onTimestampClick = onTimestampClick,
            )
        },
    )
}

@Composable
internal expect fun AppleWebViewHost(
    controller: AppleWebViewController,
    backingColor: Color,
    modifier: Modifier,
    onUpdate: () -> Unit,
)
