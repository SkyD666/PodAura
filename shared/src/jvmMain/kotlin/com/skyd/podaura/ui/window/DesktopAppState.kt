package com.skyd.podaura.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation3.runtime.NavKey
import com.skyd.fundation.di.get
import com.skyd.podaura.ui.component.navigation.ExternalUrlHandler
import com.skyd.podaura.ui.component.navigation.ExternalUrlHandler.UrlData
import com.skyd.podaura.ui.player.PlatformPlayerEntry
import com.skyd.podaura.ui.player.PlayerArticleContextViewModel
import com.skyd.podaura.ui.player.PlayerOpenRequest
import com.skyd.podaura.ui.player.PlayerSession
import com.skyd.podaura.ui.player.PlayerViewModel
import com.skyd.podaura.ui.player.coordinator.PlayerCoordinator
import com.skyd.podaura.ui.player.jumper.PlayDataMode
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

sealed interface DesktopWindowId {
    data object Main : DesktopWindowId
    data object Player : DesktopWindowId
    data object Nano : DesktopWindowId
    data class ImagePreview(val image: String) : DesktopWindowId
}

sealed interface DesktopWindowSpec {
    val id: DesktopWindowId

    data object Main : DesktopWindowSpec {
        override val id: DesktopWindowId = DesktopWindowId.Main
    }

    data object Player : DesktopWindowSpec {
        override val id: DesktopWindowId = DesktopWindowId.Player
    }

    data object Nano : DesktopWindowSpec {
        override val id: DesktopWindowId = DesktopWindowId.Nano
    }

    data class ImagePreview(val image: String, val title: String? = null) : DesktopWindowSpec {
        override val id: DesktopWindowId = DesktopWindowId.ImagePreview(image)
    }
}

@Immutable
data class DesktopWindowEntry(
    val spec: DesktopWindowSpec,
    val activationToken: Long,
) {
    val id: DesktopWindowId
        get() = spec.id
}

/**
 * Owns the set of native desktop windows that should currently exist.
 *
 * Window-specific UI state and close policies remain in each window host. Reopening an existing
 * ID only changes its activation token, which lets the host restore and focus the native window
 * without creating a duplicate.
 */
@Stable
class DesktopWindowManager {
    private val windowEntries = mutableStateListOf(
        DesktopWindowEntry(
            spec = DesktopWindowSpec.Main,
            activationToken = 0L,
        )
    )
    private var nextActivationToken = 0L

    val windows: List<DesktopWindowEntry>
        get() = windowEntries

    fun openOrActivate(spec: DesktopWindowSpec) {
        val activationToken = newActivationToken()
        val index = windowEntries.indexOfFirst { it.id == spec.id }
        if (index == -1) {
            windowEntries += DesktopWindowEntry(
                spec = spec,
                activationToken = activationToken,
            )
        } else {
            windowEntries[index] = windowEntries[index].copy(
                spec = spec,
                activationToken = activationToken,
            )
        }
    }

    fun activate(id: DesktopWindowId) {
        val index = windowEntries.indexOfFirst { it.id == id }
        if (index != -1) {
            windowEntries[index] = windowEntries[index].copy(
                activationToken = newActivationToken(),
            )
        }
    }

    fun close(id: DesktopWindowId) {
        // The main window is application-owned: its close callback exits the application.
        if (id != DesktopWindowId.Main) {
            windowEntries.removeAll { it.id == id }
        }
    }

    private fun newActivationToken(): Long = ++nextActivationToken
}

/**
 * Application-lifetime state and business-facing operations for JVM desktop windows.
 */
@Stable
class DesktopAppState internal constructor(
    val windowManager: DesktopWindowManager,
    internal val playerWindowController: PlayerWindowController,
    internal val playerArticleContextViewModel: PlayerArticleContextViewModel,
    hasAcceptedTerms: (() -> Boolean)? = null,
) : PlayerSession {
    private val playerEntry =
        PlatformPlayerEntry(windowManager, playerWindowController, hasAcceptedTerms)
    private val mainRouteChannel = Channel<NavKey>(Channel.UNLIMITED)
    internal val mainRouteRequests: Flow<NavKey> = mainRouteChannel.receiveAsFlow()

    override val coordinator: PlayerCoordinator?
        get() = playerWindowController.coordinator

    override val isFullPlayerVisible: Boolean
        get() = windowManager.windows.any { it.id == DesktopWindowId.Player }

    fun openPlayer(mode: PlayDataMode, showPlayer: Boolean = true) =
        playerEntry.open(PlayerOpenRequest.Media(mode, showPlayer = showPlayer))

    fun openFiles(files: List<PlatformFile>) = playerEntry.open(PlayerOpenRequest.Files(files))

    override fun openFullPlayer() = playerEntry.open(PlayerOpenRequest.Resume)

    fun closePlayer() {
        windowManager.close(DesktopWindowId.Player)
        playerWindowController.close()
    }

    suspend fun shutdown() {
        windowManager.close(DesktopWindowId.Player)
        windowManager.close(DesktopWindowId.Nano)
        playerWindowController.shutdown()
    }

    override fun destroySession() {
        windowManager.close(DesktopWindowId.Player)
        playerWindowController.destroy()
    }

    fun openNano() {
        windowManager.openOrActivate(DesktopWindowSpec.Nano)
    }

    fun closeNano() {
        windowManager.close(DesktopWindowId.Nano)
    }

    fun openImagePreview(image: String, title: String? = null) {
        windowManager.openOrActivate(DesktopWindowSpec.ImagePreview(image = image, title = title))
    }

    fun closeImagePreview(image: String) {
        windowManager.close(DesktopWindowId.ImagePreview(image))
    }

    fun openMainPage(deeplink: String) {
        ExternalUrlHandler.onNewUrl(UrlData(url = deeplink))
        windowManager.activate(DesktopWindowId.Main)
    }

    fun openMainRoute(route: NavKey) {
        mainRouteChannel.trySend(route)
        windowManager.activate(DesktopWindowId.Main)
    }
}

internal val LocalDesktopAppState = staticCompositionLocalOf<DesktopAppState> {
    error("DesktopAppState is not provided")
}

@Composable
fun rememberDesktopAppState(): DesktopAppState {
    // Playback preparation belongs to the application, not a navigation entry.
    val playerViewModel = remember { get<PlayerViewModel>() }
    val playerArticleContextViewModel = remember { get<PlayerArticleContextViewModel>() }
    return remember(playerViewModel, playerArticleContextViewModel) {
        DesktopAppState(
            windowManager = DesktopWindowManager(),
            playerWindowController = PlayerWindowController(playerViewModel),
            playerArticleContextViewModel = playerArticleContextViewModel,
        )
    }
}
