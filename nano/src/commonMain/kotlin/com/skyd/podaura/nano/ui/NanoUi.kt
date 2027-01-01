package com.skyd.podaura.nano.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_content_unreadable
import com.skyd.nano.resources.nano_ok
import com.skyd.nano.resources.nano_preparing
import com.skyd.nano.resources.nano_processing
import com.skyd.nano.resources.nano_reply_streaming
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantPhase
import com.skyd.podaura.nano.core.AssistantProgress
import com.skyd.podaura.nano.core.UnreadableContent
import com.skyd.podaura.nano.model.bean.AssistantReplyContent
import com.skyd.podaura.nano.model.bean.contentPartKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

internal val LocalCapabilityUis = staticCompositionLocalOf { emptyList<AssistantCapabilityUi>() }

@Composable
fun nanoProgressText(progress: AssistantProgress?): String {
    for (ui in LocalCapabilityUis.current) ui.progressText(progress)?.let { return it }
    return stringResource(
        when (progress) {
            AssistantPhase.STREAMING -> Res.string.nano_reply_streaming
            AssistantPhase.PROCESSING -> Res.string.nano_processing
            else -> Res.string.nano_preparing
        }
    )
}

@Composable
fun nanoFailureText(error: AssistantFailure): String {
    for (ui in LocalCapabilityUis.current) ui.failureText(error)?.let { return it }
    return nanoErrorText(error as? AssistantError ?: AssistantError.INVALID_OUTPUT)
}

fun LazyListScope.nanoContent(
    turnId: Long, content: AssistantContent, showFallbackText: Boolean,
    formatDate: (Long) -> String, onAction: (AssistantAction) -> Unit,
    uis: List<AssistantCapabilityUi>,
    keyPrefix: String = turnId.toString(),
) {
    if (content is AssistantReplyContent) {
        if (showFallbackText && content.text.isNotBlank()) {
            item(key = "$keyPrefix-reply-summary") {
                NanoMarkdown(text = content.text)
            }
        }
        content.parts.forEachIndexed { index, part ->
            nanoContent(
                turnId = turnId,
                content = part,
                showFallbackText = showFallbackText,
                formatDate = formatDate,
                onAction = onAction,
                uis = uis,
                keyPrefix = contentPartKey(parent = keyPrefix, index = index),
            )
        }
    } else {
        val ui = uis.firstOrNull { it.supports(content) }
        if (ui != null) {
            with(ui) {
                render(
                    turnId = keyPrefix,
                    content = content,
                    showFallbackText = showFallbackText,
                    formatDate = formatDate,
                    onAction = onAction,
                )
            }
        } else {
            item(key = "$keyPrefix-unknown-content") {
                NanoMarkdown(
                    text = (content as? UnreadableContent)?.fallback?.ifBlank {
                        stringResource(Res.string.nano_content_unreadable)
                    } ?: content.historySnapshot()?.summary.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
    }
}

internal fun nanoContentKeys(
    turnId: Long,
    content: AssistantContent,
    showFallbackText: Boolean,
    uis: List<AssistantCapabilityUi>,
    keyPrefix: String = turnId.toString()
): List<String> =
    if (content is AssistantReplyContent) {
        buildList {
            if (showFallbackText && content.text.isNotBlank()) add("$keyPrefix-reply-summary")
            content.parts.forEachIndexed { index, part ->
                addAll(
                    nanoContentKeys(
                        turnId = turnId,
                        content = part,
                        showFallbackText = showFallbackText,
                        uis = uis,
                        keyPrefix = contentPartKey(parent = keyPrefix, index = index)
                    )
                )
            }
        }
    } else {
        uis.firstOrNull { it.supports(content) }
            ?.itemKeys(turnId = keyPrefix, content = content, showFallbackText = showFallbackText)
            ?: listOf("$keyPrefix-unknown-content")
    }

// Workaround for material3 1.13.0 where OutlinedTextFieldDefaults.tonalColors() still fills
// containers with OnPrimary instead of transparent (fixed upstream in I79be4).
@Composable
internal fun expressiveOutlinedTextFieldColors(): TextFieldColors =
    OutlinedTextFieldDefaults.tonalColors().copy(
        focusedContainerColor = Color.Transparent,
        unfocusedContainerColor = Color.Transparent,
        disabledContainerColor = Color.Transparent,
    )

@Composable
internal fun rememberSyncedTextFieldState(
    value: String,
    onValueChange: (String) -> Unit,
): TextFieldState {
    val state = remember { TextFieldState(initialText = value) }
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val pendingLocalEdits = remember { ArrayDeque<String>() }
    var ignoredSyncText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .drop(1)
            .collect { currentText ->
                if (currentText == ignoredSyncText) {
                    ignoredSyncText = null
                } else {
                    ignoredSyncText = null
                    pendingLocalEdits.addLast(currentText)
                    latestOnValueChange(currentText)
                }
            }
    }

    LaunchedEffect(value) {
        val echoIndex = pendingLocalEdits.indexOf(value)
        if (echoIndex >= 0) {
            repeat(echoIndex + 1) { pendingLocalEdits.removeFirst() }
        } else {
            pendingLocalEdits.clear()
            if (state.text.toString() != value) {
                ignoredSyncText = value
                state.setTextAndPlaceCursorAtEnd(value)
            }
        }
    }

    return state
}

private enum class HistoryOpenError { MISSING, FAILED }

/** Opening an old card checks local existence only; viewing history never re-runs a search. */
@Composable
internal fun rememberVerifiedHistoryOpener(
    key: Any,
    exists: suspend (String) -> Boolean,
    missingText: String,
    failureText: String,
    onOpen: (String) -> Unit,
): (String) -> Unit {
    val scope = rememberCoroutineScope()
    val currentOpen by rememberUpdatedState(onOpen)
    val currentExists by rememberUpdatedState(exists)
    var error by remember { mutableStateOf<HistoryOpenError?>(null) }
    error?.let { kind ->
        AlertDialog(
            onDismissRequest = { error = null },
            text = {
                Text(
                    when (kind) {
                        HistoryOpenError.MISSING -> missingText
                        HistoryOpenError.FAILED -> failureText
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { error = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.nano_ok))
                }
            },
        )
    }
    return remember(key, scope) {
        { id ->
            scope.launch {
                try {
                    if (currentExists(id)) {
                        currentOpen(id)
                    } else {
                        error = HistoryOpenError.MISSING
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = HistoryOpenError.FAILED
                }
            }
        }
    }
}
