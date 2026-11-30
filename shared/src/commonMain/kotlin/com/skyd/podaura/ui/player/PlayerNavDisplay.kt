package com.skyd.podaura.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import com.skyd.podaura.ui.component.PodAuraNavDisplay
import com.skyd.podaura.ui.player.jumper.PlayDataMode
import com.skyd.podaura.ui.player.jumper.rememberPlayerJumper
import com.skyd.podaura.ui.player.mini.rememberMiniPlayerNavEntryDecorator

private val launchers = mutableListOf<(PlayDataMode) -> Unit>()

internal val currentPlayerLauncher: ((PlayDataMode) -> Unit)?
    get() = launchers.lastOrNull()

@Composable
internal fun PlayerNavDisplay(
    backStack: MutableList<NavKey>,
    modifier: Modifier = Modifier,
    entryProvider: (key: NavKey) -> NavEntry<NavKey>,
) {
    val jumper = rememberPlayerJumper()
    DisposableEffect(jumper) {
        val launch: (PlayDataMode) -> Unit = { mode -> jumper.jump(mode) }
        launchers.add(launch)
        onDispose { launchers.remove(launch) }
    }
    PodAuraNavDisplay(
        backStack = backStack,
        modifier = modifier,
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
            rememberMiniPlayerNavEntryDecorator(),
        ),
        entryProvider = entryProvider,
    )
}
