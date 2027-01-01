package com.skyd.podaura.nano.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.skyd.compone.component.BackIcon
import com.skyd.compone.component.ComponeIconButton
import com.skyd.compone.component.ComponeTopBar
import com.skyd.compone.component.ComponeTopBarStyle
import com.skyd.compone.component.pointerOnBack
import com.skyd.mvi.MviEventListener
import com.skyd.mvi.getDispatcher
import com.skyd.nano.resources.Res
import com.skyd.nano.resources.nano_add_profile
import com.skyd.nano.resources.nano_cancel
import com.skyd.nano.resources.nano_clear_configuration
import com.skyd.nano.resources.nano_config_corrupt
import com.skyd.nano.resources.nano_config_newer
import com.skyd.nano.resources.nano_config_storage
import com.skyd.nano.resources.nano_config_unknown_protocol
import com.skyd.nano.resources.nano_delete_profile_confirm
import com.skyd.nano.resources.nano_delete_profile_message
import com.skyd.nano.resources.nano_delete_profile_title
import com.skyd.nano.resources.nano_delete_replacement
import com.skyd.nano.resources.nano_edit_named_profile
import com.skyd.nano.resources.nano_edit_profile
import com.skyd.nano.resources.nano_endpoint_preview
import com.skyd.nano.resources.nano_no_profiles
import com.skyd.nano.resources.nano_no_profiles_description
import com.skyd.nano.resources.nano_ok
import com.skyd.nano.resources.nano_openai_compatible
import com.skyd.nano.resources.nano_profiles
import com.skyd.nano.resources.nano_reload
import com.skyd.nano.resources.nano_settings_cleared
import com.skyd.nano.resources.nano_settings_description
import com.skyd.nano.resources.nano_settings_disclosure
import com.skyd.nano.resources.nano_settings_failed
import com.skyd.nano.resources.nano_settings_info
import com.skyd.nano.resources.nano_settings_saved
import com.skyd.nano.resources.nano_test_connection
import com.skyd.nano.resources.nano_test_description
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantProtocol
import com.skyd.podaura.nano.core.AssistantReasoningEffort
import com.skyd.podaura.nano.core.assistantEndpointPath
import com.skyd.podaura.nano.core.supportsAssistantReasoningEffort
import com.skyd.podaura.nano.ui.nanoErrorText
import com.skyd.podaura.nano.ui.screen.chat.nanoModelIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun AssistantSettingsScreen(
    onBack: () -> Unit,
    viewModel: AssistantSettingsViewModel,
) {
    val state by viewModel.viewState.collectAsStateWithLifecycle()
    val dispatch = viewModel.getDispatcher(startWith = null)
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var showInfo by remember(state.editing, state.saved.configId) { mutableStateOf(false) }
    var showDeleteDialog by remember(state.editing, state.saved.configId, state.saved.readError) {
        mutableStateOf(false)
    }
    // Never rememberSaveable: neither credentials nor chat belong in saved instance state.
    val apiKeyState = remember(state.keyRevision, state.editing) { TextFieldState() }
    var apiKeyVisible by remember(state.keyRevision, state.editing) { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val normalizedBaseUrl = state.normalizedBaseUrl
    val savedText = stringResource(Res.string.nano_settings_saved)
    val clearedText = stringResource(Res.string.nano_settings_cleared)
    val failedText = stringResource(Res.string.nano_settings_failed)
    val errorTexts = AssistantError.entries.associateWith { nanoErrorText(it) }

    LaunchedEffect(state.editing) {
        scrollBehavior.state.heightOffset = 0f
        if (state.editing) {
            snackbar.currentSnackbarData?.dismiss()
        }
    }
    LaunchedEffect(apiKeyState, state.keyRevision, state.editing) {
        if (!state.editing) {
            return@LaunchedEffect
        }
        snapshotFlow { apiKeyState.text.toString() }
            .drop(1)
            .collect { value ->
                dispatch(
                    AssistantSettingsIntent.SetHasNewKey(
                        value = value.isNotBlank(),
                        keyRevision = state.keyRevision,
                    )
                )
            }
    }

    MviEventListener(viewModel.singleEvent) { event ->
        val message = when (event) {
            AssistantSettingsEvent.Saved -> savedText
            AssistantSettingsEvent.Cleared -> clearedText
            AssistantSettingsEvent.ConnectionSucceeded -> null
            is AssistantSettingsEvent.Failed -> if (viewModel.viewState.value.editing) {
                null
            } else {
                event.error?.let(errorTexts::get) ?: failedText
            }
        }
        if (message != null) {
            snackbar.showSnackbar(message)
        }
    }
    LifecycleStartEffect(viewModel) {
        onStopOrDispose {
            // The composition dispatcher is cancelled on disposal; cleanup belongs to the VM.
            viewModel.viewModelScope.launch(Dispatchers.Main.immediate) {
                viewModel.processIntent(AssistantSettingsIntent.CancelVerification)
            }
        }
    }
    DisposableEffect(viewModel) {
        onDispose {
            viewModel.viewModelScope.launch(Dispatchers.Main.immediate) {
                viewModel.processIntent(
                    AssistantSettingsIntent.SetHasNewKey(
                        value = false,
                        keyRevision = viewModel.viewState.value.keyRevision,
                    )
                )
            }
        }
    }

    fun back() {
        if (state.editing) {
            dispatch(AssistantSettingsIntent.CloseEditor)
        } else {
            onBack()
        }
    }

    fun activeDraftKey(): String? = apiKeyState.text.toString().takeIf { it.isNotBlank() }

    if (state.editing) {
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = ::back,
        )
    }

    val showBottomBar = state.editing && state.loaded && state.saved.readError == null &&
            state.providerId != null
    val systemInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val contentInsets = systemInsets.union(WindowInsets.ime)

    Scaffold(
        modifier = Modifier
            .testTag("nano_settings_screen")
            .pointerOnBack(onBack = ::back),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            ComponeTopBar(
                style = ComponeTopBarStyle.LargeFlexible,
                scrollBehavior = scrollBehavior,
                title = {
                    val title = when {
                        !state.editing -> Res.string.nano_profiles
                        state.saved.configId == null -> Res.string.nano_add_profile
                        else -> Res.string.nano_edit_profile
                    }
                    Crossfade(
                        targetState = title,
                        label = "Profile title",
                    ) { Text(stringResource(it)) }
                },
                navigationIcon = {
                    Box(modifier = Modifier.testTag("nano_settings_back")) {
                        BackIcon(onClick = ::back)
                    }
                },
                actions = {
                    if (!state.editing && state.loaded && state.saved.readError == null &&
                        state.profiles.profiles.isNotEmpty()
                    ) {
                        ComponeIconButton(
                            onClick = { dispatch(AssistantSettingsIntent.EditProfile(null)) },
                            modifier = Modifier.testTag("nano_add_profile"),
                            imageVector = Icons.Outlined.Add,
                            contentDescription = stringResource(Res.string.nano_add_profile),
                            enabled = state.editable,
                        )
                    }
                    if ((state.editing && state.saved.configId != null) || state.saved.readError != null) {
                        ComponeIconButton(
                            onClick = { showDeleteDialog = true },
                            modifier = Modifier.testTag("nano_delete_profile"),
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(Res.string.nano_clear_configuration),
                            enabled = state.loaded && state.operation == null && state.available,
                            colors = IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        )
                    }
                    if (state.editing) {
                        ComponeIconButton(
                            onClick = { showInfo = true },
                            imageVector = Icons.Outlined.Info,
                            contentDescription = stringResource(Res.string.nano_settings_info),
                        )
                    }
                },
                windowInsets = systemInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = showBottomBar,
                enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
            ) {
                EditorBottomBar(
                    state = state,
                    windowInsets = contentInsets.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                    ),
                    onVerify = {
                        dispatch(
                            AssistantSettingsIntent.Verify(
                                apiKey = activeDraftKey(),
                                editRevision = state.editRevision,
                                keyRevision = state.keyRevision,
                            )
                        )
                    },
                    onCancelVerification = {
                        dispatch(AssistantSettingsIntent.CancelVerification)
                    },
                    onSave = {
                        dispatch(
                            AssistantSettingsIntent.Save(
                                apiKey = activeDraftKey(),
                                editRevision = state.editRevision,
                                keyRevision = state.keyRevision,
                            )
                        )
                    },
                )
            }
        },
        contentWindowInsets = contentInsets,
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val listScroll = rememberScrollState()
            AnimatedContent(
                targetState = state,
                contentKey = { it.editing },
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxSize()
                    .clipToBounds(),
                transitionSpec = {
                    val direction =
                        if (targetState.editing) SlideDirection.Start else SlideDirection.End
                    val slide = tween<IntOffset>(durationMillis = 260)
                    slideIntoContainer(towards = direction, animationSpec = slide) togetherWith
                            slideOutOfContainer(towards = direction, animationSpec = slide)
                },
                label = "Profile editor navigation",
            ) { page ->
                val send: (AssistantSettingsIntent) -> Unit = { intent ->
                    if (page.editing == state.editing) dispatch(intent)
                }
                Column(
                    modifier = Modifier
                        .testTag(if (page.editing) "nano_settings_form" else "nano_profiles_list")
                        .fillMaxWidth()
                        .nestedScroll(scrollBehavior.nestedScrollConnection)
                        .verticalScroll(if (page.editing) rememberScrollState() else listScroll)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!page.available) {
                        Text(
                            text = nanoErrorText(AssistantError.UNAVAILABLE),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    page.saved.readError?.let { error ->
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = stringResource(
                                    when (error) {
                                        AssistantConfigurationReadError.NEWER_FORMAT -> Res.string.nano_config_newer
                                        AssistantConfigurationReadError.UNKNOWN_PROTOCOL -> Res.string.nano_config_unknown_protocol
                                        AssistantConfigurationReadError.CORRUPT -> Res.string.nano_config_corrupt
                                        AssistantConfigurationReadError.STORAGE -> Res.string.nano_config_storage
                                    }
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            OutlinedButton(onClick = { send(AssistantSettingsIntent.Reload) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.nano_reload))
                            }
                        }
                    }
                    if (page.loaded && page.saved.readError == null) {
                        if (page.editing) {
                            AssistantProfileEditor(
                                state = page,
                                apiKeyState = apiKeyState,
                                apiKeyVisible = apiKeyVisible,
                                onApiKeyVisibleChange = { apiKeyVisible = it },
                                onClearApiKey = {
                                    apiKeyState.clearText()
                                    apiKeyVisible = false
                                    send(
                                        AssistantSettingsIntent.SetHasNewKey(
                                            value = false,
                                            keyRevision = page.keyRevision,
                                        )
                                    )
                                },
                                dispatch = send,
                            )
                        } else {
                            ProfileList(
                                profiles = page.profiles,
                                enabled = page.editable,
                                onSelect = { send(AssistantSettingsIntent.SelectProfile(it)) },
                                onEdit = { send(AssistantSettingsIntent.EditProfile(it)) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDeleteDialog) {
        DeleteProfileDialog(
            state = state,
            onDismiss = { showDeleteDialog = false },
            onConfirm = { profileId, replacementId ->
                showDeleteDialog = false
                dispatch(
                    AssistantSettingsIntent.Clear(
                        profileId = profileId,
                        replacementId = replacementId,
                    )
                )
            },
        )
    }

    if (showInfo) {
        AlertDialog(
            onDismissRequest = { showInfo = false },
            icon = { Icon(imageVector = Icons.Outlined.Info, contentDescription = null) },
            title = { Text(stringResource(Res.string.nano_settings_info)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(stringResource(Res.string.nano_settings_description))
                    Text(
                        text = protocolLabel(state.protocol),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (normalizedBaseUrl != null) {
                        Text(
                            stringResource(
                                Res.string.nano_endpoint_preview,
                                normalizedBaseUrl + assistantEndpointPath(
                                    baseUrl = normalizedBaseUrl,
                                    modelId = state.modelId,
                                    protocol = state.protocol,
                                ),
                            )
                        )
                        Text(
                            stringResource(
                                Res.string.nano_settings_disclosure,
                                normalizedBaseUrl,
                            )
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(Res.string.nano_test_connection),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(stringResource(Res.string.nano_test_description))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showInfo = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.nano_ok))
                }
            },
        )
    }
}

@Composable
private fun DeleteProfileDialog(
    state: AssistantSettingsState,
    onDismiss: () -> Unit,
    onConfirm: (profileId: String?, replacementId: String?) -> Unit,
) {
    val deleteId = state.saved.configId
    val otherProfiles = remember(state.profiles.profiles, deleteId) {
        state.profiles.profiles.filter { it.configId != deleteId }
    }
    val needsReplacement = deleteId != null &&
            deleteId == state.profiles.activeProfileId &&
            otherProfiles.isNotEmpty()
    var selectedReplacementId by remember(deleteId, otherProfiles) {
        mutableStateOf(otherProfiles.firstOrNull()?.configId)
    }
    val label = if (deleteId != null) {
        state.profiles.label(state.saved)
    } else {
        null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (deleteId != null) {
                        Res.string.nano_delete_profile_title
                    } else {
                        Res.string.nano_clear_configuration
                    }
                )
            )
        },
        text = if (label != null || needsReplacement) {
            {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (label != null) {
                        Text(stringResource(Res.string.nano_delete_profile_message, label))
                    }
                    if (needsReplacement) {
                        Text(
                            text = stringResource(Res.string.nano_delete_replacement),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Column(
                            modifier = Modifier.selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            otherProfiles.forEach { profile ->
                                val optionId = requireNotNull(profile.configId)
                                val optionSelected = optionId == selectedReplacementId
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(MaterialTheme.shapes.small)
                                        .selectable(
                                            selected = optionSelected,
                                            role = Role.RadioButton,
                                            onClick = { selectedReplacementId = optionId },
                                        )
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    RadioButton(selected = optionSelected, onClick = null)
                                    Text(
                                        text = state.profiles.label(profile),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            null
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        deleteId,
                        if (needsReplacement) selectedReplacementId else null,
                    )
                },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(Res.string.nano_delete_profile_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.nano_cancel))
            }
        },
    )
}

@Composable
private fun ProfileList(
    profiles: AssistantProfiles,
    enabled: Boolean,
    onSelect: (String) -> Unit,
    onEdit: (String?) -> Unit,
) {
    if (profiles.profiles.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(Res.string.nano_no_profiles),
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = stringResource(Res.string.nano_no_profiles_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onEdit(null) },
                enabled = enabled,
                modifier = Modifier.testTag("nano_add_profile"),
                shapes = ButtonDefaults.shapes(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(Res.string.nano_add_profile))
            }
        }
        return
    }

    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        profiles.profiles.forEach { profile ->
            val id = requireNotNull(profile.configId)
            val selected = id == profiles.activeProfileId
            ProfileRow(
                profile = profile,
                label = profiles.label(profile),
                selected = selected,
                enabled = enabled,
                onSelect = { onSelect(id) },
                onEdit = { onEdit(id) },
            )
        }
    }
}

@Composable
private fun ProfileRow(
    profile: AssistantSettings,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
) {
    val provider = AssistantProviderPresets.find(AssistantProviderPresets.selection(profile))
    val reasoningTag = profile.reasoningEffort.id.takeIf {
        supportsAssistantReasoningEffort(
            baseUrl = profile.baseUrl,
            modelId = profile.modelId,
            protocol = profile.protocol,
        ) && profile.reasoningEffort != AssistantReasoningEffort.LOW
    }
    val subtitle = listOfNotNull(
        provider?.displayName ?: profile.baseUrl.takeIf { label == profile.name },
        profile.modelId.takeUnless { it == profile.name },
        reasoningTag,
    ).joinToString(" · ")
    val shape = MaterialTheme.shapes.medium
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val supportingColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val iconTint = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            ),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val icon = provider?.icon ?: nanoModelIcon(profile.modelId)
            if (icon != null) {
                Icon(
                    painter = painterResource(icon),
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = supportingColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onEdit,
                enabled = enabled,
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = stringResource(
                        Res.string.nano_edit_named_profile,
                        label,
                    ),
                )
            }
        }
    }
}

@Composable
internal fun protocolLabel(protocol: AssistantProtocol): String = when (protocol) {
    AssistantProtocol.OPENAI_COMPATIBLE -> stringResource(Res.string.nano_openai_compatible)
    AssistantProtocol.ANTHROPIC_MESSAGES -> "Claude"
    AssistantProtocol.GEMINI_GENERATE_CONTENT -> "Gemini"
}
