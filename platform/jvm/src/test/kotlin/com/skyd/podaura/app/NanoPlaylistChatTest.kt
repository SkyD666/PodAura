package com.skyd.podaura.app

import androidx.compose.foundation.lazy.LazyColumn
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
import com.skyd.podaura.api.model.bean.download.AssistantDownloadArticle
import com.skyd.podaura.api.model.bean.download.AssistantDownloadAttachment
import com.skyd.podaura.api.model.bean.download.AssistantDownloadReceipt
import com.skyd.podaura.api.model.bean.download.AssistantDownloadTarget
import com.skyd.podaura.api.model.bean.download.AttachmentMediaKind
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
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
import com.skyd.podaura.api.model.repository.IAssistantDownloadRepository
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.di.initKoin
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.instance
import com.skyd.podaura.nano.core.AssistantCompletionRequest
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
import com.skyd.podaura.nano.model.repository.conversation.AssistantConversationRepository
import com.skyd.podaura.nano.model.repository.conversation.ConversationStore
import com.skyd.podaura.nano.model.repository.conversation.RoomConversationStore
import com.skyd.podaura.nano.settings.AssistantSettingsRepository
import com.skyd.podaura.nano.ui.AssistantCapabilityUi
import com.skyd.podaura.nano.ui.nanoContent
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    private val failLibrary = AtomicBoolean(false)
    private val libraryReads = AtomicInteger()
    private val contentReads = AtomicInteger()
    private val submissions = ConcurrentLinkedQueue<List<AssistantDownloadTarget>>()
    private val edits = AtomicInteger()
    private val feed = "https://feed.test/rss"
    private val metadata = AssistantSessionState(title = "Fixture", lastTurnId = 1, lastStatus = AssistantTurnStatus.COMPLETED)
    private val queueRead = AtomicReference<(suspend () -> PlaylistContents?)?>(null)
    private val editableQueueSource = AtomicReference<String?>(null)
    private val beforeReply = AtomicReference<suspend (AssistantCompletionRequest) -> String?>({ null })
    private val readQueue = """{"role":"assistant","tool_calls":[{"id":"q","type":"function","function":{"name":"read_playlists","arguments":"{\"queue\":true}"}}]}"""
    private val chat by lazy { app.koin.get<AssistantConversationRepository>() }
    private val uis get() = app.koin.getAll<AssistantCapabilityUi>()

    private suspend fun open(vararg plugins: NanoPlugin) {
        app = initKoin { modules(nanoAppModule(listOf(articleSearchPlugin, playlistPlugin) + plugins)) }
        server.createContext("/v1/chat/completions") { exchange ->
            val request = Json.parseToJsonElement(exchange.requestBody.bufferedReader().use { it.readText() }).jsonObject
            val messages = request.getValue("messages").jsonArray
            val last = messages.last().jsonObject["content"] as? JsonPrimitive
            val report = last?.content?.takeIf { it.startsWith("{\"verifiedResult\":") }?.let { Json.parseToJsonElement(it).jsonObject }
            val message = if (report == null) {
                if (request["tools"]?.jsonArray.isNullOrEmpty()) {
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
                        val option = actionReplies.peek()?.takeIf { it.startsWith("""{"option":""") }
                        if (option != null) {
                            actionReplies.poll()
                            val receipt = toolData(toolResults.last().jsonObject)
                            val number = Json.parseToJsonElement(option).jsonObject.getValue("option")
                            tools(call(
                                id = "fixture-choice", name = "edit_playlist",
                                arguments = """{"operation":"CHOOSE","reference":${receipt.getValue("reference")},"option":$number}""",
                            ))
                        } else reply("")
                    } else {
                        replies.poll() ?: reply("Unexpected planning call")
                    }
                }
            } else {
                actionReports.add(report)
                val script = actionReplies.poll()
                if (script == "HTTP 503") {
                    exchange.sendResponseHeaders(503, -1)
                    exchange.close()
                    return@createContext
                }
                val fact = report.getValue("verifiedResult").jsonObject.getValue("facts").jsonArray.last().jsonObject
                val outcome = (fact["playback"] ?: fact.getValue("outcome")).jsonPrimitive.content
                reply(script?.let { Json.parseToJsonElement(it).jsonObject.getValue("text").jsonPrimitive.content } ?: "模型回执 · $outcome")
            }
            if (message == "HTTP 503") {
                exchange.sendResponseHeaders(503, -1)
                exchange.close()
                return@createContext
            }
            val reason = if ("tool_calls" in message) "tool_calls" else "stop"
            val body = """{"id":"test","object":"chat.completion","created":0,"model":"test","choices":[{"index":0,"finish_reason":"$reason","message":$message}]}""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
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
            override suspend fun summaries(offset: Int, limit: Int) =
                store.summaries(offset = offset, limit = limit).also {
                    beforeSummaries.getAndSet(null)?.invoke()
                    check(!failSummaries.get())
                }

            override suspend fun commitTurns(id: Uuid, turns: List<AssistantSessionTurn>, metadata: AssistantSessionState?) {
                check(!rejectWrites.get()(turns)) { "Injected receipt write failure" }
                store.commitTurns(id = id, turns = turns, metadata = metadata)
            }
        })
        app.koin.declare<IPlaylistRepository>(object : IPlaylistRepository by playlistRepository {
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
            override suspend fun complete(request: AssistantCompletionRequest, connection: AssistantConnection): String {
                return beforeReply.get()(request) ?: realModel.complete(request = request, connection = local)
            }
            override fun continueFromReceipt(
                request: AssistantTurnRequest,
                receipt: JsonObject,
                compactReceipt: JsonObject?,
                connection: AssistantConnection,
            ): Flow<AssistantRunEvent> = flow {
                val observed = AssistantCompletionRequest(
                    instructions = "",
                    question = request.question,
                    history = request.history,
                    data = receipt,
                )
                val answer = beforeReply.get()(observed)
                if (answer != null) {
                    emit(AssistantRunEvent.ReplyDelta(answer))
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
        app.koin.declare<IAssistantDownloadRepository>(object : IAssistantDownloadRepository by TestDownloads() {
            override suspend fun articlesByIds(articleIds: List<String>) =
                db.articleDao().getArticleWithEnclosureListByIds(articleIds).map { row ->
                    AssistantDownloadArticle(
                        articleId = row.article.articleId, title = row.article.title.orEmpty(), feedUrl = row.article.feedUrl,
                        attachments = row.enclosures.map { file ->
                            AssistantDownloadAttachment(
                                url = file.url, type = file.type, length = file.length,
                                mediaKind = if (file.type?.startsWith("audio/") == true) AttachmentMediaKind.Audio else AttachmentMediaKind.Video,
                            )
                        },
                    )
                }

            override suspend fun submit(
                batchId: String,
                submissionId: String,
                targets: List<AssistantDownloadTarget>,
            ): AssistantDownloadReceipt {
                submissions.add(targets)
                return AssistantDownloadReceipt(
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
                val card = payload(state.selected.turns.single { it.id == turn.id })
                card?.get("text") != null && "replyError" !in card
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
            replies.add(tools(first))
            var step = 0
            answerTool { message ->
                val data = toolData(message)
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
                beforeReply.set { request ->
                    val receipts = request.data.getValue("receipts").jsonArray.map { it.jsonObject }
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
                check(toolData(message).getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("applied"))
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
                check(toolData(message).getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("multipleMatches"))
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
        beforeReply.set { request ->
            val saved = request.data.getValue("receipts").jsonArray.single().jsonObject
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
        val facts = payload(done)!!.getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive(1), facts["episodes"])
        assertEquals(JsonPrimitive(2), facts["added"])
        val copy = playlistRepository.playlists().single { it.name == "Copy" }
        assertEquals(urls.drop(1).toSet(), playlistRepository.contents(copy.id)!!.media.map { it.url }.toSet())
    }

    @Test
    fun playlistConflictsReturnFactsAndDestructiveChangesRequireFreshConsent() = runBlocking {
        open()
        replies.add(readQueue)
        val empty = send("从当前队列移除第二期", """{"operation":"REMOVE","queue":true,"reference":"read-1","mediaPositions":[2]}""")
        assertEquals("模型回执 · emptyQueue", payload(empty)?.get("text")?.jsonPrimitive?.content)
        assertTrue(plays.isEmpty())
        val create = send("新建周末，加入刚才三期，从第二期开始播", """{"operation":"CREATE","newName":"Weekend","recommendationPositions":[1,2,3],"articleFormats":{"three":"AUDIO","one":"VIDEO"},"play":true,"startArticleId":"missing"}""")
        val list = playlistRepository.playlists().single()
        val created = checkNotNull(payload(create))
        val failure = created.getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("requestedStartUnavailable"), failure["outcome"])
        assertEquals(JsonPrimitive(2), failure["availableStartCount"])
        assertEquals(JsonPrimitive(list.id), created.getValue("playlist").jsonObject["id"])
        assertNull(created["confirmation"])
        assertTrue(plays.isEmpty())
        val outOfRange = send("从第三项开始", """{"operation":"PLAY","id":"${list.id}","startMediaPosition":3}""")
        val unavailable = payload(outOfRange)!!.getValue("facts").jsonArray.last().jsonObject
        assertEquals(JsonPrimitive("requestedStartUnavailable"), unavailable["outcome"])
        assertEquals(JsonPrimitive(2), unavailable["availableStartCount"])
        val started = send("从第二项开始", """{"operation":"PLAY","id":"${list.id}","startMediaPosition":2}""")
        assertEquals(listOf("https://media.test/one.mp4"), plays.toList())
        assertEquals("模型回执 · STARTED", payload(started)!!.getValue("text").jsonPrimitive.content)
        val missing = send("把第一期加到新清单", """{"operation":"ADD","name":"New","recommendationPositions":[1]}""")
        assertNull(payload(missing)?.get("confirmation"))
        assertEquals(JsonPrimitive("playlistMissing"), payload(missing)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
        assertEquals(1, playlistRepository.playlists().size)
        send("新建并加入", """{"operation":"CREATE","newName":"New","recommendationPositions":[1],"ifNameAbsent":true}""")
        assertEquals(2, playlistRepository.playlists().size)
        assertEquals(list.id, payload(store.turn(metadata.id, create.id))!!.getValue("playlist").jsonObject.getValue("id").jsonPrimitive.content)
        send("周末按最近加入排序", """{"operation":"SORT","name":"Weekend","order":"NEWEST_ADDED"}""")
        val view = showPlaylists("看看周末列表", """{"name":"Weekend"}""")
        val originalUrls = playlistRepository.contents(list.id)!!.media.map { it.url }
        val move = """{"operation":"MOVE","id":"${list.id}","reference":"turn-${view.id}","mediaPositions":[1],"placement":"LAST" """
        val conflict = send("把第一项移到最后", "$move}")
        assertEquals(JsonPrimitive("sortConflict"), payload(conflict)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
        val stale = send("排序还是最早加入就改为手动", """$move,"sortResolution":"USE_MANUAL","expectedSortOrder":"OLDEST_ADDED"}""")
        assertEquals(JsonPrimitive("targetChanged"), payload(stale)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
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
        val renewed = send("确认", """{"operation":"CHOOSE","reference":"turn-${confirm.id}","option":1}""")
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
                Triple(create, "APPLYING", "editOutcomeUnknown"),
                Triple(missing, "SAVED", "playbackNotRequested"),
                Triple(delete, "OPENING", "playbackOutcomeUnknown"),
            )
            val playlistRecord = Json.decodeFromString<CapabilityRecord>(checkNotNull(codec.content(create.content)))
            val added = Json.parseToJsonElement("""{"operation":"ADD","outcome":"applied","added":2}""").jsonObject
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
                payload = """{"resultId":"terminal","facts":[{"operation":"CHOOSE","outcome":"cancelled"}]}""",
            )
            store.commitTurns(id = metadata.id, turns = listOf(empty.copy(content = codec.content(Json.encodeToString(cancelled)))))
            chat.loadWindow(id = metadata.id, anchor = empty.id)
            val terminal = payload(store.turn(metadata.id, empty.id))!!
            assertEquals(JsonPrimitive("terminal"), terminal["resultId"])
            assertEquals(JsonPrimitive("STREAM_INTERRUPTED"), terminal["replyError"])
            chat.loadWindow(id = metadata.id, anchor = null)
            val current = chat.state.value.selected
            assertTrue(chat.submit(id = current.id, editorId = current.editorId, revision = current.draftRevision, retryTurnId = renewed.id))
        }
        checkInterruptedHistory()
        val noMedia = send("新建并播放没有匹配节目的列表", """{"operation":"CREATE","newName":"No hits","play":true}""")
        assertEquals(
            JsonPrimitive("emptyPlaylist"),
            payload(noMedia)!!.getValue("facts").jsonArray.last().jsonObject["outcome"],
        )
        assertTrue(playlistRepository.playlists().any { it.name == "No hits" })

        suspend fun checkReplyRetry() {
            val failedReply = send("建一个叫 Once 的清单", """{"operation":"CREATE","newName":"Once"}""", "HTTP 503", expectedStatus = AssistantTurnStatus.FAILED)
            assertEquals(JsonPrimitive("NETWORK"), payload(failedReply)!!["replyError"])
            val createdOnce = playlistRepository.playlists().single { it.name == "Once" }.id
            val settings = app.koin.get<AssistantSettingsRepository>()
            settings.save(baseUrl = "https://test.invalid", modelId = "new-test-model", apiKey = "corrected", editing = settings.snapshot())
            val recoveredReply = retryReply(failedReply)
            assertEquals("new-test-model", recoveredReply.source?.modelId)
            assertEquals(JsonPrimitive("模型回执 · applied"), payload(recoveredReply)!!["text"])
            assertEquals(payload(failedReply)!!["facts"], payload(recoveredReply)!!["facts"])
            assertEquals(createdOnce, playlistRepository.playlists().single { it.name == "Once" }.id)
        }
        checkReplyRetry()
        suspend fun checkStorageRetry() {
            val failed = send("新建保留收据", """{"operation":"CREATE","newName":"Write once"}""", "HTTP 503", expectedStatus = AssistantTurnStatus.FAILED)
            rejectWrites.set { turns -> turns.any { it.question == failed.question && payload(it)?.get("text") != null } }
            val retry = try {
                val session = chat.state.value.selected
                assertTrue(chat.submit(id = session.id, editorId = session.editorId, revision = session.draftRevision, retryTurnId = failed.id))
                withTimeout(10_000) {
                    chat.state.first { payload(it.selected.turns.last())?.get("replyError") == JsonPrimitive("CONVERSATION_STORAGE") }.selected.turns.last()
                }
            } finally {
                rejectWrites.set { false }
            }
            assertEquals(JsonPrimitive("模型回执 · applied"), payload(retryReply(retry))!!["text"])
            assertEquals(1, playlistRepository.playlists().count { it.name == "Write once" })
        }
        checkStorageRetry()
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
            val shortSize = payload(short)!!.toString().encodeToByteArray().size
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
            val card = payload(store.turn(metadata.id, turn.id))!!
            assertEquals(url, card.getValue("media").jsonArray.single().jsonObject.getValue("url").jsonPrimitive.content)
            val snapshot = JsonObject(card - setOf("text", "resultId"))
            assertEquals(targetBytes, snapshot.toString().encodeToByteArray().size)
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
        repeat(2) { replies.add(reply(finalEdit)) }
        val rejected = send(
            question = "创建 Final output edit",
            selection = null,
            expectedStatus = AssistantTurnStatus.FAILED,
        )
        assertEquals(AssistantError.INVALID_OUTPUT, rejected.error)
        assertTrue(playlistRepository.playlists().none { it.name == "Final output edit" })
        val noRead = """{"operation":"SORT","queue":true,"order":"OLDEST_ADDED"}"""
        replies.add(tools(call(id = "sort-current", name = "edit_playlist", arguments = noRead)))
        answerTool { message ->
            check(toolData(message).getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("emptyQueue"))
            reply("当前队列为空。")
        }
        try {
            val emptyQueue = send(question = "按最早加入排序当前队列。", selection = null)
            assertEquals(JsonPrimitive("当前队列为空。"), payload(emptyQueue)?.get("text"))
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
                        check(receipt.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("playlistMissing"))
                        check("confirmationRequired" !in receipt)
                        add(callId = "try-backup", name = backup, play = true)
                    }
                    "try-backup" -> {
                        check(receipt.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("playlistMissing"))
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
            assertEquals(JsonPrimitive("已加入备用清单并播放，另建了同名清单。"), payload(turn)?.get("text"))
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
                        check(receipt.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("sortConflict"))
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
            val card = checkNotNull(payload(cancelled))
            assertEquals(JsonPrimitive(created.id), card.getValue("playlist").jsonObject["id"])
            assertEquals(JsonPrimitive(queue.sessionId), card.getValue("queue").jsonObject["sessionId"])
            assertEquals(JsonPrimitive("sortConflict"), card.getValue("facts").jsonArray.last().jsonObject["outcome"])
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
            suspend fun propose(): AssistantSessionTurn {
                replies.add(read("read-proposal", id))
                answerTool { message ->
                    val data = toolData(message)
                    if (message["tool_call_id"] == JsonPrimitive("propose-removal")) {
                        return@answerTool reply("请确认移除列出的条目。")
                    }
                    val positions = data.getValue("media").jsonArray.map { it.jsonObject }
                        .filter { it.getValue("file").jsonPrimitive.content.startsWith("preview-") }
                        .map { it.getValue("position") }
                    val pages = JsonArray(positions.map { position ->
                        JsonObject(mapOf("position" to position, "reference" to data.getValue("reference")))
                    })
                    tools(call(
                        id = "propose-removal",
                        name = "edit_playlist",
                        arguments = """{"operation":"REMOVE","name":"$name","pages":$pages,"proposedRemovalPositions":${JsonArray(positions)}}""",
                    ))
                }
                return try {
                    send(question = "移除文件名以 preview- 开头的条目。", selection = null)
                } finally {
                    answerTools.set(null)
                }
            }
            suspend fun remaining() = checkNotNull(playlistRepository.contents(id)).media.map { it.url }.toSet()
            suspend fun confirm(turn: AssistantSessionTurn) = send(
                question = "确认移除这些条目。",
                selection = """{"operation":"CHOOSE","reference":"turn-${turn.id}","option":1}""",
            )
            val firstProposal = propose()
            val card = checkNotNull(payload(store.turn(metadata.id, firstProposal.id)))
            assertEquals(JsonPrimitive("confirmationRequired"), card.getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(setOf(first, second), card.getValue("media").jsonArray.map { it.jsonObject.getValue("url").jsonPrimitive.content }.toSet())
            assertEquals(setOf(first, second, keep), remaining())
            playlistRepository.edit(id = id, edit = PlaylistEdit.Remove(urls = listOf(first)))
            val stale = confirm(firstProposal)
            assertEquals(JsonPrimitive("targetChanged"), payload(stale)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(setOf(second, keep), remaining())
            val current = propose()
            val later = "/local/preview-later.mp3"
            add(later)
            confirm(current)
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
        assertEquals(JsonPrimitive("NETWORK"), payload(turn)?.get("replyError"))
        val retried = payload(retryReply(turn))!!
        assertEquals(2, retried.getValue("facts").jsonArray.count { it.jsonObject["operation"] == JsonPrimitive("ADD") })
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
        val renames = payload(interrupted)!!.getValue("facts").jsonArray
        assertEquals(listOf("Draft B", "Tool B", "Draft B"), renames.map { it.jsonObject.getValue("newName").jsonPrimitive.content })
        assertEquals(JsonPrimitive("NETWORK"), payload(interrupted)!!["replyError"])
        assertEquals(5, edits.get() - editsBefore)
        val explained = retryReply(interrupted)
        assertEquals(AssistantTurnStatus.FAILED, explained.status)
        assertEquals(renames, payload(explained)!!.getValue("facts").jsonArray)
        assertEquals(5, edits.get() - editsBefore)

        val completionsBefore = actionReports.size
        replies.add(tools(call(id = "play-missing", name = "edit_playlist", arguments = """{"operation":"PLAY","name":"No such list"}""")))
        answerTool { message ->
            val data = toolData(message)
            when (message.getValue("tool_call_id").jsonPrimitive.content) {
                "play-missing" -> {
                    val outcome = data.getValue("facts").jsonArray.last().jsonObject.getValue("outcome")
                    check(outcome == JsonPrimitive("playlistMissing"))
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
        val savedDirect = payload(store.turn(metadata.id, direct.id))!!
        assertEquals(JsonPrimitive(expectedText), savedDirect["text"])
        assertEquals(JsonPrimitive(b), savedDirect.getValue("playlist").jsonObject["id"])
        val savedFirst = savedDirect.getValue("media").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("one"), savedFirst["articleId"])
        assertEquals(JsonPrimitive(restoredList.media.single().url), savedFirst["url"])
        val facts = savedDirect.getValue("facts").jsonArray.map { it.jsonObject }
        assertEquals(listOf("PLAY", "RENAME", "VIEW"), facts.map { it.getValue("operation").jsonPrimitive.content })
        assertEquals(JsonPrimitive("playlistMissing"), facts.first()["outcome"])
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
                val outcome = (fact["playback"] ?: fact.getValue("outcome")).jsonPrimitive.content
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
            val card = payload(store.turn(metadata.id, turn.id))!!
            val targets = if (expected.size == 1) listOf(a) else listOf(a, b)
            assertEquals(targets, requested.toList())
            val facts = card.getValue("facts").jsonArray.map { it.jsonObject }
            assertEquals(targets, facts.map { it.getValue("targetId").jsonPrimitive.content })
            assertEquals(targets.map { playlistRepository.contents(it)!!.playlist!!.name }, facts.map { it.getValue("playlist").jsonPrimitive.content })
            assertEquals(targets.map { playlistRepository.contents(it)!!.media.first().url.substringAfterLast('/') }, facts.map { it.getValue("file").jsonPrimitive.content })
            assertEquals(expected, facts.map { result ->
                (result["playback"] ?: result.getValue("outcome")).jsonPrimitive.content
            })
            assertEquals(JsonPrimitive("播放器反馈 · ${expected.last()}"), card.getValue("text"))
            assertEquals(completionsBefore, actionReports.size)
        }
        checkConditionalPlay(firstResult = PlaylistPlayResult.STARTED, expected = listOf("STARTED", "STARTED"), batch = true)
        checkConditionalPlay(firstResult = PlaylistPlayResult.STARTED, expected = listOf("STARTED"), batch = false)
        checkConditionalPlay(firstResult = PlaylistPlayResult.ENDED_BEFORE_START, expected = listOf("ENDED_BEFORE_START", "STARTED"), batch = false)
        checkConditionalPlay(firstResult = null, expected = listOf("playbackOutcomeUnknown"), batch = false)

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
                        check(receipt.first().jsonObject["outcome"] == JsonPrimitive("applied"))
                        check(receipt.last().jsonObject["outcome"] == JsonPrimitive("requestedStartUnavailable"))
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
                        check(report.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("requestedStartUnavailable"))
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
            val facts = payload(store.turn(metadata.id, turn.id))!!.getValue("facts").jsonArray.map { it.jsonObject }
            assertEquals(listOf("CREATE", "PLAY", "PLAY", "PLAY"), facts.map { it.getValue("operation").jsonPrimitive.content })
            assertEquals(JsonPrimitive("requestedStartUnavailable"), facts[1]["outcome"])
            assertEquals(completionsBefore, actionReports.size)
            assertTrue(playlistRepository.delete(id = created.id, expectedName = name, expectedUrls = setOf(url)))
            assertTrue(playlistRepository.delete(id = otherId, expectedName = name, expectedUrls = emptySet()))
        }
        checkUnavailableStartWithFallback()

        suspend fun checkRepeatedCreateAndPlay() {
            val playsBefore = plays.size
            val name = "Created for playback"
            val arguments = """{"operation":"CREATE","newName":"$name","articleIds":["three"],"format":"AUDIO","play":true}"""
            val receipts = mutableListOf<JsonObject>()
            replies.add(tools(call(id = "create", name = "edit_playlist", arguments = arguments)))
            answerTool { message ->
                receipts.add(toolData(message))
                when (receipts.size) {
                    1 -> tools(call(id = "create", name = "edit_playlist", arguments = arguments))
                    2 -> tools(call(id = "second-copy", name = "edit_playlist", arguments = arguments))
                    else -> reply("两份同名列表都已创建并播放。")
                }
            }
            val turn = try {
                send(question = "创建两份同名同内容的播放列表，分别播放。", selection = null)
            } finally {
                answerTools.set(null)
            }
            assertEquals(receipts.first(), receipts[1])
            val created = playlistRepository.playlists().filter { it.name == name }
            assertEquals(2, created.size)
            val card = checkNotNull(payload(turn))
            assertEquals(JsonPrimitive("两份同名列表都已创建并播放。"), card["text"])
            val facts = card.getValue("facts").jsonArray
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
                    check(data.getValue("facts").jsonArray.last().jsonObject["outcome"] == JsonPrimitive("playlistMissing"))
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
                        assertEquals(JsonPrimitive("OPENING"), payload(inFlight)?.get("phase"))
                        chat.stop(metadata.id)
                        cancelled.await()
                        sending.await()
                    }
                }
            } finally {
                startFeedback.set { PlaylistPlayResult.STARTED }
            }
            val card = payload(stopped)!!
            assertEquals(JsonPrimitive("playbackOutcomeUnknown"), card.getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(JsonPrimitive("STREAM_INTERRUPTED"), card["replyError"])
            val explained = retryReply(stopped)
            assertEquals(AssistantTurnStatus.STOPPED, explained.status)
            assertEquals(card["facts"], payload(explained)!!["facts"])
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
        val stoppedCard = payload(stopped)!!
        assertEquals(JsonPrimitive("STREAM_INTERRUPTED"), stoppedCard["replyError"])
        assertEquals(JsonPrimitive("Paused A"), stoppedCard.getValue("facts").jsonArray.single().jsonObject["newName"])
        chat.loadWindow(id = metadata.id, anchor = stopped.id)
        assertEquals(AssistantTurnStatus.STOPPED, store.turn(metadata.id, stopped.id)?.status)
        val stoppedReply = retryReply(stopped)
        assertEquals(AssistantTurnStatus.STOPPED, stoppedReply.status)
        assertEquals(stoppedCard["facts"], payload(stoppedReply)!!["facts"])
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
            return payload(turn)!!.getValue("facts").jsonArray.last().jsonObject
        }
        editableQueueSource.set(sourceId)
        try {
            assertEquals(JsonPrimitive("applied"), sortQueue(temporary = true, shuffled = false)["outcome"])
            assertEquals(PlaylistMediaSort.NEWEST_ADDED, playlistRepository.playlist(sourceId)?.mediaSort)
            assertEquals(JsonPrimitive("unsupportedSortOrder"), sortQueue(temporary = false, shuffled = true)["outcome"])
            assertEquals(JsonPrimitive("applied"), sortQueue(temporary = false, shuffled = false)["outcome"])
            assertEquals(PlaylistMediaSort.OLDEST_ADDED, playlistRepository.contents(sourceId)!!.playlist?.mediaSort)
        } finally {
            queueRead.set(null)
            editableQueueSource.set(null)
        }
        assertTrue(playlistRepository.delete(id = sourceId, expectedName = "Season", expectedUrls = source.media.map { it.url }.toSet()))
        assertTrue(playlistRepository.delete(id = copyId, expectedName = "Season copy", expectedUrls = copied.media.map { it.url }.toSet()))
    }

    @Test
    fun largeCardsRetainOriginalRowsAcrossPagingAndReopening() = runBlocking {
        open()
        playlistRepository.create(id = "new", name = "New", episodes = emptyList())
        val playsBefore = plays.toList()
        playlistRepository.create(id = "pages", name = "Pages", episodes = emptyList())
        // The snapshot exceeds 2 MiB even though an individual library row is small.
        val query = "x".repeat(18 * 1024)
        val urls = (1..123).map { "/local/$it.m4a?token=$query" }
        urls.forEachIndexed { index, url ->
            db.playlistItemDao().appendPlaylistMedia(playlistId = "pages", url = url, articleId = null, createTime = index.toLong())
        }
        val front = showPlaylists("看此列表", """{"name":"Pages"}""")
        val report = queryReports.last()
        assertEquals(JsonPrimitive(urls.size), report["total"])
        assertEquals(20, report.getValue("media").jsonArray.size)
        assertFalse("token=" in report.toString())
        val preview = payload(store.tail(id = metadata.id, limit = 1).single())!!
        assertTrue("media" !in preview)
        assertEquals(urls.size, preview.getValue("total").jsonPrimitive.content.toInt())
        val full = payload(front)!!
        assertEquals(full, payload(store.window(id = metadata.id, anchor = front.id).turns.first { it.id == front.id }))
        assertEquals(full, payload(store.turn(metadata.id, front.id)))
        val rows = full.getValue("media").jsonArray
        assertEquals(urls, rows.map { it.jsonObject.getValue("url").jsonPrimitive.content })
        fun rowText(n: Int) = "$n. ${rows[n - 1].jsonObject.getValue("title").jsonPrimitive.content} · $n.m4a"
        val previous = getString(Res.string.nano_previous_page)
        val next = getString(Res.string.nano_next_page)
        runDesktopComposeUiTest(width = 700, height = 850) {
            setContent {
                LazyColumn {
                    nanoContent(
                        turnId = front.id, content = checkNotNull(front.content), showFallbackText = true,
                        formatDate = Long::toString, uis = uis, onAction = { error("Pagination dispatched $it") },
                    )
                }
            }
            onNodeWithText(rowText(1)).assertExists()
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
            onNodeWithText(rowText(1)).assertExists()
            onNodeWithText(rowText(51)).assertDoesNotExist()
        }
        assertEquals(front.id, store.metadata(metadata.id)?.lastTurnId)
        playlistRepository.edit(id = "pages", edit = PlaylistEdit.Sort(PlaylistMediaSort.MANUAL))
        playlistRepository.edit(
            id = "pages",
            edit = PlaylistEdit.Move(
                urls = listOf(urls[99]),
                position = MediaPosition(placement = Placement.BEFORE, relativeToMediaUrl = urls[24]),
            ),
        )
        assertEquals(urls[99], playlistRepository.contents("pages")!!.media[24].url)
        val crossPage = send("移除第一和第一百项", """{"operation":"REMOVE","name":"Pages","reference":"turn-${front.id}","mediaPositions":[1,100]}""")
        assertEquals(urls.size - 2, payload(crossPage)!!.getValue("playlist").jsonObject.getValue("count").jsonPrimitive.content.toInt())
        assertEquals(urls.drop(1) - urls[99], playlistRepository.contents("pages")!!.media.map { it.url })
        suspend fun checkPlaylistSortSettingsAndExplicitCancel() {
            val ordered = send("用手动列表排序", """{"operation":"SORT_LISTS","listSort":"MANUAL","ascending":false}""")
            assertFalse("ascending" in payload(ordered)!!.getValue("facts").jsonArray.last().jsonObject)
            send("首页按名称排序", """{"operation":"SORT_LISTS","listSort":"NAME","ascending":true}""")
            val home = showPlaylists("查看所有播放列表", "{}")
            assertEquals("查询完成", home.reply)
            val names = payload(store.turn(metadata.id, home.id))!!.getValue("lists").jsonArray.map { it.jsonObject }
            val destination = names.first { it["name"] == JsonPrimitive("New") }.getValue("id").jsonPrimitive.content
            val moved = send(
                "把 Pages 移到 New 的位置，需要就切为手动",
                """{"operation":"MOVE_LIST","id":"pages","toId":"$destination","sortResolution":"USE_MANUAL"}""",
            )
            assertEquals(JsonPrimitive("MOVED"), payload(moved)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(PlaylistSort.MANUAL, playlistRepository.sortSettings().sortBy)
            val expected = names.map { it.getValue("id").jsonPrimitive.content }.toMutableList()
            val destinationIndex = expected.indexOf(destination)
            expected.remove("pages")
            expected.add(destinationIndex, "pages")
            assertEquals(expected, playlistRepository.playlists().map { it.id })
            val cancel = send(
                "清理 Pages，如果需要清空整个列表就取消", """{"operation":"CLEAR","name":"Pages"}""", """{"option":2}""",
            )
            assertFalse("confirmation" in payload(cancel)!!)
            assertEquals(JsonPrimitive("cancelled"), payload(cancel)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
            assertEquals(urls.size - 2, playlistRepository.contents("pages")!!.media.size)
        }
        suspend fun checkFallbackAndFailedPlaybackReceipt() {
            val playsBefore = plays.toList()
            val unavailable = send("从原来的第一项播放", """{"operation":"PLAY","id":"pages","reference":"turn-${front.id}","startMediaPosition":1}""")
            assertEquals(JsonPrimitive("requestedStartUnavailable"), payload(unavailable)!!.getValue("facts").jsonArray.last().jsonObject["outcome"])
            val play = send(
                "改从现在的第25项起播", """{"operation":"PLAY","id":"pages","startMediaPosition":25}""",
                "HTTP 503", expectedStatus = AssistantTurnStatus.FAILED,
            )
            assertEquals(JsonPrimitive("NETWORK"), payload(play)!!["replyError"])
            assertEquals(JsonPrimitive("STARTED"), payload(play)!!.getValue("facts").jsonArray.last().jsonObject["playback"])
            assertEquals(JsonPrimitive("模型回执 · STARTED"), payload(retryReply(play))!!["text"])
            assertFalse("token=" in actionReports.last().toString())
            assertEquals(playsBefore + urls[25], plays.toList())
        }
        checkFallbackAndFailedPlaybackReceipt()
        checkPlaylistSortSettingsAndExplicitCancel()
        chat.close().join()
        store.open()
        try {
            assertEquals(rows, payload(store.turn(metadata.id, front.id))!!.getValue("media").jsonArray)
            assertEquals(playsBefore + urls[25], plays.toList())
        } finally {
            store.close()
        }
    }

}
