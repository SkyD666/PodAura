package com.skyd.podaura.ui.screen.nano

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.skyd.podaura.ui.window.LocalDesktopAppState

@Composable
internal actual fun rememberNanoOpener(): NanoOpener {
    val appState = LocalDesktopAppState.current
    return remember(appState) {
        object : NanoOpener {
            override fun open() {
                appState.openNano()
            }
        }
    }
}
