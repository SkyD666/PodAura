package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRequestEvidence
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.core.UnreadableContext
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.SavedToolContent
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.bean.conversation.AssistantConversationsState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationPosition
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageException
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import com.skyd.podaura.nano.model.bean.parts
import com.skyd.podaura.nano.model.bean.withSavedResults
import com.skyd.podaura.nano.settings.AssistantSettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** Application-owned tasks and uncommitted deltas. Disk I/O never holds [stateMutex]. */
class AssistantConversationRepository internal constructor(
    private val modelRequests: ConversationModelRequests,
    private val capabilities: List<ConversationCapability>,
    private val store: ConversationStore = InMemoryConversationStore(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    saveClock: () -> Long = monotonicSaveClock(),
) {
    constructor(
        assistant: AssistantRuntime,
        settings: AssistantSettingsRepository,
        store: ConversationStore = InMemoryConversationStore(),
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        saveClock: () -> Long = monotonicSaveClock(),
    ) : this(
        modelRequests = ConversationModelRequests(runtime = assistant, settings = settings),
        capabilities = emptyList(),
        store = store,
        scope = scope,
        saveClock = saveClock,
    )

    private val mutableState = MutableStateFlow(AssistantConversationsState())
    val state = mutableState.asStateFlow()
    val available: Boolean get() = modelRequests.available
    private val notifications = MutableSharedFlow<Notice>(extraBufferCapacity = 64)
    val notices = notifications.asSharedFlow()

    // Only disk commands take this lock. Input and streaming deltas can arrive during a write.
    private val writes = Mutex()
    private val capabilityJobs = SupervisorJob(scope.coroutineContext[Job])
    private val capabilityScope = CoroutineScope(scope.coroutineContext + capabilityJobs)
    private val stateMutex = Mutex()
    private var closing = false
    private var initialized = false
    private var workspace = ConversationWorkspace()
    private val pending = ConversationPendingChanges(saveClock)
    private val runs = mutableMapOf<Uuid, ConversationGeneration>()

    // Protected by writes, including registration and removal.
    private val continuingTurns = mutableSetOf<Pair<Uuid, Long>>()

    sealed interface Notice {
        data class Rejected(val conversationId: Uuid, val error: AssistantFailure) : Notice
        data class Accepted(val conversationId: Uuid, val editorId: String, val revision: Long) :
            Notice

    }

    init {
        scope.launch { writes.withLock { initialize() } }
        scope.launch {
            while (isActive) {
                delay(100.milliseconds)
                writes.withLock {
                    if (state.value.storage == ConversationStorageState.READY) {
                        val ids = stateMutex.withLock {
                            pending.dueIds()
                        }
                        for (id in ids) {
                            if (!flush(id)) break
                        }
                    }
                }
            }
        }
    }

    private suspend fun initialize(): Boolean {
        if (initialized) return true
        stateMutex.withLock {
            mutableState.value = state.value.copy(storage = ConversationStorageState.LOADING)
        }
        return try {
            store.open()
            workspace = store.workspace()
            val selected = workspace.selectedId?.let { store.metadata(it) }
                ?: store.summaries(offset = 0, limit = 1).firstOrNull()
                    ?.let { store.metadata(it.id) }
                ?: store.blank()
                ?: state.value.selected
            workspace = workspace.copy(selectedId = selected.id)
            store.commit(metadata = selected, workspace = workspace)
            initialized = true
            loadSelected(selected.id)
            refreshSummaries()
            stateMutex.withLock {
                mutableState.value = state.value.copy(storage = ConversationStorageState.READY)
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            initialized = false
            stateMutex.withLock {
                mutableState.value = state.value.copy(
                    storage = (failure as? ConversationStorageException)?.state
                        ?: ConversationStorageState.OPEN_FAILED
                )
            }
            false
        }
    }

    suspend fun retrySave() = writes.withLock {
        if (!initialized) {
            initialize()
            return@withLock
        }
        val ids = stateMutex.withLock { pending.keys.toList() }
        for (id in ids) {
            if (!flush(id)) return@withLock
        }
        try {
            refreshSummaries()
            stateMutex.withLock {
                mutableState.value = state.value.copy(storage = ConversationStorageState.READY)
            }
        } catch (_: Exception) {
            storageFailure()
        }
    }

    suspend fun updateDraft(
        id: Uuid,
        text: String,
        editorId: String,
        revision: Long,
        selectionStart: Int = text.length,
        selectionEnd: Int = selectionStart,
    ): Boolean {
        if (!initialized && !writes.withLock { initialize() }) return false
        if (text.length > AssistantLimits.INPUT_CHARS) return false
        suspend fun edit(current: AssistantSessionState): Boolean = stateMutex.withLock {
            val latest = pending[id]?.metadata ?: current
            if (latest.editorId == editorId && revision <= latest.draftRevision) return@withLock false
            stageLocked(
                metadata = latest.copy(
                    draft = text,
                    editorId = editorId,
                    draftRevision = revision,
                    selectionStart = selectionStart.coerceIn(0, text.length),
                    selectionEnd = selectionEnd.coerceIn(0, text.length),
                ),
                delayMillis = 900,
            )
            true
        }

        val current = stateMutex.withLock {
            pending[id]?.metadata ?: state.value.selected.takeIf { it.id == id }
        }
        return if (current != null) {
            edit(current)
        } else {
            writes.withLock {
                readStorage(id) { store.metadata(id) }?.let { edit(it) } ?: false
            }
        }
    }

    suspend fun updatePosition(id: Uuid, position: ConversationPosition) = stateMutex.withLock {
        val current = pending[id]?.metadata ?: state.value.selected.takeIf { it.id == id }
        ?: return@withLock
        stageLocked(current.copy(position = position, rawPosition = null), delayMillis = 900)
    }

    suspend fun flushPending() = writes.withLock {
        val ids = stateMutex.withLock { pending.keys.toList() }
        for (id in ids) {
            if (!flush(id)) break
        }
    }

    suspend fun select(id: Uuid) = writes.withLock {
        if (!initialize() || state.value.storage != ConversationStorageState.READY) return@withLock
        if (!flush(state.value.selected.id)) return@withLock
        val target = metadata(id) ?: return@withLock
        val next = workspace.copy(selectedId = id)
        if (commit(target, workspaceUpdate = next)) {
            workspace = next
            loadSelected(id)
        }
    }

    suspend fun newConversation(context: AssistantContext? = null): Uuid = writes.withLock {
        if (!initialize() || state.value.storage != ConversationStorageState.READY) return@withLock state.value.selected.id
        if (!flush(state.value.selected.id)) return@withLock state.value.selected.id
        val current = state.value.selected
        val blank = current.takeIf { !it.retained && it.id !in state.value.runningIds }
            ?: readStorage { store.blank() }?.takeUnless { it.id in state.value.runningIds }
        val next = (blank ?: AssistantSessionState()).copy(
            context = (context ?: current.context).snapshot(),
        )
        val nextWorkspace = workspace.copy(selectedId = next.id)
        if (commit(next, workspaceUpdate = nextWorkspace)) {
            workspace = nextWorkspace
            loadSelected(next.id)
        }
        state.value.selected.id
    }

    suspend fun rename(id: Uuid, title: String) = writes.withLock {
        if (!ready()) return@withLock
        val current = metadata(id) ?: return@withLock
        val next = current.copy(
            title = title.trim().take(AssistantLimits.TITLE_CHARS),
            manuallyNamed = true
        )
        if (next.title.isNotEmpty() && commit(next)) refreshSummaries()
    }

    suspend fun resetContext(id: Uuid) = writes.withLock {
        if (!ready()) return@withLock
        val current = metadata(id) ?: return@withLock
        commit(current.copy(context = AssistantContext.Empty))
    }

    suspend fun delete(id: Uuid, stopReplyConfirmed: Boolean = false): Boolean = writes.withLock {
        if (!ready()) return@withLock false
        val run = stateMutex.withLock { runs[id] }
        if (run != null && !stopReplyConfirmed) return@withLock false
        stateMutex.withLock { run?.valid = false }
        run?.job?.cancel()
        try {
            val selected = if (workspace.selectedId == id) {
                store.summaries(offset = 0, limit = 2).firstOrNull { it.id != id }?.id
            } else workspace.selectedId
            val replacement = if (selected == null) {
                store.blank()?.takeUnless { it.id == id || it.id in state.value.runningIds }
                    ?: AssistantSessionState()
            } else null
            val nextWorkspace = workspace.copy(selectedId = selected ?: replacement!!.id)
            withContext(NonCancellable) {
                store.delete(id = id, workspace = nextWorkspace, replacement = replacement)
                workspace = nextWorkspace
                stateMutex.withLock {
                    pending.remove(id)
                    runMetadata.remove(id)
                }
                if (state.value.selected.id == id) loadSelected(nextWorkspace.selectedId!!)
            }
            refreshSummaries()
            true
        } catch (_: Exception) {
            storageFailure()
            false
        }
    }

    suspend fun stop(id: Uuid) {
        val run = stateMutex.withLock {
            runs[id]?.also { it.valid = false }
        } ?: return
        run.job?.cancel()
        withContext(NonCancellable) {
            writes.withLock { finish(id = id, run = run, status = AssistantTurnStatus.STOPPED) }
        }
    }

    /** Preparation owns a slot before resolving credentials, but does not yet acknowledge a send. */
    suspend fun submit(
        id: Uuid,
        editorId: String,
        revision: Long,
        retryTurnId: Long? = null,
    ): Boolean = writes.withLock {
        if (!ready()) return@withLock reject(id, AssistantError.CONVERSATION_STORAGE)
        val current = metadata(id) ?: return@withLock false
        if (stateMutex.withLock { id in runs }) return@withLock reject(
            id,
            AssistantError.GENERATION_LIMIT
        )
        val retry = retryTurnId?.let { target ->
            if (target != current.lastTurnId) return@withLock false
            if ((id to target) in continuingTurns) return@withLock true
            val saved = readStorage(id) { store.turn(id = id, turnId = target) }
                ?: return@withLock false
            val access = Access(id)
            val turn = restoreTurn(access, saved)
            if (access.retrySavedReceipts(turn) ||
                capabilities.any { it.retry(conversation = access, turn = turn) }
            ) {
                access.launchContinuation()
                return@withLock true
            }
            turn.takeIf {
                it.status in setOf(
                    AssistantTurnStatus.FAILED,
                    AssistantTurnStatus.STOPPED,
                    AssistantTurnStatus.INTERRUPTED,
                )
            } ?: return@withLock false
        }
        if (!available || !scope.isActive) return@withLock reject(id, AssistantError.UNAVAILABLE)
        if (stateMutex.withLock { runs.size >= AssistantLimits.GENERATIONS }) {
            return@withLock reject(id, AssistantError.GENERATION_LIMIT)
        }
        if (current.editorId != editorId || current.draftRevision != revision) {
            return@withLock reject(id, AssistantError.STALE_INPUT)
        }
        val question = retry?.question ?: current.draft.trim()
        if (question.isBlank() || question.length > AssistantLimits.INPUT_CHARS) return@withLock false
        val context = (retry?.context ?: current.context).snapshot()
        if (context is UnreadableContext) {
            return@withLock reject(id, AssistantError.SEARCH_CONTEXT_REQUIRED)
        }
        val profile = modelRequests.currentProfile()
        if (profile.configId == null) {
            return@withLock reject(id, AssistantError.CONFIGURATION_REQUIRED)
        }
        val run = ConversationGeneration()

        suspend fun generate() {
            try {
                val connection = modelRequests.connect(profile)
                val accepted = writes.withLock {
                    val latest = metadata(id) ?: return@withLock false
                    if (!stateMutex.withLock { run.valid && runs[id] === run } || !ready()) return@withLock false
                    val turn = AssistantSessionTurn(
                        id = retry?.id ?: (latest.lastTurnId + 1),
                        question = question,
                        context = context,
                        source = profile.replySource(connection),
                    )
                    val clear =
                        retry == null && latest.editorId == editorId && latest.draftRevision == revision
                    val next = latest.copy(
                        draft = if (clear) "" else latest.draft,
                        selectionStart = if (clear) 0 else latest.selectionStart,
                        selectionEnd = if (clear) 0 else latest.selectionEnd,
                        title = if (!latest.manuallyNamed && latest.lastTurnId == 0L) {
                            question.take(AssistantLimits.TITLE_CHARS)
                        } else {
                            latest.title
                        },
                        lastTurnId = turn.id,
                        lastStatus = turn.status,
                        activityAt = now(),
                    )
                    if (!commit(metadata = next, turn = turn)) return@withLock false
                    stateMutex.withLock { run.turn = turn }
                    if (retry == null) {
                        notifications.tryEmit(
                            Notice.Accepted(
                                conversationId = id,
                                editorId = editorId,
                                revision = revision
                            )
                        )
                    }
                    refreshSummaries()
                    true
                }
                if (!accepted) return
                val history = readStorage(id) {
                    store.tail(id = id, limit = AssistantLimits.HISTORY_TURNS + 1)
                }
                val request = run.request(
                    turns = history,
                    question = question,
                    context = context,
                    evidence = capabilityEvidence(id = id, run = run, history = history),
                )
                currentCoroutineContext().ensureActive()
                val turnTimeout = connection.timeouts.turnMillis.milliseconds
                val completed = withTimeoutOrNull(turnTimeout) {
                    modelRequests.run(request = request, connection = connection)
                        .takeWhile { event ->
                            if (event is AssistantRunEvent.Failed && stateMutex.withLock { run.checkpoints.isNotEmpty() }) {
                                // Finish the turn and recover its saved operation in the same write.
                                throw AssistantException(event.error)
                            }
                            val terminal =
                                event is AssistantRunEvent.Completed || event is AssistantRunEvent.Failed
                            update(id = id, run = run, event = event)
                            if (terminal) writes.withLock { flush(id) }
                            !terminal && stateMutex.withLock { run.valid }
                        }.collect()
                    true
                }
                if (completed == null) {
                    val partial = stateMutex.withLock {
                        run.turn?.let { it.content != null || it.reply.isNotEmpty() } == true
                    }
                    throw AssistantException(if (partial) AssistantError.STREAM_INTERRUPTED else AssistantError.TIMEOUT)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val error = (failure as? AssistantException)?.error ?: AssistantError.NETWORK
                withContext(NonCancellable) {
                    writes.withLock {
                        if (run.turn == null) {
                            reject(id, error)
                        } else {
                            finish(
                                id = id,
                                run = run,
                                status = AssistantTurnStatus.FAILED,
                                error = error
                            )
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    try {
                        writes.withLock {
                            finish(
                                id = id,
                                run = run,
                                status = if (run.valid) AssistantTurnStatus.FAILED else AssistantTurnStatus.STOPPED,
                                error = if (run.valid) AssistantError.STREAM_INTERRUPTED else null,
                            )
                        }
                    } finally {
                        stateMutex.withLock {
                            if (runs[id] === run) runs.remove(id)
                            publishRunningLocked()
                        }
                    }
                }
            }
        }
        stateMutex.withLock {
            if (closing) return@withLock false
            runs[id] = run
            run.job = scope.launch { generate() }
            publishRunningLocked()
            true
        }
    }

    private suspend fun update(
        id: Uuid,
        run: ConversationGeneration,
        event: AssistantRunEvent,
    ) = stateMutex.withLock {
        if (runs[id] !== run || !run.valid) return@withLock
        val next = run.update(event) ?: return@withLock
        val current = pending[id]?.metadata ?: runMetadata[id] ?: return@withLock
        stageLocked(
            metadata = current.copy(
                lastStatus = next.status,
                activityAt = if (next.status == AssistantTurnStatus.RUNNING) current.activityAt else now(),
            ),
            turn = next,
            delayMillis = if (next.status == AssistantTurnStatus.RUNNING) 1900 else 0,
        )
    }

    private suspend fun capabilityEvidence(
        id: Uuid,
        run: ConversationGeneration,
        history: List<AssistantSessionTurn>,
    ): List<AssistantRequestEvidence> {
        if (capabilities.isEmpty()) return emptyList()
        val turn = run.turn ?: return emptyList()
        val access = Access(id)
        return capabilities.mapNotNull { capability ->
            capability.evidence(
                conversation = access,
                history = history,
                currentTurnId = turn.id,
                tools = ConversationToolTurn(
                    conversationId = id,
                ) { slot, content, originId, updateOrigin ->
                    checkpointTool(
                        id = id,
                        run = run,
                        slot = slot,
                        content = content,
                        originId = originId,
                        updateOrigin = updateOrigin,
                    )
                },
            )
        }
    }

    private suspend fun checkpointTool(
        id: Uuid,
        run: ConversationGeneration,
        slot: String,
        content: AssistantContent,
        originId: Long?,
        updateOrigin: (AssistantSessionTurn) -> AssistantSessionTurn,
    ) {
        suspend fun stage() = stateMutex.withLock {
            val turn = run.turn
            if (!isCurrentRunLocked(id, run) || turn?.status != AssistantTurnStatus.RUNNING) {
                throw AssistantException(AssistantError.STALE_INPUT)
            }
            val metadata = pending[id]?.metadata ?: checkNotNull(runMetadata[id])
            val nextContent = AssistantReplyContent(
                parts = emptyList(),
                kind = AssistantAnswerKind.RESULTS,
                text = "",
                savedResults = run.checkpoints.toMutableMap()
                    .apply { put(slot, content) }.values.toList(),
            )
            nextContent.requireStoredSize()
            run.checkpoints[slot] = content
            val next = turn.copy(content = nextContent)
            run.turn = next
            stageLocked(metadata = metadata, turn = next, delayMillis = 0)
            metadata to next
        }
        if (originId == null) stage()
        writes.withLock {
            val saved = if (originId == null) {
                flush(id)
            } else {
                val origin = readStorage(id) { store.turn(id = id, turnId = originId) }
                    ?: throw AssistantException(AssistantError.STALE_INPUT)
                val updated = updateOrigin(origin)
                val (metadata, turn) = stage()
                commit(metadata = metadata, turn = turn, updatedTurns = listOf(updated))
            }
            if (!saved) throw AssistantException(AssistantError.CONVERSATION_STORAGE)
            if (!stateMutex.withLock { isCurrentRunLocked(id, run) }) {
                throw AssistantException(AssistantError.STALE_INPUT)
            }
            currentCoroutineContext().ensureActive()
        }
    }

    private fun isCurrentRunLocked(id: Uuid, run: ConversationGeneration) =
        runs[id] === run && run.valid && scope.isActive

    internal suspend fun performAction(id: Uuid, action: AssistantAction): Boolean {
        val capability = capabilities.firstOrNull { it.handles(action) } ?: return false
        val access = Access(id)
        writes.withLock {
            if (ready()) {
                capability.perform(access, action)
            }
            access.launchContinuation()
        }
        return true
    }

    private suspend fun restoreTurn(
        access: ConversationAccess,
        turn: AssistantSessionTurn
    ): AssistantSessionTurn {
        var restored = turn
        for (capability in capabilities) {
            restored = capability.restore(access, restored)
        }
        if (restored == turn) return turn

        val metadata = if (restored.status != turn.status) metadata(access.id) else null
        if (metadata?.lastTurnId == turn.id) {
            commit(metadata = metadata.copy(lastStatus = restored.status), turn = restored)
        } else {
            access.updateTurns(turns = listOf(restored), showOnSaveFailure = true)
        }
        return restored
    }

    private inner class Access(override val id: Uuid) : ConversationAccess {
        private var continuation: Pair<Long, suspend () -> Unit>? = null

        fun launchContinuation() {
            val (turnId, next) = continuation ?: return
            val key = id to turnId
            if (!continuingTurns.add(key)) return
            capabilityScope.launch {
                try {
                    // Register before shutdown can drain jobs, and wait for the registering writer to leave.
                    writes.withLock { }
                    next()
                } finally {
                    withContext(NonCancellable) { writes.withLock { continuingTurns.remove(key) } }
                }
            }
        }

        override val scope get() = capabilityScope

        override suspend fun turn(turnId: Long, allowCached: Boolean): AssistantSessionTurn? {
            if (!allowCached) return readStorage(id) { store.turn(id = id, turnId = turnId) }
            return try {
                store.turn(id = id, turnId = turnId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                state.value.selected.takeIf { it.id == id }?.turns?.firstOrNull { it.id == turnId }
            }
        }

        override suspend fun recentTurns(limit: Int, throughTurnId: Long) = readStorage(id) {
            store.tail(id = id, limit = limit, throughTurnId = throughTurnId)
        }

        override suspend fun recentCapabilityTurns(
            capabilityId: String,
            beforeTurnId: Long,
            limit: Int
        ) = readStorage(id) {
            store.recentCapabilityTurns(
                id = id,
                capabilityId = capabilityId,
                beforeTurnId = beforeTurnId,
                limit = limit
            )
        }

        override suspend fun updateTurns(
            turns: List<AssistantSessionTurn>,
            showOnSaveFailure: Boolean
        ): Boolean {
            turns.forEach { it.content?.requireStoredSize() }
            val saved = try {
                withContext(NonCancellable) { store.commitTurns(id = id, turns = turns) }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (saved || showOnSaveFailure) {
                stateMutex.withLock { mutableState.value = state.value.withUpdatedTurns(id, turns) }
            }
            return saved
        }

        override fun continueFromReceipts(
            turn: AssistantSessionTurn,
            data: JsonObject,
            compactData: JsonObject,
        ) {
            check(continuation == null)
            continuation = turn.id to suspend {
                try {
                    val profile = modelRequests.currentProfile()
                    val connection = modelRequests.connect(profile)
                    val source = profile.replySource(connection)
                    val continuation = continueAction(turn = turn) {
                        it.status == turn.status
                    }
                    val (answer, content) = modelRequests.completeContinuation(
                        connection = connection,
                        data = data,
                        compactData = compactData,
                        continuation = continuation,
                    )
                    write {
                        val current = turn(turn.id)?.takeIf {
                            it.status == turn.status
                        } ?: return@write
                        if (answer.length > AssistantLimits.REPLY_CHARS) {
                            throw AssistantException(AssistantError.INVALID_OUTPUT)
                        }
                        val answered = current.copy(
                            content = content?.withSavedResults(
                                current.content.allParts()
                                    .filterIsInstance<SavedToolContent>()
                            ) ?: current.content,
                            reply = answer,
                            source = source,
                            status = AssistantTurnStatus.COMPLETED,
                            error = null,
                            rawError = null
                        )
                        val done = capabilities.fold(answered) { value, capability ->
                            capability.restore(this@Access, value)
                        }
                        val metadata = metadata(id)
                        if (metadata?.lastTurnId == current.id) {
                            commit(metadata = metadata.copy(lastStatus = done.status), turn = done)
                        } else {
                            updateTurns(listOf(done))
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    reject((failure as? AssistantException)?.error ?: AssistantError.NETWORK)
                }
            }
        }

        override suspend fun continueAction(
            turn: AssistantSessionTurn,
            isCurrent: (AssistantSessionTurn) -> Boolean,
        ): AssistantTurnRequest {
            val resumed = turn(turn.id)?.takeIf(isCurrent)?.content ?: throw AssistantException(
                AssistantError.STALE_INPUT
            )
            val saved: MutableMap<String, AssistantContent> =
                resumed.allParts().mapNotNull { part ->
                    (part as? SavedToolContent)?.toolSlot?.let { it to part }
                }.toMap().toMutableMap()

            suspend fun storePart(
                slot: String,
                content: AssistantContent,
                others: List<AssistantSessionTurn>
            ) {
                val live = turn(turn.id)?.takeIf(isCurrent) ?: throw AssistantException(
                    AssistantError.STALE_INPUT
                )
                val current = others.singleOrNull { it.id == turn.id } ?: live
                val previous = saved[slot]
                if (previous != null && previous !in current.content.allParts()) {
                    throw AssistantException(AssistantError.STALE_INPUT)
                }
                val reply = when (val value = current.content) {
                    is AssistantReplyContent -> value.copy(
                        savedResults = value.savedResults.filterNot { it == previous } + content
                    )

                    else -> AssistantReplyContent(
                        parts = value.parts(),
                        kind = AssistantAnswerKind.RESULTS,
                        text = "",
                        savedResults = listOf(content),
                    )
                }
                if (!updateTurns(others.filterNot { it.id == turn.id } + current.copy(content = reply))) {
                    throw AssistantException(AssistantError.CONVERSATION_STORAGE)
                }
                saved[slot] = content
            }

            val tools = ConversationToolTurn(
                conversationId = id,
                resumed = resumed
            ) { slot, value, origin, update ->
                write {
                    val earlier = origin?.let {
                        turn(it)?.let(update)
                            ?: throw AssistantException(AssistantError.STALE_INPUT)
                    }
                    storePart(slot, value, listOfNotNull(earlier))
                }
            }
            val history =
                recentTurns(limit = AssistantLimits.HISTORY_TURNS, throughTurnId = turn.id - 1)
            val evidence = capabilities.mapNotNull {
                it.evidence(
                    conversation = this,
                    history = history,
                    currentTurnId = turn.id,
                    tools = tools
                )
            }
            val request = ConversationGeneration().request(
                turns = history,
                question = turn.question,
                context = turn.context,
                evidence = evidence
            )
            return request
        }

        override suspend fun refresh(turn: AssistantSessionTurn) = restoreTurn(this, turn)

        override fun reject(error: AssistantFailure) {
            notifications.tryEmit(Notice.Rejected(conversationId = id, error = error))
        }

        override suspend fun <T> write(block: suspend () -> T): T = writes.withLock { block() }
    }

    // At most three metadata rows, no completed conversation cache.
    private val runMetadata = mutableMapOf<Uuid, AssistantSessionState>()

    private suspend fun finish(
        id: Uuid,
        run: ConversationGeneration,
        status: AssistantTurnStatus,
        error: AssistantFailure? = null
    ) {
        val turn = stateMutex.withLock {
            run.turn?.takeIf { runs[id] === run && it.status == AssistantTurnStatus.RUNNING }
        }
        if (turn != null) {
            val terminal = turn.copy(status = status, progress = null, error = error)
            val recovered = if (run.checkpoints.isEmpty()) terminal else {
                capabilities.fold(terminal) { current, capability ->
                    capability.restore(Access(id), current)
                }
            }
            stateMutex.withLock {
                if (runs[id] !== run || run.turn !== turn) return@withLock
                val current = pending[id]?.metadata ?: runMetadata[id] ?: return@withLock
                run.turn = recovered
                stageLocked(
                    metadata = current.copy(lastStatus = recovered.status, activityAt = now()),
                    turn = recovered,
                    delayMillis = 0
                )
            }
        }
        if (state.value.storage == ConversationStorageState.READY) flush(id)
    }

    /** Must hold stateMutex. The first deadline is retained under continuous changes. */
    private fun stageLocked(
        metadata: AssistantSessionState,
        turn: AssistantSessionTurn? = null,
        delayMillis: Long
    ) {
        val next = pending.stage(metadata = metadata, turn = turn, delayMillis = delayMillis)
        projectPendingLocked(next)
    }

    private fun projectPendingLocked(value: PendingConversationChange) {
        mutableState.value = state.value.withPending(value)
    }

    private suspend fun metadata(id: Uuid): AssistantSessionState? =
        stateMutex.withLock { pending[id]?.metadata } ?: readStorage(id) { store.metadata(id) }

    /** Capture version before I/O; reconcile edits made while SQLite was committing. */
    private suspend fun commit(
        metadata: AssistantSessionState,
        turn: AssistantSessionTurn? = null,
        workspaceUpdate: ConversationWorkspace? = null,
        updatedTurns: List<AssistantSessionTurn> = emptyList(),
        publish: (() -> Boolean)? = null,
        capturedChange: PendingConversationChange? = null,
    ): Boolean {
        val captured = capturedChange ?: stateMutex.withLock { pending[metadata.id] }
        val writing = pending.prepare(metadata = metadata, captured = captured)
        val writingTurn = turn ?: captured?.turn
        writingTurn?.content?.requireStoredSize()
        updatedTurns.forEach { it.content?.requireStoredSize() }
        return try {
            withContext(NonCancellable) {
                if (updatedTurns.isEmpty()) {
                    store.commit(
                        metadata = writing,
                        turn = writingTurn,
                        workspace = workspaceUpdate,
                    )
                } else {
                    store.commitTurns(
                        id = metadata.id,
                        turns = updatedTurns + checkNotNull(writingTurn),
                        metadata = writing,
                    )
                }
            }
            stateMutex.withLock {
                if (publish?.invoke() == false) return@withLock false
                val merged = pending.committed(
                    writing = writing,
                    turn = writingTurn,
                    captured = captured,
                )
                if (metadata.id in runs) runMetadata[metadata.id] = merged.copy(turns = emptyList())
                val remaining = pending[metadata.id]
                if (remaining?.turn != null) {
                    projectPendingLocked(remaining)
                } else {
                    projectLocked(metadata = merged, turn = writingTurn)
                }
                if (updatedTurns.isNotEmpty()) {
                    mutableState.value =
                        state.value.withUpdatedTurns(metadata.id, updatedTurns)
                }
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            storageFailure(metadata.id)
            false
        }
    }

    private suspend fun flush(id: Uuid): Boolean {
        val value = stateMutex.withLock { pending[id] } ?: return true
        val success = commit(metadata = value.metadata, capturedChange = value)
        if (success && value.turn?.status != AssistantTurnStatus.RUNNING) {
            try {
                refreshSummaries()
            } catch (_: Exception) {
                storageFailure()
                return false
            }
        }
        return success
    }

    private suspend fun storageFailure(id: Uuid = state.value.selected.id) {
        stateMutex.withLock {
            mutableState.value = state.value.copy(storage = ConversationStorageState.SAVE_FAILED)
            pending.values.forEach { value ->
                projectLocked(
                    metadata = value.metadata.copy(lastStatus = value.turn?.let { AssistantTurnStatus.STOPPED }
                        ?: value.metadata.lastStatus),
                    turn = value.turn?.copy(
                        status = AssistantTurnStatus.STOPPED,
                        progress = null,
                        error = AssistantError.CONVERSATION_STORAGE
                    ),
                )
            }
            runs.values.forEach {
                it.valid = false
                it.job?.cancel()
            }
        }
        notifications.tryEmit(
            Notice.Rejected(
                conversationId = id,
                error = AssistantError.CONVERSATION_STORAGE
            )
        )
    }

    private suspend fun <T> readStorage(
        id: Uuid = state.value.selected.id,
        read: suspend () -> T
    ): T = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        storageFailure(id)
        throw AssistantException(AssistantError.CONVERSATION_STORAGE)
    }

    private suspend fun ready(): Boolean =
        !stateMutex.withLock { closing } && initialize() && state.value.storage == ConversationStorageState.READY

    private fun projectLocked(metadata: AssistantSessionState, turn: AssistantSessionTurn?) {
        mutableState.value = state.value.withConversation(metadata = metadata, turn = turn)
    }

    private fun publishRunningLocked() {
        runMetadata.keys.retainAll(runs.keys)
        mutableState.value = state.value.copy(runningIds = runs.keys.toSet())
    }

    private suspend fun refreshSummaries(offset: Int = state.value.summaryOffset) {
        val values = readStorage { store.summaries(offset = offset, limit = 51) }
        stateMutex.withLock {
            mutableState.value = state.value.copy(
                summaries = values.take(50),
                summaryOffset = offset,
                hasMoreSummaries = values.size > 50
            )
            pending.values.forEach { projectPendingLocked(it) }
        }
    }

    suspend fun loadSummaries(offset: Int) = writes.withLock {
        if (ready()) refreshSummaries(offset.coerceAtLeast(0))
    }

    private suspend fun loadSelected(id: Uuid, anchor: Long? = null) {
        val metadata = metadata(id) ?: return
        val position = metadata.position
        val window = readStorage(id) {
            store.window(
                id = id,
                anchor = anchor ?: position.turnId.takeUnless { position.followLatest })
        }
        val access = Access(id)
        val recovered = window.turns.map { restoreTurn(access, it) }
        stateMutex.withLock {
            val latest = pending[id]?.metadata ?: metadata
            mutableState.value = state.value.copy(
                selected = latest.copy(
                    turns = recovered,
                    lastStatus = recovered.lastOrNull { it.id == latest.lastTurnId }?.status
                        ?: latest.lastStatus,
                    hasBefore = window.hasBefore,
                    hasAfter = window.hasAfter
                ),
                windowRevision = state.value.windowRevision + 1,
            )
            pending[id]?.let { projectPendingLocked(it) }
        }
    }

    suspend fun loadWindow(id: Uuid, anchor: Long?) = writes.withLock {
        if (ready() && state.value.selected.id == id) loadSelected(id = id, anchor = anchor)
    }

    /** Best effort shutdown; periodic bounded saves remain the crash guarantee. */
    fun close(): Job = scope.launch {
        withContext(NonCancellable) {
            val jobs = stateMutex.withLock {
                closing = true
                runs.values.mapNotNull { it.job }.also { jobs ->
                    runs.values.forEach { it.valid = false }
                    jobs.forEach { it.cancel() }
                }
            }
            jobs.joinAll()
            // Let any action already under the write lock finish launching its work before draining it.
            writes.withLock {
                capabilityJobs.complete()
            }
            capabilityJobs.join()
            try {
                writes.withLock {
                    stateMutex.withLock { pending.keys.toList() }.forEach { flush(it) }
                    store.close()
                }
            } catch (_: Exception) {
                storageFailure()
            } finally {
                scope.cancel()
            }
        }
    }

    private fun reject(id: Uuid, error: AssistantFailure): Boolean {
        notifications.tryEmit(Notice.Rejected(conversationId = id, error = error))
        return false
    }

    private fun now() = Clock.System.now().toEpochMilliseconds()
}

private fun monotonicSaveClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}
