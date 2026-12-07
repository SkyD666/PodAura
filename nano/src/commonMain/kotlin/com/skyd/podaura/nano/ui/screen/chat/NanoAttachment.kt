package com.skyd.podaura.nano.ui.screen.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import com.skyd.mvi.getDispatcher
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_content_unreadable
import com.skyd.nano.resources.nano_retry
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.AttachedContent
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid

private data class AttachmentHost(
    val conversationId: Uuid,
    val state: State<NanoState>,
    val dispatch: (NanoIntent) -> Unit,
)

private val LocalAttachmentHost = compositionLocalOf<AttachmentHost?> { null }

/** Keeps decoded attachments for the turns displayed by this renderer, including archived conversations. */
@Composable
fun NanoCardHost(
    conversationId: Uuid,
    turns: List<AssistantSessionTurn>,
    viewModel: NanoViewModel,
    content: @Composable () -> Unit,
) {
    val state = viewModel.viewState.collectAsState()
    val dispatch = viewModel.getDispatcher(viewModel, startWith = null)
    val ids = remember(turns) {
        buildSet { turns.forEach { addVisibleAttachments(it.content) } }
    }
    key(conversationId) {
        for (id in ids) {
            key(id) {
                DisposableEffect(viewModel) {
                    onDispose(viewModel.observeAttachment(conversationId to id))
                }
            }
        }
        CompositionLocalProvider(
            LocalAttachmentHost provides AttachmentHost(
                conversationId = conversationId,
                state = state,
                dispatch = dispatch
            ),
            content = content,
        )
    }
}

private fun MutableSet<String>.addVisibleAttachments(content: AssistantContent?) {
    when (content) {
        is AssistantReplyContent -> content.parts.forEach { addVisibleAttachments(it) }
        is AttachedContent -> content.attachmentId?.let(::add)
    }
}

@Composable
internal fun WithNanoAttachment(
    id: String?,
    snapshot: AssistantContent?,
    decode: (String) -> AssistantContent?,
    validate: (AssistantContent) -> Boolean,
    render: @Composable (AssistantContent?) -> Unit,
) {
    val host = LocalAttachmentHost.current
    val inline = snapshot?.takeIf(validate)
    if (id == null || host == null) {
        Column {
            render(inline)
            if (snapshot != null && inline == null) {
                Text(stringResource(Res.string.nano_content_unreadable))
            }
        }
        return
    }
    val key = host.conversationId to id
    val state = host.state.value
    val cached = state.attachments
    // Cached data can be shared by several cards; validate it against each owner's expectations.
    val resolved = inline ?: cached[key]?.takeIf(validate)
    fun load(retry: Boolean = false) {
        host.dispatch(
            LoadAttachment(
                conversationId = host.conversationId,
                id = id,
                decode = decode,
                retry = retry
            )
        )
    }

    val storage = state.conversations.storage
    LaunchedEffect(key, storage, inline) {
        if (inline == null && key !in cached && storage != ConversationStorageState.LOADING) load()
    }
    Column {
        render(resolved)
        if (resolved == null && (key in cached || snapshot != null)) {
            Text(stringResource(Res.string.nano_content_unreadable))
            TextButton(onClick = { load(retry = true) }) { Text(stringResource(Res.string.nano_retry)) }
        }
    }
}
