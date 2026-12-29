package com.skyd.podaura.ui.screen.feed

import androidx.compose.material3.adaptive.WindowAdaptiveInfo
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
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
import com.skyd.podaura.ui.screen.article.ArticleRoute
import kotlinx.serialization.Serializable


@Serializable
data object FeedRoute : NavKey

@Composable
fun FeedScreen() {
    val containerSize = LocalWindowInfo.current.containerSize
    if (containerSize.width <= 0 || containerSize.height <= 0) return

    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(
        directive = remember(windowAdaptiveInfo) {
            calculateFeedPaneScaffoldDirective(windowAdaptiveInfo)
        }
    )
    val newBackStack = rememberFeedNavBackStack(isSinglePane = listDetailStrategy.isSinglePane)

    CompositionLocalProvider(LocalNavBackStack provides newNavBackStack(newBackStack)) {
        val navBackStack = LocalNavBackStack.current
        FeedDetailPaneNavDisplay(
            navBackStack = navBackStack,
            sceneStrategy = listDetailStrategy,
        )
    }
}

internal fun calculateFeedPaneScaffoldDirective(
    windowAdaptiveInfo: WindowAdaptiveInfo,
): PaneScaffoldDirective {
    val base = calculatePaneScaffoldDirective(windowAdaptiveInfo)
    return PaneScaffoldDirective(
        maxHorizontalPartitions = base.maxHorizontalPartitions,
        horizontalPartitionSpacerSize = 0.dp,
        maxVerticalPartitions = base.maxVerticalPartitions,
        verticalPartitionSpacerSize = base.verticalPartitionSpacerSize,
        defaultPanePreferredWidth = base.defaultPanePreferredWidth,
        defaultPanePreferredHeight = base.defaultPanePreferredHeight,
        excludedBounds = base.excludedBounds,
        shouldAutoFocusCurrentDestination = false,
    )
}

@Composable
internal fun rememberFeedNavBackStack(isSinglePane: Boolean): NavBackStack<NavKey> {
    val backStack = rememberNavBackStack(
        configuration = SavedStateConfiguration { serializersModule = PodAuraSerializersModule },
        *buildList {
            add(FeedListRoute())
            if (!isSinglePane) {
                add(ArticleRoute())
            }
        }.toTypedArray()
    )
    LaunchedEffect(isSinglePane) {
        if (!isSinglePane && backStack.none { it !is FeedListRoute }) {
            backStack.add(ArticleRoute())
        }
    }
    return backStack
}
