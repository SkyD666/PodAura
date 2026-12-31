package com.skyd.podaura.nano.ui.screen.chat

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.skyd.mvi.MviEventListener
import com.skyd.mvi.getDispatcher
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionState
import com.skyd.podaura.nano.model.bean.conversation.ConversationPosition
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import com.skyd.podaura.nano.ui.screen.chat.history.ConversationHistoryPane
import com.skyd.podaura.nano.ui.screen.chat.history.NanoHistoryScreen
import kotlin.uuid.Uuid

@Composable
fun NanoScreen(
    viewModel: NanoViewModel,
    formatDate: (Long) -> String,
    onBack: (() -> Unit)?,
    onSettings: () -> Unit,
    onAction: (conversationId: Uuid, action: AssistantAction) -> Unit,
    onSearch: () -> Unit,
) {
    val uiState by viewModel.viewState.collectAsStateWithLifecycle()
    val state = uiState.session
    val dispatch = viewModel.getDispatcher(viewModel, startWith = null)
    val editor = remember(
        state.id, uiState.conversations.storage == ConversationStorageState.LOADING
    ) {
        ConversationEditor(state)
    }
    var followLatest by editor.followLatest
    var input by editor.input
    val editorId = editor.id
    var inputRevision by editor.revision
    var error by remember(state.id) { mutableStateOf<AssistantFailure?>(null) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    fun hideKeyboard() {
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    fun back() {
        if (keyboardVisible) hideKeyboard() else dispatch(NanoIntent.Back)
    }

    // Consume the completed back gesture before navigation can remove the chat page.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = keyboardVisible,
        onBackCompleted = ::hideKeyboard,
    )

    // MviEventListener keeps its first callback; resolve the current editor on every event.
    val onEvent by rememberUpdatedState(newValue = { event: NanoEvent ->
        when (event) {
            is NanoEvent.ClearDraft -> {
                if (event.conversationId == state.id &&
                    event.editorId == editor.id &&
                    event.revision == editor.revision.value
                ) {
                    editor.input.value = TextFieldValue("")
                }
            }

            is NanoEvent.Rejected -> {
                if (event.conversationId == state.id && event.error != AssistantError.CONVERSATION_STORAGE) {
                    error = event.error
                }
            }

            NanoEvent.Back -> onBack?.invoke()
            NanoEvent.OpenSettings -> onSettings()
            NanoEvent.OpenSearch -> onSearch()
            is NanoEvent.Action -> {
                if (event.conversationId == state.id) onAction(event.conversationId, event.action)
            }
        }
        Unit
    })
    MviEventListener(viewModel.singleEvent) { event -> onEvent(event) }

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        // Reconcile background acceptance only on resume, never from older input echoes.
        val draft = viewModel.viewState.value.session.draft
        if (input.text != draft) {
            input = TextFieldValue(draft, TextRange(state.selectionStart, state.selectionEnd))
            inputRevision = viewModel.viewState.value.session.draftRevision
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        dispatch(NanoIntent.FlushPending)
    }
    fun send() {
        followLatest = true
        dispatch(
            NanoIntent.UpdatePosition(
                conversationId = state.id,
                position = ConversationPosition(),
            )
        )
        if (state.hasAfter) {
            dispatch(NanoIntent.LoadWindow(conversationId = state.id, anchor = null))
        }
        dispatch(
            NanoIntent.Send(
                conversationId = state.id,
                editorId = editorId,
                revision = inputRevision,
            )
        )
    }

    NanoDialogs(
        error = error,
        onDismissError = { error = null },
    )
    val systemInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val chatBaseInsets = systemInsets.union(WindowInsets.ime)
    var historyVisible by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 900.dp
        LaunchedEffect(wide) {
            if (wide) {
                historyVisible = false
            }
        }
        val historyPaneInsets = systemInsets.only(
            WindowInsetsSides.Vertical + WindowInsetsSides.Start
        )
        val chatPaneInsets = if (wide) {
            chatBaseInsets.only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
        } else {
            chatBaseInsets
        }
        Crossfade(
            targetState = !wide && historyVisible,
            animationSpec = tween(durationMillis = 160),
            label = "nano_history_page",
        ) { showHistory ->
            if (showHistory) {
                NanoHistoryScreen(
                    conversations = uiState.conversations,
                    dispatch = dispatch,
                    onBack = { historyVisible = false },
                    windowInsets = systemInsets,
                )
            } else {
                Row(modifier = Modifier.fillMaxSize()) {
                    if (wide) {
                        ConversationHistoryPane(
                            state = uiState.conversations,
                            dispatch = dispatch,
                            contentWindowInsets = historyPaneInsets,
                            contentWidth = 296.dp,
                        )
                    }
                    NanoChatPane(
                        uiState = uiState,
                        listState = editor.list,
                        followLatest = followLatest,
                        onFollowLatest = { followLatest = it },
                        input = input,
                        onInput = { next ->
                            if (next.text.length <= AssistantLimits.INPUT_CHARS) {
                                input = next
                                inputRevision++
                                dispatch(
                                    NanoIntent.UpdateDraft(
                                        conversationId = state.id,
                                        text = next.text,
                                        editorId = editorId,
                                        revision = inputRevision,
                                        selectionStart = next.selection.start,
                                        selectionEnd = next.selection.end,
                                    )
                                )
                            }
                        },
                        onSend = ::send,
                        keyboardVisible = keyboardVisible,
                        onHideKeyboard = ::hideKeyboard,
                        canNewConversation = state.turns.isNotEmpty() || state.draft.isNotEmpty(),
                        showHistoryAction = !wide,
                        onOpenHistory = {
                            followLatest = !editor.list.canScrollForward
                            hideKeyboard()
                            historyVisible = true
                        },
                        onBack = onBack?.let { ::back },
                        formatDate = formatDate,
                        dispatch = dispatch,
                        windowInsets = chatPaneInsets,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private class ConversationEditor(state: AssistantSessionState) {
    val id = state.editorId.ifEmpty { Uuid.random().toString() }
    val input = mutableStateOf(
        TextFieldValue(state.draft, TextRange(state.selectionStart, state.selectionEnd))
    )
    val revision = mutableStateOf(state.draftRevision)
    val list = LazyListState()
    val followLatest = mutableStateOf(state.position.followLatest)
}
