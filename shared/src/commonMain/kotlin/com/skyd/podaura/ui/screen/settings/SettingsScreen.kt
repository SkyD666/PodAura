package com.skyd.podaura.ui.screen.settings

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.savedstate.serialization.SavedStateConfiguration
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.compone.component.navigation.newNavBackStack
import com.skyd.podaura.ext.isSinglePane
import com.skyd.podaura.ui.component.navigation.PodAuraSerializersModule
import com.skyd.podaura.ui.component.navigation.rememberListDetailSceneStrategy
import com.skyd.podaura.ui.screen.settings.appearance.AppearanceRoute
import kotlinx.serialization.Serializable

@Serializable
data object SettingsRoute : NavKey

@Composable
fun SettingsScreen() {
    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(
        directive = remember(windowAdaptiveInfo) {
            calculatePaneScaffoldDirective(windowAdaptiveInfo)
                .copy(horizontalPartitionSpacerSize = 0.dp)
        }
    )
    val newBackStack = rememberSettingsNavBackStack(isSinglePane = listDetailStrategy.isSinglePane)

    CompositionLocalProvider(LocalNavBackStack provides newNavBackStack(newBackStack)) {
        val navBackStack = LocalNavBackStack.current
        SettingsDetailPaneNavDisplay(
            navBackStack = navBackStack,
            sceneStrategy = listDetailStrategy,
            onPaneBack = if (listDetailStrategy.isSinglePane) {
                { navBackStack.removeLastOrNull() }
            } else null,
        )
    }
}

@Composable
internal fun rememberSettingsNavBackStack(isSinglePane: Boolean): NavBackStack<NavKey> {
    val backStack = rememberNavBackStack(
        configuration = SavedStateConfiguration {
            serializersModule = PodAuraSerializersModule
        },
        *buildList {
            add(SettingsListRoute)
            if (!isSinglePane) {
                add(AppearanceRoute)
            }
        }.toTypedArray<NavKey>()
    )
    LaunchedEffect(isSinglePane) {
        if (!isSinglePane && backStack.none { it !is SettingsListRoute }) {
            backStack.add(AppearanceRoute)
        }
    }
    return backStack
}
