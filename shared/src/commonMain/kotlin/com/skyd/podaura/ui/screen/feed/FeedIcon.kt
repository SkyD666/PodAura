package com.skyd.podaura.ui.screen.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.skyd.podaura.ext.firstCodePointOrNull
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.ui.component.PodAuraImage


@Composable
fun FeedIcon(
    modifier: Modifier = Modifier,
    data: FeedBean,
    size: Dp = 22.dp,
    shape: Shape = CircleShape,
) {
    val defaultIcon: @Composable () -> Unit = {
        Box(
            modifier = modifier
                .size(size)
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = shape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = (data.nickname?.takeIf { it.isNotEmpty() } ?: data.title)
                    ?.firstCodePointOrNull().orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
    var imageLoadError by rememberSaveable(data) { mutableStateOf(false) }

    var icon by remember(data) { mutableStateOf(data.customIcon.orEmpty().ifBlank { data.icon }) }
    if (icon.isNullOrBlank() || imageLoadError) {
        defaultIcon()
    } else {
        PodAuraImage(
            modifier = modifier
                .size(size)
                .clip(shape),
            model = icon,
            onError = {
                if (icon == data.customIcon) {
                    icon = data.icon
                } else {
                    imageLoadError = true
                }
            },
            contentScale = ContentScale.Crop,
        )
    }
}

private data class FallbackCoverPalette(
    val start: Color,
    val end: Color,
    val content: Color,
)

private val LightFallbackCoverPalettes = listOf(
    FallbackCoverPalette(
        start = Color(0xFFE3ECFA),
        end = Color(0xFFCFE0F7),
        content = Color(0xFF1A3A63),
    ),
    FallbackCoverPalette(
        start = Color(0xFFE1F2EA),
        end = Color(0xFFC9E7DA),
        content = Color(0xFF194433),
    ),
    FallbackCoverPalette(
        start = Color(0xFFFAE9DF),
        end = Color(0xFFF3D5C4),
        content = Color(0xFF5D2D16),
    ),
    FallbackCoverPalette(
        start = Color(0xFFEDE6F8),
        end = Color(0xFFDCD0F2),
        content = Color(0xFF3A2563),
    ),
    FallbackCoverPalette(
        start = Color(0xFFE0F1F4),
        end = Color(0xFFC6E4EA),
        content = Color(0xFF17434D),
    ),
    FallbackCoverPalette(
        start = Color(0xFFF6EED9),
        end = Color(0xFFEBDCBA),
        content = Color(0xFF4F3B12),
    ),
)

private val DarkFallbackCoverPalettes = listOf(
    FallbackCoverPalette(
        start = Color(0xFF283A52),
        end = Color(0xFF1D2B3E),
        content = Color(0xFFD6E6FA),
    ),
    FallbackCoverPalette(
        start = Color(0xFF233D33),
        end = Color(0xFF192E26),
        content = Color(0xFFCDEEE0),
    ),
    FallbackCoverPalette(
        start = Color(0xFF4A3127),
        end = Color(0xFF38241C),
        content = Color(0xFFF8DDD0),
    ),
    FallbackCoverPalette(
        start = Color(0xFF372E4E),
        end = Color(0xFF29223B),
        content = Color(0xFFE6DCFA),
    ),
    FallbackCoverPalette(
        start = Color(0xFF223C43),
        end = Color(0xFF192D33),
        content = Color(0xFFCCEBF2),
    ),
    FallbackCoverPalette(
        start = Color(0xFF443923),
        end = Color(0xFF332A19),
        content = Color(0xFFF3E6C8),
    ),
)

@Composable
fun FeedCover(
    data: FeedBean,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
) {
    var imageLoadError by remember(data.customIcon, data.icon) { mutableStateOf(false) }
    var icon by remember(data.customIcon, data.icon) {
        mutableStateOf(data.customIcon.orEmpty().ifBlank { data.icon })
    }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val rimColor = if (isDark) {
        Color.White.copy(alpha = 0.10f)
    } else {
        Color.Black.copy(alpha = 0.06f)
    }

    if (icon.isNullOrBlank() || imageLoadError) {
        val palettes = if (isDark) DarkFallbackCoverPalettes else LightFallbackCoverPalettes
        val palette = remember(data.url, isDark) {
            palettes[data.url.hashCode().and(Int.MAX_VALUE) % palettes.size]
        }
        Box(
            modifier = modifier
                .clip(shape)
                .background(
                    brush = Brush.linearGradient(
                        colors = listOf(palette.start, palette.end),
                    ),
                )
                .border(width = 0.5.dp, color = rimColor, shape = shape),
            contentAlignment = Alignment.Center,
        ) {
            val initial = (data.nickname?.takeIf { it.isNotEmpty() } ?: data.title)
                ?.firstCodePointOrNull()
                .orEmpty()
            Text(
                text = initial,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Medium,
                color = palette.content.copy(alpha = 0.88f),
            )
        }
    } else {
        Box(
            modifier = modifier
                .clip(shape)
                .background(color = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            PodAuraImage(
                modifier = Modifier.fillMaxSize(),
                model = icon,
                onError = {
                    if (icon == data.customIcon && !data.icon.isNullOrBlank()) {
                        icon = data.icon
                    } else {
                        imageLoadError = true
                    }
                },
                contentScale = ContentScale.Crop,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(width = 0.5.dp, color = rimColor, shape = shape),
            )
        }
    }
}