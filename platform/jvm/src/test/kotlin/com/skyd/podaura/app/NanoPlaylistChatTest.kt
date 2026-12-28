package com.skyd.podaura.app

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.skyd.fundation.credential.CredentialStore
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_next_page
import com.skyd.nano.resources.nano_playlist_view
import com.skyd.nano.resources.nano_previous_page
import com.skyd.nano.resources.nano_retry
import com.skyd.podaura.api.model.bean.download.DownloadArticle
import com.skyd.podaura.api.model.bean.download.DownloadAttachment
import com.skyd.podaura.api.model.bean.download.DownloadReceipt
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.api.model.bean.download.AttachmentMediaKind
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistChanges
import com.skyd.podaura.api.model.bean.playlist.PlaylistContents
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.nano.core.AssistantConnection
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.di.assistantPlatformModule
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import com.skyd.podaura.nano.model.db.ConversationRecordCodec
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.CONVERSATION_ATTACHMENT_TABLE_NAME
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.ATTACHMENT_ID_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONTENT_COLUMN
import com.skyd.podaura.nano.model.db.entity.ConversationAttachmentRecord.Companion.CONVERSATION_ID_COLUMN
import com.skyd.podaura.nano.model.repository.conversation.AssistantConversationRepository
import com.skyd.podaura.nano.model.repository.conversation.ConversationStore
import com.skyd.podaura.nano.model.repository.conversation.RoomConversationStore
import com.skyd.podaura.nano.settings.AssistantSettingsRepository
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import com.skyd.podaura.nano.ui.nanoContent
import com.skyd.podaura.nano.ui.screen.chat.NanoCardHost
import com.skyd.podaura.nano.ui.screen.chat.NanoEvent
import com.skyd.podaura.nano.ui.screen.chat.NanoIntent
import com.skyd.podaura.nano.ui.screen.chat.NanoViewModel
import com.skyd.podaura.ui.screen.playlist.medialist.PlaylistMediaListRoute
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.compose.resources.getString
import org.koin.core.KoinApplication
import org.koin.core.context.stopKoin

/** The normal conversation, model transport, plugin, card and library, with two isolated Room databases. */
@OptIn(ExperimentalTestApi::class)
class NanoPlaylistChatTest {
    private val dir = Files.createTempDirectory("playlist-chat").toFile()
    private val db = AppDatabase.instance(Room.databaseBuilder<AppDatabase>(dir.resolve("library.db").path).setDriver(BundledSQLiteDriver()))
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val replies = ConcurrentLinkedQueue<String>()
    private val actionReplies = ConcurrentLinkedQueue<String>()
    private val actionReports = ConcurrentLinkedQueue<JsonObject>()
    private val queryReports = ConcurrentLinkedQueue<JsonObject>()
    private val answerTools = AtomicReference<((List<JsonObject>) -> String)?>(null)
    private fun answerTool(block: (JsonObject) -> String) = answerTools.set { block(it.last()) }
    private val toolScriptError = AtomicReference<Throwable?>(null)
    private fun reply(text: String) = """{"role":"assistant","content":${JsonPrimitive(text)}}"""
    private lateinit var app: KoinApplication
    private val plays = ConcurrentLinkedQueue<String>()
    private val startFeedback = AtomicReference<suspend (String) -> PlaylistPlayResult?>({ PlaylistPlayResult.STARTED })
    private val feedbackCollected = AtomicReference<(() -> Unit)?>(null)
    private val codec by lazy { app.koin.get<ConversationRecordCodec>() }
    private val store by lazy { RoomConversationStore(codec = codec, path = { dir.resolve("chat.db").path }) }
    private val rejectWrites = AtomicReference<(List<AssistantSessionTurn>) -> Boolean>({ false })
    private val failSummaries = AtomicBoolean(false)
    private val beforeSummaries = AtomicReference<(suspend () -> Unit)?>(null)
    private val playlistRepository by lazy { app.koin.get<IPlaylistRepository>() }
    private val failAfterCreate = AtomicBoolean(false)
    private val failPlaylistRead = AtomicBoolean(false)
    private val beforeCreate = AtomicReference<suspend (String) -> Unit>({})
    private val historyPages = ConcurrentLinkedQueue<String>()
    private val historyReads = ConcurrentLinkedQueue<Long>()
    private val failLibrary = AtomicBoolean(false)
    private val libraryReads = AtomicInteger()
    private val contentReads = AtomicInteger()
    private val attachmentReads = AtomicInteger()
    private val failAttachmentRead = AtomicBoolean()
    private val submissions = ConcurrentLinkedQueue<List<DownloadTarget>>()
    private val edits = AtomicInteger()
    private val feed = "https://feed.test/rss"
    private val metadata = AssistantSessionState(title = "Fixture", lastTurnId = 1, lastStatus = AssistantTurnStatus.COMPLETED)
    private val queueRead = AtomicReference<(suspend () -> PlaylistContents?)?>(null)
    private val editableQueueSource = AtomicReference<String?>(null)
    private val beforeReply = AtomicReference<suspend (JsonObject) -> String?>({ null })
    private val readQueue = """{"role":"assistant","tool_calls":[{"id":"q","type":"function","function":{"name":"read_playlists","arguments":"{\"queue\":true}"}}]}"""
    private val chat by lazy { app.koin.get<AssistantConversationRepository>() }
    private val uis get() = app.koin.getAll<AssistantCapabilityUi>()

    private suspend fun open(vararg plugins: NanoPlugin, observeRequest: (JsonObject) -> Unit = {}) {
        app = initKoin { modules(nanoAppModule(listOf(articleSearchPlugin, playlistPlugin) + plugins)) }
        server.createContext("/v1/chat/completions") { exchange ->
            val request = Json.parseToJsonElement(exchange.requestBody.bufferedReader().use { it.readText() }).jsonObject
            observeRequest(request)
            val messages = request.getValue("messages").jsonArray
            val last = messages.last().jsonObject["content"] as? JsonPrimitive
            val report = last?.content?.takeIf { it.startsWith("{") }
                ?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                ?.takeIf { it["receipts"] is JsonArray }
            if (report != null) actionReports.add(report)
            val message = if (report == null || replies.isNotEmpty()) {
                if (request["tools"]?.jsonArray.isNullOrEmpty() || last?.content?.let {
                        it.startsWith("The previous reply was invalid") || it.startsWith("Invalid display reference")
                    } == true) {
                    val script = actionReplies.poll()
                    if (script == "HTTP 503") {
                        exchange.sendResponseHeaders(503, -1)
                        exchange.close()
                        return@createContext
                    }
                    script?.let { reply(Json.parseToJsonElement(it).jsonObject.getValue("text").jsonPrimitive.content) }
                        ?: replies.poll() ?: run {
                            val fact = messages.asReversed()
                                .filter { it.jsonObject["role"] == JsonPrimitive("tool") }
                                .firstNotNullOfOrNull { item ->
                                    runCatching { toolData(item.jsonObject)["facts"]?.jsonArray?.lastOrNull()?.jsonObject }.getOrNull()
                                }
                            val outcome = fact?.let { (it["playback"] ?: it["outcome"])?.jsonPrimitive?.content }
                            reply(outcome?.let { "模型回执 · $it" } ?: "查询完成")
                        }
                } else {
                    val toolResults = messages.takeLastWhile { it.jsonObject["role"] == JsonPrimitive("tool") }
                    val scripted = if (toolResults.isEmpty()) null else {
                        try {
                            answerTools.get()?.invoke(toolResults.map { it.jsonObject })
                        } catch (error: Exception) {
                            toolScriptError.compareAndSet(null, error)
                            reply("Done")
                        }
                    }
                    scripted ?: if (toolResults.lastOrNull()?.jsonObject?.get("tool_call_id") in
                        setOf(JsonPrimitive("fixture-edit"), JsonPrimitive("fixture-choice"))
                    ) {
                        val receipt = toolData(toolResults.last().jsonObject)
                        val script = actionReplies.poll()
                        if (script == "HTTP 503") {
                            script
                        } else if (script?.startsWith("""{"option":""") == true) {
                            val number = Json.parseToJsonElement(script).jsonObject.getValue("option")
                            tools(call(
                                id = "fixture-choice", name = "edit_playlist",
                                arguments = """{"operation":"CHOOSE","reference":${receipt.getValue("reference")},"option":$number}""",
                            ))
                        } else {
                            val fact = receipt["facts"]?.jsonArray?.lastOrNull()?.jsonObject
                            val outcome = (fact?.get("playback") ?: fact?.get("outcome"))?.jsonPrimitive?.content
                            val text = script?.let { Json.parseToJsonElement(it).jsonObject.getValue("text").jsonPrimitive.content }
                                ?: outcome?.let { "模型回执 · $it" }.orEmpty()
                            val reference = receipt["reference"]
                            if (reference == null) reply(text) else {
                                reply("""{"kind":"RESULTS","text":${JsonPrimitive(text)},"outputs":{"playlists":{"reference":$reference}}}""")
                            }
                        }
                    } else {
                        replies.poll() ?: reply("Unexpected planning call")
                    }
                }
            } else {
                val script = actionReplies.poll()
                if (script == "HTTP 503") {
                    exchange.sendResponseHeaders(503, -1)
                    exchange.close()
                    return@createContext
                }
                val fact = report.getValue("receipts").jsonArray.last().jsonObject["facts"]?.jsonArray?.lastOrNull()?.jsonObject
                val outcome = (fact?.get("playback") ?: fact?.get("outcome"))?.jsonPrimitive?.content
                reply(script?.let { Json.parseToJsonElement(it).jsonObject.getValue("text").jsonPrimitive.content } ?: outcome?.let { "模型回执 · $it" } ?: "查询完成")
            }
            if (message == "HTTP 503") {
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
                return@createContext
            }
            val reason = if ("tool_calls" in message) "tool_calls" else "stop"
            val streaming = request["stream"]?.jsonPrimitive?.content == "true"
            val payload = if (streaming) {
                val msg = Json.parseToJsonElement(message).jsonObject
                val chunks = mutableListOf<String>()
                val content = msg["content"]?.jsonPrimitive?.content
                if (content != null) {
                    chunks += """{"id":"test","object":"chat.completion.chunk","created":0,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","content":${JsonPrimitive(content)}}}]}"""
                }
                val calls = msg["tool_calls"]?.jsonArray
                if (calls != null && calls.isNotEmpty()) {
                    val indexed = JsonArray(calls.mapIndexed { idx, item ->
                        JsonObject(item.jsonObject + ("index" to JsonPrimitive(idx)))
                    })
                    chunks += """{"id":"test","object":"chat.completion.chunk","created":0,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","tool_calls":$indexed}}]}"""
                }
                chunks += """{"id":"test","object":"chat.completion.chunk","created":0,"model":"test","choices":[{"index":0,"delta":{},"finish_reason":"$reason"}]}"""
                chunks += "[DONE]"
                chunks.joinToString(separator = "\n\n", postfix = "\n\n") { "data: $it" }
            } else {
                """{"id":"test","object":"chat.completion","created":0,"model":"test","choices":[{"index":0,"finish_reason":"$reason","message":$message}]}"""
            }
            val body = payload.toByteArray()
            exchange.responseHeaders.add("Content-Type", if (streaming) "text/event-stream" else "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        app.koin.declare(db)
        app.koin.declare<DataStore<Preferences>>(object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences) =
                transform(data.value).also { data.value = it }
        })
        app.koin.declare<CredentialStore>(object : CredentialStore {
            override suspend fun put(id: String, secret: String) = Unit
            override suspend fun get(id: String) = "synthetic"
            override suspend fun delete(id: String) = Unit
        })
        app.koin.declare<ConversationStore>(object : ConversationStore by store {
            override suspend fun recentCapabilityTurns(id: Uuid, capabilityId: String, beforeTurnId: Long, limit: Int): List<AssistantSessionTurn> {
                historyPages += capabilityId
                return store.recentCapabilityTurns(id = id, capabilityId = capabilityId, beforeTurnId = beforeTurnId, limit = limit)
            }

            override suspend fun turn(id: Uuid, turnId: Long): AssistantSessionTurn? {
                historyReads += turnId
                return store.turn(id = id, turnId = turnId)
            }

            override suspend fun attachment(conversationId: Uuid, id: String): String? {
                attachmentReads.incrementAndGet()
                check(!failAttachmentRead.getAndSet(false)) { "Injected attachment read failure" }
                return store.attachment(conversationId, id)
            }

            override suspend fun summaries(offset: Int, limit: Int) =
                store.summaries(offset = offset, limit = limit).also {
                    beforeSummaries.getAndSet(null)?.invoke()
                    check(!failSummaries.get())
                }

            override suspend fun commit(metadata: AssistantSessionState?, turn: AssistantSessionTurn?, workspace: ConversationWorkspace?) {
                check(!rejectWrites.get()(listOfNotNull(turn))) { "Injected receipt write failure" }
                store.commit(metadata = metadata, turn = turn, workspace = workspace)
            }

            override suspend fun commitTurns(id: Uuid, turns: List<AssistantSessionTurn>, metadata: AssistantSessionState?) {
                check(!rejectWrites.get()(turns)) { "Injected receipt write failure" }
                store.commitTurns(id = id, turns = turns, metadata = metadata)
            }
        })
        app.koin.declare<IPlaylistRepository>(object : IPlaylistRepository by playlistRepository {
            override suspend fun create(
                id: String,
                name: String,
                episodes: List<EpisodeMediaSelection>,
                ifNameAbsent: Boolean,
                entries: List<PlaylistEntry>,
            ): PlaylistEditResult {
                beforeCreate.get()(id)
                return playlistRepository.create(
                    id = id,
                    name = name,
                    episodes = episodes,
                    ifNameAbsent = ifNameAbsent,
                    entries = entries,
                ).also { check(!failAfterCreate.getAndSet(false)) { "Lost the committed create result" } }
            }

            override suspend fun playlist(id: String): Playlist? {
                check(!failPlaylistRead.getAndSet(false)) { "Temporary playlist read error" }
                return playlistRepository.playlist(id)
            }

            override suspend fun playlists(): List<Playlist> {
                libraryReads.incrementAndGet()
                check(!failLibrary.getAndSet(false)) { "Injected library read failure" }
                return playlistRepository.playlists()
            }

            override suspend fun contents(id: String): PlaylistContents? {
                contentReads.incrementAndGet()
                return playlistRepository.contents(id)
            }

            override suspend fun edit(id: String, edit: PlaylistEdit, editOptions: PlaylistEditOptions) =
                playlistRepository.edit(id = id, edit = edit, editOptions = editOptions).also { edits.incrementAndGet() }

            override suspend fun rename(id: String, expectedName: String, newName: String): Boolean {
                edits.incrementAndGet()
                return playlistRepository.rename(id = id, expectedName = expectedName, newName = newName)
            }
        })
        if (downloadPlugin in plugins) installDownloads()
        db.feedDao().setFeed(FeedBean(url = feed))
        val ids = listOf("three", "missing", "one")
        for (id in ids) {
            db.articleDao().innerUpsertArticle(ArticleBean(articleId = id, feedUrl = feed, title = id))
            if (id != "missing") {
                db.enclosureDao().innerUpdateEnclosure(EnclosureBean(
                    articleId = id, url = "https://media.test/$id.mp3", length = 123, type = "audio/mpeg",
                ))
                db.enclosureDao().innerUpdateEnclosure(EnclosureBean(
                    articleId = id, url = "https://media.test/$id.mp4", length = 321, type = "video/mp4",
                ))
            }
        }
        val recommended = ids.joinToString { """{"article":{"articleId":"$it","title":"$it","sourceName":"","snippet":""},"reason":"Test"}""" }
        val record = CapabilityRecord(
            capabilityId = "articles", version = 1, payload = """{"kind":"RESULTS","articles":[$recommended]}""", fallback = "Episodes",
        )
        store.open()
        store.commit(
            metadata = metadata,
            turn = AssistantSessionTurn(id = 1, question = "Recommend three episodes", content = codec.content(Json.encodeToString(record)), status = AssistantTurnStatus.COMPLETED),
            workspace = ConversationWorkspace(selectedId = metadata.id),
        )
        val realPlayer = app.koin.get<IPlayerController>()
        app.koin.declare<IPlayerController>(object : IPlayerController by realPlayer {
            override suspend fun currentQueue(): PlaylistContents? {
                queueRead.get()?.let { return it() }
                return realPlayer.currentQueue()
            }

            override suspend fun editQueue(queue: QueueIdentity, edit: PlaylistEdit, editOptions: PlaylistEditOptions): PlaylistEditResult {
                val source = editableQueueSource.get()
                if (source == null || queue.id != source) return realPlayer.editQueue(queue, edit, editOptions)
                if (editOptions.expectedShuffleEnabled != null && currentQueue()?.shuffled != editOptions.expectedShuffleEnabled) {
                    return PlaylistEditResult.Changed
                }
                edits.incrementAndGet()
                if (currentQueue()?.playlist == null) {
                    check(edit is PlaylistEdit.Sort)
                    return PlaylistEditResult.Applied(PlaylistChanges())
                }
                return playlistRepository.edit(
                    id = source,
                    edit = edit,
                    editOptions = editOptions.copy(expectedShuffleEnabled = null),
                )
            }

            override fun play(playlistId: String, url: String) = flow {
                assertTrue(playlistRepository.contents(playlistId)!!.media.any { it.url == url })
                plays.add(url)
                emit(PlaylistPlayResult.REQUESTED)
                startFeedback.get()(playlistId)?.let { result ->
                    try {
                        emit(result)
                    } finally {
                        feedbackCollected.get()?.invoke()
                    }
                }
            }
        })
        val realModel = app.koin.get<AssistantRuntime>()
        // Release the production singleton before overriding it, so the shared Koin
        // module can create a fresh runtime for the next application in this JVM.
        app.koin.unloadModules(listOf(assistantPlatformModule))
        val local = AssistantConnection(baseUrl = "http://127.0.0.1:${server.address.port}/v1/", modelId = "test", apiKey = "synthetic")
        app.koin.declare<AssistantRuntime>(object : AssistantRuntime by realModel {
            override fun run(request: AssistantTurnRequest, connection: AssistantConnection) = realModel.run(request, local)
            override fun continueFromReceipt(
                request: AssistantTurnRequest,
                receipt: JsonObject,
                compactReceipt: JsonObject?,
                connection: AssistantConnection,
            ): Flow<AssistantRunEvent> = flow {
                val answer = beforeReply.get()(receipt)
                if (answer != null) {
                    emit(AssistantRunEvent.ReplyDelta(answer))
                    emit(AssistantRunEvent.Completed)
                } else {
                    emitAll(realModel.continueFromReceipt(
                        request = request,
                        receipt = receipt,
                        compactReceipt = compactReceipt,
                        connection = local,
                    ))
                }
            }
        })
        app.koin.get<AssistantSettingsRepository>().save(baseUrl = "https://test.invalid", modelId = "test", apiKey = "synthetic")
        chat.state.first { it.storage == ConversationStorageState.READY }
    }

    private fun installDownloads() {
        app.koin.declare<IDownloadQueueRepository>(object : IDownloadQueueRepository by TestDownloads() {
            override suspend fun articlesByIds(articleIds: List<String>) =
                db.articleDao().getArticleWithEnclosureListByIds(articleIds).map { row ->
                    DownloadArticle(
                        articleId = row.article.articleId, title = row.article.title.orEmpty(), feedUrl = row.article.feedUrl,
                        attachments = row.enclosures.map { file ->
                            DownloadAttachment(
                                url = file.url, type = file.type, length = file.length,
                                mediaKind = if (file.type?.startsWith("audio/") == true) AttachmentMediaKind.Audio else AttachmentMediaKind.Video,
                            )
                        },
                    )
                }

            override suspend fun submit(
                batchId: String,
                submissionId: String,
                targets: List<DownloadTarget>,
            ): DownloadReceipt {
                submissions.add(targets)
                return DownloadReceipt(
                    batchId = batchId, submissionId = submissionId, queued = targets.associate { it.key to it.url },
                    existing = emptyMap(), failed = emptySet(), matchedCount = targets.size,
                    remainingCount = 0, limitExceeded = false,
                )
            }
        })
    }

    @AfterTest
    fun close() {
        runBlocking { chat.close().join() }
        stopKoin()
        server.stop(0)
        db.close()
        dir.deleteRecursively()
    }

    private fun records(parts: List<AssistantContent>): List<CapabilityRecord> {
        return parts.map { Json.decodeFromString(checkNotNull(codec.content(it))) }
    }

    private fun visibleRecords(turn: AssistantSessionTurn?): List<CapabilityRecord> {
        val value = turn?.content ?: return emptyList()
        return records((value as? AssistantReplyContent)?.parts ?: listOf(value))
    }

    private fun savedRecords(turn: AssistantSessionTurn?): List<CapabilityRecord> =
        records((turn?.content as? AssistantReplyContent)?.savedResults.orEmpty())

    private fun savedPlaylistReceipt(turn: AssistantSessionTurn): JsonObject {
        val record = (visibleRecords(turn) + savedRecords(turn)).last { it.capabilityId == "playlists" }
        return Json.parseToJsonElement(record.payload).jsonObject
    }

    private fun playlistFacts(turn: AssistantSessionTurn?): List<JsonObject> =
        (savedRecords(turn) + visibleRecords(turn)).distinct().filter { it.capabilityId == "playlists" }
            .flatMap { record -> Json.parseToJsonElement(record.payload).jsonObject["facts"]?.jsonArray.orEmpty() }
            .map { it.jsonObject }

    private fun payload(turn: AssistantSessionTurn?): JsonObject? {
        val cards = visibleRecords(turn).filter { it.capabilityId == "playlists" }
            .map { Json.parseToJsonElement(it.payload).jsonObject }
        val last = cards.lastOrNull() ?: return null
        val fields = last.toMutableMap()
        if (cards.size > 1) fields["facts"] = JsonArray(cards.flatMap { it["facts"]?.jsonArray.orEmpty() })
        if (turn != null && turn.reply.isNotEmpty() && "text" !in last && cards.any { it["usesTurnReply"] == JsonPrimitive(true) }) {
            fields["text"] = JsonPrimitive(turn.reply)
        }
        return JsonObject(fields)
    }

    private suspend fun retryReply(turn: AssistantSessionTurn): AssistantSessionTurn {
        val session = chat.state.value.selected
        assertTrue(chat.submit(id = session.id, editorId = session.editorId, revision = session.draftRevision, retryTurnId = turn.id))
        return withTimeout(10_000) {
            chat.state.first { state ->
                if (session.id in state.runningIds) return@first false
                val current = state.selected.turns.single { it.id == turn.id }
                val card = savedPlaylistReceipt(current)
                (current.reply.isNotEmpty() || card["text"] != null) && "replyError" !in card
            }.selected.turns.single { it.id == turn.id }
        }
    }
    private suspend fun send(
        question: String,
        selection: String?,
        vararg actionOutput: String,
        expectedStatus: AssistantTurnStatus = AssistantTurnStatus.COMPLETED,
        kind: String = "RESULTS",
        capabilityId: String = "playlists",
    ): AssistantSessionTurn {
        actionReplies.addAll(actionOutput.toList())
        val session = chat.state.value.selected
        val id = session.lastTurnId + 1
        if (selection != null) {
            val operation = Json.parseToJsonElement(selection).jsonObject["operation"]?.jsonPrimitive?.content
            if (capabilityId == "playlists" && operation != null) {
                replies.add("""{"role":"assistant","tool_calls":[{"id":"fixture-edit","type":"function","function":{"name":"edit_playlist","arguments":${JsonPrimitive(selection)}}}]}""")
            } else {
                replies.add(reply("""{"kind":"$kind","text":"","outputs":{"$capabilityId":$selection}}"""))
            }
        }
        chat.updateDraft(id = session.id, text = question, editorId = "test", revision = session.draftRevision + 1)
        assertTrue(chat.submit(id = session.id, editorId = "test", revision = session.draftRevision + 1), question)
        val done = withTimeout(10_000) {
            chat.state.first { state ->
                val turn = state.selected.turns.lastOrNull()
                turn?.id == id && session.id !in state.runningIds && turn.status != AssistantTurnStatus.RUNNING &&
                        payload(turn)?.get("phase")?.jsonPrimitive?.content !in setOf("APPLYING", "SAVED", "OPENING")
            }.selected.turns.last()
        }
        toolScriptError.getAndSet(null)?.let { throw AssertionError("Mock planning response failed", it) }
        assertEquals(expectedStatus, done.status, "$question · ${done.error}")
        return done
    }
    private suspend fun showPlaylists(question: String, lookup: String, kind: String = "RESULTS"): AssistantSessionTurn {
        replies.add(tools(call(id = "display", name = "read_playlists", arguments = lookup)))
        answerTool { message ->
            val data = toolData(message)
            queryReports.add(data)
            reply("""{"kind":"$kind","text":"查询完成","outputs":{"playlists":{"reference":${data.getValue("reference")}}}}""")
        }
        return try {
            send(question = question, selection = null)
        } finally {
            answerTools.set(null)
        }
    }

    private suspend fun retryUntilRejected(turn: AssistantSessionTurn, error: AssistantError = AssistantError.NETWORK) = coroutineScope {
        val session = chat.state.value.selected
        val rejected = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(10_000) { chat.notices.first { it is AssistantConversationRepository.Notice.Rejected } }
        }
        assertTrue(chat.submit(id = session.id, editorId = session.editorId, revision = session.draftRevision, retryTurnId = turn.id))
        assertEquals(AssistantConversationRepository.Notice.Rejected(session.id, error), rejected.await())
        withTimeout(10_000) { chat.state.first { session.id !in it.runningIds } }
    }

    private fun call(id: String, name: String, arguments: String) =
        """{"id":"$id","type":"function","function":{"name":"$name","arguments":${JsonPrimitive(arguments)}}}"""
    private fun tools(vararg calls: String) =
        """{"role":"assistant","tool_calls":[${calls.joinToString(",")}]}"""
    private fun read(id: String, playlistId: String) =
        tools(call(id = id, name = "read_playlists", arguments = """{"playlistId":"$playlistId"}"""))
    private fun toolData(message: JsonObject) = decodeToolData(message.getValue("content"))
    private fun decodeToolData(content: JsonElement): JsonObject {
        val value = Json.parseToJsonElement(content.jsonPrimitive.content)
        return if (value is JsonPrimitive) Json.parseToJsonElement(value.content).jsonObject else value.jsonObject
    }
    @Test
    fun downloadHistoryPagesReadOnlyWhatTheModelRequestsWithPlaylistsInstalled() = runBlocking<Unit> {
        open(downloadPlugin)
        val history = (2L..121L).map { id ->
            val record = CapabilityRecord(
                capabilityId = "downloads",
                version = 1,
                payload = """{"choices":[{"id":"choice-$id","title":"Episode $id","options":[{"id":"audio","title":"Audio","targets":[{"type":"DirectLink","url":"https://media.test/playlists/$id.mp3"}]}]}]}""",
                fallback = "",
            )
            AssistantSessionTurn(
                id = id,
                question = "Download $id",
                status = AssistantTurnStatus.COMPLETED,
                content = codec.content(Json.encodeToString(record)),
            )
        }
        store.commitTurns(id = metadata.id, turns = history, metadata = metadata.copy(lastTurnId = history.last().id))
        chat.loadWindow(id = metadata.id, anchor = null)
        historyPages.clear()
        historyReads.clear()
        replies.add(reply("Episode title"))
        send(question = "What is the title?", selection = null)
        assertTrue(historyPages.isEmpty())
        assertTrue(historyReads.none { it < 82 })
        fun readHistory(callId: String, arguments: String) = tools(call(id = callId, name = "read_download_history", arguments = arguments))
        replies.add(readHistory("first-page", "{}"))
        answerTool { message ->
            val result = toolData(message)
            when (message["tool_call_id"]?.jsonPrimitive?.content) {
                "first-page" -> {
                    check(result.getValue("pendingTurnIds").jsonArray.size == 20)
                    check(historyPages.isEmpty())
                    readHistory("one-turn", """{"turnId":2}""")
                }
                "one-turn" -> {
                    check(result["userMessage"] == JsonPrimitive("Download 2"))
                    check(historyReads.count { it == 2L } == 1)
                    check(historyPages.isEmpty())
                    readHistory("next-page", """{"offset":20}""")
                }
                else -> {
                    check(result.getValue("pendingTurnIds").jsonArray.size == 20)
                    check(historyPages.toList() == listOf("downloads"))
                    reply("Found the choices.")
                }
            }
        }
        try {
            send(question = "Look up earlier download choices.", selection = null)
        } finally {
            answerTools.set(null)
        }
    }

    @Test
    fun retryingACompletedCreateKeepsTheOriginalPlaylist() = runBlocking {
        open()
        val name = "Retryable playlist"
        val create = tools(call(
            id = "create-once",
            name = "edit_playlist",
            arguments = """{"operation":"CREATE","newName":"$name"}""",
        ))
        replies.add(create)
        replies.add("HTTP 503")
        val failed = send(
            question = "Create a playlist",
            selection = null,
            expectedStatus = AssistantTurnStatus.FAILED,
        )
        val original = playlistRepository.playlists().single { it.name == name }
        val retriedArguments = """{"operation":"CREATE","newName":"$name","actionId":"original-action"}"""
        replies.add(tools(call(id = "create-once", name = "edit_playlist", arguments = retriedArguments)))
        replies.add(tools(call(id = "fresh-provider-id", name = "edit_playlist", arguments = retriedArguments)))
        replies.add(reply("Created."))
        assertEquals(AssistantTurnStatus.COMPLETED, retryReply(failed).status)
        assertEquals(listOf(original.id), playlistRepository.playlists().filter { it.name == name }.map { it.id })

        replies.add(create)
        replies.add(create.replace("create-once", "second-copy"))
        replies.add(reply("Created both."))
        send(question = "Create two more playlists with the same name", selection = null)
        assertEquals(3, playlistRepository.playlists().filter { it.name == name }.map { it.id }.distinct().size)
    }

    @Test
    fun aRepeatedProviderCallCanAcquireOneModelActionId() = runBlocking {
        open()
        val name = "Separate copies"
        fun create(providerId: String, actionId: String? = null): String {
            val arguments = buildJsonObject {
                put("operation", "CREATE")
                put("newName", name)
                if (actionId != null) put("actionId", actionId)
            }
            return tools(call(id = providerId, name = "edit_playlist", arguments = arguments.toString()))
        }
        val calls = listOf(create("p"), create("p", "a"), create("q", "a"), create("p", ""), create("p", "b"), create("r", "b"))
        val reports = mutableListOf<JsonObject>()
        replies.add(calls.first())
        answerTool { message ->
            reports += message
            calls.getOrNull(reports.size) ?: reply("Created both.")
        }
        try {
            send(question = "Create two separate copies named $name", selection = null)
        } finally {
            answerTools.set(null)
        }
        assertEquals(calls.size, reports.size)
        val first = toolData(reports.first()).getValue("target").jsonObject.getValue("id")
        for (report in reports.slice(1..2).map(::toolData)) {
            assertEquals(JsonPrimitive(true), report["replayed"])
            assertEquals(first, report.getValue("target").jsonObject.getValue("id"))
        }
        assertTrue("INVALID_EDIT" in reports[3].getValue("content").jsonPrimitive.content)
        assertTrue("CONFLICTING_CALL_ID" in reports[4].getValue("content").jsonPrimitive.content)
        val second = toolData(reports.last()).getValue("target").jsonObject.getValue("id")
        assertTrue(first != second)
        assertEquals(2, playlistRepository.playlists().count { it.name == name })
    }

    @Test
    fun replayingTwoIdenticalCreatesReturnsTheirOwnReceiptsWithoutPlayingAgain() = runBlocking {
        open()
        val arguments = """{"operation":"CREATE","newName":"Twins","articleIds":["three"],"format":"AUDIO","play":true}"""
        fun create(id: String) = tools(call(id = id, name = "edit_playlist", arguments = arguments))
        replies.add(create("first"))
        replies.add(create("second"))
        replies.add("HTTP 503")
        val failed = send(
            question = "Create two identical playlists and play each",
            selection = null,
            expectedStatus = AssistantTurnStatus.FAILED,
        )
        val ids = savedPlaylistReceipt(failed).getValue("actions").jsonArray.map { it.jsonObject.getValue("targetId") }
        assertEquals(2, ids.distinct().size)
        val replayed = mutableListOf<JsonElement>()
        replies.add(create("first"))
        answerTool { message ->
            val data = toolData(message)
            check(data["replayed"] == JsonPrimitive(true))
            val facts = data.getValue("facts").jsonArray.map { it.jsonObject }
            check(facts.map { it["operation"] } == listOf(JsonPrimitive("CREATE"), JsonPrimitive("PLAY")))
            val id = facts.first().getValue("targetId")
            check(data.getValue("target").jsonObject["id"] == id)
            replayed += id
            when (replayed.size) {
                1 -> create("alias-of-second")
                2 -> "HTTP 503"
                else -> reply("Both playlists were created and played.")
            }
        }
        try {
            retryUntilRejected(failed)
            replies.add(create("alias-of-second"))
            assertEquals(AssistantTurnStatus.COMPLETED, retryReply(failed).status)
        } finally {
            answerTools.set(null)
        }
        toolScriptError.getAndSet(null)?.let { throw AssertionError("Unexpected replay receipt", it) }
        assertEquals(listOf(ids.first(), ids.last(), ids.last()), replayed)
        assertEquals(2, playlistRepository.playlists().count { it.name == "Twins" })
        assertEquals(2, plays.size)
    }

    @Test
    fun anImmediateRetryCannotRepeatACommittedCreateAfterAnError() = runBlocking {
        open()
        for (canRead in listOf(true, false)) {
            beforeCreate.set {}
            val name = "Lost receipt $canRead"
            val args = """{"operation":"CREATE","newName":"$name"}"""
            fun edit(callId: String, arguments: String) = tools(call(id = callId, name = "edit_playlist", arguments = arguments))
            val attempts = mutableListOf<String>()
            var firstTarget: JsonElement? = null
            val changed = """{"operation":"CREATE","newName":"$name","ifNameAbsent":true}"""
            replies.add(tools(call(
                id = "prefix",
                name = "edit_playlist",
                arguments = """{"operation":"CREATE","newName":"Other $canRead","articleIds":["three"],"format":"AUDIO","play":true}""",
            )))
            answerTool { message ->
                when (message["tool_call_id"]) {
                    JsonPrimitive("prefix") -> {
                        firstTarget = toolData(message).getValue("target").jsonObject.getValue("id")
                        failAfterCreate.set(true)
                        failPlaylistRead.set(!canRead)
                        beforeCreate.set { attempts += it }
                        edit("original", args)
                    }
                    JsonPrimitive("original") -> if (canRead) {
                        edit("intervening", """{"operation":"RENAME","id":$firstTarget,"newName":"Intervening rename"}""")
                    } else {
                        edit("retry", changed)
                    }
                    JsonPrimitive("intervening") -> {
                        val fact = toolData(message).getValue("facts").jsonArray.single().jsonObject
                        check(fact["operation"] == JsonPrimitive("RENAME") && fact["targetId"] == firstTarget)
                        edit("retry", changed)
                    }
                    JsonPrimitive("rename") -> {
                        val fact = toolData(message).getValue("facts").jsonArray.single().jsonObject
                        check(fact["operation"] == JsonPrimitive("RENAME") && fact["targetId"] == firstTarget)
                        reply(if (canRead) "Created." else "The creation outcome is unknown. Would you like another?")
                    }
                    else -> {
                        val fact = toolData(message).getValue("facts").jsonArray.single().jsonObject
                        check(fact["targetId"] == JsonPrimitive(attempts.single()))
                        check(fact["outcome"] == JsonPrimitive(if (canRead) "APPLIED" else "EDIT_OUTCOME_UNKNOWN"))
                        if (!canRead && message["tool_call_id"] == JsonPrimitive("retry")) {
                            edit("changed", args)
                        } else {
                            failPlaylistRead.set(false)
                            edit("rename", """{"operation":"RENAME","id":$firstTarget,"newName":"Renamed $canRead"}""")
                        }
                    }
                }
            }
            try {
                send(question = "Create Other and $name, then rename Other.", selection = null)
            } finally {
                answerTools.set(null)
            }
            toolScriptError.getAndSet(null)?.let { throw AssertionError("Unexpected edit receipt", it) }
            assertEquals(playlistRepository.playlists().single { it.name == name }.id, attempts.single())
        }
    }

    @Test
    fun aCopyAndSeparatePlayCanReplayWithFreshDisplayReferences() = runBlocking {
        open()
        val source = "stable-source"
        playlistRepository.create(id = source, name = "Source", episodes = emptyList())
        db.playlistItemDao().appendPlaylistMedia(playlistId = source, url = "https://media.test/three.mp3", articleId = "three", createTime = 1)
        val references = mutableListOf<JsonElement>()
        var attempt = 0
        fun edit(id: String, arguments: String) = tools(call(id = id, name = "edit_playlist", arguments = arguments))
        fun copy(id: String, ref: JsonElement) =
            edit(id, """{"operation":"CREATE","newName":"Verified copy","sourceRows":[{"reference":$ref,"position":1}]}""")
        answerTool { message ->
            val data = toolData(message)
            when (message["tool_call_id"]?.jsonPrimitive?.content) {
                "source" -> {
                    val reference = data.getValue("reference")
                    references += reference
                    copy(if (attempt == 0) "copy" else "fresh-copy", reference)
                }
                "copy", "fresh-copy" -> {
                    if (attempt > 0) check(data["replayed"] == JsonPrimitive(true))
                    val reference = data.getValue("reference")
                    edit(if (attempt == 0) "play" else "fresh-play", """{"operation":"PLAY","reference":$reference}""")
                }
                else -> {
                    if (attempt > 0) check(data["replayed"] == JsonPrimitive(true))
                    if (attempt == 2) reply("Copied and played.") else "HTTP 503"
                }
            }
        }
        try {
            replies.add(read(id = "source", playlistId = source))
            val failed = send(question = "Copy the first source row, then play the copy.", selection = null, expectedStatus = AssistantTurnStatus.FAILED)
            attempt = 1
            replies.add(read(id = "source", playlistId = source))
            retryUntilRejected(failed)
            attempt = 2
            replies.add(copy("fresh-copy", references.last()))
            assertEquals(AssistantTurnStatus.COMPLETED, retryReply(failed).status)
        } finally {
            answerTools.set(null)
        }
        toolScriptError.getAndSet(null)?.let { throw AssertionError("Unexpected copy or playback receipt", it) }
        assertEquals(2, references.distinct().size)
        assertEquals(1, playlistRepository.playlists().count { it.name == "Verified copy" })
        assertEquals(1, plays.size)
    }

    @Test
    fun ambiguousPlaybackReturnsBothCandidateIdsOnFirstCallAndRetry() = runBlocking {
        open()
        val ids = setOf("first-match", "second-match")
        for (id in ids) {
            playlistRepository.create(id = id, name = "Matches", episodes = emptyList())
        }
        val play = tools(call(id = "play", name = "edit_playlist", arguments = """{"operation":"PLAY","name":"Matches"}"""))
        var calls = 0
        answerTool { message ->
            val data = toolData(message)
            check(data.getValue("playlists").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet() == ids)
            check(data.getValue("total") == JsonPrimitive(2))
            calls++
            if (calls == 1) "HTTP 503" else reply("There are two matching playlists. Which one would you like?")
        }
        try {
            replies.add(play)
            val failed = send(question = "Play Matches.", selection = null, expectedStatus = AssistantTurnStatus.FAILED)
            replies.add(play)
            assertEquals(AssistantTurnStatus.COMPLETED, retryReply(failed).status)
        } finally {
            answerTools.set(null)
        }
        toolScriptError.getAndSet(null)?.let { throw AssertionError("Missing matching playlists", it) }
        assertEquals(2, calls)
        assertTrue(plays.isEmpty())
    }

    @Test
    fun retryReconcilesBothSidesOfTheCreateCheckpoint() = runBlocking {
        open()
        for (boundary in listOf("before", "after", "deleted")) {
            val committed = boundary != "before"
            val exists = boundary == "after"
            val turnId = chat.state.value.selected.lastTurnId + 1
            val name = "Crash boundary $boundary"
            val arguments = """{"operation":"CREATE","newName":"$name"}"""
            val attempts = ConcurrentLinkedQueue<String>()
            val marker = AtomicReference<AssistantContent>()
            beforeCreate.set { id ->
                attempts += id
                val turn = checkNotNull(store.turn(id = metadata.id, turnId = turnId))
                marker.set(checkNotNull(turn.content))
                val card = savedPlaylistReceipt(turn)
                assertEquals(JsonPrimitive("APPLYING"), card["phase"])
                assertEquals(JsonPrimitive(id), card.getValue("actions").jsonArray.single().jsonObject["targetId"])
                check(committed) { "Interrupted before the domain write" }
            }
            failAfterCreate.set(boundary == "after")
            replies.add(tools(call(id = "original", name = "edit_playlist", arguments = arguments)))
            replies.add("HTTP 503")
            val failed = send(question = "Create $name", selection = null, expectedStatus = AssistantTurnStatus.FAILED)
            val id = attempts.single()
            assertEquals(committed, playlistRepository.playlist(id) != null)
            if (boundary == "deleted") {
                assertTrue(playlistRepository.delete(id = id, expectedName = name, expectedUrls = emptySet()))
            }
            if (!exists) {
                // Reopen the state before the receipt was saved. The "after" case already failed there.
                store.commitTurns(id = metadata.id, turns = listOf(failed.copy(content = checkNotNull(marker.get()))))
            }
            chat.loadWindow(id = metadata.id, anchor = turnId)
            val restored = checkNotNull(store.turn(id = metadata.id, turnId = turnId))
            val fact = savedPlaylistReceipt(restored).getValue("facts").jsonArray.single().jsonObject
            assertEquals(JsonPrimitive(if (exists) "APPLIED" else "EDIT_OUTCOME_UNKNOWN"), fact["outcome"])
            assertEquals(JsonPrimitive(true), fact["detailsUnavailable"])
            beforeCreate.set { attempts += it }
            replies.add(tools(call(
                id = "new-provider-id",
                name = "edit_playlist",
                arguments = """{"operation":"CREATE","newName":"$name","ifNameAbsent":true}""",
            )))
            answerTool { message ->
                val retry = toolData(message).getValue("facts").jsonArray.single().jsonObject
                check(retry["targetId"] == JsonPrimitive(id))
                check(retry["outcome"] == JsonPrimitive(if (exists) "APPLIED" else "EDIT_OUTCOME_UNKNOWN"))
                reply(if (exists) "Created." else "The outcome is unknown. Would you like to create it again?")
            }
            val retried = try { retryReply(restored) } finally { answerTools.set(null) }
            toolScriptError.getAndSet(null)?.let { throw AssertionError("Unexpected recovery outcome", it) }
            assertEquals(AssistantTurnStatus.COMPLETED, retried.status)
            assertEquals(listOf(id), attempts.toList())
            assertEquals(exists, playlistRepository.playlist(id) != null)
            if (!exists) {
                assertTrue("unknown" in retried.reply)
                replies.add(tools(call(id = "user-approved", name = "edit_playlist", arguments = arguments)))
                replies.add(reply("Created."))
                send(question = "Yes, create it again.", selection = null)
                assertTrue(playlistRepository.playlists().single { it.name == name }.id != id)
            }
        }
    }

    @Test
    fun twoNewCreatesAfterAnEmptyReplyBothTakeEffect() = runBlocking {
        open()
        val name = "Twins after an empty reply"
        val arguments = """{"operation":"CREATE","newName":"$name"}"""
        replies.add(reply(""))
        replies.add(tools(
            call(id = "first", name = "edit_playlist", arguments = arguments),
            call(id = "second", name = "edit_playlist", arguments = arguments),
        ))
        replies.add(reply("Created both."))
        send(question = "Create two playlists named $name", selection = null)
        assertEquals(2, playlistRepository.playlists().count { it.name == name })
    }

    @Test
    fun replayingTheSameProviderCallAfterRepairLeavesRoomForANewCopy() = runBlocking {
        open()
        val name = "Repair followed by a new copy"
        val arguments = """{"operation":"CREATE","newName":"$name"}"""
        fun create(id: String) = tools(call(id = id, name = "edit_playlist", arguments = arguments))
        val reports = mutableListOf<JsonObject>()
        replies.add(create("original"))
        replies.add(create("original"))
        answerTool { message ->
            reports += toolData(message)
            when (reports.size) {
                1 -> reply("")
                2 -> create("additional")
                else -> reply("Both copies were created.")
            }
        }
        try {
            send(question = "Create two copies named $name", selection = null)
        } finally {
            answerTools.set(null)
        }
        assertEquals(listOf(null, JsonPrimitive(true), null), reports.map { it["replayed"] })
        val targets = reports.map { it.getValue("target").jsonObject.getValue("id") }
        assertEquals(targets[0], targets[1])
        assertTrue(targets[0] != targets[2])
        assertEquals(2, playlistRepository.playlists().count { it.name == name })
    }

    @Test
    fun repairingAReplyCanReplayACreateOrCreateAnExplicitSecondCopy() = runBlocking {
        open()
        for (secondCopy in listOf(false, true)) {
            val name = "Repair $secondCopy"
            fun create(callId: String, separate: Boolean = false): String {
                val args = buildJsonObject {
                    put("operation", "CREATE")
                    put("newName", name)
                    if (separate) put("actionId", "second-copy")
                }
                return tools(call(id = callId, name = "edit_playlist", arguments = args.toString()))
            }
            replies.add(create("initial"))
            replies.add(create("reissued"))
            answerTool { message ->
                when (message.getValue("tool_call_id").jsonPrimitive.content) {
                    "initial" -> reply("")
                    "reissued" -> {
                        check(toolData(message)["replayed"] == JsonPrimitive(true))
                        if (secondCopy) create(callId = "additional", separate = true) else reply("已建好一份。")
                    }
                    else -> reply("已建好两份。")
                }
            }
            val count = if (secondCopy) 2 else 1
            send(question = "创建 $count 份名为 $name 的播放列表。", selection = null)
            assertEquals(count, playlistRepository.playlists().count { it.name == name })
        }
    }

    @Test
    fun fieldLookupsCanFollowAndShareCallsWithPlaylistTools() = runBlocking {
        open()
        replies.add(tools(call(id = "library", name = "read_playlists", arguments = "{}")))
        answerTools.set { results ->
            if (results.singleOrNull()?.get("tool_call_id") == JsonPrimitive("library")) {
                tools(
                    call(id = "title", name = "lookup_article_field", arguments = """{"articleId":"three","articleField":"TITLE"}"""),
                    call(id = "save", name = "edit_playlist", arguments = """{"operation":"CREATE","newName":"Field test","articleIds":["three"],"format":"AUDIO"}"""),
                )
            } else {
                val title = toolData(results.first()).getValue("value").jsonPrimitive.content
                check(toolData(results.last()).getValue("facts").jsonArray.isNotEmpty())
                reply("已把 $title 加入 Field test。")
            }
        }
        val turn = send(question = "告诉我 three 的标题，并把它放进新列表 Field test", selection = null)
        val playlist = playlistRepository.playlists().single { it.name == "Field test" }
        assertEquals(listOf("three"), playlistRepository.contents(playlist.id)?.media?.map { it.articleId })
        assertEquals("已把 three 加入 Field test。", turn.reply)
    }

    @Test
    fun playlistEditsAndDownloadsCanDependOnEachOthersReceipts() = runBlocking {
        open(downloadPlugin)
        val audio = """{"articleIds":["three"],"attachmentFormat":"audio"}"""
        val download = call(id = "download", name = "submit_download", arguments = audio)
        val create = call(
            id = "save", name = "edit_playlist",
            arguments = """{"operation":"CREATE","newName":"Mixed","articleIds":["three"],"format":"AUDIO"}""",
        )
        for (downloadFirst in listOf(false, true)) {
            val before = submissions.size
            val first = if (downloadFirst) download else create
            val next = if (downloadFirst) create else download
            replies.add(tools(call(
                id = "load",
                name = "load_capabilities",
                arguments = """{"ids":["downloads","playlists"]}""",
            )))
            var step = 0
            answerTool { message ->
                val data = toolData(message)
                if (message["tool_call_id"] == JsonPrimitive("load")) {
                    check(data.keys == setOf("downloads", "playlists"))
                    return@answerTool tools(first)
                }
                if (message["tool_call_id"] == JsonPrimitive("download")) {
                    check(data.getValue("receipt").jsonObject["added"] == JsonPrimitive(1)) { data.toString() }
                } else {
                    check(data.getValue("facts").jsonArray.isNotEmpty())
                }
                when (step++) {
                    0 -> tools(next)
                    1 -> tools(next)
                    else -> reply(if (downloadFirst) "" else "已保存并加入下载队列。")
                }
            }
            if (downloadFirst) actionReplies.add("HTTP 503")
            val original = send(
                question = "保存 three 的音频并下载，以前一步成功为条件。",
                selection = null,
                expectedStatus = if (downloadFirst) AssistantTurnStatus.FAILED else AssistantTurnStatus.COMPLETED,
            )
            val done = if (downloadFirst) {
                beforeReply.set { data ->
                    val receipts = data.getValue("receipts").jsonArray.map { it.jsonObject }
                    check(receipts.any { "receipt" in it } && receipts.any { "facts" in it })
                    "已保存并加入下载队列。"
                }
                retryReply(original)
            } else original
            assertEquals("已保存并加入下载队列。", done.reply)
            assertEquals(listOf("downloads", "playlists"), savedRecords(store.turn(metadata.id, done.id)).map { it.capabilityId }.sorted())
            assertEquals(before + 1, submissions.size)
            assertEquals("https://media.test/three.mp3", submissions.last().single().url)
        }
        assertEquals(2, playlistRepository.playlists().count { it.name == "Mixed" })
    }

    @Test
    fun confirmationCanFollowAnIndependentEditAndBeConsumedOnlyOnce() = runBlocking {
        open()
        playlistRepository.create(id = "a", name = "A", episodes = emptyList())
        playlistRepository.create(id = "b", name = "B", episodes = emptyList())
        replies.add(tools(
            call(id = "delete", name = "edit_playlist", arguments = """{"operation":"DELETE","id":"a"}"""),
            call(id = "rename", name = "edit_playlist", arguments = """{"operation":"RENAME","id":"b","newName":"B1"}"""),
        ))
        answerTools.set { reply("B 已改名。确认删除 A 吗？") }
        val pending = send(question = "删除 A，同时把 B 改名为 B1。", selection = null)
        assertNotNull(playlistRepository.playlist("a"))
        assertEquals("B1", playlistRepository.playlist("b")?.name)
        val cards = savedRecords(store.turn(metadata.id, pending.id))
        assertEquals(2, cards.size)
        val reference = "turn-${pending.id}-1"
        val choose = call(id = "confirm", name = "edit_playlist", arguments = """{"operation":"CHOOSE","reference":"$reference","option":1}""")
        replies.add(tools(choose))
        answerTool { message ->
            if (message["tool_call_id"] == JsonPrimitive("confirm")) {
                check(toolData(message).getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("APPLIED"))
                tools(call(id = "rename-again", name = "edit_playlist", arguments = """{"operation":"RENAME","id":"b","newName":"B2"}"""))
            } else reply("已删除 A，B1 已改名为 B2。")
        }
        send(question = "确认删除，再把 B1 改为 B2。", selection = null)
        assertNull(playlistRepository.playlist("a"))
        assertEquals("B2", playlistRepository.playlist("b")?.name)
        assertTrue(savedRecords(store.turn(metadata.id, pending.id)).none { "confirmation" in Json.parseToJsonElement(it.payload).jsonObject })

        replies.add(tools(choose))
        answerTool { message ->
            check("CHOICE_UNAVAILABLE" in message.getValue("content").toString())
            reply("先前的操作已处理。")
        }
        assertEquals("先前的操作已处理。", send(question = "再确认一次。", selection = null).reply)
    }

    @Test
    fun aFailedReadCanBeRetriedAndAnsweredDirectly() = runBlocking {
        open()
        playlistRepository.create(id = "retry", name = "Retry", episodes = emptyList())
        failLibrary.set(true)
        replies.add(tools(call(id = "library", name = "read_playlists", arguments = "{}")))
        answerTool { message ->
            if (message["tool_call_id"] == JsonPrimitive("library")) {
                check("READ_FAILED" in message.getValue("content").toString())
                read(id = "by-id", playlistId = "retry")
            } else {
                reply("列表名是 ${toolData(message).getValue("target").jsonObject.getValue("name").jsonPrimitive.content}。")
            }
        }
        assertEquals("列表名是 Retry。", send(question = "查一下 retry 的列表名。", selection = null).reply)
        assertEquals(1, libraryReads.get())
    }

    @Test
    fun downloadChoicesCanBeCombinedWithinOrAcrossTurns() = runBlocking {
        open(downloadPlugin)
        for (sameTurn in listOf(true, false)) {
            val choiceIds = mutableListOf<String>()
            val readsBefore = submissions.size
            val requests = listOf("one", "three").map { article ->
                call(id = article, name = "submit_download", arguments = """{"articleIds":["$article"]}""")
            }
            fun choose() = tools(call(
                id = "chosen", name = "submit_download",
                arguments = """{"choices":[${choiceIds.joinToString { """{"choiceId":"$it","optionIds":["1"]}""" }}]}""",
            ))
            replies.add(tools(*requests.toTypedArray()))
            answerTools.set { messages ->
                if (messages.first()["tool_call_id"] != JsonPrimitive("chosen")) {
                    choiceIds += messages.map { toolData(it).getValue("pending").jsonObject.getValue("entries").jsonArray.first().jsonObject.getValue("choiceId").jsonPrimitive.content }
                    if (sameTurn) choose() else reply("请选择附件。")
                } else {
                    val items = toolData(messages.single()).getValue("receipt").jsonObject.getValue("items").jsonArray
                    check(items.map { it.jsonObject["articleId"] }.toSet() == setOf(JsonPrimitive("three"), JsonPrimitive("one")))
                    reply("已下载所选附件。")
                }
            }
            val offered = send(question = "下载 one 和 three，各自选第一项。", selection = null)
            if (!sameTurn) {
                replies.add(choose())
                send(question = "两个都选第一项。", selection = null)
            }
            assertEquals(readsBefore + 1, submissions.size)
            assertEquals(2, submissions.last().size)
            assertEquals(1, savedRecords(store.turn(metadata.id, offered.id)).count { it.capabilityId == "downloads" })
        }
    }

    @Test
    fun aConfirmedPlaylistActionCanPresentTheOriginalDownloadReceipt() = runBlocking {
        open(downloadPlugin)
        playlistRepository.create(id = "a", name = "A", episodes = emptyList())
        val download = """{"articleIds":["one"],"attachmentFormat":"audio"}"""
        replies.add(tools(
            call(id = "download", name = "submit_download", arguments = download),
            call(id = "delete", name = "edit_playlist", arguments = """{"operation":"DELETE","id":"a"}"""),
        ))
        answerTools.set { reply("已提交下载，确认删除 A 吗？") }
        val turn = send(question = "下载 one 音频，删除 A，再告诉我下载结果。", selection = null)
        answerTool {
            reply("""{"kind":"RESULTS","text":"下载已提交。","outputs":{"downloads":{}}}""")
        }
        send(
            question = "确认删除 A，再告诉我下载结果。",
            selection = """{"operation":"CHOOSE","reference":"turn-${turn.id}","option":1}""",
        )
        assertNull(playlistRepository.playlist("a"))
        assertEquals(1, submissions.size)
        assertEquals(1, savedRecords(store.turn(metadata.id, turn.id)).count { it.capabilityId == "downloads" })
    }

    @Test
    fun finalDownloadPresentationDoesNotSubmitReorderedTargetsAgain() = runBlocking {
        open(downloadPlugin)
        val args = """{"articleIds":["three","one"],"attachmentFormat":"audio"}"""
        replies.add(tools(call(id = "download", name = "submit_download", arguments = args)))
        answerTool {
            reply("""{"kind":"RESULTS","text":"","outputs":{"downloads":{"articleIds":["one","three"],"attachmentFormat":"audio"}}}""")
        }
        replies.add(reply("""{"kind":"RESULTS","text":"下载已提交。","outputs":{"downloads":{}}}"""))
        val done = send(question = "下载 three 和 one 的音频。", selection = null)
        assertEquals(1, submissions.size)
        assertEquals(2, submissions.single().size)
        assertEquals(1, visibleRecords(store.turn(metadata.id, done.id)).count { it.capabilityId == "downloads" })
    }

    @Test
    fun nameEditsCheckCurrentMatchesAndInvalidDisplayReferencesCanBeCorrected() = runBlocking {
        open()
        playlistRepository.create(id = "a", name = "A", episodes = emptyList())
        replies.add(tools(call(id = "library", name = "read_playlists", arguments = "{}")))
        answerTool { message ->
            if (message["tool_call_id"] == JsonPrimitive("library")) {
                runBlocking { playlistRepository.create(id = "b", name = "A", episodes = emptyList()) }
                tools(call(id = "rename", name = "edit_playlist", arguments = """{"operation":"RENAME","name":"A","newName":"B"}"""))
            } else {
                check(toolData(message).getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("MULTIPLE_MATCHES"))
                reply("""{"kind":"RESULTS","text":"见下表。","outputs":{"playlists":{"reference":"unknown"}}}""")
            }
        }
        actionReplies.add("""{"text":"有两个同名列表，请选择。"}""")
        val turn = send(question = "把 A 改为 B。", selection = null)
        assertEquals("有两个同名列表，请选择。", turn.reply)
        assertEquals(2, playlistRepository.playlists().count { it.name == "A" })
        assertEquals(0, edits.get())
    }

    @Test
    fun aSavedEditAndSelectedSnapshotCanFinishWithoutText() = runBlocking {
        open()
        replies.add(tools(call(id = "create", name = "edit_playlist", arguments = """{"operation":"CREATE","newName":"Once"}""")))
        answerTool { message ->
            if (message["tool_call_id"] == JsonPrimitive("create")) {
                tools(call(id = "read", name = "read_playlists", arguments = """{"name":"Once"}"""))
            } else {
                val reference = toolData(message).getValue("reference")
                reply("""{"kind":"RESULTS","text":"","outputs":{"playlists":{"reference":$reference}}}""")
            }
        }
        val turn = send(question = "新建并显示 Once。", selection = null)
        assertTrue(turn.reply.isEmpty())
        assertTrue(visibleRecords(turn).any { it.capabilityId == "playlists" })
        assertEquals(1, playlistRepository.playlists().count { it.name == "Once" })
    }

    @Test
    fun retryingDownloadNarrationUsesTheCommittedReceipt() = runBlocking {
        open(downloadPlugin)
        replies.add(tools(call(id = "download", name = "submit_download", arguments = """{"articleIds":["one"],"attachmentFormat":"audio"}""")))
        answerTool { "HTTP 503" }
        val failed = send(question = "下载 one。", selection = null, expectedStatus = AssistantTurnStatus.FAILED)
        beforeReply.set { data ->
            val saved = data.getValue("receipts").jsonArray.single().jsonObject
            val item = saved.getValue("receipt").jsonObject.getValue("items").jsonArray.single().jsonObject
            check(item["articleId"] == JsonPrimitive("one") && item["state"] == JsonPrimitive("queued"))
            "已加入下载队列。"
        }
        val session = chat.state.value.selected
        assertTrue(chat.submit(id = session.id, editorId = session.editorId, revision = session.draftRevision, retryTurnId = failed.id))
        withTimeout(5_000) {
            chat.state.first { it.selected.turns.last().reply == "已加入下载队列。" && it.selected.lastStatus == AssistantTurnStatus.COMPLETED }
        }
        assertEquals(1, submissions.size)
    }

    @Test
    fun copiesOnlyTheReferencedFilesIncludingLocalMedia() = runBlocking {
        open()
        val id = "copy-source"
        playlistRepository.create(id = id, name = "Source", episodes = emptyList())
        val urls = listOf("https://media.test/three.mp3", "https://media.test/alternate.mp3", "/local/file.mp3")
        db.enclosureDao().innerUpdateEnclosure(EnclosureBean(articleId = "three", url = urls[1], type = "audio/mpeg", length = 90))
        for ((index, url) in urls.withIndex()) {
            db.playlistItemDao().appendPlaylistMedia(
                playlistId = id, url = url, articleId = "three".takeIf { index < 2 }, createTime = 1,
            )
        }
        replies.add(read(id = "source", playlistId = id))
        answerTool { message ->
            if (message["tool_call_id"] != JsonPrimitive("source")) return@answerTool reply("已复制。")
            val source = toolData(message)
            val rows = source.getValue("media").jsonArray.map { it.jsonObject }
                .filter { it["file"]?.jsonPrimitive?.content in setOf("alternate.mp3", "file.mp3") }
                .map { """{"reference":${source.getValue("reference")},"position":${it.getValue("position")}}""" }
            tools(call(
                id = "copy", name = "edit_playlist",
                arguments = """{"operation":"CREATE","newName":"Copy","sourceRows":[${rows.joinToString()}]}""",
            ))
        }
        val done = send(question = "把 alternate.mp3 和本地 file.mp3 复制到新列表。", selection = null)
        assertEquals("已复制。", done.reply)
        val facts = savedPlaylistReceipt(done).getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive(1), facts["episodes"])
        assertEquals(JsonPrimitive(2), facts["added"])
        val copy = playlistRepository.playlists().single { it.name == "Copy" }
        assertEquals(urls.drop(1).toSet(), playlistRepository.contents(copy.id)!!.media.map { it.url }.toSet())
    }

    @Test
    fun copiesADownloadFromAHistoricalCardAfterSwitchingQueues() = runBlocking {
        open()
        val file = "/downloads/three.mp3"
        queueRead.set {
            PlaylistContents(
                playlist = null,
                media = listOf(PlaylistEntry(
                    url = file, title = "Three", articleId = "three", addedAt = 1, finished = null,
                    enclosureUrl = "https://media.test/three.mp3",
                )),
                queue = QueueIdentity(id = "downloads"),
            )
        }
        val shown = showPlaylists("Show the download queue", """{"queue":true}""")
        queueRead.set { null }
        answerTool { reply("Copied.") }
        send(
            question = "Copy the first item of that card to a new playlist",
            selection = """{"operation":"CREATE","newName":"Historical copy","sourceRows":[{"reference":"turn-${shown.id}","position":1}]}""",
        )
        val list = playlistRepository.playlists().single { it.name == "Historical copy" }
        assertEquals(listOf(file), playlistRepository.contents(list.id)!!.media.map { it.url })
    }

    @Test
    fun copiesTheSameDownloadedFileFromTheQueueAndFromASavedPlaylistByUrl() = runBlocking {
        open()
        val file = "/downloads/three.mp3"
        val row = PlaylistEntry(url = file, title = "Three", articleId = "three", addedAt = 1, finished = null)
        queueRead.set {
            PlaylistContents(playlist = null, media = listOf(row), queue = QueueIdentity(id = "downloads"))
        }
        answerTool { reply("完成。") }
        send(
            question = "把队列里的下载文件复制到 A",
            selection = """{"operation":"CREATE","newName":"A","sourceQueue":true,"urls":["$file"]}""",
        )
        val first = playlistRepository.playlists().single { it.name == "A" }
        queueRead.set { null }
        playlistRepository.create(id = "B", name = "B", episodes = emptyList())
        send(
            question = "把 A 里的同一文件复制到 B",
            selection = """{"operation":"ADD","id":"B","sourcePlaylistId":"${first.id}","urls":["$file"]}""",
        )
        for (id in listOf(first.id, "B")) {
            val copy = checkNotNull(playlistRepository.contents(id)).media.single()
            assertEquals(file, copy.url)
            assertEquals(row.articleId, copy.articleId)
        }

        answerTool { message ->
            check("URL_NOT_IN_SOURCE" in message.getValue("content").toString())
            reply("A 中没有第二个文件。")
        }
        val missing = send(
            question = "将 A 中的两个文件复制到 C",
            selection = """{"operation":"CREATE","newName":"C","sourcePlaylistId":"${first.id}","urls":["$file","/other/three.mp3"]}""",
        )
        assertEquals("A 中没有第二个文件。", missing.reply)
        assertFalse(playlistRepository.playlists().any { it.name == "C" })
    }

    @Test
    fun confirmationAndHistoryHideAnotherPrivateFeedWithTheSameAddressPrefix() = runBlocking<Unit> {
        val requests = ConcurrentLinkedQueue<JsonObject>()
        open(feedSearchPlugin, feedManagementPlugin) { requests.add(it) }
        val nickname = "My show $feed?token=secret-feed-key&amp;lang=zh"
        db.feedDao().updateFeed(assertNotNull(db.feedDao().getFeed(feed)).copy(nickname = nickname))
        replies.add(tools(call(id = "preview", name = "preview_feed_removal", arguments = """{"action":"DELETE_FEED","url":"$feed"}""")))
        answerTool { message ->
            val data = toolData(message)
            check(data["outcome"] == JsonPrimitive("CONFIRMATION_REQUIRED"))
            check(data.getValue("targetName").jsonPrimitive.content.startsWith("My show"))
            reply("Delete My show and its episodes?")
        }
        send(question = "Unsubscribe from My show.", selection = null)
        replies.add(tools(call(id = "history", name = "load_capabilities", arguments = """{"ids":["feed_management"]}""")))
        answerTool { message ->
            check("CONFIRMATION_REQUIRED" in toolData(message).toString())
            reply("The subscription is still saved.")
        }
        send(question = "What is pending?", selection = null)
        assertFalse(requests.any { "secret-feed-key" in it.toString() })
        assertNotNull(db.feedDao().getFeed(feed))
    }

    @Test
    fun removingAFeedGroupWithMigrationKeepsItsPlaylistEntriesAfterPlainTextConfirmation() = runBlocking {
        val requests = ConcurrentLinkedQueue<JsonObject>()
        open(feedSearchPlugin, feedManagementPlugin) { requests.add(it) }
        playlistRepository.create(
            id = "keep",
            name = "Saved episodes",
            episodes = listOf(
                EpisodeMediaSelection(
                    articleId = "one",
                    title = "One",
                    urls = listOf("https://media.test/one.mp3"),
                    feedUrl = feed,
                )
            ),
        )
        fun invoke(tool: String, arguments: String) =
            tools(call(id = tool, name = tool, arguments = arguments))

        replies.add(invoke("manage_feed_group", """{"action":"CREATE","name":"Tech"}"""))
        var groupId = ""
        var reference = ""
        answerTool { message ->
            val data = toolData(message)
            when (message.getValue("tool_call_id").jsonPrimitive.content) {
                "manage_feed_group" -> {
                    groupId = data.getValue("group").jsonObject.getValue("groupId").jsonPrimitive.content
                    invoke("search_feeds", "{}")
                }
                "search_feeds" -> {
                    val id = data.getValue("feeds").jsonArray.single().jsonObject.getValue("feedId")
                    invoke("edit_feed", """{"feedId":$id,"changes":{"groupId":"$groupId"}}""")
                }
                "edit_feed" -> {
                    check(data["outcome"] == JsonPrimitive("APPLIED"))
                    reply("Moved to Tech.")
                }
                "preview_feed_removal" -> {
                    check(data["outcome"] == JsonPrimitive("CONFIRMATION_REQUIRED"))
                    check(data["feedCount"] == JsonPrimitive(1))
                    reference = data.getValue("reference").jsonPrimitive.content
                    reply("Move the feed to Default and delete Tech?")
                }
                "respond_to_feed_removal" -> {
                    check(data["outcome"] == JsonPrimitive("APPLIED"))
                    reply("Kept the feed and removed Tech.")
                }
                else -> error("Unexpected tool")
            }
        }
        val moved = send(question = "Create Tech and move the subscription there.", selection = null)
        assertTrue(visibleRecords(moved).isEmpty())
        assertEquals(groupId, db.feedDao().getFeed(feed)?.groupId)
        replies.add(invoke("preview_feed_removal", """{"action":"DELETE_GROUP","groupId":"$groupId","deleteFeeds":false,"moveToGroupId":"default"}"""))
        val preview = send(question = "Remove Tech but keep its feed.", selection = null)
        assertTrue(visibleRecords(preview).isEmpty())
        assertEquals(groupId, db.feedDao().getFeed(feed)?.groupId)
        assertTrue(reference.isNotBlank())
        replies.add(invoke("respond_to_feed_removal", """{"reference":"$reference","confirm":true}"""))
        val confirmed = send(question = "Yes, keep the feed.", selection = null)
        assertEquals("Kept the feed and removed Tech.", confirmed.reply)
        assertNull(db.groupDao().getGroupByIdOrNull(groupId))
        assertNull(assertNotNull(db.feedDao().getFeed(feed)).groupId)
        assertEquals("one", playlistRepository.contents("keep")?.media?.single()?.articleId)
        assertFalse(requests.any { feed in it.toString() })
    }

    @Test
    fun createsOnePlaylistInRecommendationOrderAfterCorrectingTheNameAndPositions() = runBlocking {
        val requests = ConcurrentLinkedQueue<JsonObject>()
        open(plugins = arrayOf(feedSearchPlugin, downloadPlugin), observeRequest = { requests.add(it) })
        fun offeredTools(request: JsonObject) = request.getValue("tools").jsonArray.map {
            it.jsonObject.getValue("function").jsonObject.getValue("name").jsonPrimitive.content
        }.toSet()
        val searchTools = setOf("search_articles", "lookup_article_field", "search_feeds", "load_capabilities")
        val ids = listOf("ep4", "ep2", "ep1", "ep6", "ep5", "ep3")
        for (id in ids) {
            db.articleDao().innerUpsertArticle(
                ArticleBean(articleId = id, feedUrl = feed, title = "罗大佑 $id")
            )
            db.enclosureDao().innerUpdateEnclosure(
                EnclosureBean(
                    articleId = id,
                    url = "https://media.test/$id.mp3",
                    length = 123,
                    type = "audio/mpeg",
                )
            )
        }
        val search = call(id = "episodes", name = "search_articles", arguments = """{"keywords":["罗大佑"]}""")
        replies.add(tools(search))
        val recommendations = ids.joinToString { """{"articleId":"$it"}""" }
        send(
            question = "有没有罗大佑相关的内容",
            selection = """{"articles":[$recommendations]}""",
            capabilityId = "articles",
        )
        assertEquals(2, requests.size)
        assertTrue(requests.all { offeredTools(it) == searchTools })
        assertFalse("sourcePlaylistId" in requests.first().toString())
        requests.clear()

        fun edit(id: String, args: String) = tools(call(id = id, name = "edit_playlist", arguments = args))
        val name = "罗大佑相关"
        replies.add(tools(call(id = "load", name = "load_capabilities", arguments = """{"ids":["playlists"]}""")))
        answerTool { message ->
            when (message.getValue("tool_call_id").jsonPrimitive.content) {
                "load" -> {
                    val rows = toolData(message).getValue("playlists").jsonObject.getValue("recommendations").jsonArray
                    check(rows.map { it.jsonObject.getValue("articleId").jsonPrimitive.content } == ids)
                    check(rows.map { it.jsonObject.getValue("position").jsonPrimitive.content.toInt() } == (1..6).toList())
                    edit("name", """{"operation":"CREATE","name":"$name","recommendationPositions":[1,2,3,4,5,6]}""")
                }
                "name" -> {
                    check("INVALID_NEW_NAME" in message.getValue("content").jsonPrimitive.content)
                    edit("positions", """{"operation":"CREATE","newName":"$name","recommendationPositions":[1,7]}""")
                }
                "positions" -> {
                    check("RECOMMENDATION_POSITION_UNAVAILABLE" in message.getValue("content").jsonPrimitive.content)
                    edit("create", """{"operation":"CREATE","newName":"$name","recommendationPositions":[1,2,3,4,5,6]}""")
                }
                "create" -> {
                    val reference = toolData(message).getValue("reference")
                    reply("""{"kind":"RESULTS","text":"已加入 6 期节目。","outputs":{"playlists":{"reference":$reference}}}""")
                }
                else -> error("Unexpected tool result")
            }
        }
        val turn = try {
            send(question = "创建个新的播放列表，把这些播客放进去", selection = null)
        } finally {
            answerTools.set(null)
        }
        assertEquals(searchTools, offeredTools(requests.first()))
        val loaded = requests.elementAt(1)
        assertEquals(searchTools + setOf("read_playlists", "edit_playlist"), offeredTools(loaded))
        assertTrue("sourcePlaylistId" in loaded.getValue("tools").toString())
        assertFalse("Guard media edits" in loaded.toString())
        val playlist = playlistRepository.playlists().single()
        assertEquals(name, playlist.name)
        assertEquals(ids, playlistRepository.contents(playlist.id)?.media?.map { it.articleId })
        assertEquals(JsonPrimitive(playlist.id), payload(turn)?.getValue("playlist")?.jsonObject?.get("id"))
        assertEquals(JsonPrimitive(6), playlistFacts(turn).single().getValue("episodes"))
    }

    @Test
    fun playlistConflictsReturnFactsAndDestructiveChangesRequireFreshConsent() = runBlocking {
        open()
        replies.add(readQueue)
        val empty = send("从当前队列移除第二期", """{"operation":"REMOVE","queue":true,"reference":"read-1","mediaPositions":[2]}""")
        assertEquals("模型回执 · EMPTY_QUEUE", payload(empty)?.get("text")?.jsonPrimitive?.content)
        assertTrue(plays.isEmpty())
        val create = send("新建周末，加入刚才三期，从第二期开始播", """{"operation":"CREATE","newName":"Weekend","recommendationPositions":[1,2,3],"articleFormats":{"three":"AUDIO","one":"VIDEO"},"play":true,"startArticleId":"missing"}""")
        val list = playlistRepository.playlists().single()
        val created = checkNotNull(payload(create))
        val failure = created.getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("REQUESTED_START_UNAVAILABLE"), failure["outcome"])
        assertEquals(JsonPrimitive(2), failure["availableStartCount"])
        assertEquals(JsonPrimitive(list.id), created.getValue("playlist").jsonObject["id"])
        assertNull(created["confirmation"])
        assertTrue(plays.isEmpty())
        val outOfRange = send("从第三项开始", """{"operation":"PLAY","id":"${list.id}","startMediaPosition":3}""")
        val unavailable = payload(outOfRange)!!.getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("REQUESTED_START_UNAVAILABLE"), unavailable["outcome"])
        assertEquals(JsonPrimitive(2), unavailable["availableStartCount"])
        val started = send("从第二项开始", """{"operation":"PLAY","id":"${list.id}","startMediaPosition":2}""")
        assertEquals(listOf("https://media.test/one.mp4"), plays.toList())
        assertEquals("模型回执 · STARTED", payload(started)!!.getValue("text").jsonPrimitive.content)
        val missing = send("把第一期加到新清单", """{"operation":"ADD","name":"New","recommendationPositions":[1]}""")
        assertNull(payload(missing)?.get("confirmation"))
        assertEquals(JsonPrimitive("PLAYLIST_MISSING"), payload(missing)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
        assertEquals(1, playlistRepository.playlists().size)
        send("新建并加入", """{"operation":"CREATE","newName":"New","recommendationPositions":[1],"ifNameAbsent":true}""")
        assertEquals(2, playlistRepository.playlists().size)
        assertEquals(list.id, payload(store.turn(metadata.id, create.id))!!.getValue("playlist").jsonObject.getValue("id").jsonPrimitive.content)
        send("周末按最近加入排序", """{"operation":"SORT","name":"Weekend","order":"NEWEST_ADDED"}""")
        val view = showPlaylists("看看周末列表", """{"name":"Weekend"}""")
        val originalUrls = playlistRepository.contents(list.id)!!.media.map { it.url }
        val move = """{"operation":"MOVE","id":"${list.id}","reference":"turn-${view.id}","mediaPositions":[1],"placement":"LAST" """
        val conflict = send("把第一项移到最后", "$move}")
        assertEquals(JsonPrimitive("SORT_CONFLICT"), payload(conflict)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
        val stale = send("排序还是最早加入就改为手动", """$move,"sortResolution":"USE_MANUAL","expectedSortOrder":"OLDEST_ADDED"}""")
        assertEquals(JsonPrimitive("TARGET_CHANGED"), payload(stale)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
        assertEquals(originalUrls, playlistRepository.contents(list.id)!!.media.map { it.url })
        send("切成手动并移动", """$move,"sortResolution":"USE_MANUAL","expectedSortOrder":"NEWEST_ADDED"}""")
        assertEquals(originalUrls.reversed(), playlistRepository.contents(list.id)!!.media.map { it.url })
        assertEquals(PlaylistMediaSort.MANUAL, playlistRepository.contents(list.id)!!.playlist?.mediaSort)
        playlistRepository.create(id = "duplicate", name = "Weekend", episodes = emptyList())
        val ambiguousView = showPlaylists(question = "看看周末列表", lookup = """{"name":"Weekend"}""")
        val candidates = payload(ambiguousView)!!.getValue("lists").jsonArray
        assertEquals(setOf(list.id, "duplicate"), candidates.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet())
        val delete = send("删除周末", """{"operation":"DELETE","name":"Weekend"}""")
        val options = payload(delete)!!.getValue("lists").jsonArray
        assertNull(payload(delete)?.get("confirmation"))
        val picked = options.single { it.jsonObject["count"] == JsonPrimitive(2) }.jsonObject.getValue("id")
        val confirm = send("选有两期的", """{"operation":"DELETE","id":$picked}""")
        assertNotNull(payload(confirm)?.get("confirmation"))
        assertEquals(2, playlistRepository.contents(list.id)!!.media.size)
        val removedUrl = playlistRepository.contents(list.id)!!.media.last().url
        playlistRepository.edit(list.id, PlaylistEdit.Remove(listOf(removedUrl)))
        val changed = send("确认", """{"operation":"CHOOSE","reference":"turn-${confirm.id}","option":1}""")
        assertEquals(JsonPrimitive("TARGET_CHANGED"), savedPlaylistReceipt(changed).getValue("facts").jsonArray.last().jsonObject["outcome"])
        assertEquals(1, playlistRepository.contents(list.id)!!.media.size)
        val renewed = send("按现在的内容重新删除", """{"operation":"DELETE","id":$picked}""")
        assertNotNull(payload(renewed)?.get("confirmation"))
        assertEquals(1, playlistRepository.contents(list.id)!!.media.size)
        val vm = app.koin.get<NanoViewModel>()
        val uis = app.koin.getAll<AssistantCapabilityUi>()
        val scope = app.koin.createScope<NanoPlaylistChatTest>("playlist-test")
        var route: PlaylistMediaListRoute? = null
        runDesktopComposeUiTest(width = 700, height = 850) {
            setContent {
                val state by vm.viewState.collectAsState()
                val coroutineScope = rememberCoroutineScope()
                val navigate = listOf(playlistPlugin).bindNavigation(scope) { route = it as? PlaylistMediaListRoute }
                LaunchedEffect(vm) {
                    vm.singleEvent.collect { event ->
                        if (event is NanoEvent.Action) navigate(event.conversationId, event.action)
                    }
                }
                LazyColumn {
                    for (id in listOf(started.id, renewed.id)) {
                        val card = state.session.turns.firstOrNull { it.id == id }?.content ?: continue
                        nanoContent(
                            turnId = id, content = card, showFallbackText = true, formatDate = Long::toString, uis = uis,
                            onAction = { action ->
                                coroutineScope.launch(Dispatchers.Main.immediate) {
                                    vm.processIntent(NanoIntent.PerformAction(state.session.id, action))
                                    vm.processIntent(NanoIntent.PerformAction(state.session.id, action))
                                }
                            },
                        )
                    }
                }
            }
            val viewLabel = runBlocking { getString(Res.string.nano_playlist_view) }
            onAllNodesWithText(viewLabel)[0].performClick()
            waitUntil { route == PlaylistMediaListRoute(list.id) }
        }
        send("确认删除选中的列表", """{"operation":"CHOOSE","reference":"turn-${renewed.id}","option":1}""")
        assertNull(playlistRepository.contents(list.id))
        assertEquals(setOf("New", "Weekend"), playlistRepository.playlists().map { it.name }.toSet())
        assertTrue(replies.isEmpty())
        suspend fun checkInterruptedHistory() {
            // Reopen a window containing each possible last durable record of an interrupted operation.
            val interruptions = listOf(
                Triple(create, "APPLYING", "EDIT_OUTCOME_UNKNOWN"),
                Triple(missing, "SAVED", "PLAYBACK_NOT_REQUESTED"),
                Triple(delete, "OPENING", "PLAYBACK_OUTCOME_UNKNOWN"),
            )
            val playlistRecord = visibleRecords(create).single { it.capabilityId == "playlists" }
            val added = Json.parseToJsonElement("""{"operation":"ADD","outcome":"APPLIED","added":2}""").jsonObject
            store.commitTurns(id = metadata.id, turns = interruptions.map { (turn, phase, _) ->
                val savedFacts = if (phase == "APPLYING") emptyList() else listOf(added)
                val marker = playlistRecord.copy(
                    payload = """{"phase":"$phase","facts":${Json.encodeToString(savedFacts)}}""",
                    fallback = "",
                )
                turn.copy(content = codec.content(Json.encodeToString(marker)))
            })
            for ((turn, phase, explanation) in interruptions) {
                chat.loadWindow(id = metadata.id, anchor = turn.id)
                val restored = payload(store.turn(metadata.id, turn.id))!!
                val facts = restored.getValue("facts").jsonArray
                assertEquals(explanation, facts.last().jsonObject.getValue("outcome").jsonPrimitive.content)
                assertEquals("STREAM_INTERRUPTED", restored.getValue("replyError").jsonPrimitive.content)
                assertEquals(if (phase == "APPLYING") emptyList() else listOf(added), facts.dropLast(1))
            }
            val cancelled = playlistRecord.copy(
                fallback = "",
                payload = """{"resultId":"terminal","facts":[{"operation":"CHOOSE","outcome":"CANCELLED"}]}""",
            )
            store.commitTurns(id = metadata.id, turns = listOf(empty.copy(content = codec.content(Json.encodeToString(cancelled)))))
            chat.loadWindow(id = metadata.id, anchor = empty.id)
            val terminal = payload(store.turn(metadata.id, empty.id))!!
            assertEquals(JsonPrimitive("terminal"), terminal["resultId"])
            assertEquals(JsonPrimitive("STREAM_INTERRUPTED"), terminal["replyError"])
            chat.loadWindow(id = metadata.id, anchor = null)
            val current = chat.state.value.selected
            assertFalse(chat.submit(id = current.id, editorId = current.editorId, revision = current.draftRevision, retryTurnId = renewed.id))
        }
        checkInterruptedHistory()
        val noMedia = send("新建并播放没有匹配节目的列表", """{"operation":"CREATE","newName":"No hits","play":true}""")
        assertEquals(
            JsonPrimitive("EMPTY_PLAYLIST"),
            payload(noMedia)!!.getValue("facts").jsonArray.last().jsonObject["outcome"],
        )
        assertTrue(playlistRepository.playlists().any { it.name == "No hits" })

        suspend fun checkReplyRetry() {
            val failedReply = send("建一个叫 Once 的清单", """{"operation":"CREATE","newName":"Once"}""", "HTTP 503", expectedStatus = AssistantTurnStatus.FAILED)
            assertEquals(JsonPrimitive("NETWORK"), savedPlaylistReceipt(failedReply)["replyError"])
            val createdOnce = playlistRepository.playlists().single { it.name == "Once" }.id
            val settings = app.koin.get<AssistantSettingsRepository>()
            settings.save(baseUrl = "https://test.invalid", modelId = "new-test-model", apiKey = "corrected", editing = settings.snapshot())
            val recoveredReply = retryReply(failedReply)
            assertEquals("new-test-model", recoveredReply.source?.modelId)
            assertEquals("模型回执 · APPLIED", recoveredReply.reply)
            assertEquals(savedPlaylistReceipt(failedReply)["facts"], savedPlaylistReceipt(recoveredReply)["facts"])
            assertEquals(createdOnce, playlistRepository.playlists().single { it.name == "Once" }.id)
        }
        checkReplyRetry()
        suspend fun checkStorageRetry() {
            val failed = send("新建保留收据", """{"operation":"CREATE","newName":"Write once"}""", "HTTP 503", expectedStatus = AssistantTurnStatus.FAILED)
            val rejectedWrite = AtomicBoolean(false)
            rejectWrites.set { turns ->
                turns.any { it.question == failed.question && it.status == AssistantTurnStatus.COMPLETED }
                    .also { if (it) rejectedWrite.set(true) }
            }
            try {
                retryUntilRejected(turn = failed, error = AssistantError.CONVERSATION_STORAGE)
            } finally {
                rejectWrites.set { false }
            }
            assertTrue(rejectedWrite.get())
            val stored = checkNotNull(store.turn(id = metadata.id, turnId = failed.id))
            assertEquals(AssistantTurnStatus.FAILED, stored.status)
            assertEquals(savedPlaylistReceipt(failed)["facts"], savedPlaylistReceipt(stored)["facts"])
            chat.retrySave()
            assertEquals("模型回执 · APPLIED", retryReply(stored).reply)
            assertEquals(1, playlistRepository.playlists().count { it.name == "Write once" })
        }
        checkStorageRetry()
    }

    @Test
    fun textOnlyRetryPreservesTheHiddenListingAndOriginalReceipt() = runBlocking {
        open()
        val failed = interruptedReplyWithLargeListing()
        val answer = "已创建列表。".repeat(100)
        replies.add(reply(answer))
        assertEquals(AssistantTurnStatus.COMPLETED, retryReply(failed).status)

        val stored = checkNotNull(store.turn(id = metadata.id, turnId = failed.id))
        assertEquals(answer, stored.reply)
        assertTrue(visibleRecords(stored).isEmpty())
        val saved = savedRecords(stored).map { Json.parseToJsonElement(it.payload).jsonObject }
        val receipt = saved.single { "resultId" in it }
        assertEquals(savedPlaylistReceipt(failed)["facts"], receipt["facts"])
        assertEquals(1, playlistRepository.playlists().count { it.name == "Once" })
        val listing = saved.single { "snapshotId" in it }
        assertTrue(listing["media"]?.jsonArray.isNullOrEmpty())
        val id = listing.getValue("snapshotId").jsonPrimitive.content
        assertEquals(visibleRecords(failed).single().payload, store.attachment(conversationId = metadata.id, id = id))
    }

    @Test
    fun retryCompactsTheListingBeforeSavingAnotherToolResult() = runBlocking {
        open()
        val failed = interruptedReplyWithLargeListing()
        val original = playlistRepository.playlists().single { it.name == "Once" }
        replies.add(tools(call(
            id = "rename",
            name = "edit_playlist",
            arguments = """{"operation":"RENAME","id":"${original.id}","newName":"Renamed"}""",
        )))
        // Interrupt again so the last durable write is the tool checkpoint, before the final reply.
        replies.add("HTTP 503")
        retryUntilRejected(failed)

        val checkpoint = checkNotNull(store.turn(id = metadata.id, turnId = failed.id))
        val id = checkNotNull(payload(checkpoint)).getValue("snapshotId").jsonPrimitive.content
        assertEquals(visibleRecords(failed).single().payload, store.attachment(conversationId = metadata.id, id = id))
        assertEquals("Renamed", playlistRepository.playlist(original.id)?.name)
        assertEquals(1, edits.get())
        assertEquals(listOf("CREATE", "RENAME"), playlistFacts(checkpoint).map {
            it.getValue("operation").jsonPrimitive.content
        })
    }

    private suspend fun interruptedReplyWithLargeListing(): AssistantSessionTurn {
        val failed = send(
            question = "创建 Once 并显示当前队列。",
            selection = """{"operation":"CREATE","newName":"Once"}""",
            actionOutput = arrayOf("HTTP 503"),
            expectedStatus = AssistantTurnStatus.FAILED,
        )
        // Recreate an interruption after the listing and the edit receipt fit together inline.
        val reply = failed.content as AssistantReplyContent
        val record = savedRecords(failed).single()
        fun withListing(padding: Int): AssistantReplyContent {
            val first = PlaylistEntry(url = "/one.mp3", title = "One", articleId = null, addedAt = 1, finished = null)
            val second = first.copy(url = "/two.mp3?key=" + "x".repeat(padding), title = "Two")
            val rows = Json.encodeToString(listOf(first, second))
            val listing = record.copy(payload = """{"queue":{"id":"original"},"media":$rows}""")
            val card = checkNotNull(codec.content(Json.encodeToString(listing)))
            return reply.copy(parts = listOf(card))
        }
        val target = AssistantLimits.CONTENT_BYTES - 64
        val content = withListing(target - withListing(0).retainedBytes)
        assertEquals(target, content.retainedBytes)
        val interrupted = failed.copy(content = content)
        store.commitTurns(id = metadata.id, turns = listOf(interrupted))
        return interrupted
    }

    @Test
    fun readsRetryAndRetainTheDisplayedSnapshot() = runBlocking {
        open()
        suspend fun checkDirectQueries() {
            val id = "ordinary"
            playlistRepository.create(id = id, name = "Ordinary", episodes = emptyList())
            val actionsBeforeQuery = actionReports.size
            failLibrary.set(true)
            replies.add(tools(call(id = "failed", name = "read_playlists", arguments = "{}")))
            answerTool { message ->
                check("READ_FAILED" in message.toString())
                reply("读取失败。")
            }
            assertEquals("读取失败。", send(question = "列出播放列表", selection = null).reply)
            val emptyView = showPlaylists(question = "查看这个空列表", lookup = """{"playlistId":"ordinary"}""", kind = "NO_MATCH")
            assertEquals("查询完成", emptyView.reply)
            assertEquals(JsonPrimitive(0), queryReports.last()["total"])

            val urls = (1..105).map { "/local/$it.m4a" }
            urls.forEachIndexed { index, url ->
                db.playlistItemDao().appendPlaylistMedia(
                    playlistId = id,
                    url = url,
                    articleId = null,
                    createTime = index.toLong(),
                )
            }
            val readsBefore = contentReads.get()
            val done = showPlaylists(question = "查看完整列表", lookup = """{"playlistId":"ordinary"}""")
            assertEquals(1, contentReads.get() - readsBefore)
            assertEquals("查询完成", done.reply)
            val report = queryReports.last()
            assertEquals(JsonPrimitive(105), report["total"])
            assertEquals(20, report.getValue("media").jsonArray.size)
            val saved = payload(store.turn(metadata.id, done.id))!!
            assertEquals(urls, saved.getValue("media").jsonArray.map { it.jsonObject.getValue("url").jsonPrimitive.content })
            assertTrue("resultId" !in saved)
            assertEquals(actionsBeforeQuery, actionReports.size)
            assertTrue(playlistRepository.delete(id = id, expectedName = "Ordinary", expectedUrls = urls.toSet()))
        }
        checkDirectQueries()

        val queueWasEmpty = AtomicBoolean(true)
        queueRead.set {
            if (queueWasEmpty.getAndSet(false)) {
                null
            } else {
                PlaylistContents(
                    playlist = null,
                    media = listOf(PlaylistEntry(url = "one.mp3", title = "One", articleId = null, addedAt = 0, finished = null)),
                    queue = QueueIdentity(id = "new queue"),
                )
            }
        }
        val emptyQueue = showPlaylists(question = "查看刚读过的队列", lookup = """{"queue":true}""", kind = "NO_MATCH")
        assertEquals("查询完成", emptyQueue.reply)
        assertEquals(JsonPrimitive(true), queryReports.last()["empty"])
        queueRead.set(null)

        suspend fun checkLargeCombinedQuery() {
            val id = "near-limit"
            playlistRepository.create(id = id, name = "Near limit", episodes = emptyList())
            val shortUrl = "/local/one.mp3?key="
            db.playlistItemDao().appendPlaylistMedia(playlistId = id, url = shortUrl, articleId = null, createTime = 1)
            val short = showPlaylists(question = "查看此列表", lookup = """{"name":"Near limit"}""")
            val shortSize = visibleRecords(short).single().payload.encodeToByteArray().size
            // The list alone fits. A combined reply's envelope alone would exceed the limit.
            val targetBytes = AssistantLimits.CONTENT_BYTES - 64
            val url = shortUrl + "x".repeat(targetBytes - shortSize)
            db.playlistItemDao().deletePlaylistMedia(playlistId = id, url = shortUrl)
            db.playlistItemDao().appendPlaylistMedia(playlistId = id, url = url, articleId = null, createTime = 1)
            val article = """{"articles":[{"articleId":"one","reason":"Matches"}]}"""
            val readsBefore = contentReads.get()
            val libraryReadsBefore = libraryReads.get()
            replies.add("""{"role":"assistant","tool_calls":[{"id":"p","type":"function","function":{"name":"read_playlists","arguments":"{\"playlistId\":\"near-limit\"}"}},{"id":"a","type":"function","function":{"name":"search_articles","arguments":"{}"}}]}""")
            answerTools.set { messages ->
                val reference = toolData(messages.first()).getValue("reference")
                reply("""{"kind":"RESULTS","text":"","outputs":{"playlists":{"reference":$reference},"articles":$article}}""")
            }
            val turn = try {
                send(question = "查看此列表，也查找一篇文章", selection = null)
            } finally {
                answerTools.set(null)
            }
            val card = checkNotNull(payload(store.turn(id = metadata.id, turnId = turn.id)))
            val attachmentId = card.getValue("snapshotId").jsonPrimitive.content
            val snapshot = checkNotNull(store.attachment(conversationId = metadata.id, id = attachmentId))
            assertEquals(targetBytes, snapshot.encodeToByteArray().size)
            assertEquals(url, Json.parseToJsonElement(snapshot).jsonObject.getValue("media").jsonArray.single().jsonObject["url"]?.jsonPrimitive?.content)
            assertTrue(card["media"]?.jsonArray.isNullOrEmpty())
            assertEquals(1, contentReads.get() - readsBefore)
            assertEquals(0, libraryReads.get() - libraryReadsBefore)
            assertEquals(setOf("articles", "playlists"), visibleRecords(turn).map { it.capabilityId }.toSet())
            assertTrue(playlistRepository.delete(id = id, expectedName = "Near limit", expectedUrls = setOf(url)))
        }
        checkLargeCombinedQuery()
    }

    @Test
    fun editsReturnReceiptsAndSupportConditionalFollowUps() = runBlocking {
        open()
        val a = "tool-a"
        val b = "tool-b"
        val existing = playlistRepository.resolveEpisodeMedia(articleIds = listOf("three"), format = MediaFormat.AUDIO)
        playlistRepository.create(id = a, name = "Tool A", episodes = existing)
        playlistRepository.create(id = b, name = "Tool B", episodes = emptyList())

        val finalEdit = """{"kind":"RESULTS","text":"","outputs":{"playlists":{"operation":"CREATE","newName":"Final output edit"}}}"""
        replies.add(reply(finalEdit))
        replies.add(reply("尚未创建列表。"))
        val corrected = send(question = "创建 Final output edit", selection = null)
        assertEquals("尚未创建列表。", corrected.reply)
        assertTrue(playlistRepository.playlists().none { it.name == "Final output edit" })
        val noRead = """{"operation":"SORT","queue":true,"order":"OLDEST_ADDED"}"""
        replies.add(tools(call(id = "sort-current", name = "edit_playlist", arguments = noRead)))
        answerTool { message ->
            check(toolData(message).getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("EMPTY_QUEUE"))
            reply("当前队列为空。")
        }
        try {
            val emptyQueue = send(question = "按最早加入排序当前队列。", selection = null)
            assertEquals("当前队列为空。", emptyQueue.reply)
        } finally {
            answerTools.set(null)
        }
        suspend fun checkMissingDestinationChoices() {
            val missing = "Missing destination"
            val backup = "Backup destination"
            val before = actionReports.size
            val playsBefore = plays.size
            fun add(callId: String, name: String, play: Boolean = false) = tools(call(
                id = callId,
                name = "edit_playlist",
                arguments = """{"operation":"ADD","name":"$name","articleIds":["three"],"format":"AUDIO","play":$play}""",
            ))
            var createdReceipt: JsonObject? = null
            replies.add(read(id = "find-three", playlistId = a))
            answerTool { message ->
                val receipt = toolData(message)
                when (message.getValue("tool_call_id").jsonPrimitive.content) {
                    "find-three" -> add(callId = "try-first", name = missing)
                    "try-first" -> {
                        check(receipt.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("PLAYLIST_MISSING"))
                        check("confirmationRequired" !in receipt)
                        add(callId = "try-backup", name = backup, play = true)
                    }
                    "try-backup" -> {
                        check(receipt.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("PLAYLIST_MISSING"))
                        read(id = "check-source", playlistId = a)
                    }
                    "check-source" -> tools(call(
                        id = "create-backup", name = "edit_playlist",
                        arguments = """{"operation":"CREATE","newName":"$backup","ifNameAbsent":true,"articleIds":["three"],"format":"AUDIO","play":true}""",
                    ))
                    "create-backup" -> {
                        createdReceipt = receipt
                        check(plays.size == playsBefore + 1)
                        tools(call(
                            id = "explicit-copy",
                            name = "edit_playlist",
                            arguments = """{"operation":"CREATE","newName":"$backup","articleIds":["three"],"format":"AUDIO","play":true}""",
                        ))
                    }
                    else -> reply("已加入备用清单并播放，另建了同名清单。")
                }
            }
            val turn = try {
                send(question = "把 three 的音频加入 $missing；它不存在就跳过，改加到 $backup 并播放。备用清单不存在时请新建。最后再建一份同名清单，放入并播放同一集音频。", selection = null)
            } finally {
                answerTools.set(null)
            }
            assertEquals("已加入备用清单并播放，另建了同名清单。", turn.reply)
            assertEquals(playsBefore + 2, plays.size)
            assertEquals(before, actionReports.size)
            val lists = playlistRepository.playlists()
            assertTrue(lists.none { it.name == missing })
            val firstId = checkNotNull(createdReceipt).getValue("target").jsonObject.getValue("id").jsonPrimitive.content
            val created = lists.single { it.id == firstId }
            val second = lists.single { it.name == backup && it.id != firstId }
            val added = playlistRepository.contents(created.id)!!.media.single()
            assertEquals("three", added.articleId)
            assertTrue(playlistRepository.delete(id = second.id, expectedName = backup, expectedUrls = setOf(added.url)))
            val other = "/local/previous-episode.mp3"
            db.playlistItemDao().appendPlaylistMedia(playlistId = created.id, url = other, articleId = null, createTime = 1L)
            playlistRepository.edit(id = created.id, edit = PlaylistEdit.Sort(PlaylistMediaSort.NEWEST_ADDED))
            val queue = QueueIdentity(id = created.id, sessionId = "backup-queue")
            editableQueueSource.set(created.id)
            queueRead.set { playlistRepository.contents(created.id)?.copy(queue = queue, currentUrl = added.url) }
            replies.add(tools(call(id = "read-queue", name = "read_playlists", arguments = """{"queue":true}""")))
            answerTool { message ->
                val receipt = toolData(message)
                when (message.getValue("tool_call_id").jsonPrimitive.content) {
                    "read-queue" -> tools(call(
                        id = "move-in-queue",
                        name = "edit_playlist",
                        arguments = """{"operation":"MOVE","queue":true,"reference":${receipt.getValue("reference")},"mediaPositions":[1],"placement":"LAST"}""",
                    ))
                    "move-in-queue" -> {
                        check(receipt.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("SORT_CONFLICT"))
                        reply("已取消移动。")
                    }
                    else -> reply("已取消移动。")
                }
            }
            val cancelled = try {
                send(question = "把队列第一项移到最后，遇到排序冲突就取消。", selection = null)
            } finally {
                queueRead.set(null)
                editableQueueSource.set(null)
                answerTools.set(null)
            }
            val card = savedPlaylistReceipt(cancelled)
            assertEquals(JsonPrimitive(created.id), card.getValue("playlist").jsonObject["id"])
            assertEquals(JsonPrimitive(queue.sessionId), card.getValue("queue").jsonObject["sessionId"])
            assertEquals(JsonPrimitive("SORT_CONFLICT"), card.getValue("facts").jsonArray.last().jsonObject["outcome"])
            for (sortChoice in listOf("KEEP_SORT", "USE_MANUAL")) {
                val starts = plays.size
                val edit = """{"operation":"ADD","name":"$backup","articleIds":["three"],"format":"AUDIO","placement":"LAST","play":true}"""
                replies.add(read(id = "read-source", playlistId = created.id))
                answerTool { message ->
                    val receipt = toolData(message)
                    when (message.getValue("tool_call_id").jsonPrimitive.content) {
                        "read-source" -> tools(call(id = "add-last", name = "edit_playlist", arguments = edit))
                        "add-last" -> {
                            val order = receipt.getValue("facts").jsonArray.last().jsonObject.getValue("currentSort")
                            tools(call(
                                id = "resolve-sort",
                                name = "edit_playlist",
                                arguments = edit.dropLast(1) + ""","sortResolution":"$sortChoice","expectedSortOrder":$order}""",
                            ))
                        }
                        else -> {
                            reply("已处理。")
                        }
                    }
                }
                try {
                    val preference = if (sortChoice == "KEEP_SORT") "保留现有排序" else "改用手动排序"
                    send(question = "把 three 的音频放到 $backup 最后并播放，遇到冲突时$preference。", selection = null)
                } finally {
                    answerTools.set(null)
                }
                assertEquals(starts + 1, plays.size)
            }
            assertTrue(playlistRepository.delete(id = created.id, expectedName = backup, expectedUrls = setOf(added.url, other)))
        }
        checkMissingDestinationChoices()
        suspend fun checkPagedTargetChoice() {
            val name = "Paged choices"
            val newName = "Selected original option"
            repeat(22) { index ->
                playlistRepository.create(id = "choice-$index", name = name, episodes = emptyList())
            }
            val original = playlistRepository.playlists().filter { it.name == name }
            var reference: JsonPrimitive? = null
            replies.add(tools(call(
                id = "rename",
                name = "edit_playlist",
                arguments = """{"operation":"RENAME","name":"$name","newName":"$newName"}""",
            )))
            answerTool { message ->
                val data = toolData(message)
                when (message.getValue("tool_call_id").jsonPrimitive.content) {
                    "rename" -> {
                        reference = data.getValue("reference").jsonPrimitive
                        check(data.getValue("playlists").jsonArray.size == 20)
                        runBlocking {
                            check(playlistRepository.delete(id = original.first().id, expectedName = name, expectedUrls = emptySet()))
                        }
                        tools(call(
                            id = "next-options",
                            name = "read_playlists",
                            arguments = """{"reference":$reference,"offset":${data.getValue("nextOffset")}}""",
                        ))
                    }
                    "next-options" -> {
                        check(data.getValue("reference") == reference)
                        val id = data.getValue("playlists").jsonArray.first().jsonObject.getValue("id")
                        check(id == JsonPrimitive(original[20].id))
                        tools(call(
                            id = "rename-original",
                            name = "edit_playlist",
                            arguments = """{"operation":"RENAME","id":$id,"newName":"$newName"}""",
                        ))
                    }
                    else -> reply("已改名。")
                }
            }
            try {
                send(question = "把 $name 同名清单中的第 21 个改名为 $newName。", selection = null)
            } finally {
                answerTools.set(null)
            }
            assertEquals(original[20].id, playlistRepository.playlists().single { it.name == newName }.id)
            for (list in original.drop(1)) {
                val expected = if (list.id == original[20].id) newName else name
                assertTrue(playlistRepository.delete(id = list.id, expectedName = expected, expectedUrls = emptySet()))
            }
        }
        checkPagedTargetChoice()
        suspend fun checkProposedRemovals() {
            val id = "removal-proposals"
            val name = "Removal proposals"
            playlistRepository.create(id = id, name = name, episodes = emptyList())
            suspend fun add(file: String) = db.playlistItemDao().appendPlaylistMedia(
                playlistId = id, url = file, articleId = null, createTime = 1L,
            )
            val first = "/local/preview-first.mp3"
            val second = "/local/preview-second.mp3"
            val keep = "/local/regular.mp3"
            add(first)
            add(second)
            add(keep)
            replies.add(read(id = "preview-files", playlistId = id))
            val positions = mutableListOf<Int>()
            answerTool { message ->
                val data = toolData(message)
                val rows = data.getValue("media").jsonArray.map { it.jsonObject }
                positions += rows.filter { it.getValue("file").jsonPrimitive.content.startsWith("preview-") }
                    .map { it.getValue("position").jsonPrimitive.content.toInt() }
                reply("""{"kind":"CLARIFICATION","text":"移除这两个 preview 文件吗？","outputs":{"playlists":{"reference":${data.getValue("reference")}}}}""")
            }
            val proposal = try {
                send(question = "找出 preview 开头的文件，先问我是否要移除。", selection = null)
            } finally {
                answerTools.set(null)
            }
            suspend fun remaining() = checkNotNull(playlistRepository.contents(id)).media.map { it.url }.toSet()
            assertEquals(2, positions.size)
            assertEquals(setOf(first, second, keep), remaining())
            val later = "/local/preview-later.mp3"
            add(later)
            playlistRepository.edit(
                id = id,
                edit = PlaylistEdit.Move(urls = listOf(later), position = MediaPosition(Placement.FIRST)),
                editOptions = PlaylistEditOptions(
                    expectedSortOrder = checkNotNull(playlistRepository.playlist(id)).mediaSort,
                    sortConflictResolution = SortResolution.USE_MANUAL,
                ),
            )
            val reordered = checkNotNull(playlistRepository.contents(id)).media.map { it.url }
            assertEquals(later, reordered.first())
            assertTrue(positions.map { reordered[it - 1] }.toSet() != setOf(first, second))
            val removed = send(
                question = "移除刚才选的两项。",
                selection = """{"operation":"REMOVE","id":"$id","reference":"turn-${proposal.id}","mediaPositions":${JsonArray(positions.map(::JsonPrimitive))}}""",
            )
            assertEquals(JsonPrimitive("APPLIED"), savedPlaylistReceipt(removed).getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(setOf(keep, later), remaining())
            assertTrue(playlistRepository.delete(id = id, expectedName = name, expectedUrls = remaining()))
        }
        checkProposedRemovals()
        for (id in listOf("two", "four")) {
            db.articleDao().innerUpsertArticle(ArticleBean(articleId = id, feedUrl = feed, title = id))
            db.enclosureDao().innerUpdateEnclosure(
                EnclosureBean(articleId = id, url = "https://media.test/$id.mp4", length = 321, type = "video/mp4")
            )
        }
        val recommendedVideos = listOf("three", "one", "two", "four").joinToString {
            """{"articleId":"$it","reason":"Video"}"""
        }
        replies.add(tools(call(id = "episodes", name = "search_articles", arguments = "{}")))
        send(
            question = "推荐四集节目。",
            selection = """{"articles":[$recommendedVideos]}""",
            capabilityId = "articles",
        )
        val addToA = """{"operation":"ADD","name":"Tool A","recommendationPositions":[1,2,3,4],"format":"VIDEO"}"""
        val observed = ConcurrentHashMap<String, JsonObject>()
        val editsBefore = edits.get()
        replies.add(read("before-a", a))
        answerTool { message ->
            val id = message.getValue("tool_call_id").jsonPrimitive.content
            val result = toolData(message)
            val isReplay = observed.putIfAbsent(id, result) != null
            if (isReplay) observed["replayed-$id"] = result
            when (id) {
                "before-a" -> read("before-b", b)
                "before-b" -> tools(call(id = "add-a", name = "edit_playlist", arguments = addToA))
                "add-a" -> if (isReplay) {
                    read("after-a", a)
                } else {
                    val added = result.getValue("facts").jsonArray.last().jsonObject.getValue("addedArticleIds").jsonArray
                    val firstTwo = JsonArray(added.take(2))
                    tools(call(
                        id = "add-b",
                        name = "edit_playlist",
                        arguments = """{"operation":"ADD","name":"Tool B","articleIds":$firstTwo,"format":"VIDEO"}""",
                    ))
                }
                "add-b" -> tools(call(id = "add-a", name = "edit_playlist", arguments = addToA))
                "after-a" -> read("after-b", b)
                else -> reply("")
            }
        }
        val turn = try {
            actionReplies.add("HTTP 503")
            send(question = "把推荐的视频加到 Tool A，再把这次首次进入 A 的前两集视频加到 Tool B，并检查两个列表。", selection = null, expectedStatus = AssistantTurnStatus.FAILED)
        } finally {
            answerTools.set(null)
        }
        fun articles(id: String) = checkNotNull(observed[id]) { "Missing $id. Observed ${observed.keys}; turn ${payload(turn)}" }["media"]?.jsonArray.orEmpty()
            .map { it.jsonObject.getValue("articleId").jsonPrimitive.content }
        assertEquals(listOf("three"), articles("before-a"))
        assertEquals(emptyList(), articles("before-b"))
        assertEquals(listOf("four", "one", "three", "three", "two"), articles("after-a").sorted())
        assertEquals(listOf("one", "two"), articles("after-b").sorted())
        assertEquals(observed.getValue("add-a"), observed.getValue("replayed-add-a"))
        val firstEdit = observed.getValue("add-a").getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive(4), firstEdit["added"])
        assertEquals(JsonPrimitive(0), firstEdit["alreadyPresent"])
        assertEquals(listOf("one", "two", "four"), firstEdit.getValue("addedArticleIds").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf(JsonPrimitive("three")), firstEdit.getValue("existingArticleIds").jsonArray.toList())
        assertEquals(JsonPrimitive("NETWORK"), savedPlaylistReceipt(turn)["replyError"])
        val retried = retryReply(turn)
        val receipts = savedRecords(retried).filter { it.capabilityId == "playlists" }
        assertEquals(2, receipts.flatMap { Json.parseToJsonElement(it.payload).jsonObject.getValue("facts").jsonArray }.count { it.jsonObject["operation"] == JsonPrimitive("ADD") })
        assertEquals(2, edits.get() - editsBefore)
        // The following scenarios share a destination containing one episode.
        playlistRepository.edit(id = b, edit = PlaylistEdit.Remove(urls = listOf("https://media.test/two.mp4")))

        fun rename(id: String, from: String, to: String) = tools(call(
            id = id,
            name = "edit_playlist",
            arguments = """{"operation":"RENAME","name":"$from","newName":"$to"}""",
        ))
        val otherDraft = "other-draft"
        playlistRepository.create(id = otherDraft, name = "Draft B", episodes = emptyList())
        replies.add(rename(id = "rename", from = "Tool B", to = "Draft B"))
        answerTool { message ->
            when (message.getValue("tool_call_id").jsonPrimitive.content) {
                "rename" -> {
                    val receipt = toolData(message)
                    val id = receipt.getValue("target").jsonObject.getValue("id")
                    val ref = receipt.getValue("reference")
                    tools(call(
                        id = "undo",
                        name = "edit_playlist",
                        arguments = """{"operation":"RENAME","id":$id,"reference":$ref,"newName":"Tool B"}""",
                    ))
                }
                "undo" -> rename(id = "redo", from = "Tool B", to = "Draft B")
                else -> "HTTP 503"
            }
        }
        val interrupted = try {
            send(
                question = "把 Tool B 改叫 Draft B，撤回改名，然后重做一次。",
                selection = null,
                expectedStatus = AssistantTurnStatus.FAILED,
            )
        } finally {
            answerTools.set(null)
        }
        assertEquals("Draft B", playlistRepository.contents(b)!!.playlist!!.name)
        assertTrue(playlistRepository.delete(id = otherDraft, expectedName = "Draft B", expectedUrls = emptySet()))
        val renames = playlistFacts(interrupted)
        assertEquals(listOf("Draft B", "Tool B", "Draft B"), renames.map { it.jsonObject.getValue("newName").jsonPrimitive.content })
        assertEquals(JsonPrimitive("NETWORK"), savedPlaylistReceipt(interrupted)["replyError"])
        assertEquals(5, edits.get() - editsBefore)
        val explained = retryReply(interrupted)
        assertEquals(AssistantTurnStatus.COMPLETED, explained.status)
        assertEquals(renames, playlistFacts(explained))
        assertEquals(5, edits.get() - editsBefore)

        val completionsBefore = actionReports.size
        replies.add(tools(call(id = "play-missing", name = "edit_playlist", arguments = """{"operation":"PLAY","name":"No such list"}""")))
        answerTool { message ->
            val data = toolData(message)
            when (message.getValue("tool_call_id").jsonPrimitive.content) {
                "play-missing" -> {
                    val outcome = data.getValue("facts").jsonArray.last().jsonObject.getValue("outcome")
                    check(outcome == JsonPrimitive("PLAYLIST_MISSING"))
                    rename(id = "restore-name", from = "Draft B", to = "Tool B")
                }
                "restore-name" -> read("verify-name", b)
                else -> {
                    val name = data.getValue("target").jsonObject.getValue("name").jsonPrimitive.content
                    val first = data.getValue("media").jsonArray.single().jsonObject
                    check(first["position"] == JsonPrimitive(1))
                    val title = first.getValue("title").jsonPrimitive.content
                    reply("""{"kind":"RESULTS","text":${JsonPrimitive("$name 现在有一集《$title》。")},"outputs":{"playlists":{"reference":${data.getValue("reference")}}}}""")
                }
            }
        }
        val direct = try {
            send(question = "播放 No such list。如果找不到，就把 Draft B 恢复成 Tool B 并看一下里面有什么。", selection = null)
        } finally {
            answerTools.set(null)
        }
        val restoredList = playlistRepository.contents(b)!!
        assertEquals("Tool B", restoredList.playlist!!.name)
        val expectedText = "Tool B 现在有一集《${restoredList.media.single().title}》。"
        val savedTurn = checkNotNull(store.turn(id = metadata.id, turnId = direct.id))
        val savedDirect = checkNotNull(payload(savedTurn))
        assertEquals(expectedText, savedTurn.reply)
        assertEquals(JsonPrimitive(b), savedDirect.getValue("playlist").jsonObject["id"])
        val savedFirst = savedDirect.getValue("media").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("one"), savedFirst["articleId"])
        assertEquals(JsonPrimitive(restoredList.media.single().url), savedFirst["url"])
        val facts = playlistFacts(savedTurn)
        assertEquals(listOf("PLAY", "RENAME", "VIEW"), facts.map { it.getValue("operation").jsonPrimitive.content })
        assertEquals(JsonPrimitive("PLAYLIST_MISSING"), facts.first()["outcome"])
        assertEquals(completionsBefore, actionReports.size)

        val conditionalPlay = "播放 Tool A，只有明确启动失败才播放 Tool B。"
        fun playCall(name: String) = call(
            id = name,
            name = "edit_playlist",
            arguments = """{"operation":"PLAY","name":"Tool $name"}""",
        )
        suspend fun checkConditionalPlay(firstResult: PlaylistPlayResult?, expected: List<String>, batch: Boolean) {
            val requested = ConcurrentLinkedQueue<String>()
            startFeedback.set { id ->
                requested.add(id)
                if (id == a) firstResult else PlaylistPlayResult.STARTED
            }
            replies.add(if (batch) tools(playCall("A"), playCall("B")) else tools(playCall("A")))
            answerTools.set { results ->
                val message = results.last()
                val fact = toolData(message).getValue("facts").jsonArray.last().jsonObject
                val outcome = (fact?.get("playback") ?: fact?.get("outcome"))?.jsonPrimitive?.content
                if (message.getValue("tool_call_id") == JsonPrimitive("A") && outcome == "ENDED_BEFORE_START") {
                    tools(playCall("B"))
                } else {
                    reply("播放器反馈 · $outcome")
                }
            }
            val turn = try {
                send(question = if (batch) "依次启动 Tool A 和 Tool B。" else conditionalPlay, selection = null)
            } finally {
                answerTools.set(null)
                startFeedback.set { PlaylistPlayResult.STARTED }
            }
            val stored = store.turn(id = metadata.id, turnId = turn.id)
            val targets = if (expected.size == 1) listOf(a) else listOf(a, b)
            assertEquals(targets, requested.toList())
            val facts = playlistFacts(stored)
            assertEquals(targets, facts.map { it.getValue("targetId").jsonPrimitive.content })
            assertEquals(targets.map { playlistRepository.contents(it)!!.playlist!!.name }, facts.map { it.getValue("playlist").jsonPrimitive.content })
            assertEquals(targets.map { playlistRepository.contents(it)!!.media.first().url.substringAfterLast('/') }, facts.map { it.getValue("file").jsonPrimitive.content })
            assertEquals(expected, facts.map { result ->
                (result["playback"] ?: result.getValue("outcome")).jsonPrimitive.content
            })
            assertEquals("播放器反馈 · ${expected.last()}", turn.reply)
            assertEquals(completionsBefore, actionReports.size)
        }
        checkConditionalPlay(firstResult = PlaylistPlayResult.STARTED, expected = listOf("STARTED", "STARTED"), batch = true)
        checkConditionalPlay(firstResult = PlaylistPlayResult.STARTED, expected = listOf("STARTED"), batch = false)
        checkConditionalPlay(firstResult = PlaylistPlayResult.ENDED_BEFORE_START, expected = listOf("ENDED_BEFORE_START", "STARTED"), batch = false)
        checkConditionalPlay(firstResult = null, expected = listOf("PLAYBACK_OUTCOME_UNKNOWN"), batch = false)

        suspend fun checkUnavailableStartWithFallback() {
            val name = "Fallback playback"
            val otherId = "same-name-playlist"
            playlistRepository.create(id = otherId, name = name, episodes = emptyList())
            val playsBefore = plays.toList()
            replies.add(read(id = "find-episodes", playlistId = a))
            answerTool { message ->
                val report = toolData(message)
                when (message.getValue("tool_call_id").jsonPrimitive.content) {
                    "find-episodes" -> tools(call(
                        id = "create-with-start",
                        name = "edit_playlist",
                        arguments = """{"operation":"CREATE","newName":"$name","articleIds":["three","two"],"format":"AUDIO","play":true,"startArticleId":"two"}""",
                    ))
                    "create-with-start" -> {
                        val receipt = report.getValue("facts").jsonArray
                        check(receipt.first().jsonObject["outcome"] == JsonPrimitive("APPLIED"))
                        check(receipt.last().jsonObject["outcome"] == JsonPrimitive("REQUESTED_START_UNAVAILABLE"))
                        check(receipt.last().jsonObject.getValue("availableStartCount").jsonPrimitive.content.toInt() > 0)
                        check("confirmationRequired" !in report)
                        val target = report.getValue("target").jsonObject.getValue("id")
                        tools(call(
                            id = "try-four",
                            name = "edit_playlist",
                            arguments = """{"operation":"PLAY","id":$target,"reference":${report.getValue("reference")},"startArticleId":"four"}""",
                        ))
                    }
                    "try-four" -> {
                        check(report.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("REQUESTED_START_UNAVAILABLE"))
                        read(id = "read-alternatives", playlistId = report.getValue("target").jsonObject.getValue("id").jsonPrimitive.content)
                    }
                    "read-alternatives" -> {
                        val row = report.getValue("media").jsonArray.single().jsonObject
                        check(row["articleId"] == JsonPrimitive("three"))
                        val target = report.getValue("target").jsonObject.getValue("id")
                        tools(call(
                            id = "play-fallback",
                            name = "edit_playlist",
                            arguments = """{"operation":"PLAY","id":$target,"reference":${report.getValue("reference")},"startMediaPosition":${row.getValue("position")}}""",
                        ))
                    }
                    else -> {
                        check(report.getValue("facts").jsonArray.last().jsonObject["playback"] == JsonPrimitive("STARTED"))
                        reply("已创建列表并从 three 开始播放。")
                    }
                }
            }
            val turn = try {
                send(question = "新建列表，加入 three 和 two 的音频，从 two 开始；没有它就找列表里的 four，再找不到就播 three。", selection = null)
            } finally {
                answerTools.set(null)
            }
            val created = playlistRepository.playlists().single { it.name == name && it.id != otherId }
            val url = "https://media.test/three.mp3"
            assertEquals(playsBefore + url, plays.toList())
            val facts = playlistFacts(store.turn(id = metadata.id, turnId = turn.id))
            assertEquals(listOf("CREATE", "PLAY", "PLAY", "PLAY"), facts.map { it.getValue("operation").jsonPrimitive.content })
            assertEquals(JsonPrimitive("REQUESTED_START_UNAVAILABLE"), facts[1]["outcome"])
            assertEquals(completionsBefore, actionReports.size)
            assertTrue(playlistRepository.delete(id = created.id, expectedName = name, expectedUrls = setOf(url)))
            assertTrue(playlistRepository.delete(id = otherId, expectedName = name, expectedUrls = emptySet()))
        }
        checkUnavailableStartWithFallback()

        suspend fun checkRepeatedCreateAndPlay() {
            val playsBefore = plays.size
            val name = "Created for playback"
            fun arguments(copy: Int) = """{"operation":"CREATE","actionId":"copy-$copy","newName":"$name","articleIds":["three"],"format":"AUDIO","play":true}"""
            val receipts = mutableListOf<JsonObject>()
            replies.add(tools(call(id = "create", name = "edit_playlist", arguments = arguments(1))))
            answerTool { message ->
                receipts.add(toolData(message))
                when (receipts.size) {
                    1 -> tools(call(id = "create", name = "edit_playlist", arguments = arguments(1)))
                    2 -> tools(call(id = "second-copy", name = "edit_playlist", arguments = arguments(2)))
                    else -> reply("两份同名列表都已创建并播放。")
                }
            }
            val turn = try {
                send(question = "创建两份同名同内容的播放列表，分别播放。", selection = null)
            } finally {
                answerTools.set(null)
            }
            assertEquals(receipts.first().getValue("facts"), receipts[1].getValue("facts"))
            assertEquals(receipts.first().getValue("target"), receipts[1].getValue("target"))
            val created = playlistRepository.playlists().filter { it.name == name }
            assertEquals(2, created.size)
            assertEquals("两份同名列表都已创建并播放。", turn.reply)
            val facts = playlistFacts(turn)
            assertEquals(listOf("CREATE", "PLAY", "CREATE", "PLAY"), facts.map { it.jsonObject.getValue("operation").jsonPrimitive.content })
            assertEquals(playsBefore + 2, plays.size)
            for (copy in created) {
                assertTrue(playlistRepository.delete(id = copy.id, expectedName = name, expectedUrls = setOf(plays.last())))
            }
        }
        checkRepeatedCreateAndPlay()

        suspend fun checkMissingTargetWithListingReference() {
            lateinit var reference: String
            replies.add(read(id = "read-source", playlistId = a))
            answerTool { message ->
                val data = toolData(message)
                if (message.getValue("tool_call_id") == JsonPrimitive("read-source")) {
                    check(data.getValue("media").jsonArray.size >= 2)
                    reference = data.getValue("reference").jsonPrimitive.content
                    tools(call(
                        id = "missing-target",
                        name = "edit_playlist",
                        arguments = """{"operation":"ADD","name":"Uncreated target","articleIds":["three"]}""",
                    ))
                } else {
                    check("confirmationRequired" !in data)
                    check(data.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("PLAYLIST_MISSING"))
                    reply("""{"kind":"RESULTS","text":"见下面第2条","outputs":{"playlists":{"reference":${JsonPrimitive(reference)}}}}""")
                }
            }
            val turn = try {
                send(question = "把 Tool A 中的 three 加到 Uncreated target。", selection = null)
            } finally {
                answerTools.set(null)
            }
            val card = checkNotNull(payload(turn))
            assertEquals("见下面第2条", turn.reply)
            assertTrue("media" in card)
            assertTrue(visibleRecords(turn).none { "confirmation" in Json.parseToJsonElement(it.payload).jsonObject })
        }
        checkMissingTargetWithListingReference()

        suspend fun checkStopWhileWaitingForPlayback() {
            val playsBefore = plays.size
            val waiting = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            startFeedback.set {
                waiting.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            replies.add(tools(playCall("A")))
            val stopped = try {
                coroutineScope {
                    val sending = async {
                        send(question = conditionalPlay, selection = null, expectedStatus = AssistantTurnStatus.STOPPED)
                    }
                    withTimeout(5_000) {
                        waiting.await()
                        val inFlight = store.turn(metadata.id, chat.state.value.selected.lastTurnId)
                        assertEquals(JsonPrimitive("OPENING"), inFlight?.let(::savedPlaylistReceipt)?.get("phase"))
                        chat.stop(metadata.id)
                        cancelled.await()
                        sending.await()
                    }
                }
            } finally {
                startFeedback.set { PlaylistPlayResult.STARTED }
            }
            val card = savedPlaylistReceipt(stopped)
            assertEquals(JsonPrimitive("PLAYBACK_OUTCOME_UNKNOWN"), card.getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(JsonPrimitive("STREAM_INTERRUPTED"), card["replyError"])
            val explained = retryReply(stopped)
            assertEquals(AssistantTurnStatus.COMPLETED, explained.status)
            assertEquals(card["facts"], savedPlaylistReceipt(explained)["facts"])
            assertEquals(playsBefore + 1, plays.size)
        }
        checkStopWhileWaitingForPlayback()

        val clear = call(id = "confirm-clear", name = "edit_playlist", arguments = """{"operation":"CLEAR","name":"Tool B"}""")
        val later = call(
            id = "after-confirmation",
            name = "read_playlists",
            arguments = """{"playlistId":"$b"}""",
        )
        replies.add(tools(clear, later))
        answerTools.set { messages ->
            check(toolData(messages.last()).getValue("target").jsonObject["id"] == JsonPrimitive(b))
            reply("清空 B 需要确认。B 现有一项。")
        }
        val pending = try { send(question = "清空 B，同时查看 B。", selection = null) } finally { answerTools.set(null) }
        val confirmation = savedRecords(pending).mapNotNull { Json.parseToJsonElement(it.payload).jsonObject["confirmation"] }.single().jsonObject
        assertEquals(JsonPrimitive("CLEAR"), confirmation.getValue("plan").jsonObject["operation"])
        assertEquals(listOf("one"), playlistRepository.contents(b)!!.media.map { it.articleId })
        assertEquals(6, edits.get() - editsBefore)

        val renamed = CompletableDeferred<Unit>()
        val continuePlanning = CompletableDeferred<Unit>()
        replies.add(rename(id = "stop-after-rename", from = "Tool A", to = "Paused A"))
        answerTool {
            renamed.complete(Unit)
            runBlocking { withTimeout(10_000) { continuePlanning.await() } }
            reply("Done")
        }
        val stopped = try {
            coroutineScope {
                val sending = async {
                    send(question = "把 Tool A 改名为 Paused A，再检查列表。", selection = null, expectedStatus = AssistantTurnStatus.STOPPED)
                }
                try {
                    withTimeout(5_000) { renamed.await() }
                    chat.stop(metadata.id)
                    sending.await()
                } finally {
                    continuePlanning.complete(Unit)
                }
            }
        } finally {
            answerTools.set(null)
        }
        val stoppedCard = savedPlaylistReceipt(stopped)
        assertEquals(JsonPrimitive("STREAM_INTERRUPTED"), stoppedCard["replyError"])
        assertEquals(JsonPrimitive("Paused A"), stoppedCard.getValue("facts").jsonArray.single().jsonObject["newName"])
        chat.loadWindow(id = metadata.id, anchor = stopped.id)
        assertEquals(AssistantTurnStatus.STOPPED, store.turn(metadata.id, stopped.id)?.status)
        val stoppedReply = retryReply(stopped)
        assertEquals(AssistantTurnStatus.COMPLETED, stoppedReply.status)
        assertEquals(stoppedCard["facts"], savedPlaylistReceipt(stoppedReply)["facts"])
        assertEquals(7, edits.get() - editsBefore)

        val hidden = "/unavailable/hidden.mp4"
        val firstUrl = "https://media.test/three.mp4"
        playlistRepository.edit(id = b, edit = PlaylistEdit.Sort(PlaylistMediaSort.MANUAL))
        db.playlistItemDao().appendPlaylistMedia(playlistId = b, url = hidden, articleId = null, createTime = 0)
        editableQueueSource.set(b)
        queueRead.set {
            val source = checkNotNull(playlistRepository.contents(b))
            val visible = source.media.filterNot { it.url == hidden }
            source.copy(playlist = source.playlist!!.copy(count = visible.size), media = visible, queue = QueueIdentity(b))
        }
        var queueAdd = ""
        fun addFirst(callId: String) = tools(call(id = callId, name = "edit_playlist", arguments = queueAdd))
        replies.add(read("identify-episode", a))
        answerTool { message ->
            val id = message.getValue("tool_call_id").jsonPrimitive.content
            val report = toolData(message)
            observed[id] = report
            when (id) {
                "identify-episode" -> tools(call(id = "visible-queue", name = "read_playlists", arguments = """{"queue":true}"""))
                "visible-queue" -> {
                    queueAdd = """{"operation":"ADD","queue":true,"reference":${report.getValue("reference")},"articleIds":["three"],"format":"VIDEO","placement":"FIRST"}"""
                    addFirst("queue-add")
                }
                "queue-add" -> addFirst("unchanged")
                "unchanged" -> {
                    runBlocking {
                        playlistRepository.edit(id = b, edit = PlaylistEdit.Move(urls = listOf(firstUrl), position = MediaPosition(Placement.LAST)))
                        check(playlistRepository.contents(b)!!.media.last().url == firstUrl)
                    }
                    addFirst("after-external-move")
                }
                "after-external-move" -> {
                    runBlocking {
                        check(playlistRepository.contents(b)!!.media.first().url == firstUrl)
                        check(db.playlistItemDao().deletePlaylistMedia(playlistId = b, url = firstUrl) == 1)
                    }
                    addFirst("fresh-add")
                }
                "fresh-add" -> {
                    runBlocking {
                        check(db.playlistItemDao().updatePlaylistMediaArticleId(playlistId = b, url = firstUrl, articleId = "one") == 1)
                    }
                    addFirst("after-owner-change")
                }
                else -> reply("Done")
            }
        }
        try {
            send(question = "把 three 的视频放在当前队列首位；如果其他地方改了队列，重新检查并放到首位。", selection = null)
        } finally {
            answerTools.set(null)
            queueRead.set(null)
            editableQueueSource.set(null)
        }
        fun lastFact(id: String) = observed.getValue(id).getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive(1), observed.getValue("visible-queue").getValue("target").jsonObject["count"])
        assertEquals(listOf(JsonPrimitive("three")), lastFact("queue-add").getValue("addedArticleIds").jsonArray.toList())
        assertEquals(listOf(JsonPrimitive("three")), lastFact("unchanged").getValue("existingArticleIds").jsonArray.toList())
        assertTrue(lastFact("after-external-move").getValue("addedArticleIds").jsonArray.isEmpty())
        assertEquals(listOf(JsonPrimitive("three")), lastFact("after-external-move").getValue("existingArticleIds").jsonArray.toList())
        assertEquals(listOf(JsonPrimitive("three")), lastFact("fresh-add").getValue("addedArticleIds").jsonArray.toList())
        assertTrue(lastFact("after-owner-change").getValue("addedArticleIds").jsonArray.isEmpty())
        assertEquals(listOf(JsonPrimitive("three")), lastFact("after-owner-change").getValue("skippedArticleIds").jsonArray.toList())
        assertEquals(12, edits.get() - editsBefore)
        for ((id, name) in listOf(a to "Paused A", b to "Tool B")) {
            val urls = playlistRepository.contents(id)!!.media.map { it.url }.toSet()
            assertTrue(playlistRepository.delete(id = id, expectedName = name, expectedUrls = urls))
        }
    }

    @Test
    fun copiesReferencedRowsAndSortsSupportedQueues() = runBlocking {
        open()
        val sourceId = "full-season"
        val episodeIds = (1..21).map { "season-episode-$it" }
        for (id in episodeIds) {
            db.articleDao().innerUpsertArticle(ArticleBean(articleId = id, feedUrl = feed, title = id))
            db.enclosureDao().innerUpdateEnclosure(
                EnclosureBean(articleId = id, url = "https://media.test/$id.mp3", length = 1, type = "audio/mpeg")
            )
        }
        val episodes = playlistRepository.resolveEpisodeMedia(articleIds = episodeIds, format = MediaFormat.AUDIO)
        playlistRepository.create(id = sourceId, name = "Season", episodes = episodes)
        replies.add(read(id = "first-page", playlistId = sourceId))
        replies.add(tools(call(id = "last-page", name = "read_playlists", arguments = """{"playlistId":"$sourceId","offset":20}""")))
        val copy = send(
            question = "把 Season 全部二十一集复制到 Season copy。",
            selection = """{"operation":"CREATE","newName":"Season copy","articleIds":${JsonArray(episodeIds.map(::JsonPrimitive))}}""",
        )
        val copyId = payload(copy)!!.getValue("playlist").jsonObject.getValue("id").jsonPrimitive.content
        val copied = checkNotNull(playlistRepository.contents(copyId))
        assertEquals(episodeIds.toSet(), copied.media.map { it.articleId }.toSet())
        playlistRepository.edit(id = sourceId, edit = PlaylistEdit.Sort(PlaylistMediaSort.NEWEST_ADDED))
        val source = checkNotNull(playlistRepository.contents(sourceId))
        suspend fun sortQueue(temporary: Boolean, shuffled: Boolean): JsonObject {
            queueRead.set {
                source.copy(
                    playlist = source.playlist.takeUnless { temporary },
                    queue = QueueIdentity(sourceId),
                    shuffled = shuffled,
                )
            }
            replies.add(readQueue)
            answerTool { message ->
                if (message.getValue("tool_call_id") == JsonPrimitive("q")) {
                    val ref = toolData(message).getValue("reference")
                    tools(call(
                        id = "sort-queue",
                        name = "edit_playlist",
                        arguments = """{"operation":"SORT","queue":true,"reference":$ref,"order":"OLDEST_ADDED"}""",
                    ))
                } else {
                    reply("已检查队列。")
                }
            }
            val turn = try {
                send(question = "把当前队列按最早加入排序。", selection = null)
            } finally {
                answerTools.set(null)
            }
            return savedPlaylistReceipt(turn).getValue("facts").jsonArray.last().jsonObject
        }
        editableQueueSource.set(sourceId)
        try {
            assertEquals(JsonPrimitive("APPLIED"), sortQueue(temporary = true, shuffled = false)["outcome"])
            assertEquals(PlaylistMediaSort.NEWEST_ADDED, playlistRepository.playlist(sourceId)?.mediaSort)
            assertEquals(JsonPrimitive("UNSUPPORTED_SORT_ORDER"), sortQueue(temporary = false, shuffled = true)["outcome"])
            assertEquals(JsonPrimitive("APPLIED"), sortQueue(temporary = false, shuffled = false)["outcome"])
            assertEquals(PlaylistMediaSort.OLDEST_ADDED, playlistRepository.contents(sourceId)!!.playlist?.mediaSort)
        } finally {
            queueRead.set(null)
            editableQueueSource.set(null)
        }
        assertTrue(playlistRepository.delete(id = sourceId, expectedName = "Season", expectedUrls = source.media.map { it.url }.toSet()))
        assertTrue(playlistRepository.delete(id = copyId, expectedName = "Season copy", expectedUrls = copied.media.map { it.url }.toSet()))
    }

    private suspend fun createLargePlaylist(): List<String> {
        playlistRepository.create(id = "pages", name = "Pages", episodes = emptyList())
        // The snapshot exceeds 2 MiB even though an individual library row is small.
        val query = "x".repeat(18 * 1024)
        val urls = (1..123).map { "/local/$it.m4a?token=$query" }
        urls.forEachIndexed { index, url ->
            db.playlistItemDao().appendPlaylistMedia(playlistId = "pages", url = url, articleId = null, createTime = index.toLong())
        }
        return urls
    }

    @Test
    fun largeCardsRetainOriginalRowsAcrossPaging() = runBlocking {
        open()
        playlistRepository.create(id = "new", name = "New", episodes = emptyList())
        val playsBefore = plays.toList()
        val urls = createLargePlaylist()
        val front = showPlaylists("看此列表", """{"name":"Pages","offset":20}""")
        val report = queryReports.last()
        assertEquals(JsonPrimitive(urls.size), report["total"])
        assertEquals(20, report.getValue("media").jsonArray.size)
        assertFalse("token=" in report.toString())
        val preview = payload(store.tail(id = metadata.id, limit = 1).single())!!
        assertTrue("media" !in preview)
        assertEquals(urls.size, preview.getValue("total").jsonPrimitive.content.toInt())
        val saved = payload(front)!!
        assertEquals(20, saved.getValue("media").jsonArray.size)
        assertEquals(JsonPrimitive(20), saved["pageOffset"])
        assertEquals(urls.size, saved.getValue("total").jsonPrimitive.content.toInt())
        assertNotNull(saved["snapshotId"])
        assertEquals(saved, payload(store.window(id = metadata.id, anchor = front.id).turns.first { it.id == front.id }))
        val archived = assertNotNull(store.turn(metadata.id, front.id))
        assertEquals(saved, payload(archived))
        fun rowText(n: Int) = "$n. $n.m4a · $n.m4a"
        val previous = getString(Res.string.nano_previous_page)
        val next = getString(Res.string.nano_next_page)
        val retry = getString(Res.string.nano_retry)
        val readsBefore = attachmentReads.get()
        failAttachmentRead.set(true)
        val vm = app.koin.get<NanoViewModel>()
        chat.newConversation()
        runDesktopComposeUiTest(width = 700, height = 850) {
            val visible = mutableStateOf(true)
            setContent {
                NanoCardHost(conversationId = metadata.id, turns = listOf(archived), viewModel = vm) {
                    LazyColumn {
                        if (visible.value) {
                            nanoContent(
                                turnId = archived.id,
                                content = checkNotNull(archived.content),
                                showFallbackText = true,
                                formatDate = Long::toString,
                                uis = uis,
                                onAction = { error("Pagination dispatched $it") },
                            )
                        }
                    }
                }
            }
            waitUntil { onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
            onNodeWithText(rowText(21)).assertExists()
            onNodeWithText(retry).performScrollTo().performClick()
            waitUntil { onAllNodesWithText(rowText(1)).fetchSemanticsNodes().isNotEmpty() }
            runOnIdle { visible.value = false }
            waitUntil { onAllNodesWithText(rowText(1)).fetchSemanticsNodes().isEmpty() }
            runOnIdle { visible.value = true }
            waitUntil { onAllNodesWithText(rowText(1)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(readsBefore + 2, attachmentReads.get())
            onNodeWithText(rowText(50)).assertExists()
            onNodeWithText(rowText(51)).assertDoesNotExist()
            onNodeWithText(previous).assertIsNotEnabled()
            onNodeWithText(next).performScrollTo().performClick()
            onNodeWithText(rowText(50)).assertDoesNotExist()
            onNodeWithText(rowText(51)).assertExists()
            onNodeWithText(rowText(100)).assertExists()
            onNodeWithText(rowText(101)).assertDoesNotExist()
            onNodeWithText(next).performScrollTo().performClick()
            onNodeWithText(rowText(101)).assertExists()
            onNodeWithText(rowText(123)).assertExists()
            onNodeWithText(next).assertIsNotEnabled()
            onNodeWithText(previous).performScrollTo().performClick()
            onNodeWithText(rowText(51)).assertExists()
            onNodeWithText(previous).performScrollTo().performClick()
            onNodeWithText(rowText(1)).assertExists()
            onNodeWithText(rowText(51)).assertDoesNotExist()
        }
        chat.select(metadata.id)
        assertEquals(front.id, store.metadata(metadata.id)?.lastTurnId)
        showPlaylists("回看刚才的列表", """{"turnId":${front.id}}""")
        assertEquals(JsonPrimitive(front.reply), queryReports.last()["message"])
        playlistRepository.edit(id = "pages", edit = PlaylistEdit.Sort(PlaylistMediaSort.MANUAL))
        playlistRepository.edit(
            id = "pages",
            edit = PlaylistEdit.Move(
                urls = listOf(urls[99]),
                position = MediaPosition(placement = Placement.BEFORE, relativeToMediaUrl = urls[24]),
            ),
        )
        assertEquals(urls[99], playlistRepository.contents("pages")!!.media[24].url)
        send(
            question = "移除第一和第一百项",
            selection = """{"operation":"REMOVE","name":"Pages","reference":"turn-${front.id}","mediaPositions":[1,100]}""",
        )
        assertEquals(urls.drop(1) - urls[99], playlistRepository.contents("pages")!!.media.map { it.url })
        suspend fun checkPlaylistSortSettingsAndExplicitCancel() {
            val ordered = send("用手动列表排序", """{"operation":"SORT_LISTS","listSort":"MANUAL","ascending":false}""")
            assertFalse("ascending" in savedPlaylistReceipt(ordered).getValue("facts").jsonArray.last().jsonObject)
            send("首页按名称排序", """{"operation":"SORT_LISTS","listSort":"NAME","ascending":true}""")
            val home = showPlaylists("查看所有播放列表", "{}")
            assertEquals("查询完成", home.reply)
            val names = payload(store.turn(metadata.id, home.id))!!.getValue("lists").jsonArray.map { it.jsonObject }
            val destination = names.first { it["name"] == JsonPrimitive("New") }.getValue("id").jsonPrimitive.content
            val moved = send(
                "把 Pages 移到 New 的位置，需要就切为手动",
                """{"operation":"MOVE_LIST","id":"pages","toId":"$destination","sortResolution":"USE_MANUAL"}""",
            )
            assertEquals(JsonPrimitive("MOVED"), savedPlaylistReceipt(moved).getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(PlaylistSort.MANUAL, playlistRepository.sortSettings().sortBy)
            val expected = names.map { it.getValue("id").jsonPrimitive.content }.toMutableList()
            val destinationIndex = expected.indexOf(destination)
            expected.remove("pages")
            expected.add(destinationIndex, "pages")
            assertEquals(expected, playlistRepository.playlists().map { it.id })
            val cancel = send(
                "清理 Pages，如果需要清空整个列表就取消", """{"operation":"CLEAR","name":"Pages"}""", """{"option":2}""",
            )
            assertFalse("confirmation" in savedPlaylistReceipt(cancel))
            assertEquals(JsonPrimitive("CANCELLED"), savedPlaylistReceipt(cancel).getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(urls.size - 2, playlistRepository.contents("pages")!!.media.size)
        }
        suspend fun checkFallbackAndFailedPlaybackReceipt() {
            val playsBefore = plays.toList()
            val unavailable = send("从原来的第一项播放", """{"operation":"PLAY","id":"pages","reference":"turn-${front.id}","startMediaPosition":1}""")
            assertEquals(JsonPrimitive("REQUESTED_START_UNAVAILABLE"), savedPlaylistReceipt(unavailable).getValue("facts").jsonArray.last().jsonObject["outcome"])
            val play = send(
                "改从现在的第25项起播", """{"operation":"PLAY","id":"pages","startMediaPosition":25}""",
                "HTTP 503", expectedStatus = AssistantTurnStatus.FAILED,
            )
            assertEquals(JsonPrimitive("NETWORK"), savedPlaylistReceipt(play)["replyError"])
            assertEquals(JsonPrimitive("STARTED"), savedPlaylistReceipt(play).getValue("facts").jsonArray.last().jsonObject["playback"])
            assertEquals("模型回执 · STARTED", retryReply(play).reply)
            assertFalse("token=" in actionReports.last().toString())
            assertEquals(playsBefore + urls[25], plays.toList())
        }
        checkFallbackAndFailedPlaybackReceipt()
        checkPlaylistSortSettingsAndExplicitCancel()
        assertEquals(playsBefore + urls[25], plays.toList())
    }

    @Test
    fun largeCardsRetainOriginalRowsAfterReopening() = runBlocking {
        open()
        val urls = createLargePlaylist()
        replies.add(read(id = "count", playlistId = "pages"))
        answerTool { reply("列表里有 123 项。") }
        val countOnly = send(question = "这个列表有多少项？", selection = null)
        assertEquals("列表里有 123 项。", countOnly.reply)
        val front = showPlaylists(question = "看此列表", lookup = """{"name":"Pages","offset":20}""")
        val saved = assertNotNull(payload(front))
        assertEquals(20, saved.getValue("media").jsonArray.size)
        chat.close().join()
        val path = dir.resolve("chat.db").path
        BundledSQLiteDriver().open(path).use { connection ->
            val columns = "$CONVERSATION_ID_COLUMN, $ATTACHMENT_ID_COLUMN"
            connection.prepare(
                "SELECT $columns FROM $CONVERSATION_ATTACHMENT_TABLE_NAME " +
                        "EXCEPT SELECT $columns FROM $CONVERSATION_ATTACHMENT_REFERENCE_TABLE_NAME LIMIT 1"
            ).use { rows -> assertFalse(rows.step(), "Found an attachment without a message reference") }
        }
        val reopened = RoomConversationStore(codec = codec, path = { path })
        try {
            reopened.open()
            assertNull(payload(reopened.turn(id = metadata.id, turnId = countOnly.id)))
            val card = assertNotNull(payload(reopened.turn(id = metadata.id, turnId = front.id)))
            assertEquals(saved, card)
            val snapshotId = card.getValue("snapshotId").jsonPrimitive.content
            val snapshot = assertNotNull(reopened.attachment(conversationId = metadata.id, id = snapshotId))
            val media = Json.parseToJsonElement(snapshot).jsonObject.getValue("media").jsonArray
            assertEquals(urls, media.map { it.jsonObject.getValue("url").jsonPrimitive.content })
        } finally {
            reopened.close()
        }
    }

    @Test
    fun enumeratingHistoricalCardsDoesNotPresentTheToolPreviewAsTheDisplayRange() = runBlocking<Unit> {
        open()
        createLargePlaylist()
        replies.add(tools(call(
            id = "create", name = "edit_playlist", arguments = """{"operation":"CREATE","newName":"Independent"}""",
        )))
        answerTool { message ->
            if (message.getValue("tool_call_id").jsonPrimitive.content == "create") {
                tools(call(id = "show", name = "read_playlists", arguments = """{"playlistId":"pages","offset":20}"""))
            } else {
                val reference = toolData(message).getValue("reference")
                reply("""{"kind":"RESULTS","text":"查询完成","outputs":{"playlists":{"reference":$reference}}}""")
            }
        }
        val shown = send(question = "创建一个空列表，再显示 Pages。", selection = null)
        replies.add(tools(call(
            id = "enumerate", name = "read_playlists", arguments = """{"turnId":${shown.id}}""",
        )))
        answerTool { message ->
            val data = toolData(message)
            if (message.getValue("tool_call_id").jsonPrimitive.content == "enumerate") {
                val card = data.getValue("cards").jsonArray.map { it.jsonObject }
                    .single { it["total"] == JsonPrimitive(123) }
                check("initialCardRange" !in card)
                tools(call(
                    id = "card", name = "read_playlists",
                    arguments = """{"turnId":${shown.id},"cardId":${card.getValue("cardId")}}""",
                ))
            } else {
                check(data.getValue("initialCardRange") == JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(50))))
                check(data.getValue("media").jsonArray.first().jsonObject["position"] == JsonPrimitive(21))
                reply("卡片初始显示第 1–50 项，工具预览从第 21 项开始。")
            }
        }
        try {
            val done = send(question = "查看上一条消息里的卡片。", selection = null)
            assertEquals("卡片初始显示第 1–50 项，工具预览从第 21 项开始。", done.reply)
        } finally {
            answerTools.set(null)
        }
    }

    @Test
    fun unavailableSnapshotsLeaveTheModelFreeToReadCurrentRows() = runBlocking {
        open()
        val urls = createLargePlaylist()
        val front = showPlaylists(question = "看此列表", lookup = """{"name":"Pages","offset":20}""")
        val saved = assertNotNull(payload(front))
        val snapshotId = saved.getValue("snapshotId").jsonPrimitive.content
        val truncated = JsonObject(saved + ("pageOffset" to JsonPrimitive(0))).toString()
        for (damaged in listOf("not json", "{}", truncated, null)) {
            BundledSQLiteDriver().open(dir.resolve("chat.db").path).use { connection ->
                val sql = if (damaged == null) {
                    "DELETE FROM $CONVERSATION_ATTACHMENT_TABLE_NAME WHERE $ATTACHMENT_ID_COLUMN = ?"
                } else {
                    "UPDATE $CONVERSATION_ATTACHMENT_TABLE_NAME SET $CONTENT_COLUMN = ? WHERE $ATTACHMENT_ID_COLUMN = ?"
                }
                connection.prepare(sql).use { statement ->
                    if (damaged == null) {
                        statement.bindText(1, snapshotId)
                    } else {
                        statement.bindText(1, damaged)
                        statement.bindText(2, snapshotId)
                    }
                    statement.step()
                }
            }
            replies.add(tools(call(
                id = "history", name = "read_playlists", arguments = """{"turnId":${front.id}}""",
            )))
            answerTool { message ->
                when (message.getValue("tool_call_id").jsonPrimitive.content) {
                    "history" -> {
                        check("SNAPSHOT_UNAVAILABLE" in message.getValue("content").toString())
                        tools(call(
                            id = "copy", name = "edit_playlist",
                            arguments = """{"operation":"CREATE","newName":"Unavailable copy","sourceRows":[{"reference":"turn-${front.id}","position":100}]}""",
                        ))
                    }
                    "copy" -> {
                        check("SNAPSHOT_UNAVAILABLE" in message.getValue("content").toString())
                        read(id = "current", playlistId = "pages")
                    }
                    else -> {
                        check(toolData(message)["total"] == JsonPrimitive(urls.size))
                        reply("旧卡不可读，当前列表有 123 项。")
                    }
                }
            }
            try {
                val done = send(question = "复制旧卡第 100 项，失败后查一下当前列表。", selection = null)
                assertEquals("旧卡不可读，当前列表有 123 项。", done.reply)
                assertNull(payload(done))
            } finally {
                answerTools.set(null)
            }
        }
        assertFalse(playlistRepository.playlists().any { it.name == "Unavailable copy" })
        assertEquals(urls, playlistRepository.contents("pages")!!.media.map { it.url })
    }

}
