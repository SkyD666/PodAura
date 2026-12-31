package com.skyd.podaura.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.window.Dialog
import androidx.navigation3.runtime.NavKey
import com.skyd.podaura.api.model.repository.IArticleRepository
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.feeds.model.bean.FeedSearchContent
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.core.UnreadableContent
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import com.skyd.podaura.nano.ui.nanoContent
import com.skyd.podaura.ui.screen.article.ArticleRoute
import com.skyd.podaura.ui.screen.read.ReadRoute
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_download_missing_attachment
import com.skyd.nano.resources.nano_download_open
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.compose.resources.getString
import org.koin.core.context.stopKoin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class NanoPluginTest {
    private val article = record("articles", """{"kind":"RESULTS","articles":[{"article":{"articleId":"local-id","title":"Saved episode","sourceName":"","snippet":""},"reason":"Earlier result"}]}""")
    private val feed = record("feeds", """{"feeds":[{"feed":{"feedId":"F1","title":"Saved feed","description":"","muted":false},"reason":"Earlier result","feedUrl":"https://feed.test/"}],"hadCandidates":true,"resultsChanged":false}""")
    private val download = record(
        "downloads",
        """
        {"originTurnId":2,"issues":[{"title":"Episode format","kind":"MISSING_ATTACHMENT"}],"submissions":[{"id":"turn:2","messageId":2,"requestedCount":1,"state":"INTERRUPTED"}]}
        """.trimIndent(),
    )

    @Test
    fun removingAndRestoringOneRegistrationChangesCardsActionsAndHistoryTogether() {
        var saved = download
        val testDownloadPlugin = createDownloadPlugin { request, dismiss ->
            Dialog(onDismissRequest = dismiss) {
                BasicText(text = request.batchId, modifier = Modifier.clickable(onClick = dismiss))
            }
        }
        val installed = builtInNanoPlugins.map { if (it === downloadPlugin) testDownloadPlugin else it }
        for (plugins in listOf(installed, installed - testDownloadPlugin, installed.reversed())) {
            val app = initKoin { modules(nanoAppModule(plugins)) }
            try {
                app.koin.declare<IArticleRepository>(TestArticles)
                app.koin.declare<IFeedRepository>(TestFeeds)
                val enabled = testDownloadPlugin in plugins
                val ids = app.koin.getAll<AssistantHistoryCodec>().map { it.capabilityId }.toSet()
                assertEquals(plugins.map { it.id }.toSet(), ids)
                val codec = app.koin.get<ConversationRecordCodec>()
                val contents = listOf(article, feed, saved).map { checkNotNull(codec.content(it)) }
                if (!enabled) {
                    saved = checkNotNull(codec.content(assertIs<UnreadableContent>(contents.last())))
                    assertEquals(download, saved)
                }
                val uis = app.koin.getAll<AssistantCapabilityUi>()
                val scope = app.koin.createScope<NanoPluginTest>("plugin-test")
                val open = runBlocking { getString(Res.string.nano_download_open) }
                val missing = runBlocking {
                    getString(Res.string.nano_download_missing_attachment, "Episode format")
                }
                runDesktopComposeUiTest(width = 700, height = 850) {
                    val routes = mutableListOf<NavKey>()
                    val conversationId = Uuid.random()
                    setContent {
                        val onAction = plugins.bindNavigation(scope) { routes.add(it) }
                        LazyColumn {
                            contents.forEachIndexed { index, content ->
                                nanoContent(
                                    turnId = index.toLong(),
                                    content = content,
                                    showFallbackText = true,
                                    formatDate = { "" },
                                    onAction = { onAction(conversationId, it) },
                                    uis = uis,
                                )
                            }
                        }
                    }
                    onNodeWithText("Saved episode").performClick()
                    waitUntil { routes.contains(ReadRoute("local-id")) }
                    onNodeWithText("Saved feed").performClick()
                    waitUntil { routes.contains(ArticleRoute(feedUrls = listOf("https://feed.test/"))) }
                    if (enabled) {
                        onNodeWithText(missing).assertExists()
                        onNodeWithText(open).performClick()
                        val sheet = onNodeWithText("$conversationId:2")
                        sheet.performClick()
                        sheet.assertDoesNotExist()
                        assertEquals(2, routes.size)
                    } else {
                        onNodeWithText(open).assertDoesNotExist()
                        onNodeWithText("Saved downloads").assertExists()
                    }
                }
            } finally {
                stopKoin()
            }
        }
    }

    @Test
    fun runtimeOffersOnlyInstalledFeaturesAndChecksDirectLinksWithoutSearch() = runBlocking {
        val link = "https://media.test/file.mp3"
        for (plugins in listOf(builtInNanoPlugins, builtInNanoPlugins - downloadPlugin, listOf(downloadPlugin))) {
            val app = initKoin()
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            try {
                val enabled = downloadPlugin in plugins
                val downloads = TestDownloads()
                app.koin.declare<IDownloadQueueRepository>(downloads)
                app.koin.declare<IArticleRepository>(TestArticles)
                app.koin.declare<IFeedRepository>(TestFeeds)
                app.koin.loadModules(modules = listOf(nanoAppModule(plugins)), allowOverride = false)
                assertSame(downloads, app.koin.get<IDownloadQueueRepository>())
                val question = if (enabled) "Download $link" else "Find local articles and subscriptions. Download $link"
                val requests = mutableListOf<String>()
                val download = """{"directLinks":["$link"]}"""
                val replies = if (enabled) {
                    val load = JsonPrimitive("""{"ids":["downloads"]}""")
                    listOf(
                        completion(
                            message = """{"role":"assistant","tool_calls":[{"id":"load","type":"function","function":{"name":"load_capabilities","arguments":$load}}]}""",
                            finishReason = "tool_calls",
                        ),
                        completion(
                            message = """{"role":"assistant","tool_calls":[{"id":"submit","type":"function","function":{"name":"submit_download","arguments":${JsonPrimitive(download)}}}]}""",
                            finishReason = "tool_calls",
                        ),
                        textReply("Download handed off."),
                    )
                } else {
                    val searchCalls = listOf("search_articles", "search_feeds").mapIndexed { index, name ->
                        """{"id":"call-$index","type":"function","function":{"name":"$name","arguments":"{}"}}"""
                    }
                    val articleArgs = JsonPrimitive("""{"articles":[{"articleId":"local-id","reason":"Found"}]}""")
                    val feedArgs = JsonPrimitive("""{"feeds":[{"feedId":"feed-1","reason":"Found"}]}""")
                    val showCalls = listOf(
                        """{"id":"show-0","type":"function","function":{"name":"show_article_cards","arguments":$articleArgs}}""",
                        """{"id":"show-1","type":"function","function":{"name":"show_feed_cards","arguments":$feedArgs}}""",
                    )
                    listOf(
                        completion(message = """{"role":"assistant","tool_calls":[${searchCalls.joinToString(",")}]}""", finishReason = "tool_calls"),
                        completion(message = """{"role":"assistant","tool_calls":[${showCalls.joinToString(",")}]}""", finishReason = "tool_calls"),
                        textReply("Found local articles and feeds."),
                    )
                }
                server.createContext("/v1/chat/completions") { exchange ->
                    val request = exchange.requestBody.bufferedReader().use { it.readText() }
                    val index = requests.size
                    requests += request
                    val streaming = Json.parseToJsonElement(request).jsonObject["stream"]?.jsonPrimitive?.content == "true"
                    val raw = replies.getOrElse(index) { textReply("Unexpected extra request") }
                    val response = if (streaming) chatCompletionToSse(raw) else raw
                    val body = response.toByteArray()
                    exchange.responseHeaders.add("Content-Type", if (streaming) "text/event-stream" else "application/json")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                server.start()
                val events = app.koin.get<AssistantRuntime>().run(
                    request = AssistantTurnRequest(question),
                    connection = AssistantConnection(
                        baseUrl = "http://127.0.0.1:${server.address.port}/v1/",
                        modelId = "test",
                        apiKey = "synthetic",
                    ),
                ).toList()
                assertEquals(AssistantRunEvent.Completed, events.last(), "Plugins ${plugins.map { it.id }}, ${requests.size} provider requests")
                assertEquals(link.takeIf { enabled }, downloads.checkedLink)
                assertEquals(enabled, "downloads - " in requests.first())
                assertEquals(playlistPlugin in plugins, "playlists - " in requests.first())
                fun toolNames(request: String) = Json.parseToJsonElement(request).jsonObject["tools"]?.jsonArray.orEmpty().map {
                    it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
                }.toSet()
                val tools = toolNames(requests.first())
                assertEquals(articleSearchPlugin in plugins, "search_articles" in tools)
                assertEquals(feedSearchPlugin in plugins, "search_feeds" in tools)
                assertEquals(enabled || playlistPlugin in plugins, "load_capabilities" in tools)
                assertFalse("submit_download" in tools || "list_feed_episodes" in tools || "read_playlists" in tools)
                assertFalse("listedAttachments" in requests.first() || "sourcePlaylistId" in requests.first())
                if (enabled) {
                    val loaded = toolNames(requests[1])
                    assertTrue(loaded.containsAll(tools))
                    assertTrue(
                        "submit_download" in loaded &&
                                "list_download_attachments" in loaded &&
                                "list_feed_episodes" in loaded
                    )
                    assertTrue("Capability downloads:" in requests[1] && "subscriptions" in requests[1])
                    assertFalse("read_playlists" in loaded || "Capability playlists:" in requests[1])
                } else {
                    val toolResults = Json.parseToJsonElement(requests[1]).jsonObject.getValue("messages").jsonArray
                        .map { it.jsonObject }.filter { it["role"]?.jsonPrimitive?.content == "tool" }
                    assertTrue(toolResults.any { "Local title" in it.toString() })
                    assertTrue(toolResults.any { "Saved feed" in it.toString() })
                    val reply = assertIs<AssistantReplyContent>(events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content)
                    val articleCard = reply.parts.filterIsInstance<ArticleSearchContent>().single()
                    val feedCard = reply.parts.filterIsInstance<FeedSearchContent>().single()
                    assertEquals("Local title", articleCard.answer?.articles?.single()?.article?.title)
                    assertEquals("https://feed.test/", feedCard.feeds.single().feedUrl)
                }
            } finally {
                server.stop(0)
                stopKoin()
            }
        }
    }

    private fun textReply(text: String) =
        completion(message = """{"role":"assistant","content":${JsonPrimitive(text)}}""", finishReason = "stop")

    private fun completion(message: String, finishReason: String) =
        """{"id":"local","object":"chat.completion","created":0,"model":"test","choices":[{"index":0,"finish_reason":"$finishReason","message":$message}]}"""

    private fun chatCompletionToSse(raw: String): String {
        val obj = Json.parseToJsonElement(raw).jsonObject
        val choice = obj.getValue("choices").jsonArray.first().jsonObject
        val message = choice.getValue("message").jsonObject
        val finishReason = choice.getValue("finish_reason").jsonPrimitive.content
        val chunks = mutableListOf<String>()
        message["content"]?.jsonPrimitive?.content?.let { content ->
            chunks += """{"id":"local","object":"chat.completion.chunk","created":0,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","content":${JsonPrimitive(content)}}}]}"""
        }
        message["tool_calls"]?.jsonArray?.takeIf { it.isNotEmpty() }?.let { calls ->
            val indexed = JsonArray(calls.mapIndexed { idx, item ->
                JsonObject(item.jsonObject + ("index" to JsonPrimitive(idx)))
            })
            chunks += """{"id":"local","object":"chat.completion.chunk","created":0,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","tool_calls":$indexed}}]}"""
        }
        chunks += """{"id":"local","object":"chat.completion.chunk","created":0,"model":"test","choices":[{"index":0,"delta":{},"finish_reason":"$finishReason"}]}"""
        chunks += "[DONE]"
        return chunks.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" }
    }

    private fun record(id: String, payload: String) = Json.encodeToString(
        CapabilityRecord(capabilityId = id, version = 1, payload = payload, fallback = "Saved $id")
    )
}
