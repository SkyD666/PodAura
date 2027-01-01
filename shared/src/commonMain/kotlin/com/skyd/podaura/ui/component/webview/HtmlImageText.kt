package com.skyd.podaura.ui.component.webview

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.ui.widgets.BasicHtmlImageText
import com.skyd.htmlrender.ui.widgets.HtmlText
import com.skyd.podaura.ext.safeOpenUri
import com.skyd.podaura.model.preference.appearance.read.ReadTextSizePreference
import com.skyd.podaura.ui.component.PodAuraImage
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.open_link_in_browser
import podaura.shared.generated.resources.read_screen_preview_image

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
            imageContent = { imageUrl, linkUrl ->
                ArticleImage(
                    imageUrl = imageUrl,
                    linkUrl = linkUrl,
                    onImageClick = onImageClick,
                )
            },
            linkContent = { text ->
                HtmlText(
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
private fun ArticleImage(
    imageUrl: String,
    linkUrl: String?,
    onImageClick: ((imageUrl: String, alt: String) -> Unit)?,
) {
    val webLink = linkUrl.takeIf { onImageClick != null }
    var loadFailed by remember(imageUrl) { mutableStateOf(false) }
    val fallbackSize = if (loadFailed && webLink != null) {
        Modifier.sizeIn(minWidth = 96.dp, minHeight = 48.dp)
    } else {
        Modifier
    }
    Box(
        modifier = Modifier.clickable(
            enabled = onImageClick != null,
            interactionSource = null,
            indication = null,
            onClick = { onImageClick?.invoke(imageUrl, "") },
        ),
    ) {
        PodAuraImage(
            model = imageUrl,
            contentDescription = stringResource(Res.string.read_screen_preview_image),
            modifier = Modifier
                .widthIn(max = 1000.dp)
                .wrapContentHeight()
                .then(fallbackSize),
            contentScale = ContentScale.FillWidth,
            onError = { loadFailed = true },
        )
        if (webLink != null) {
            val uriHandler = LocalUriHandler.current
            BoxWithConstraints(
                modifier = Modifier.matchParentSize(),
                contentAlignment = AbsoluteAlignment.TopRight,
            ) {
                val platform = LocalViewConfiguration.current
                val minimum = platform.minimumTouchTargetSize
                val targetSize =
                    minOf(maxOf(minimum.width, minimum.height), maxWidth / 2, maxHeight)
                // On thumbnails, touch expansion must leave the other half available for preview.
                val buttonConfig = remember(platform, targetSize) {
                    object : ViewConfiguration by platform {
                        override val minimumTouchTargetSize =
                            DpSize(width = targetSize, height = targetSize)
                    }
                }
                CompositionLocalProvider(LocalViewConfiguration provides buttonConfig) {
                    FilledTonalIconButton(
                        onClick = { uriHandler.safeOpenUri(webLink) },
                        modifier = Modifier
                            .size(targetSize)
                            .wrapContentSize()
                            .size(IconButtonDefaults.extraSmallContainerSize()),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = stringResource(Res.string.open_link_in_browser),
                            modifier = Modifier.size(IconButtonDefaults.extraSmallIconSize),
                        )
                    }
                }
            }
        }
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
