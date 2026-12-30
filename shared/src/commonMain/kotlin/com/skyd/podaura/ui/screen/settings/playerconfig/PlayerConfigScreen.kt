package com.skyd.podaura.ui.screen.settings.playerconfig

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.Speaker
import androidx.compose.material.icons.outlined.Timelapse
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.navigation3.runtime.NavKey
import com.skyd.compone.component.DefaultBackClick
import com.skyd.compone.component.dialog.SliderWithLabelDialog
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.isPhone
import com.skyd.fundation.util.platform
import com.skyd.podaura.ext.fileSize
import com.skyd.podaura.ext.toSignedString
import com.skyd.podaura.model.preference.player.BackgroundPlayPreference
import com.skyd.podaura.model.preference.player.DirectBackgroundPlayPreference
import com.skyd.podaura.model.preference.player.PauseOnScreenOffPreference
import com.skyd.podaura.model.preference.player.PlayerAutoPipPreference
import com.skyd.podaura.model.preference.player.PlayerDoubleTapPreference
import com.skyd.podaura.model.preference.player.PlayerForwardSecondsPreference
import com.skyd.podaura.model.preference.player.PlayerMaxBackCacheSizePreference
import com.skyd.podaura.model.preference.player.PlayerMaxCacheSizePreference
import com.skyd.podaura.model.preference.player.PlayerReplaySecondsPreference
import com.skyd.podaura.model.preference.player.PlayerSeekOptionPreference
import com.skyd.podaura.model.preference.player.PlayerShowForwardSecondsButtonPreference
import com.skyd.podaura.model.preference.player.PlayerShowProgressIndicatorPreference
import com.skyd.podaura.model.preference.player.PlayerShowReplaySecondsButtonPreference
import com.skyd.podaura.model.preference.player.PlayerShowScreenshotButtonPreference
import com.skyd.podaura.ui.screen.settings.DropdownPreferenceSettingsItem
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.podaura.ui.screen.settings.playerconfig.advanced.PlayerConfigAdvancedRoute
import com.skyd.settings.BaseSettingsItem
import com.skyd.settings.SwitchBaseSettingsItem
import com.skyd.settings.SwitchSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.player_config_advanced_screen_name
import podaura.shared.generated.resources.player_config_screen_advanced_category
import podaura.shared.generated.resources.player_config_screen_appearance_category
import podaura.shared.generated.resources.player_config_screen_auto_pip
import podaura.shared.generated.resources.player_config_screen_auto_pip_description
import podaura.shared.generated.resources.player_config_screen_background_play
import podaura.shared.generated.resources.player_config_screen_background_play_description
import podaura.shared.generated.resources.player_config_screen_behavior_category
import podaura.shared.generated.resources.player_config_screen_cache_category
import podaura.shared.generated.resources.player_config_screen_direct_background_play
import podaura.shared.generated.resources.player_config_screen_direct_background_play_description
import podaura.shared.generated.resources.player_config_screen_direct_background_play_disabled
import podaura.shared.generated.resources.player_config_screen_double_tap
import podaura.shared.generated.resources.player_config_screen_forward_second_button_value
import podaura.shared.generated.resources.player_config_screen_forward_seconds
import podaura.shared.generated.resources.player_config_screen_forward_seconds_description
import podaura.shared.generated.resources.player_config_screen_max_back_cache_size
import podaura.shared.generated.resources.player_config_screen_max_cache_size
import podaura.shared.generated.resources.player_config_screen_name
import podaura.shared.generated.resources.player_config_screen_pause_on_screen_off
import podaura.shared.generated.resources.player_config_screen_pause_on_screen_off_ios_description
import podaura.shared.generated.resources.player_config_screen_replay_second_button_value
import podaura.shared.generated.resources.player_config_screen_replay_seconds_description
import podaura.shared.generated.resources.player_config_screen_seek_option
import podaura.shared.generated.resources.player_config_screen_show_progress_indicator
import podaura.shared.generated.resources.player_config_screen_show_progress_indicator_description
import podaura.shared.generated.resources.player_config_screen_show_screenshot_button
import podaura.shared.generated.resources.player_config_screen_show_screenshot_button_description


@Serializable
data object PlayerConfigRoute : NavKey

@Composable
fun PlayerConfigScreen(
    onBack: (() -> Unit)? = DefaultBackClick,
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val scope = rememberCoroutineScope()
    val navBackStack = LocalNavBackStack.current
    var openReplaySecondDialog by rememberSaveable { mutableStateOf(false) }
    var openForwardSecondDialog by rememberSaveable { mutableStateOf(false) }
    var openMaxCacheSizeDialog by rememberSaveable { mutableStateOf(false) }
    var openMaxBackCacheSizeDialog by rememberSaveable { mutableStateOf(false) }

    SettingsScreenScaffold(
        title = stringResource(Res.string.player_config_screen_name),
        windowInsets = windowInsets,
        onBack = onBack,
    ) {
        group(text = { getString(Res.string.player_config_screen_behavior_category) }) {
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Speaker,
                    text = stringResource(Res.string.player_config_screen_background_play),
                    description = stringResource(Res.string.player_config_screen_background_play_description),
                    checked = BackgroundPlayPreference.current,
                    onCheckedChange = { BackgroundPlayPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.PlayCircleOutline,
                    text = stringResource(Res.string.player_config_screen_direct_background_play),
                    description = stringResource(
                        if (BackgroundPlayPreference.current) {
                            Res.string.player_config_screen_direct_background_play_description
                        } else {
                            Res.string.player_config_screen_direct_background_play_disabled
                        }
                    ),
                    enabled = BackgroundPlayPreference.current,
                    checked = BackgroundPlayPreference.current && DirectBackgroundPlayPreference.current,
                    onCheckedChange = { DirectBackgroundPlayPreference.put(scope, it) },
                )
            }
            if (platform.isPhone) {
                item {
                    SwitchSettingsItem(
                        imageVector = Icons.Outlined.ScreenLockPortrait,
                        text = stringResource(Res.string.player_config_screen_pause_on_screen_off),
                        description = if (platform == Platform.iOS) {
                            stringResource(Res.string.player_config_screen_pause_on_screen_off_ios_description)
                        } else {
                            null
                        },
                        checked = PauseOnScreenOffPreference.current,
                        onCheckedChange = { PauseOnScreenOffPreference.put(scope, it) },
                    )
                }
            }
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(image = Icons.Outlined.TouchApp),
                    text = stringResource(Res.string.player_config_screen_double_tap),
                    preference = PlayerDoubleTapPreference,
                    values = PlayerDoubleTapPreference.values,
                    displayName = { PlayerDoubleTapPreference.toDisplayName(it) },
                )
            }
            if (platform == Platform.Android || platform == Platform.iOS) {
                item {
                    SwitchSettingsItem(
                        imageVector = Icons.Outlined.PictureInPictureAlt,
                        text = stringResource(Res.string.player_config_screen_auto_pip),
                        description = stringResource(Res.string.player_config_screen_auto_pip_description),
                        checked = PlayerAutoPipPreference.current,
                        onCheckedChange = { PlayerAutoPipPreference.put(scope, it) },
                    )
                }
            }
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(Icons.AutoMirrored.Outlined.Redo),
                    text = stringResource(Res.string.player_config_screen_seek_option),
                    preference = PlayerSeekOptionPreference,
                    values = PlayerSeekOptionPreference.values,
                    displayName = { PlayerSeekOptionPreference.toDisplayName(it) },
                )
            }
        }
        group(text = { getString(Res.string.player_config_screen_appearance_category) }) {
            if (platform == Platform.Android) {
                item {
                    SwitchSettingsItem(
                        imageVector = Icons.Outlined.PhotoCamera,
                        text = stringResource(Res.string.player_config_screen_show_screenshot_button),
                        description = stringResource(Res.string.player_config_screen_show_screenshot_button_description),
                        checked = PlayerShowScreenshotButtonPreference.current,
                        onCheckedChange = {
                            PlayerShowScreenshotButtonPreference.put(scope, it)
                        },
                    )
                }
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Timelapse,
                    text = stringResource(Res.string.player_config_screen_show_progress_indicator),
                    description = stringResource(Res.string.player_config_screen_show_progress_indicator_description),
                    checked = PlayerShowProgressIndicatorPreference.current,
                    onCheckedChange = { PlayerShowProgressIndicatorPreference.put(scope, it) },
                )
            }
            item {
                val replaySeconds = PlayerReplaySecondsPreference.current
                SwitchBaseSettingsItem(
                    imageVector = Icons.Outlined.Replay,
                    text = stringResource(
                        Res.string.player_config_screen_forward_seconds,
                        replaySeconds.toSignedString(),
                    ),
                    description = stringResource(
                        Res.string.player_config_screen_replay_seconds_description,
                        replaySeconds.toSignedString(),
                    ),
                    checked = PlayerShowReplaySecondsButtonPreference.current,
                    onCheckedChange = {
                        PlayerShowReplaySecondsButtonPreference.put(scope, it)
                    },
                    onClick = { openReplaySecondDialog = true },
                )
            }
            item {
                val forwardSeconds = PlayerForwardSecondsPreference.current
                SwitchBaseSettingsItem(
                    imageVector = Icons.Outlined.Refresh,
                    text = stringResource(
                        Res.string.player_config_screen_forward_seconds,
                        forwardSeconds.toSignedString(),
                    ),
                    description = stringResource(
                        Res.string.player_config_screen_forward_seconds_description,
                        forwardSeconds.toSignedString(),
                    ),
                    checked = PlayerShowForwardSecondsButtonPreference.current,
                    onCheckedChange = {
                        PlayerShowForwardSecondsButtonPreference.put(scope, it)
                    },
                    onClick = { openForwardSecondDialog = true },
                )
            }
        }
        group(text = { getString(Res.string.player_config_screen_cache_category) }) {
            item {
                BaseSettingsItem(
                    icon = rememberVectorPainter(Icons.AutoMirrored.Outlined.KeyboardArrowRight),
                    text = stringResource(Res.string.player_config_screen_max_cache_size),
                    descriptionText = PlayerMaxCacheSizePreference.current.fileSize(),
                    onClick = { openMaxCacheSizeDialog = true },
                )
            }
            item {
                BaseSettingsItem(
                    icon = rememberVectorPainter(Icons.AutoMirrored.Outlined.KeyboardArrowLeft),
                    text = stringResource(Res.string.player_config_screen_max_back_cache_size),
                    descriptionText = PlayerMaxBackCacheSizePreference.current.fileSize(),
                    onClick = { openMaxBackCacheSizeDialog = true },
                )
            }
        }
        group(text = { getString(Res.string.player_config_screen_advanced_category) }) {
            item {
                BaseSettingsItem(
                    icon = null,
                    text = stringResource(Res.string.player_config_advanced_screen_name),
                    descriptionText = null,
                    onClick = { navBackStack.add(PlayerConfigAdvancedRoute) },
                )
            }
        }
    }

    ReplaySecondsDialog(
        visible = { openReplaySecondDialog },
        onDismissRequest = { openReplaySecondDialog = false },
    )
    ForwardSecondsDialog(
        visible = { openForwardSecondDialog },
        onDismissRequest = { openForwardSecondDialog = false },
    )

    if (openMaxCacheSizeDialog) {
        MaxCacheSizeDialog(
            onDismissRequest = { openMaxCacheSizeDialog = false },
            title = stringResource(Res.string.player_config_screen_max_cache_size),
            initValue = PlayerMaxCacheSizePreference.current,
            defaultValue = { PlayerMaxCacheSizePreference.default },
            onConfirm = { PlayerMaxCacheSizePreference.put(scope, it) },
        )
    }
    if (openMaxBackCacheSizeDialog) {
        MaxCacheSizeDialog(
            onDismissRequest = { openMaxBackCacheSizeDialog = false },
            title = stringResource(Res.string.player_config_screen_max_back_cache_size),
            initValue = PlayerMaxBackCacheSizePreference.current,
            defaultValue = { PlayerMaxBackCacheSizePreference.default },
            onConfirm = { PlayerMaxBackCacheSizePreference.put(scope, it) },
        )
    }
}

@Composable
internal fun ReplaySecondsDialog(visible: () -> Boolean, onDismissRequest: () -> Unit) {
    if (visible()) {
        val scope = rememberCoroutineScope()
        SecondsDialog(
            value = PlayerReplaySecondsPreference.current,
            trackRange = PlayerReplaySecondsPreference.range,
            title = stringResource(Res.string.player_config_screen_replay_second_button_value),
            imageVector = Icons.Outlined.Replay,
            onDismissRequest = onDismissRequest,
            onReset = { PlayerReplaySecondsPreference.default },
            onConform = { PlayerReplaySecondsPreference.put(scope, it) },
        )
    }
}


@Composable
internal fun ForwardSecondsDialog(
    visible: () -> Boolean,
    onDismissRequest: () -> Unit
) {
    if (visible()) {
        val scope = rememberCoroutineScope()
        SecondsDialog(
            value = PlayerForwardSecondsPreference.current,
            trackRange = PlayerForwardSecondsPreference.range,
            title = stringResource(Res.string.player_config_screen_forward_second_button_value),
            imageVector = Icons.Outlined.Refresh,
            onDismissRequest = onDismissRequest,
            onReset = { PlayerForwardSecondsPreference.default },
            onConform = { PlayerForwardSecondsPreference.put(scope, it) },
        )
    }
}

@Composable
internal fun SecondsDialog(
    value: Int,
    trackRange: ClosedFloatingPointRange<Float>,
    title: String,
    imageVector: ImageVector,
    onDismissRequest: () -> Unit,
    onReset: () -> Int,
    onConform: (Int) -> Unit,
) {
    val sliderState = rememberSliderState(
        value = value.toFloat(),
        trackRange = trackRange
    )

    SliderWithLabelDialog(
        onDismissRequest = onDismissRequest,
        state = sliderState,
        defaultValue = { onReset().toFloat() },
        icon = imageVector,
        title = title,
        label = { "${it.toInt().toSignedString()}s" },
        showDismissButton = true,
        onConfirm = {
            onConform(it.toInt())
            onDismissRequest()
        },
    )
}

@Composable
internal fun MaxCacheSizeDialog(
    onDismissRequest: () -> Unit,
    title: String,
    initValue: Long,
    defaultValue: () -> Long,
    onConfirm: (Long) -> Unit,
) {
    val sliderState = rememberSliderState(
        value = initValue / 1048576f,
        trackRange = 1f .. maxCacheSizeMB.toFloat()
    )

    SliderWithLabelDialog(
        onDismissRequest = onDismissRequest,
        state = sliderState,
        defaultValue = { defaultValue().toFloat() / 1048576f },
        icon = Icons.Outlined.Save,
        title = title,
        label = { (it.toLong() * 1048576).fileSize() },
        showDismissButton = true,
        onConfirm = {
            onConfirm(it.toLong() * 1048576)
            onDismissRequest()
        },
    )
}
