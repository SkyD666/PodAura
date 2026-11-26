package com.skyd.podaura.ui.component.webview

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.ui.widgets.BasicHtmlImageText
import com.skyd.podaura.model.preference.appearance.read.ReadTextSizePreference
import com.skyd.podaura.ui.component.PodAuraImage

@Composable
fun HtmlImageText(
    html: String,
    baseUri: String = "",
    readerFontSize: Float? = null,
    lineHeightMultiplier: Float? = null,
    modifier: Modifier = Modifier,
    onImageClick: ((imageUrl: String, alt: String) -> Unit)?,
    onTimestampClick: ((positionSeconds: Long) -> Unit)?,
) {
    val timestampUriHandler = rememberTimestampUriHandler(
        delegate = LocalUriHandler.current,
        onTimestampClick = onTimestampClick,
    )
    val baseSize =
        if (readerFontSize == null) ReadTextSizePreference.size else ReadTextSizePreference.default
    val fontScale = readerFontSize?.div(baseSize) ?: 1f
    val density = LocalDensity.current
    val textDensity = Density(
        density = density.density,
        fontScale = density.fontScale * fontScale,
    )
    val textStyle = LocalTextStyle.current.let { style ->
        style.copy(
            color = style.color.takeOrElse { LocalContentColor.current },
            fontSize = baseSize.sp,
            lineHeight = baseSize.sp * (lineHeightMultiplier ?: 1.3f),
        )
    }

    // Scale sp at layout time so article-defined font sizes follow the reader setting too.
    CompositionLocalProvider(LocalDensity provides textDensity) {
        BasicHtmlImageText(
            html = html,
            baseUri = baseUri,
            styleConfig = StyleConfig(
                textStyle = textStyle,
                lineHeightMultiplier = lineHeightMultiplier,
                linkStyles = TextLinkStyles(
                    style = SpanStyle(
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline,
                    ),
                ),
                uriHandler = timestampUriHandler,
            ),
            imageContent = {
                PodAuraImage(
                    model = it,
                    contentDescription = "photo",
                    modifier = Modifier
                        .widthIn(max = 1000.dp)
                        .wrapContentHeight()
                        .clickable { onImageClick?.invoke(it, "") },
                    contentScale = ContentScale.FillWidth,
                )
            },
            linkContent = { text ->
                BasicText(
                    text = text,
                    modifier = Modifier.fillMaxWidth(),
                    style = textStyle,
                )
            },
            modifier = modifier,
        )
    }
}

@Composable
private fun rememberTimestampUriHandler(
    delegate: UriHandler,
    onTimestampClick: ((positionSeconds: Long) -> Unit)?,
): UriHandler {
    val currentOnTimestampClick by rememberUpdatedState(onTimestampClick)
    return remember(delegate) {
        object : UriHandler {
            override fun openUri(uri: String) {
                val seconds = timestampSecondsFromUri(uri)
                if (seconds != null) currentOnTimestampClick?.invoke(seconds)
                else if (uri.isNotBlank()) delegate.openUri(uri)
            }
        }
    }
}
