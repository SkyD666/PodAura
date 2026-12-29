package com.skyd.podaura.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.rememberWindowState
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.savedstate.serialization.SavedStateConfiguration
import com.skyd.compone.component.navigation.LocalGlobalNavBackStack
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.compone.component.navigation.LocalResultStore
import com.skyd.compone.component.navigation.newNavBackStack
import com.skyd.compone.component.navigation.rememberResultStore
import com.skyd.compone.local.LocalWindowController
import com.skyd.compone.local.WindowController
import com.skyd.podaura.ui.component.PodAuraNavDisplay
import com.skyd.podaura.ui.component.navigation.PodAuraSerializersModule
import com.skyd.podaura.ui.player.LocalPlayerSession
import com.skyd.podaura.ui.screen.SettingsProvider
import com.skyd.podaura.ui.screen.nano.NanoPages
import com.skyd.podaura.ui.screen.nano.NanoRoute
import com.skyd.podaura.ui.screen.nano.nanoWindowEntries
import org.koin.compose.getKoin

private val nanoWindowSize = DpSize(960.dp, 740.dp)

@Composable
internal fun NanoWindow(
    entry: DesktopWindowEntry,
    mainWindowState: WindowState,
    appState: DesktopAppState,
) {
    val koin = getKoin()
    val pages = remember(koin) { koin.getOrNull<NanoPages>() }
    if (pages?.available != true) {
        LaunchedEffect(appState) {
            appState.closeNano()
        }
        return
    }

    val closeNano = appState::closeNano
    val windowController = remember(closeNano) {
        WindowController(onClose = closeNano)
    }
    val nanoWindowState = rememberWindowState(
        size = nanoWindowSize,
        position = (mainWindowState.position as? WindowPosition.Absolute)?.let { parent ->
            WindowPosition.Absolute(
                x = parent.x + (mainWindowState.size.width - nanoWindowSize.width) / 2,
                y = parent.y + (mainWindowState.size.height - nanoWindowSize.height) / 2,
            )
        } ?: WindowPosition.Aligned(alignment = Alignment.Center),
    )
    // Read outside BaseWindow content so the native window title updates reactively.
    val windowTitle by produceState(initialValue = "Nano", key1 = pages) {
        value = pages.title().takeUnless { it.isBlank() } ?: "Nano"
    }

    BaseWindow(
        onCloseRequest = closeNano,
        state = nanoWindowState,
        title = windowTitle,
    ) {
        LaunchedEffect(entry.activationToken) {
            nanoWindowState.isMinimized = false
            window.toFront()
            window.requestFocus()
        }
        CompositionLocalProvider(
            LocalDesktopAppState provides appState,
            LocalPlayerSession provides appState,
            LocalWindowController provides windowController,
        ) {
            SettingsProvider {
                NanoWindowContent(onOpenMainRoute = appState::openMainRoute)
            }
        }
    }
}

@Composable
internal fun NanoWindowContent(
    onOpenMainRoute: (NavKey) -> Unit,
) {
    val resultStore = rememberResultStore()
    val backStack = newNavBackStack(
        base = rememberNavBackStack(
            configuration = SavedStateConfiguration {
                serializersModule = PodAuraSerializersModule
            },
            NanoRoute,
        ),
        parent = null,
    )
    CompositionLocalProvider(
        LocalNavBackStack provides backStack,
        LocalGlobalNavBackStack provides backStack,
        LocalResultStore provides resultStore,
    ) {
        PodAuraNavDisplay(
            backStack = backStack,
            entryProvider = entryProvider {
                nanoWindowEntries(onNavigate = onOpenMainRoute)
            },
        )
    }
}
