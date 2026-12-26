package com.skyd.podaura.ui.player.mini

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.NavMetadataKey
import androidx.navigation3.runtime.get
import androidx.navigation3.runtime.metadata
import com.skyd.podaura.ui.player.LocalPlayerSession
import com.skyd.podaura.ui.player.PlayerSession


internal object MiniPlayerMetadataKey : NavMetadataKey<Boolean> {
    override fun toString(): String = "com.skyd.podaura.miniPlayer"
}

internal fun miniPlayerMetadata(): Map<String, Any> = metadata {
    put(MiniPlayerMetadataKey, true)
}

internal fun Map<String, Any>.hasMiniPlayerMetadata(): Boolean =
    this[MiniPlayerMetadataKey] == true

internal inline fun <reified K : NavKey> EntryProviderScope<NavKey>.miniPlayerEntry(
    metadata: Map<String, Any> = emptyMap(),
    noinline content: @Composable (K) -> Unit,
) {
    entry<K>(metadata = metadata + miniPlayerMetadata(), content = content)
}

@Composable
internal fun rememberMiniPlayerNavEntryDecorator(): NavEntryDecorator<NavKey> {
    val playerSession = rememberUpdatedState(LocalPlayerSession.current)
    return remember {
        NavEntryDecorator { entry ->
            if (entry.metadata.hasMiniPlayerMetadata()) {
                MiniPlayerNavLayout(playerSession = playerSession.value) {
                    entry.Content()
                }
            } else {
                entry.Content()
            }
        }
    }
}

@Composable
internal fun MiniPlayerNavLayout(
    playerSession: PlayerSession?,
    content: @Composable () -> Unit,
) {
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val consumedPadding = remember {
        object : PaddingValues {
            var bottom by mutableStateOf(0.dp)
            override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
            override fun calculateTopPadding(): Dp = 0.dp
            override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
            override fun calculateBottomPadding(): Dp = bottom
        }
    }
    // Compose entries before measurement: iOS modal creation transfers native focus and
    // can synchronously request layout, so a Scaffold content slot is unsafe here.
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Box(modifier = Modifier.consumeWindowInsets(consumedPadding)) {
                    content()
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    MiniPlayer(
                        coordinator = playerSession?.coordinator,
                        onOpenPlayer = { playerSession?.openFullPlayer() },
                        onClosePlayer = { playerSession?.destroySession() },
                        visible = !imeVisible,
                        windowInsets = WindowInsets.safeDrawing
                            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                    )
                }
            },
        ) { measurables, constraints ->
            val miniPlayerPlaceable = measurables[1].measure(
                constraints.copy(minHeight = 0),
            )
            val consumedBottom = miniPlayerPlaceable.height.toDp()
            if (consumedPadding.bottom != consumedBottom) {
                consumedPadding.bottom = consumedBottom
            }
            val contentConstraints = if (constraints.hasBoundedHeight) {
                val contentHeight = (constraints.maxHeight - miniPlayerPlaceable.height)
                    .coerceAtLeast(0)
                constraints.copy(
                    minHeight = contentHeight,
                    maxHeight = contentHeight,
                )
            } else {
                constraints.copy(minHeight = 0)
            }
            val contentPlaceable = measurables[0].measure(contentConstraints)
            val width = maxOf(contentPlaceable.width, miniPlayerPlaceable.width)
            val height = contentPlaceable.height + miniPlayerPlaceable.height
            layout(width, height) {
                contentPlaceable.placeRelative(0, 0)
                miniPlayerPlaceable.placeRelative(0, contentPlaceable.height)
            }
        }
    }
}
