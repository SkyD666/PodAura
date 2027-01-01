package com.skyd.podaura.nano.ui.screen.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_back_up_and_start_over
import com.skyd.nano.resources.nano_error_conversation_storage
import com.skyd.nano.resources.nano_reset_context
import com.skyd.nano.resources.nano_retry_open
import com.skyd.nano.resources.nano_retry_save
import com.skyd.nano.resources.nano_search_context_required
import com.skyd.nano.resources.nano_storage_backup_failed
import com.skyd.nano.resources.nano_storage_loading
import com.skyd.nano.resources.nano_storage_newer
import com.skyd.nano.resources.nano_storage_occupied
import com.skyd.nano.resources.nano_storage_open_failed
import com.skyd.nano.resources.nano_storage_save_failed
import com.skyd.podaura.nano.core.UnreadableContext
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import com.skyd.podaura.nano.model.bean.conversation.canBackUpAndStartOver
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ConversationStorageNotice(state: NanoState, dispatch: (NanoIntent) -> Unit) {
    val storage = state.conversations.storage
    if (storage != ConversationStorageState.READY) {
        var pickerFailed by remember(storage) { mutableStateOf(false) }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .testTag("nano_storage_notice")
        ) {
            val message = when {
                pickerFailed || storage == ConversationStorageState.BACKUP_FAILED -> Res.string.nano_storage_backup_failed
                storage == ConversationStorageState.LOADING -> Res.string.nano_storage_loading
                storage == ConversationStorageState.SAVE_FAILED -> Res.string.nano_storage_save_failed
                storage == ConversationStorageState.OCCUPIED -> Res.string.nano_storage_occupied
                storage == ConversationStorageState.NEWER_VERSION -> Res.string.nano_storage_newer
                storage == ConversationStorageState.BACKUP_AVAILABLE -> Res.string.nano_storage_open_failed
                else -> Res.string.nano_error_conversation_storage
            }
            Text(
                text = stringResource(message),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (storage == ConversationStorageState.LOADING) {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val retry = if (storage == ConversationStorageState.SAVE_FAILED) {
                        Res.string.nano_retry_save
                    } else {
                        Res.string.nano_retry_open
                    }
                    TextButton(onClick = { dispatch(NanoIntent.RetrySave) }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(retry))
                    }
                    if (storage.canBackUpAndStartOver) {
                        val picker = rememberDirectoryPickerLauncher(
                            onError = { pickerFailed = true },
                            onResult = { directory ->
                                if (directory != null) {
                                    dispatch(NanoIntent.BackUpAndStartOver(directory))
                                }
                            },
                        )
                        TextButton(
                            onClick = picker::launch,
                            modifier = Modifier.testTag("nano_backup"),
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(Res.string.nano_back_up_and_start_over))
                        }
                    }
                }
            }
        }
    }
    if (state.session.context is UnreadableContext) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(stringResource(Res.string.nano_search_context_required))
            TextButton(onClick = { dispatch(NanoIntent.ResetContext(state.session.id)) }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.nano_reset_context))
            }
        }
    }
}
