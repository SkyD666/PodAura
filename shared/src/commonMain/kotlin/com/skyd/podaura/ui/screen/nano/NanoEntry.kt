package com.skyd.podaura.ui.screen.nano

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import com.skyd.compone.component.BackInvoker
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.podaura.ext.toDateTimeString
import com.skyd.podaura.ui.player.mini.miniPlayerEntry
import com.skyd.podaura.ui.screen.search.SearchRoute
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject

@Serializable
@SerialName("NanoRoute")
data object NanoRoute : NavKey

@Serializable
@SerialName("AssistantSettingsRoute")
data object AssistantSettingsRoute : NavKey

internal fun EntryProviderScope<NavKey>.nanoEntries() {
    miniPlayerEntry<NanoRoute> { NanoEntry(onBack = BackInvoker()) }
    nanoSettingsEntry()
}

internal fun EntryProviderScope<NavKey>.nanoWindowEntries(
    onNavigate: (NavKey) -> Unit,
) {
    entry<NanoRoute> { NanoEntry(onBack = null, onNavigate = onNavigate) }
    nanoSettingsEntry()
}

private fun EntryProviderScope<NavKey>.nanoSettingsEntry() {
    entry<AssistantSettingsRoute> {
        val pages = koinInject<NanoPages>()
        pages.settings(BackInvoker())
    }
}

@Composable
private fun NanoEntry(
    onBack: (() -> Unit)?,
    onNavigate: ((NavKey) -> Unit)? = null,
) {
    val pages = koinInject<NanoPages>()
    val backStack = LocalNavBackStack.current
    val navigate: (NavKey) -> Unit = onNavigate ?: { backStack.add(it) }
    pages.chat(
        NanoChatCallbacks(
            onBack = onBack,
            onSettings = {
                if (backStack.lastOrNull() != AssistantSettingsRoute) {
                    backStack.add(AssistantSettingsRoute)
                }
            },
            onSearch = {
                navigate(
                    SearchRoute.Article(
                        feedUrls = emptyList(),
                        groupIds = emptyList(),
                        articleIds = emptyList(),
                    )
                )
            },
            navigate = navigate,
            formatDate = { millis -> millis.toDateTimeString() },
        ),
    )
}
