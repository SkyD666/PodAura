package com.skyd.podaura.ui.component.webview

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp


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
    val palette = currentHtmlRenderPalette()
    val renderedContent = remember(content, palette, styleMode) {
        if (styleMode == HtmlStyleMode.HarmonizedSource) {
            content.resolveThemeColorTokens(palette)
        } else {
            content
        }
    }
    SelectionContainer(modifier) {
        HtmlImageText(
            html = renderedContent,
            baseUri = baseUrl.orEmpty(),
            readerFontSize = readerFontSize,
            lineHeightMultiplier = lineHeightMultiplier,
            modifier = Modifier.padding(horizontal = horizontalPadding.dp),
            onImageClick = onImageClick,
            onTimestampClick = onTimestampClick,
        )
    }
}
