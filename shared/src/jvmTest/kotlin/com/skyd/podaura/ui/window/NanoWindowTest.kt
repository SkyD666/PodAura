package com.skyd.podaura.ui.window

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.navigation3.runtime.NavKey
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import com.skyd.compone.local.LocalWindowController
import com.skyd.compone.local.WindowController
import com.skyd.podaura.model.repository.player.PlayerRepository
import com.skyd.podaura.ui.component.navigation.navigateToRoute
import com.skyd.podaura.ui.player.PlayerArticleContextViewModel
import com.skyd.podaura.ui.player.PlayerViewModel
import com.skyd.podaura.ui.screen.MainRoute
import com.skyd.podaura.ui.screen.nano.NanoPages
import com.skyd.podaura.ui.screen.nano.rememberNanoOpener
import com.skyd.podaura.ui.screen.playlist.PlaylistRoute
import com.skyd.podaura.ui.screen.read.ReadRoute
import com.skyd.podaura.ui.screen.search.SearchRoute
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NanoWindowTest {

    @Test
    fun desktopAppStateOpensClosesAndShutsDownNanoWindow() = runTest {
        val app = createApp()

        app.openNano()
        assertEquals(
            listOf(DesktopWindowId.Main, DesktopWindowId.Nano),
            app.windowManager.windows.map { it.id },
        )

        app.closeNano()
        assertEquals(
            listOf(DesktopWindowId.Main),
            app.windowManager.windows.map { it.id },
        )

        app.openNano()
        app.shutdown()
        assertEquals(
            listOf(DesktopWindowId.Main),
            app.windowManager.windows.map { it.id },
        )
    }

    @Test
    fun openMainRouteQueuesRouteAndActivatesMainWindow() = runTest {
        val app = createApp()
        val previousActivation = app.windowManager.windows
            .single { it.id == DesktopWindowId.Main }
            .activationToken
        val target = ReadRoute(articleId = "article-1")

        app.openMainRoute(target)

        assertEquals(target, app.mainRouteRequests.first())
        val updatedActivation = app.windowManager.windows
            .single { it.id == DesktopWindowId.Main }
            .activationToken
        assertTrue(updatedActivation > previousActivation)
    }

    @Test
    fun navigateToRouteAvoidsDuplicatesAndPreservesRoot() {
        val stack = mutableListOf<NavKey>(MainRoute)
        val firstArticle = ReadRoute(articleId = "a")
        val secondArticle = ReadRoute(articleId = "b")

        stack.navigateToRoute(firstArticle)
        assertEquals(listOf(MainRoute, firstArticle), stack)

        stack.navigateToRoute(firstArticle)
        assertEquals(listOf(MainRoute, firstArticle), stack)

        stack.navigateToRoute(secondArticle)
        assertEquals(listOf(MainRoute, firstArticle, secondArticle), stack)

        stack.navigateToRoute(firstArticle)
        assertEquals(listOf(MainRoute, secondArticle, firstArticle), stack)

        stack.navigateToRoute(MainRoute)
        assertEquals(listOf<NavKey>(MainRoute), stack)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun nanoWindowOmitsChatBackKeepsSettingsLocalAndForwardsOtherRoutes() {
        var closeCount = 0
        var chatOnBack: (() -> Unit)? = { error("Expected null onBack for standalone window") }
        val mainRoutes = mutableListOf<NavKey>()
        val pages = NanoPages(
            available = true,
            title = { "Nano" },
            chat = { callbacks ->
                chatOnBack = callbacks.onBack
                Column {
                    Text("Nano Chat")
                    TextButton(onClick = callbacks.onSettings) { Text("Open Settings") }
                    TextButton(onClick = { callbacks.navigate(ReadRoute("article-42")) }) {
                        Text("Open Article")
                    }
                    TextButton(onClick = { callbacks.navigate(PlaylistRoute) }) {
                        Text("Open Playlist")
                    }
                    TextButton(onClick = callbacks.onSearch) { Text("Open Search") }
                }
            },
            settings = { onBack ->
                Column {
                    Text("Nano Settings")
                    TextButton(onClick = onBack) { Text("Settings Back") }
                }
            },
        )
        startKoin { modules(module { single { pages } }) }
        try {
            runDesktopComposeUiTest {
                setContent {
                    CompositionLocalProvider(
                        LocalWindowController provides WindowController(onClose = { closeCount++ }),
                        LocalNavigationEventDispatcherOwner provides rememberNavigationEventDispatcherOwner(),
                    ) {
                        NanoWindowContent(onOpenMainRoute = { mainRoutes += it })
                    }
                }

                onNodeWithText("Nano Chat").assertIsDisplayed()
                assertNull(chatOnBack)

                onNodeWithText("Open Settings").performClick()
                onNodeWithText("Nano Settings").assertIsDisplayed()
                assertEquals(0, closeCount)
                assertTrue(mainRoutes.isEmpty())

                onNodeWithText("Settings Back").performClick()
                onNodeWithText("Nano Chat").assertIsDisplayed()
                assertEquals(0, closeCount)

                onNodeWithText("Open Article").performClick()
                onNodeWithText("Open Playlist").performClick()
                onNodeWithText("Open Search").performClick()
                onNodeWithText("Nano Chat").assertIsDisplayed()
                assertEquals(
                    listOf<NavKey>(
                        ReadRoute(articleId = "article-42"),
                        PlaylistRoute,
                        SearchRoute.Article(
                            feedUrls = emptyList(),
                            groupIds = emptyList(),
                            articleIds = emptyList(),
                        ),
                    ),
                    mainRoutes,
                )
            }
        } finally {
            stopKoin()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun jvmNanoOpenerOpensDesktopNanoWindow() {
        val app = createApp()
        runDesktopComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDesktopAppState provides app) {
                    val opener = rememberNanoOpener()
                    TextButton(onClick = opener::open) {
                        Text("Launch Nano")
                    }
                }
            }

            onNodeWithText("Launch Nano").performClick()
            runOnIdle {
                assertEquals(
                    listOf(DesktopWindowId.Main, DesktopWindowId.Nano),
                    app.windowManager.windows.map { it.id },
                )
            }
        }
    }

    private fun createApp(): DesktopAppState {
        val viewModel = PlayerViewModel(
            PlayerRepository(unused(), unused(), unused()),
            unused(),
        )
        return DesktopAppState(
            windowManager = DesktopWindowManager(),
            playerWindowController = PlayerWindowController(viewModel) { null },
            playerArticleContextViewModel = PlayerArticleContextViewModel(unused()),
        )
    }

    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected repository access: ${method.name}") } as T
}
