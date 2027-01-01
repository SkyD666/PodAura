package com.skyd.podaura.nano.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldLabelPosition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_activate_on_save
import com.skyd.nano.resources.nano_api_key
import com.skyd.nano.resources.nano_api_key_keep
import com.skyd.nano.resources.nano_api_key_required
import com.skyd.nano.resources.nano_base_url
import com.skyd.nano.resources.nano_cancel_test
import com.skyd.nano.resources.nano_connection_succeeded
import com.skyd.nano.resources.nano_create_and_use
import com.skyd.nano.resources.nano_create_profile
import com.skyd.nano.resources.nano_custom_provider
import com.skyd.nano.resources.nano_hide_api_key
import com.skyd.nano.resources.nano_manual_model
import com.skyd.nano.resources.nano_model_id
import com.skyd.nano.resources.nano_profile_name
import com.skyd.nano.resources.nano_protocol
import com.skyd.nano.resources.nano_provider
import com.skyd.nano.resources.nano_reasoning_effort
import com.skyd.nano.resources.nano_reasoning_reset
import com.skyd.nano.resources.nano_reasoning_wait
import com.skyd.nano.resources.nano_reload_conflicting_profile
import com.skyd.nano.resources.nano_save_and_use
import com.skyd.nano.resources.nano_save_changes
import com.skyd.nano.resources.nano_saving
import com.skyd.nano.resources.nano_settings_failed
import com.skyd.nano.resources.nano_show_api_key
import com.skyd.nano.resources.nano_test_connection
import com.skyd.nano.resources.nano_testing
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.AssistantReasoningEffort
import com.skyd.podaura.nano.core.normalizeAssistantBaseUrl
import com.skyd.podaura.nano.ui.expressiveOutlinedTextFieldColors
import com.skyd.podaura.nano.ui.nanoFailureText
import com.skyd.podaura.nano.ui.rememberSyncedTextFieldState
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AssistantProfileEditor(
    state: AssistantSettingsState,
    apiKeyState: TextFieldState,
    apiKeyVisible: Boolean,
    onApiKeyVisibleChange: (Boolean) -> Unit,
    onClearApiKey: () -> Unit,
    dispatch: (AssistantSettingsIntent) -> Unit,
) {
    val editable = state.editable
    val normalizedBaseUrl = state.normalizedBaseUrl

    if (state.hasEditConflict) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = nanoFailureText(AssistantError.CONFIGURATION_CHANGED),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            OutlinedButton(
                onClick = { dispatch(AssistantSettingsIntent.DiscardConflictingEdits) },
                enabled = editable,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(Res.string.nano_reload_conflicting_profile))
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(Res.string.nano_provider),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val selectedProviderId =
            if (state.custom) AssistantProviderPresets.CUSTOM else state.providerId
        val customLabel = stringResource(Res.string.nano_custom_provider)
        val providerOptions = AssistantProviderPresets.entries.map { it.id to it.displayName } +
                (AssistantProviderPresets.CUSTOM to customLabel)
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("nano_provider")
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            providerOptions.forEach { [id, displayName] ->
                FilterChip(
                    selected = id == selectedProviderId,
                    onClick = { dispatch(AssistantSettingsIntent.SelectProvider(id)) },
                    enabled = editable,
                    label = { Text(displayName) },
                    shapes = FilterChipDefaults.shapes(),
                    colors = FilterChipDefaults.tonalFilterChipColors(),
                    leadingIcon = { ProviderIcon(providerId = id) },
                    modifier = Modifier.testTag("nano_provider_$id"),
                )
            }
        }
    }

    AnimatedVisibility(
        visible = state.providerId != null && state.saved.readError == null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AnimatedVisibility(
                visible = state.custom,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val baseUrlState = rememberSyncedTextFieldState(
                        value = state.baseUrl,
                        onValueChange = { value ->
                            val recipient = runCatching {
                                normalizeAssistantBaseUrl(
                                    input = value,
                                    protocol = state.protocol,
                                )
                            }.getOrNull()
                            if (recipient == null || recipient != normalizedBaseUrl) {
                                onClearApiKey()
                            }
                            dispatch(AssistantSettingsIntent.SetBaseUrl(value))
                        },
                    )
                    OutlinedTextField(
                        state = baseUrlState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nano_address"),
                        enabled = editable,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        labelPosition = TextFieldLabelPosition.Inside(),
                        label = { Text(stringResource(Res.string.nano_base_url)) },
                        placeholder = { Text("https://api.example.com/v1") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        isError = state.baseUrl.isNotBlank() && normalizedBaseUrl == null,
                        supportingText = if (state.baseUrl.isNotBlank() && normalizedBaseUrl == null) {
                            { Text(nanoFailureText(AssistantError.INVALID_ADDRESS)) }
                        } else {
                            null
                        },
                        shape = OutlinedTextFieldDefaults.roundedShape,
                        colors = expressiveOutlinedTextFieldColors(),
                    )
                    SettingsChoice(
                        tag = "nano_protocol",
                        label = stringResource(Res.string.nano_protocol),
                        selected = protocolLabel(state.protocol),
                        options = AssistantProtocol.entries.map { it.id to protocolLabel(it) },
                        selectedId = state.protocol.id,
                        enabled = editable,
                        onSelect = { id ->
                            AssistantProtocol.fromId(id)?.let {
                                dispatch(AssistantSettingsIntent.SelectProtocol(it))
                            }
                        },
                    )
                }
            }

            val preset = AssistantProviderPresets.find(state.providerId)
            if (preset != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(Res.string.nano_model_id),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nano_model_choice")
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        preset.models.forEach { model ->
                            val selected = !state.manualModel && state.modelId == model
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    dispatch(AssistantSettingsIntent.SetManualModel(false))
                                    dispatch(AssistantSettingsIntent.SetModelId(model))
                                },
                                enabled = editable,
                                label = { Text(model) },
                                shapes = FilterChipDefaults.shapes(),
                                colors = FilterChipDefaults.tonalFilterChipColors(),
                                leadingIcon = if (selected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Outlined.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                                        )
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                        FilterChip(
                            selected = state.manualModel,
                            onClick = { dispatch(AssistantSettingsIntent.SetManualModel(true)) },
                            enabled = editable,
                            label = { Text(stringResource(Res.string.nano_manual_model)) },
                            shapes = FilterChipDefaults.shapes(),
                            colors = FilterChipDefaults.tonalFilterChipColors(),
                            leadingIcon = if (state.manualModel) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            } else {
                                null
                            },
                            modifier = Modifier.testTag("nano_manual_model_chip"),
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = preset == null || state.manualModel,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                val modelIdState = rememberSyncedTextFieldState(
                    value = state.modelId,
                    onValueChange = { dispatch(AssistantSettingsIntent.SetModelId(it)) },
                )
                OutlinedTextField(
                    state = modelIdState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("nano_model_input"),
                    enabled = editable,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    labelPosition = TextFieldLabelPosition.Inside(),
                    label = { Text(stringResource(Res.string.nano_model_id)) },
                    shape = OutlinedTextFieldDefaults.roundedShape,
                    colors = expressiveOutlinedTextFieldColors(),
                )
            }

            AnimatedVisibility(
                visible = state.supportsReasoningEffort,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut(),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsChoice(
                        tag = "nano_reasoning_effort",
                        label = stringResource(Res.string.nano_reasoning_effort),
                        selected = state.reasoningEffort.id,
                        options = AssistantReasoningEffort.entries.map { it.id to it.id },
                        selectedId = state.reasoningEffort.id,
                        enabled = editable,
                        onSelect = { id ->
                            AssistantReasoningEffort.fromId(id)?.let {
                                dispatch(AssistantSettingsIntent.SetReasoningEffort(it))
                            }
                        },
                    )
                    if (state.reasoningEffort != AssistantReasoningEffort.LOW) {
                        Text(
                            text = stringResource(Res.string.nano_reasoning_wait),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (state.reasoningEffortReset) {
                Text(
                    text = stringResource(Res.string.nano_reasoning_reset),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedSecureTextField(
                state = apiKeyState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nano_key"),
                enabled = editable,
                labelPosition = TextFieldLabelPosition.Inside(),
                label = { Text(stringResource(Res.string.nano_api_key)) },
                trailingIcon = {
                    IconButton(
                        onClick = { onApiKeyVisibleChange(!apiKeyVisible) },
                        enabled = editable,
                        modifier = Modifier.testTag("nano_key_visibility"),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            imageVector = if (apiKeyVisible) {
                                Icons.Outlined.VisibilityOff
                            } else {
                                Icons.Outlined.Visibility
                            },
                            contentDescription = stringResource(
                                if (apiKeyVisible) {
                                    Res.string.nano_hide_api_key
                                } else {
                                    Res.string.nano_show_api_key
                                }
                            ),
                        )
                    }
                },
                textObfuscationMode = if (apiKeyVisible) {
                    TextObfuscationMode.Visible
                } else {
                    TextObfuscationMode.Hidden
                },
                supportingText = if (state.saved.hasApiKey) {
                    {
                        Text(
                            stringResource(
                                if (state.sameRecipient) {
                                    Res.string.nano_api_key_keep
                                } else {
                                    Res.string.nano_api_key_required
                                }
                            )
                        )
                    }
                } else {
                    null
                },
                shape = OutlinedTextFieldDefaults.roundedShape,
                colors = expressiveOutlinedTextFieldColors(),
            )

            val profileNameState = rememberSyncedTextFieldState(
                value = state.name,
                onValueChange = { dispatch(AssistantSettingsIntent.SetName(it)) },
            )
            OutlinedTextField(
                state = profileNameState,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nano_profile_name"),
                labelPosition = TextFieldLabelPosition.Inside(),
                label = { Text(stringResource(Res.string.nano_profile_name)) },
                placeholder = { Text(state.modelId) },
                lineLimits = TextFieldLineLimits.SingleLine,
                enabled = editable,
                shape = OutlinedTextFieldDefaults.roundedShape,
                colors = expressiveOutlinedTextFieldColors(),
            )

            if (state.showActivateToggle) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .testTag("nano_activate_on_save")
                        .toggleable(
                            value = state.activateOnSave,
                            enabled = editable,
                            role = Role.Switch,
                            onValueChange = {
                                dispatch(AssistantSettingsIntent.SetActivateOnSave(it))
                            },
                        )
                        .heightIn(min = 48.dp)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.nano_activate_on_save),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = state.activateOnSave,
                        onCheckedChange = null,
                        enabled = editable,
                    )
                }
            }
        }
    }
}

@Composable
internal fun EditorBottomBar(
    state: AssistantSettingsState,
    windowInsets: WindowInsets,
    onVerify: () -> Unit,
    onCancelVerification: () -> Unit,
    onSave: () -> Unit,
) {
    val failedText = stringResource(Res.string.nano_settings_failed)
    val testing = state.operation == AssistantSettingsOperation.TESTING
    val saving = state.operation == AssistantSettingsOperation.SAVING
    val showStatus = testing || state.verificationPassed || state.failure != null

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("nano_editor_bottom_bar"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(windowInsets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
            Column(
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AnimatedVisibility(
                    visible = showStatus,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut(),
                ) {
                    when {
                        testing -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("nano_status_testing"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text(
                                    text = stringResource(Res.string.nano_testing),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        state.verificationPassed -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("nano_status_passed"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircleOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(Res.string.nano_connection_succeeded),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }

                        state.failure != null -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("nano_status_failed"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = state.failure.error?.let { nanoFailureText(it) }
                                        ?: failedText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }

                val saveLabel = when {
                    saving -> Res.string.nano_saving
                    state.saved.configId != null && state.activateOnSave -> Res.string.nano_save_and_use
                    state.saved.configId != null -> Res.string.nano_save_changes
                    state.profiles.profiles.isEmpty() || state.activateOnSave -> Res.string.nano_create_and_use
                    else -> Res.string.nano_create_profile
                }
                val fontScale = LocalDensity.current.fontScale
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val stackActions = fontScale >= 1.3f && maxWidth < 440.dp
                    val testButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                        OutlinedButton(
                            onClick = if (testing) onCancelVerification else onVerify,
                            enabled = testing || state.canVerify,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = buttonModifier.testTag(
                                if (testing) "nano_cancel_test" else "nano_test_connection"
                            ),
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(
                                text = stringResource(
                                    if (testing) {
                                        Res.string.nano_cancel_test
                                    } else {
                                        Res.string.nano_test_connection
                                    }
                                ),
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    val saveButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                        Button(
                            onClick = onSave,
                            enabled = state.canSave,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = buttonModifier.testTag("nano_save_profile"),
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            if (saving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                text = stringResource(saveLabel),
                                maxLines = 2,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    if (stackActions) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            testButton(Modifier.fillMaxWidth())
                            saveButton(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            testButton(Modifier.weight(1f))
                            saveButton(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderIcon(providerId: String) {
    val icon = AssistantProviderPresets.find(providerId)?.icon
    if (icon != null) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(FilterChipDefaults.IconSize),
        )
    } else {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = null,
            modifier = Modifier.size(FilterChipDefaults.IconSize),
        )
    }
}

@Composable
internal fun SettingsChoice(
    tag: String,
    label: String,
    selected: String,
    options: List<Pair<String, String>>,
    selectedId: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val textFieldState = remember { TextFieldState(initialText = selected) }
    LaunchedEffect(selected) {
        if (textFieldState.text.toString() != selected) {
            textFieldState.setTextAndPlaceCursorAtEnd(selected)
        }
    }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = {
            if (enabled) {
                expanded = it
            }
        },
    ) {
        OutlinedTextField(
            state = textFieldState,
            readOnly = true,
            enabled = enabled,
            lineLimits = TextFieldLineLimits.SingleLine,
            labelPosition = TextFieldLabelPosition.Inside(),
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            shape = OutlinedTextFieldDefaults.roundedShape,
            colors = expressiveOutlinedTextFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(tag)
                .menuAnchor(
                    type = ExposedDropdownMenuAnchorType.PrimaryNotEditable,
                    enabled = enabled,
                ),
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
        ) {
            options.forEach { [id, text] ->
                DropdownMenuItem(
                    text = { Text(text) },
                    modifier = Modifier.semantics { this.selected = id == selectedId },
                    trailingIcon = {
                        if (id == selectedId) {
                            Icon(imageVector = Icons.Outlined.Check, contentDescription = null)
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(id)
                    },
                )
            }
        }
    }
}
