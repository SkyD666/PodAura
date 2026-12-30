package com.skyd.podaura.ui.screen.settings

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tonality
import androidx.compose.material.icons.outlined.WidthNormal
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.skyd.compone.component.BackIcon
import com.skyd.compone.component.ComponeScaffold
import com.skyd.compone.component.ComponeTopBar
import com.skyd.compone.component.ComponeTopBarStyle
import com.skyd.compone.component.DefaultBackClick
import com.skyd.compone.component.DefaultBackInvoker
import com.skyd.compone.component.dialog.SliderWithLabelDialog
import com.skyd.compone.component.menu.CheckableListMenu
import com.skyd.compone.component.pointerOnBack
import com.skyd.fundation.ext.format
import com.skyd.podaura.model.preference.BasePreference
import com.skyd.podaura.model.preference.appearance.feed.TonalElevationPreferenceUtil
import com.skyd.podaura.ui.component.dialog.ItemMinWidthDialog
import com.skyd.settings.BaseSettingsItem
import com.skyd.settings.SettingsDefaults
import com.skyd.settings.SettingsLazyColumn
import com.skyd.settings.dsl.SettingsBaseItemScope
import com.skyd.settings.dsl.SettingsLazyListScope
import com.skyd.settings.suspendString
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.min_width_dp
import podaura.shared.generated.resources.tonal_elevation

private class SettingsDialogHost {
    var content by mutableStateOf<(@Composable (CoroutineScope) -> Unit)?>(null)
        private set

    var token by mutableIntStateOf(0)
        private set

    fun show(dialog: @Composable (CoroutineScope) -> Unit) {
        token++
        content = dialog
    }

    fun dismiss() {
        content = null
    }
}

private val LocalSettingsDialogHost = staticCompositionLocalOf<SettingsDialogHost?> { null }

@Composable
internal fun SettingsScreenScaffold(
    title: String,
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
    onBack: (() -> Unit)? = DefaultBackInvoker,
    snackbarHost: @Composable () -> Unit = {},
    content: SettingsLazyListScope.() -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val isDefaultBack = onBack === DefaultBackInvoker || onBack === DefaultBackClick
    val dialogHost = remember { SettingsDialogHost() }
    val dialogScope = rememberCoroutineScope()

    ComponeScaffold(
        modifier = if (isDefaultBack) Modifier else Modifier.pointerOnBack(onBack = onBack),
        snackbarHost = snackbarHost,
        topBar = {
            ComponeTopBar(
                style = ComponeTopBarStyle.LargeFlexible,
                scrollBehavior = scrollBehavior,
                title = { Text(text = title) },
                navigationIcon = {
                    when {
                        isDefaultBack -> BackIcon()
                        onBack != null -> BackIcon(onClick = onBack)
                    }
                },
                windowInsets = windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
        },
        contentWindowInsets = windowInsets,
    ) { innerPadding ->
        CompositionLocalProvider(LocalSettingsDialogHost provides dialogHost) {
            SettingsLazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(scrollBehavior.nestedScrollConnection),
                contentPadding = innerPadding,
                content = content,
            )
        }
        dialogHost.content?.let { activeDialog ->
            key(dialogHost.token) {
                activeDialog(dialogScope)
            }
        }
    }
}

@Composable
internal fun <T : Any> SettingsBaseItemScope.DropdownPreferenceSettingsItem(
    icon: Painter?,
    text: String,
    preference: BasePreference<T>,
    values: Array<T>,
    displayName: suspend (T) -> String,
    descriptionText: @Composable (displayName: String) -> String = { it },
    enabled: Boolean = SettingsDefaults.baseItemEnabled,
) {
    DropdownPreferenceSettingsItem(
        icon = icon,
        text = text,
        preference = preference,
        values = remember(values) { values.toList() },
        displayName = displayName,
        descriptionText = descriptionText,
        enabled = enabled,
    )
}

@Composable
internal fun <T : Any> SettingsBaseItemScope.DropdownPreferenceSettingsItem(
    icon: Painter?,
    text: String,
    preference: BasePreference<T>,
    values: Collection<T>,
    displayName: suspend (T) -> String,
    descriptionText: @Composable (displayName: String) -> String = { it },
    enabled: Boolean = SettingsDefaults.baseItemEnabled,
) {
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    val current = preference.current
    val currentDisplayName = suspendString(current) { displayName(it) }
    BaseSettingsItem(
        icon = icon,
        text = text,
        descriptionText = descriptionText(currentDisplayName),
        enabled = enabled,
        extraContent = {
            CheckableListMenu(
                expanded = expanded,
                current = current,
                values = values,
                displayName = displayName,
                onChecked = { preference.put(scope, it) },
                onDismissRequest = { expanded = false },
            )
        },
        onClick = { expanded = true },
    )
}

@Composable
internal fun SettingsBaseItemScope.TonalElevationSettingsItem(
    preference: BasePreference<Float>,
) {
    val dialogHost = LocalSettingsDialogHost.current
    val scope = rememberCoroutineScope()
    var fallbackOpenDialog by remember { mutableStateOf(false) }
    val current = preference.current

    BaseSettingsItem(
        icon = rememberVectorPainter(Icons.Outlined.Tonality),
        text = stringResource(Res.string.tonal_elevation),
        descriptionText = TonalElevationPreferenceUtil.toDisplay(current),
        onClick = {
            if (dialogHost != null) {
                val initValue = current
                dialogHost.show { dialogScope ->
                    TonalElevationDialog(
                        onDismissRequest = dialogHost::dismiss,
                        initValue = initValue,
                        defaultValue = { preference.default },
                        onConfirm = {
                            preference.put(dialogScope, it)
                            dialogHost.dismiss()
                        },
                    )
                }
            } else {
                fallbackOpenDialog = true
            }
        },
    )
    if (dialogHost == null && fallbackOpenDialog) {
        TonalElevationDialog(
            onDismissRequest = { fallbackOpenDialog = false },
            initValue = current,
            defaultValue = { preference.default },
            onConfirm = {
                preference.put(scope, it)
                fallbackOpenDialog = false
            },
        )
    }
}

@Composable
internal fun TonalElevationDialog(
    onDismissRequest: () -> Unit,
    initValue: Float,
    defaultValue: () -> Float,
    onConfirm: (Float) -> Unit,
) {
    val sliderState = rememberSliderState(
        value = initValue,
        trackRange = -6f..12f,
    )
    SliderWithLabelDialog(
        onDismissRequest = onDismissRequest,
        state = sliderState,
        defaultValue = defaultValue,
        icon = Icons.Outlined.Tonality,
        title = stringResource(Res.string.tonal_elevation),
        label = { TonalElevationPreferenceUtil.toDisplay(it) },
        onConfirm = onConfirm,
    )
}

@Composable
internal fun SettingsBaseItemScope.ItemMinWidthSettingsItem(
    preference: BasePreference<Float>,
    icon: Painter? = rememberVectorPainter(Icons.Outlined.WidthNormal),
    text: String = stringResource(Res.string.min_width_dp),
    trackRange: ClosedFloatingPointRange<Float> = 200f..1000f,
) {
    val dialogHost = LocalSettingsDialogHost.current
    val scope = rememberCoroutineScope()
    var fallbackOpenDialog by remember { mutableStateOf(false) }
    val current = preference.current

    BaseSettingsItem(
        icon = icon,
        text = text,
        descriptionText = current.format(2) + " dp",
        onClick = {
            if (dialogHost != null) {
                val initValue = current
                dialogHost.show { dialogScope ->
                    ItemMinWidthDialog(
                        onDismissRequest = dialogHost::dismiss,
                        initValue = initValue,
                        defaultValue = { preference.default },
                        trackRange = trackRange,
                        onConfirm = {
                            preference.put(dialogScope, it)
                            dialogHost.dismiss()
                        },
                    )
                }
            } else {
                fallbackOpenDialog = true
            }
        },
    )
    if (dialogHost == null && fallbackOpenDialog) {
        ItemMinWidthDialog(
            onDismissRequest = { fallbackOpenDialog = false },
            initValue = current,
            defaultValue = { preference.default },
            trackRange = trackRange,
            onConfirm = {
                preference.put(scope, it)
                fallbackOpenDialog = false
            },
        )
    }
}
