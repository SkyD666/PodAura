package com.skyd.podaura.ui.component.webview

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * Renders article HTML using the platform web view where available.
 *
 * @param containerColor Opaque surface color behind this view, used on platforms whose native
 *   host punches through the Compose canvas (iOS and macOS). Defaults to the current surface color
 *   when [Color.Unspecified].
 */
@Composable
expect fun PodAuraWebView(
    modifier: Modifier = Modifier,
    content: String,
    baseUrl: String? = null,
    refererDomain: String? = null,
    styleMode: HtmlStyleMode = HtmlStyleMode.ReaderTheme,
    horizontalPadding: Float = 0f,
    readerFontSize: Float? = null,
    lineHeightMultiplier: Float? = null,
    containerColor: Color = Color.Unspecified,
    onImageClick: ((imageUrl: String, alt: String) -> Unit)? = null,
    onTimestampClick: ((positionSeconds: Long) -> Unit)? = null,
)
