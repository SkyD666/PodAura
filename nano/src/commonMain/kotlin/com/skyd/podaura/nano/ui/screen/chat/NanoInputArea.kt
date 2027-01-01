package com.skyd.podaura.nano.ui.screen.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.skyd.compone.component.ComponeIconButton
import com.skyd.compone.component.ComponeTooltipBox
import com.skyd.fundation.util.isJvm
import com.skyd.fundation.util.platform
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_add_profile
import com.skyd.nano.resources.nano_composer_hint
import com.skyd.nano.resources.nano_send
import com.skyd.nano.resources.nano_send_shortcut
import com.skyd.nano.resources.nano_settings_read_failed
import com.skyd.nano.resources.nano_settings_title
import com.skyd.nano.resources.nano_stop
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.settings.AssistantProfiles
import com.skyd.podaura.nano.ui.nanoErrorText
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NanoInputArea(
    uiState: NanoState,
    input: TextFieldValue,
    onInput: (TextFieldValue) -> Unit,
    onSend: () -> Unit,
    dispatch: (NanoIntent) -> Unit,
) {
    val state = uiState.session
    val settings = uiState.profiles?.active
    val ready = uiState.ready
    Column(
        modifier = Modifier
            .widthIn(max = 840.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (uiState.available &&
            (settings != null || uiState.settingsFailed) &&
            (uiState.settingsFailed || settings?.configured != true)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (uiState.settingsFailed) stringResource(Res.string.nano_settings_read_failed)
                    else nanoErrorText(AssistantError.CONFIGURATION_REQUIRED),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ComponeIconButton(
                    onClick = { dispatch(NanoIntent.OpenSettings) },
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = stringResource(Res.string.nano_settings_title)
                )
            }
        }
        MessageInputBox(
            input = input,
            onInput = onInput,
            ready = ready,
            running = uiState.running,
            profileMenu = {
                val profiles = uiState.profiles
                if (profiles != null && uiState.available) {
                    ProfileMenu(profiles = profiles, dispatch = dispatch)
                }
            },
            onSend = onSend,
            onStop = { dispatch(NanoIntent.Stop(state.id)) },
        )
    }
}

@Composable
private fun MessageInputBox(
    input: TextFieldValue,
    onInput: (TextFieldValue) -> Unit,
    ready: Boolean,
    running: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    profileMenu: @Composable () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val hint = stringResource(Res.string.nano_composer_hint)
    val action = stringResource(if (running) Res.string.nano_stop else Res.string.nano_send)
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            width = 1.dp,
            color = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
    ) {
        Column {
            TextField(
                value = input,
                onValueChange = onInput,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nano_composer")
                    .semantics { contentDescription = hint }
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown &&
                            (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                            !event.isShiftPressed && input.composition == null
                        ) {
                            if (ready && !running && input.text.isNotBlank()) onSend()
                            true
                        } else false
                    },
                placeholder = { Text(hint) }, minLines = 1, maxLines = 5,
                textStyle = MaterialTheme.typography.bodyLarge,
                colors = TextFieldDefaults.tonalColors().copy(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                ),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    profileMenu()
                    if (platform.isJvm) {
                        Text(
                            text = stringResource(Res.string.nano_send_shortcut),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (input.text.length >= AssistantLimits.INPUT_CHARS * 9 / 10) {
                    Text(
                        "${input.text.length}/${AssistantLimits.INPUT_CHARS}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (input.text.length == AssistantLimits.INPUT_CHARS) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ComponeTooltipBox(
                    tooltip = { PlainTooltip { Text(action) } },
                    state = rememberTooltipState()
                ) {
                    FilledIconButton(
                        onClick = if (running) onStop else onSend,
                        enabled = running || (ready && input.text.isNotBlank()),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag(if (running) "nano_stop" else "nano_send"),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = if (running) Icons.Outlined.Stop else Icons.Outlined.ArrowUpward,
                            contentDescription = action
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileMenu(profiles: AssistantProfiles, dispatch: (NanoIntent) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.widthIn(max = 180.dp)) {
        TextButton(modifier = Modifier.testTag("nano_profile_menu"), onClick = {
            if (profiles.profiles.isEmpty()) {
                dispatch(NanoIntent.OpenSettings)
            } else {
                expanded = true
            }
        }, shapes = ButtonDefaults.shapes()) {
            Text(
                text = profiles.label(profiles.active)
                    .ifEmpty { stringResource(Res.string.nano_add_profile) },
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(imageVector = Icons.Outlined.ArrowDropDown, contentDescription = null)
        }
        DropdownMenuPopup(
            expanded = expanded && profiles.profiles.isNotEmpty(),
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuGroup(
                shapes = MenuDefaults.groupShape(0, 1),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                profiles.profiles.forEachIndexed { index, profile ->
                    SelectableDropdownMenuItem(
                        selected = profile.configId == profiles.activeProfileId,
                        onClick = {
                            expanded = false
                            dispatch(NanoIntent.SelectModel(requireNotNull(profile.configId)))
                        },
                        text = { Text(profiles.label(profile)) },
                        selectedLeadingIcon = {
                            Icon(imageVector = Icons.Outlined.Check, contentDescription = null)
                        },
                        shapes = MenuDefaults.itemShape(index, profiles.profiles.size),
                    )
                }
            }
        }
    }
}
