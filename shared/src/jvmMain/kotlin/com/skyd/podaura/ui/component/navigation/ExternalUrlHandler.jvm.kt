package com.skyd.podaura.ui.component.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation3.runtime.NavKey
import com.skyd.podaura.ui.window.LocalDesktopAppState

@Composable
actual fun ExternalUrlListener(navBackStack: MutableList<NavKey>) {
    DefaultUrlListener(navBackStack = navBackStack)
    val appState = LocalDesktopAppState.current
    LaunchedEffect(appState, navBackStack) {
        appState.mainRouteRequests.collect { route ->
            navBackStack.navigateToRoute(route)
        }
    }
}

internal fun MutableList<NavKey>.navigateToRoute(route: NavKey) {
    if (lastOrNull() == route) return
    val existingIndex = indexOfFirst { it == route }
    if (existingIndex > 0) {
        removeAt(existingIndex)
    }
    if (existingIndex != 0) {
        add(route)
    } else {
        while (size > 1) {
            removeLastOrNull()
        }
    }
}

@Composable
actual fun initialNavKey(): NavKey? {
    // todo
    return null
}
