package com.skyd.podaura.nano.model.repository.conversation

import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantRuntime
import com.skyd.podaura.nano.core.UnreadableContext
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.compactForStorage
import com.skyd.podaura.nano.model.bean.conversation.AssistantConversationsState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.AssistantTurnStatus
import com.skyd.podaura.nano.model.bean.conversation.ConversationCardView
import com.skyd.podaura.nano.model.bean.conversation.ConversationPosition
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageException
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import com.skyd.podaura.nano.model.bean.conversation.ConversationWorkspace
import com.skyd.podaura.nano.model.bean.conversation.canBackUpAndStartOver
import com.skyd.podaura.nano.settings.AssistantSettingsRepository
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private val turnExecution =
        ConversationTurnExecution(modelRequests = modelRequests, capabilities = capabilities)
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
    private val writer = ConversationWriter(store)
    private val pending = ConversationPendingChanges(saveClock)
    private val flushSignals = Channel<Unit>(Channel.CONFLATED)
    private val flushJob: Job
    private val runs = mutableMapOf<Uuid, ConversationGeneration>()

    private data class Continuation(val turnId: Long, val job: Job)

    private val continuations = mutableMapOf<Uuid, Continuation>()

    sealed interface Notice {
        data class Rejected(val conversationId: Uuid, val error: AssistantFailure) : Notice
        data class Accepted(val conversationId: Uuid, val editorId: String, val revision: Long) :
            Notice

    }

    init {
        scope.launch { writes.withLock { initialize() } }
        flushJob = scope.launch { runFlushLoop() }
    }

    private suspend fun CoroutineScope.runFlushLoop() {
        while (isActive) {
            val waitMillis = stateMutex.withLock {
                if (state.value.storage == ConversationStorageState.READY) {
                    pending.nextDueDelayMillis()
                } else {
                    null
                }
            }
            when {
                waitMillis == null -> {
                    if (flushSignals.receiveCatching().isClosed) break
                }

                waitMillis > 0L -> {
                    val signal = withTimeoutOrNull(waitMillis.milliseconds) {
                        flushSignals.receiveCatching()
                    }
                    if (signal?.isClosed == true) break
                }

                else -> writes.withLock {
                    if (state.value.storage == ConversationStorageState.READY) {
                        val ids = stateMutex.withLock { pending.dueIds() }
                        for (id in ids) {
                            if (!flush(id)) break
                        }
                    }
                }
            }
        }
    }

    private fun signalFlush() {
        flushSignals.trySend(Unit)
    }

    private suspend fun initialize(open: suspend () -> Unit = store::open): Boolean {
        if (initialized) return true
        stateMutex.withLock {
            if (closing) return false
            mutableState.value = state.value.copy(storage = ConversationStorageState.LOADING)
        }
        return try {
            open()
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
            signalFlush()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            initialized = false
            val storage = (failure as? ConversationStorageException)?.state
                ?: ConversationStorageState.OPEN_FAILED
            stateMutex.withLock {
                val unavailable = storage.canBackUpAndStartOver && store !is ConversationBackup
                mutableState.value = state.value.copy(
                    storage = if (unavailable) ConversationStorageState.OPEN_FAILED else storage,
                )
            }
            false
        }
    }

    internal suspend fun backUpAndStartOver(directory: PlatformFile) = writes.withLock {
        if (store !is ConversationBackup || !state.value.storage.canBackUpAndStartOver) {
            return@withLock false
        }
        withContext(NonCancellable) {
            initialize { store.backUpAndStartOver(directory) }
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
            signalFlush()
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
        fun editLocked(current: AssistantSessionState): Boolean {
            val change = pending.stageDraft(
                metadata = current,
                text = text,
                editorId = editorId,
                revision = revision,
                selectionStart = selectionStart,
                selectionEnd = selectionEnd,
            ) ?: return false
            projectPendingLocked(change)
            signalFlush()
            return true
        }

        stateMutex.withLock {
            editableMetadataLocked(id)?.let { return editLocked(it) }
        }
        return writes.withLock {
            val stored = readStorage(id) { store.metadata(id) } ?: return@withLock false
            stateMutex.withLock { editLocked(editableMetadataLocked(id) ?: stored) }
        }
    }

    private fun editableMetadataLocked(id: Uuid): AssistantSessionState? =
        pending[id]?.metadata ?: state.value.selected.takeIf { it.id == id }

    suspend fun updatePosition(id: Uuid, position: ConversationPosition) = stateMutex.withLock {
        val current = editableMetadataLocked(id) ?: return@withLock
        projectPendingLocked(pending.stagePosition(metadata = current, position = position))
        signalFlush()
    }

    suspend fun recordCardView(id: Uuid, view: ConversationCardView) = stateMutex.withLock {
        val current = editableMetadataLocked(id) ?: return@withLock
        projectPendingLocked(pending.stageCardView(metadata = current, view = view))
        signalFlush()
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
        val (run, continuation) = stateMutex.withLock { runs[id] to continuations[id] }
        if ((run != null || continuation != null) && !stopReplyConfirmed) {
            return@withLock false
        }
        stateMutex.withLock { run?.valid = false }
        run?.job?.cancel()
        continuation?.job?.cancel()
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
        val (run, continuation) = stateMutex.withLock {
            runs[id]?.also { it.valid = false } to continuations[id]?.job
        }
        run?.job?.cancel()
        continuation?.cancel()
        if (run == null) {
            return
        }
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
        val (running, continuing) = stateMutex.withLock {
            (id in runs) to continuations[id]?.turnId
        }
        if (continuing != null && continuing == retryTurnId) {
            return@withLock true
        }
        if (running || continuing != null) {
            return@withLock reject(id, AssistantError.GENERATION_LIMIT)
        }
        if (stateMutex.withLock { runs.size + continuations.size >= AssistantLimits.GENERATIONS }) {
            return@withLock reject(id, AssistantError.GENERATION_LIMIT)
        }
        val retry = retryTurnId?.let { target ->
            if (target != current.lastTurnId) return@withLock false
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
        if (current.editorId != editorId || current.draftRevision != revision) {
            return@withLock reject(id, AssistantError.STALE_INPUT)
        }
        val question = retry?.question ?: current.draft.trim()
        val submittedViews = (retry?.cardViews ?: current.position.cardViews).toList()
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
                val acceptedTurn = writes.withLock {
                    val latest = metadata(id) ?: return@withLock null
                    if (!stateMutex.withLock { run.valid && runs[id] === run } || !ready()) return@withLock null
                    val turn = AssistantSessionTurn(
                        id = retry?.id ?: (latest.lastTurnId + 1),
                        question = question,
                        cardViews = submittedViews,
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
                    if (!commit(
                            metadata = next,
                            turn = turn,
                            consumedCardViews = if (retry == null) submittedViews.toSet() else emptySet(),
                        )
                    ) {
                        return@withLock null
                    }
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
                    turn
                }
                if (acceptedTurn == null) return
                val tools =
                    ConversationToolTurn(conversationId = id) { slot, content, originId, updateOrigin ->
                        checkpointTool(
                            id = id,
                            run = run,
                            slot = slot,
                            content = content,
                            originId = originId,
                            updateOrigin = updateOrigin,
                        )
                    }
                val completed = turnExecution.stream(
                    access = Access(id),
                    generation = run,
                    turn = acceptedTurn,
                    tools = tools,
                    connection = connection,
                ) { event ->
                    if (event is AssistantRunEvent.Failed && stateMutex.withLock { run.checkpoints.isNotEmpty() }) {
                        // Finish the turn and recover its saved operation in the same write.
                        throw AssistantException(event.error)
                    }
                    val terminal =
                        event is AssistantRunEvent.Completed || event is AssistantRunEvent.Failed
                    update(id = id, run = run, event = event)
                    if (terminal) writes.withLock { flush(id) }
                    !terminal && stateMutex.withLock { run.valid }
                }
                if (!completed) {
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
            val updatedCheckpoints = run.checkpoints.toMutableMap().apply { put(slot, content) }
            val nextContent = AssistantReplyContent(
                parts = emptyList(),
                kind = AssistantAnswerKind.RESULTS,
                text = "",
                savedResults = updatedCheckpoints.values.toList(),
            ).compactForStorage()
            nextContent.requireStoredSize()
            run.checkpoints.clear()
            updatedCheckpoints.keys.zip(nextContent.savedResults).forEach { (key, value) ->
                run.checkpoints[key] = value
            }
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

        suspend fun launchContinuation() {
            val (turnId, next) = continuation ?: return
            stateMutex.withLock {
                if (id in continuations) return@withLock
                if (closing) {
                    reject(id, AssistantError.UNAVAILABLE)
                    return@withLock
                }
                if (id in runs || runs.size + continuations.size >= AssistantLimits.GENERATIONS) {
                    reject(id, AssistantError.GENERATION_LIMIT)
                    return@withLock
                }
                val job = capabilityScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        // The registering writer must leave before this continuation can write.
                        writes.withLock { }
                        next()
                    } finally {
                        withContext(NonCancellable) {
                            stateMutex.withLock {
                                continuations.remove(id)
                                publishRunningLocked()
                            }
                        }
                    }
                }
                continuations[id] = Continuation(turnId = turnId, job = job)
                publishRunningLocked()
            }
        }

        override val scope get() = capabilityScope
        override suspend fun attachment(attachmentId: String) =
            attachment(conversationId = id, id = attachmentId)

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

        override suspend fun cardViewsByTurn(throughTurnId: Long, limit: Int, afterTurnId: Long) =
            readStorage(id) {
                store.cardViewsByTurn(
                    id = id,
                    throughTurnId = throughTurnId,
                    limit = limit,
                    afterTurnId = afterTurnId,
                )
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
            val saved = writer.updateTurns(id = id, turns = turns)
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
                turnExecution.resume(
                    access = this,
                    turn = turn,
                    data = data,
                    compactData = compactData,
                ) { done ->
                    val metadata = metadata(id)
                    if (metadata?.lastTurnId == done.id) {
                        commit(metadata = metadata.copy(lastStatus = done.status), turn = done)
                    } else {
                        updateTurns(listOf(done))
                    }
                }
            }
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
        signalFlush()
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
        capturedChange: PendingConversationChange? = null,
        consumedCardViews: Set<ConversationCardView> = emptySet(),
    ): Boolean {
        val captured = capturedChange ?: stateMutex.withLock { pending[metadata.id] }
        val writing = pending.prepare(
            metadata = metadata,
            captured = captured,
            consumedCardViews = consumedCardViews,
        )
        val writingTurn = turn ?: captured?.turn
        val saved = writer.commit(
            metadata = writing,
            turn = writingTurn,
            workspace = workspaceUpdate,
            updatedTurns = updatedTurns,
        )
        if (!saved) {
            storageFailure(metadata.id)
            return false
        }
        stateMutex.withLock {
            val merged = pending.committed(
                writing = writing,
                turn = writingTurn,
                captured = captured,
                consumedCardViews = consumedCardViews,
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
                    state.value.withUpdatedTurns(id = metadata.id, updates = updatedTurns)
            }
        }
        return true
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
            continuations.values.forEach { it.job.cancel() }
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
        mutableState.value = state.value.copy(runningIds = runs.keys + continuations.keys)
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

    internal suspend fun attachment(conversationId: Uuid, id: String) =
        store.attachment(conversationId, id)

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
            flushJob.cancel()
            flushSignals.close()
            flushJob.join()
            val jobs = stateMutex.withLock {
                closing = true
                (runs.values.mapNotNull { it.job } + continuations.values.map { it.job }).also { jobs ->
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
