package com.skyd.podaura.ui.screen.feed

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.ViewModelStore
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.paging.PagingConfig
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.compone.component.navigation.LocalGlobalNavBackStack
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.compone.component.navigation.newNavBackStack
import com.skyd.podaura.ext.put
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.group.GroupBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.model.preference.appearance.feed.FeedListItemTypePreference
import com.skyd.podaura.model.preference.appearance.feed.FeedNumberBadgePreference
import com.skyd.podaura.model.preference.behavior.feed.HideMutedFeedPreference
import com.skyd.podaura.model.preference.dataStore
import com.skyd.podaura.model.repository.article.DownloadArticleProtectionResolver
import com.skyd.podaura.model.repository.feed.FeedRefreshCoordinator
import com.skyd.podaura.model.repository.feed.FeedRepository
import com.skyd.podaura.model.repository.feed.ReorderFeedRepository
import com.skyd.podaura.model.repository.feed.RssHelper
import com.skyd.podaura.model.repository.feed.sheet.FeedSheetRepository
import com.skyd.podaura.ui.component.SettingsProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.skia.Image
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.article_screen_filter_all
import podaura.shared.generated.resources.feed_screen_all_articles
import podaura.shared.generated.resources.feed_screen_switch_to_grid_view
import podaura.shared.generated.resources.feed_screen_switch_to_list_view
import podaura.shared.generated.resources.more
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FeedGridViewTest {

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun gridViewDisplaysTopGroupChipsFramelessGalleryAndFiltersGroups() {
        val env = createTestEnv()
        try {
            runDesktopComposeUiTest(width = 390, height = 800) {
                var moreDesc = ""
                var switchToGrid = ""
                var switchToList = ""
                var allChipText = ""
                var allArticlesText = ""
                val clickedFeedUrls = mutableListOf<List<String>>()
                val clickedGroupIds = mutableListOf<String>()
                var darkMode by mutableStateOf(false)

                setContent {
                    val navBackStack = newNavBackStack(
                        base = NavBackStack<NavKey>(FeedListRoute()),
                        parent = null,
                    )
                    SettingsProvider(dataStore) {
                        CompositionLocalProvider(
                            LocalNavBackStack provides navBackStack,
                            LocalGlobalNavBackStack provides navBackStack,
                            FeedNumberBadgePreference.local provides FeedNumberBadgePreference.UNREAD_ALL,
                        ) {
                            MaterialExpressiveTheme(
                                colorScheme = if (darkMode) darkColorScheme() else lightColorScheme(),
                            ) {
                                moreDesc = stringResource(Res.string.more)
                                switchToGrid = stringResource(Res.string.feed_screen_switch_to_grid_view)
                                switchToList = stringResource(Res.string.feed_screen_switch_to_list_view)
                                allChipText = stringResource(Res.string.article_screen_filter_all)
                                allArticlesText = stringResource(Res.string.feed_screen_all_articles)
                                Surface(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .testTag("feed-root"),
                                ) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        FeedList(
                                            listPaneSelectedFeedUrls = listOf("https://example.com/feed-1"),
                                            onShowArticleListByFeedUrls = { clickedFeedUrls.add(it) },
                                            onShowArticleListByGroupId = { clickedGroupIds.add(it) },
                                            viewModel = env.viewModel,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithText("Favorites").assertIsDisplayed() }.isSuccess &&
                            runCatching {
                                onNodeWithText("Android Developers Backstage").assertIsDisplayed()
                            }.isSuccess
                }

                onNodeWithTag("FeedLazyColumn").assertIsDisplayed()
                capture("phone-list-light")

                // Switch to grid view via More menu.
                onNodeWithContentDescription(moreDesc).performClick()
                waitForIdle()
                onNodeWithText(switchToGrid).assertIsDisplayed().performClick()

                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithTag("FeedLazyGrid").assertIsDisplayed() }.isSuccess &&
                            runCatching { onNodeWithTag("FeedGroupChipRow").assertIsDisplayed() }.isSuccess &&
                            runCatching {
                                onNodeWithText("Android Developers Backstage").assertIsDisplayed()
                            }.isSuccess
                }
                capture("phone-grid-light")

                val chipRowMatcher = hasAnyAncestor(hasTestTag("FeedGroupChipRow"))
                val gridMatcher = hasAnyAncestor(hasTestTag("FeedLazyGrid"))

                // Verify frameless editorial headers & multi-column gallery alignment.
                val favHeaderBounds = onNode(hasText("Favorites") and gridMatcher)
                    .fetchSemanticsNode().boundsInRoot
                val feed1Bounds = onNodeWithText("Android Developers Backstage")
                    .fetchSemanticsNode().boundsInRoot
                val feed2Bounds = onNodeWithText("The Vergecast")
                    .fetchSemanticsNode().boundsInRoot
                val feed3Bounds = onNodeWithText("故事FM")
                    .fetchSemanticsNode().boundsInRoot
                val techHeaderBounds = onNode(hasText("Tech") and gridMatcher)
                    .fetchSemanticsNode().boundsInRoot

                assertTrue(feed2Bounds.left > feed1Bounds.right, "Feed 2 should sit in column 2")
                assertTrue(feed3Bounds.left > feed2Bounds.right, "Feed 3 should sit in column 3")
                assertTrue(
                    abs(feed1Bounds.top - feed2Bounds.top) < 2f,
                    "Feeds in the same row should align vertically",
                )
                assertTrue(
                    techHeaderBounds.top > feed1Bounds.bottom,
                    "Second group header should appear below the first group's grid items",
                )
                assertTrue(
                    favHeaderBounds.top < feed1Bounds.top,
                    "First group header should appear above its grid items",
                )

                // Dark theme capture in All mode before clicking headers.
                runOnIdle { darkMode = true }
                waitForIdle()
                capture("phone-grid-dark")
                runOnIdle { darkMode = false }
                waitForIdle()

                // Filter to a collapsed group via top chip and verify its feed appears.
                onNode(hasText("Daily News") and chipRowMatcher).assertIsDisplayed().performClick()
                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithText("Morning Brief").assertIsDisplayed() }.isSuccess
                }

                // Filter to Favorites via top chip and capture clean filtered gallery.
                onNode(hasText("Favorites") and chipRowMatcher).assertIsDisplayed().performClick()
                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithText("The Vergecast").assertIsDisplayed() }.isSuccess &&
                            runCatching { onNodeWithText("Syntax FM").assertDoesNotExist() }.isSuccess
                }
                capture("phone-grid-filtered-light")

                // Click interactions in filtered grid mode.
                onNodeWithText("The Vergecast").performClick()
                assertEquals(listOf(listOf("https://example.com/feed-2")), clickedFeedUrls)

                onNode(hasText(allArticlesText) and gridMatcher).performClick()
                assertEquals(listOf("fav"), clickedGroupIds)

                // Return to All via All chip.
                onNode(hasText(allChipText) and chipRowMatcher).assertIsDisplayed().performClick()
                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithText("Syntax FM").assertIsDisplayed() }.isSuccess
                }

                // Switch back to list view via More menu.
                onNodeWithContentDescription(moreDesc).performClick()
                waitForIdle()
                onNodeWithText(switchToList).assertIsDisplayed().performClick()
                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithTag("FeedLazyColumn").assertIsDisplayed() }.isSuccess
                }
            }
        } finally {
            env.close()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun gridViewAdaptsCleanlyToNarrowDesktopSidebar() {
        val env = createTestEnv()
        try {
            runDesktopComposeUiTest(width = 340, height = 720) {
                setContent {
                    val navBackStack = newNavBackStack(
                        base = NavBackStack<NavKey>(FeedListRoute()),
                        parent = null,
                    )
                    CompositionLocalProvider(
                        LocalNavBackStack provides navBackStack,
                        LocalGlobalNavBackStack provides navBackStack,
                        FeedListItemTypePreference.local provides FeedListItemTypePreference.GRID,
                        FeedNumberBadgePreference.local provides FeedNumberBadgePreference.UNREAD_ALL,
                    ) {
                        MaterialExpressiveTheme(colorScheme = lightColorScheme()) {
                            Surface(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("feed-root"),
                            ) {
                                FeedList(
                                    listPaneSelectedFeedUrls = listOf("https://example.com/feed-1"),
                                    onShowArticleListByFeedUrls = {},
                                    onShowArticleListByGroupId = {},
                                    viewModel = env.viewModel,
                                )
                            }
                        }
                    }
                }

                waitUntil(timeoutMillis = 5_000) {
                    runCatching { onNodeWithTag("FeedLazyGrid").assertIsDisplayed() }.isSuccess &&
                            runCatching { onNodeWithTag("FeedGroupChipRow").assertIsDisplayed() }.isSuccess &&
                            runCatching { onNodeWithText("The Vergecast").assertIsDisplayed() }.isSuccess
                }

                val feed1Bounds = onNodeWithText("Android Developers Backstage")
                    .fetchSemanticsNode().boundsInRoot
                val feed2Bounds = onNodeWithText("The Vergecast")
                    .fetchSemanticsNode().boundsInRoot
                assertTrue(feed2Bounds.left > feed1Bounds.right, "Sidebar grid should show multiple columns")
                capture("sidebar-grid-light")
            }
        } finally {
            env.close()
        }
    }

    @OptIn(ExperimentalTestApi::class)
    private fun ComposeUiTest.capture(name: String) {
        val output = File("build/reports/feed-grid-view/$name.png")
        output.parentFile.mkdirs()
        output.writeBytes(
            Image.makeFromBitmap(onNodeWithTag("feed-root").captureToImage().asSkiaBitmap())
                .encodeToData()!!.bytes
        )
    }

    private class FakePreferencesDataStore(initial: Preferences) : DataStore<Preferences> {
        val state = MutableStateFlow(initial)
        override val data = state
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(state.value).also { state.value = it }
    }

    private data class TestEnv(
        val directory: File,
        val database: AppDatabase,
        val dataStore: DataStore<Preferences>,
        val store: ViewModelStore,
        val viewModel: FeedViewModel,
    ) {
        fun close() {
            runBlocking {
                dataStore.put(FeedListItemTypePreference.key, FeedListItemTypePreference.default)
                dataStore.put(HideMutedFeedPreference.key, HideMutedFeedPreference.default)
            }
            store.clear()
            stopKoin()
            database.close()
            directory.deleteRecursively()
        }
    }

    private fun createTestEnv(): TestEnv {
        val directory = Files.createTempDirectory("feed-grid-test").toFile()
        val database = AppDatabase.instance(
            Room.databaseBuilder<AppDatabase>(File(directory, "test.db").absolutePath)
                .setDriver(BundledSQLiteDriver())
        )
        val preferences = FakePreferencesDataStore(
            preferencesOf(HideMutedFeedPreference.key to false)
        )
        val store = ViewModelStore()
        startKoin { modules(module { single<DataStore<Preferences>> { preferences } }) }
        val activeDataStore = dataStore
        try {
            runBlocking {
                activeDataStore.put(FeedListItemTypePreference.key, FeedListItemTypePreference.LIST)
                activeDataStore.put(HideMutedFeedPreference.key, false)
                val collapsedGroup = GroupBean("news", "Daily News", false, 10.0)
                val favGroup = GroupBean("fav", "Favorites", true, 20.0)
                val techGroup = GroupBean("tech", "Tech", true, 30.0)
                database.groupDao().setGroup(collapsedGroup)
                database.groupDao().setGroup(favGroup)
                database.groupDao().setGroup(techGroup)

                val longDescription = "Android Developers Backstage, a podcast by and for Android developers. " +
                        "Hosted by developers from the Android engineering team, this show covers deep technical topics " +
                        "every single episode with long detailed explanations that easily span three or more lines."

                val feeds = listOf(
                    FeedBean(
                        url = "https://example.com/news-1",
                        title = "Morning Brief",
                        groupId = collapsedGroup.groupId,
                        orderPosition = 10.0,
                    ),
                    FeedBean(
                        url = "https://example.com/feed-1",
                        title = "Android Developers Backstage",
                        description = longDescription,
                        groupId = favGroup.groupId,
                        orderPosition = 10.0,
                    ),
                    FeedBean(
                        url = "https://example.com/feed-2",
                        title = "The Vergecast",
                        description = longDescription,
                        groupId = favGroup.groupId,
                        orderPosition = 20.0,
                    ),
                    FeedBean(
                        url = "https://example.com/feed-3",
                        title = "故事FM",
                        description = "用你的声音，讲述你的故事。一档真实故事播客节目，记录普通人的生活片段与时代记忆。",
                        groupId = favGroup.groupId,
                        mute = true,
                        orderPosition = 30.0,
                    ),
                    FeedBean(
                        url = "https://example.com/feed-4",
                        title = "声动早咖啡",
                        description = longDescription,
                        groupId = favGroup.groupId,
                        orderPosition = 40.0,
                    ),
                    FeedBean(
                        url = "https://example.com/feed-5",
                        title = "Hard Fork",
                        description = longDescription,
                        groupId = favGroup.groupId,
                        orderPosition = 50.0,
                    ),
                    FeedBean(
                        url = "https://example.com/tech-1",
                        title = "Syntax FM",
                        description = longDescription,
                        groupId = techGroup.groupId,
                        orderPosition = 10.0,
                    ),
                    FeedBean(
                        url = "https://example.com/tech-2",
                        title = "Accidental Tech Podcast",
                        description = longDescription,
                        groupId = techGroup.groupId,
                        orderPosition = 20.0,
                    ),
                    FeedBean(
                        url = "https://example.com/tech-3",
                        title = "Kernel Panic Weekly",
                        description = longDescription,
                        groupId = techGroup.groupId,
                        orderPosition = 30.0,
                    ),
                )
                feeds.forEach { database.feedDao().setFeed(it) }

                val articles = listOf(
                    ArticleBean(articleId = "a1", feedUrl = "https://example.com/feed-1", title = "Ep 1", isRead = false),
                    ArticleBean(articleId = "a2", feedUrl = "https://example.com/feed-1", title = "Ep 2", isRead = false),
                    ArticleBean(articleId = "a3", feedUrl = "https://example.com/feed-1", title = "Ep 3", isRead = true),
                    ArticleBean(articleId = "a4", feedUrl = "https://example.com/feed-2", title = "Ep 1", isRead = false),
                    ArticleBean(articleId = "a5", feedUrl = "https://example.com/feed-3", title = "Ep 1", isRead = true),
                    ArticleBean(articleId = "a6", feedUrl = "https://example.com/tech-1", title = "Ep 1", isRead = false),
                    ArticleBean(articleId = "a7", feedUrl = "https://example.com/tech-1", title = "Ep 2", isRead = false),
                    ArticleBean(articleId = "a8", feedUrl = "https://example.com/tech-1", title = "Ep 3", isRead = false),
                )
                articles.forEach { database.articleDao().innerUpsertArticle(it) }
            }

            val protection = DownloadArticleProtectionResolver(unused(), database.enclosureDao())
            val rssHelper = RssHelper { error("Unexpected network access") }
            val pagingConfig = PagingConfig(pageSize = 20)
            val sheetRepository = FeedSheetRepository(
                groupDao = database.groupDao(),
                feedDao = database.feedDao(),
                articleDao = database.articleDao(),
                rssHelper = rssHelper,
                pagingConfig = pagingConfig,
                downloadArticleProtectionResolver = protection,
            )
            val repository = FeedRepository(
                database = database,
                dataStore = activeDataStore,
                rssHelper = rssHelper,
                pagingConfig = pagingConfig,
                feedSheetRepository = sheetRepository,
                reorder = ReorderFeedRepository(database.feedDao(), pagingConfig),
                downloadArticleProtectionResolver = protection,
                articleRepo = unused(),
                refreshes = FeedRefreshCoordinator(allFeedUrls = database.feedDao()::getAllFeedUrl),
            )
            val viewModel = FeedViewModel(repository, unused()).also { store.put("feed", it) }
            return TestEnv(
                directory = directory,
                database = database,
                dataStore = activeDataStore,
                store = store,
                viewModel = viewModel,
            )
        } catch (t: Throwable) {
            store.clear()
            stopKoin()
            database.close()
            directory.deleteRecursively()
            throw t
        }
    }

    private inline fun <reified T> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected call: ${method.name}") } as T
}
