package com.skyd.podaura.nano.ui.screen.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.TextFieldValue
import com.skyd.compone.component.BackIcon
import com.skyd.compone.component.ComponeIconButton
import com.skyd.compone.component.ComponeTopBar
import com.skyd.compone.component.ComponeTopBarStyle
import com.skyd.compone.component.pointerOnBack
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_history
import com.skyd.nano.resources.nano_name
import com.skyd.nano.resources.nano_new_conversation
import com.skyd.nano.resources.nano_settings_title
import com.skyd.podaura.nano.model.bean.conversation.ConversationStorageState
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NanoChatPane(
    uiState: NanoState,
    listState: LazyListState,
    followLatest: Boolean,
    onFollowLatest: (Boolean) -> Unit,
    input: TextFieldValue,
    onInput: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    keyboardVisible: Boolean,
    onHideKeyboard: () -> Unit,
    canNewConversation: Boolean,
    showHistoryAction: Boolean,
    onOpenHistory: () -> Unit,
    onBack: (() -> Unit)?,
    formatDate: (Long) -> String,
    dispatch: (NanoIntent) -> Unit,
    windowInsets: WindowInsets,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = if (onBack != null) {
            modifier.pointerOnBack(onBack = onBack)
        } else {
            modifier
        },
        topBar = {
            ComponeTopBar(
                style = ComponeTopBarStyle.Small,
                title = {
                    Text(
                        text = stringResource(Res.string.nano_name),
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    if (onBack != null) {
                        BackIcon(onClick = onBack)
                    }
                },
                actions = {
                    if (showHistoryAction) {
                        ComponeIconButton(
                            onClick = onOpenHistory,
                            modifier = Modifier.testTag("nano_history_open"),
                            imageVector = Icons.Outlined.History,
                            contentDescription = stringResource(Res.string.nano_history),
                        )
                    }
                    ComponeIconButton(
                        onClick = { dispatch(NanoIntent.NewConversation) },
                        imageVector = Icons.Outlined.AddComment,
                        contentDescription = stringResource(Res.string.nano_new_conversation),
                        enabled = canNewConversation,
                    )
                    ComponeIconButton(
                        onClick = { dispatch(NanoIntent.OpenSettings) },
                        modifier = Modifier.testTag("nano_settings"),
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = stringResource(Res.string.nano_settings_title),
                    )
                },
                windowInsets = windowInsets.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                ),
            )
        },
        contentWindowInsets = windowInsets,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConversationStorageNotice(state = uiState, dispatch = dispatch)
            if (uiState.conversations.storage in setOf(
                    ConversationStorageState.READY,
                    ConversationStorageState.SAVE_FAILED,
                )
            ) {
                NanoMessageList(
                    uiState = uiState,
                    listState = listState,
                    followLatest = followLatest,
                    onFollowLatest = onFollowLatest,
                    keyboardVisible = keyboardVisible,
                    onHideKeyboard = onHideKeyboard,
                    formatDate = formatDate,
                    dispatch = dispatch,
                    modifier = Modifier.weight(1f),
                )
                NanoInputArea(
                    uiState = uiState,
                    input = input,
                    onInput = onInput,
                    onSend = onSend,
                    dispatch = dispatch,
                )
            }
        }
    }
}
