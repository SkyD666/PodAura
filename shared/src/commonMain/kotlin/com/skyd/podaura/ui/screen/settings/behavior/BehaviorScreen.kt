package com.skyd.podaura.ui.screen.settings.behavior

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.FilterAlt
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.SwipeLeft
import androidx.compose.material.icons.outlined.SwipeRight
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import com.skyd.compone.component.DefaultBackClick
import com.skyd.compone.component.dialog.ComponeDialog
import com.skyd.podaura.model.preference.appearance.media.MediaFileFilterPreference
import com.skyd.podaura.model.preference.behavior.DefaultHomeTabPreference
import com.skyd.podaura.model.preference.behavior.LoadNetImageOnWifiOnlyPreference
import com.skyd.podaura.model.preference.behavior.article.AlwaysShowArticleFilterPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleSwipeActionPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleSwipeLeftActionPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleSwipeRightActionPreference
import com.skyd.podaura.model.preference.behavior.article.ArticleTapActionPreference
import com.skyd.podaura.model.preference.behavior.article.DeduplicateTitleInDescPreference
import com.skyd.podaura.model.preference.behavior.calendar.CalendarHideMutedArticlePreference
import com.skyd.podaura.model.preference.behavior.feed.HideEmptyDefaultPreference
import com.skyd.podaura.model.preference.behavior.feed.HideMutedFeedPreference
import com.skyd.podaura.model.preference.behavior.playlist.ReverseLoadArticlePlaylistPreference
import com.skyd.podaura.ui.component.ClipboardTextField
import com.skyd.podaura.ui.screen.settings.DropdownPreferenceSettingsItem
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.settings.BaseSettingsItem
import com.skyd.settings.SwitchSettingsItem
import com.skyd.settings.suspendString
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.behavior_screen_article_screen_always_show_filter
import podaura.shared.generated.resources.behavior_screen_article_screen_category
import podaura.shared.generated.resources.behavior_screen_article_screen_deduplicate_title_in_desc
import podaura.shared.generated.resources.behavior_screen_article_screen_deduplicate_title_in_desc_description
import podaura.shared.generated.resources.behavior_screen_article_swipe_left_action
import podaura.shared.generated.resources.behavior_screen_article_swipe_right_action
import podaura.shared.generated.resources.behavior_screen_article_tap_action
import podaura.shared.generated.resources.behavior_screen_calendar_hide_muted_article
import podaura.shared.generated.resources.behavior_screen_common_category
import podaura.shared.generated.resources.behavior_screen_default_home_tab
import podaura.shared.generated.resources.behavior_screen_default_home_tab_description
import podaura.shared.generated.resources.behavior_screen_feed_screen_category
import podaura.shared.generated.resources.behavior_screen_feed_screen_hide_empty_default
import podaura.shared.generated.resources.behavior_screen_feed_screen_hide_empty_default_description
import podaura.shared.generated.resources.behavior_screen_feed_screen_hide_muted_feed
import podaura.shared.generated.resources.behavior_screen_load_net_image_on_wifi_only
import podaura.shared.generated.resources.behavior_screen_media_file_filter
import podaura.shared.generated.resources.behavior_screen_media_file_filter_placeholder
import podaura.shared.generated.resources.behavior_screen_media_screen_category
import podaura.shared.generated.resources.behavior_screen_name
import podaura.shared.generated.resources.behavior_screen_reverse_load_article_playlist
import podaura.shared.generated.resources.calendar_screen_name
import podaura.shared.generated.resources.cancel
import podaura.shared.generated.resources.ic_ink_eraser_24
import podaura.shared.generated.resources.ok
import podaura.shared.generated.resources.playlist_screen_name


@Serializable
data object BehaviorRoute : NavKey

@Composable
fun BehaviorScreen(
    onBack: (() -> Unit)? = DefaultBackClick,
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val scope = rememberCoroutineScope()
    var openMediaFileFilterDialog by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsScreenScaffold(
        title = stringResource(Res.string.behavior_screen_name),
        windowInsets = windowInsets,
        onBack = onBack,
    ) {
        group(text = { getString(Res.string.behavior_screen_common_category) }) {
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(Icons.Outlined.Home),
                    text = stringResource(Res.string.behavior_screen_default_home_tab),
                    preference = DefaultHomeTabPreference,
                    values = DefaultHomeTabPreference.values,
                    displayName = { DefaultHomeTabPreference.toDisplayName(it) },
                    descriptionText = { displayName ->
                        stringResource(
                            Res.string.behavior_screen_default_home_tab_description,
                            displayName,
                        )
                    },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Wifi,
                    text = stringResource(Res.string.behavior_screen_load_net_image_on_wifi_only),
                    description = null,
                    checked = LoadNetImageOnWifiOnlyPreference.current,
                    onCheckedChange = { LoadNetImageOnWifiOnlyPreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.behavior_screen_feed_screen_category) }) {
            item {
                SwitchSettingsItem(
                    imageVector = if (HideEmptyDefaultPreference.current) {
                        Icons.Outlined.VisibilityOff
                    } else {
                        Icons.Outlined.Visibility
                    },
                    text = stringResource(Res.string.behavior_screen_feed_screen_hide_empty_default),
                    description = stringResource(Res.string.behavior_screen_feed_screen_hide_empty_default_description),
                    checked = HideEmptyDefaultPreference.current,
                    onCheckedChange = { HideEmptyDefaultPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.AutoMirrored.Outlined.VolumeOff,
                    text = stringResource(Res.string.behavior_screen_feed_screen_hide_muted_feed),
                    checked = HideMutedFeedPreference.current,
                    onCheckedChange = { HideMutedFeedPreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.behavior_screen_article_screen_category) }) {
            item {
                SwitchSettingsItem(
                    painter = painterResource(Res.drawable.ic_ink_eraser_24),
                    text = stringResource(Res.string.behavior_screen_article_screen_deduplicate_title_in_desc),
                    description = stringResource(Res.string.behavior_screen_article_screen_deduplicate_title_in_desc_description),
                    checked = DeduplicateTitleInDescPreference.current,
                    onCheckedChange = { DeduplicateTitleInDescPreference.put(scope, it) },
                )
            }
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(image = Icons.AutoMirrored.Outlined.Article),
                    text = stringResource(Res.string.behavior_screen_article_tap_action),
                    preference = ArticleTapActionPreference,
                    values = ArticleTapActionPreference.values,
                    displayName = { ArticleTapActionPreference.toDisplayName(it) },
                )
            }
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(image = Icons.Outlined.SwipeLeft),
                    text = stringResource(Res.string.behavior_screen_article_swipe_left_action),
                    preference = ArticleSwipeLeftActionPreference,
                    values = ArticleSwipeLeftActionPreference.values,
                    displayName = { ArticleSwipeActionPreference.toDisplayName(it) },
                )
            }
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(image = Icons.Outlined.SwipeRight),
                    text = stringResource(Res.string.behavior_screen_article_swipe_right_action),
                    preference = ArticleSwipeRightActionPreference,
                    values = ArticleSwipeRightActionPreference.values,
                    displayName = { ArticleSwipeActionPreference.toDisplayName(it) },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.FilterAlt,
                    text = stringResource(Res.string.behavior_screen_article_screen_always_show_filter),
                    checked = AlwaysShowArticleFilterPreference.current,
                    onCheckedChange = { AlwaysShowArticleFilterPreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.playlist_screen_name) }) {
            item {
                SwitchSettingsItem(
                    checked = ReverseLoadArticlePlaylistPreference.current,
                    text = stringResource(Res.string.behavior_screen_reverse_load_article_playlist),
                    imageVector = Icons.Outlined.SwapVert,
                    description = null,
                    onCheckedChange = { ReverseLoadArticlePlaylistPreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.calendar_screen_name) }) {
            item {
                SwitchSettingsItem(
                    checked = CalendarHideMutedArticlePreference.current,
                    text = stringResource(Res.string.behavior_screen_calendar_hide_muted_article),
                    imageVector = if (CalendarHideMutedArticlePreference.current) {
                        Icons.Outlined.VisibilityOff
                    } else {
                        Icons.Outlined.Visibility
                    },
                    description = null,
                    onCheckedChange = { CalendarHideMutedArticlePreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.behavior_screen_media_screen_category) }) {
            item {
                val mediaFileFilter = MediaFileFilterPreference.current
                BaseSettingsItem(
                    icon = rememberVectorPainter(image = Icons.Outlined.FilterAlt),
                    text = stringResource(Res.string.behavior_screen_media_file_filter),
                    descriptionText = suspendString(mediaFileFilter) {
                        MediaFileFilterPreference.toDisplayName(it)
                    },
                    onClick = { openMediaFileFilterDialog = mediaFileFilter },
                )
            }
        }
    }

    if (openMediaFileFilterDialog != null) {
        MediaFileFilterDialog(
            onDismissRequest = { openMediaFileFilterDialog = null },
            initValue = openMediaFileFilterDialog!!,
            onConfirm = { MediaFileFilterPreference.put(scope, it) },
        )
    }
}

@Composable
internal fun MediaFileFilterDialog(
    onDismissRequest: () -> Unit,
    initValue: String,
    onConfirm: (String) -> Unit,
) {
    var value by rememberSaveable { mutableStateOf(initValue) }

    ComponeDialog(
        onDismissRequest = onDismissRequest,
        icon = { Icon(Icons.Outlined.FilterAlt, contentDescription = null) },
        title = { Text(stringResource(Res.string.behavior_screen_media_file_filter)) },
        text = {
            Column {
                ClipboardTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = value,
                    singleLine = true,
                    onValueChange = { value = it },
                    onConfirm = onConfirm,
                    placeholder = stringResource(Res.string.behavior_screen_media_file_filter_placeholder)
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MediaFileFilterPreference.values.forEach { filter ->
                        val selected = value == filter
                        FilterChip(
                            selected = selected,
                            onClick = { value = filter },
                            label = {
                                Text(suspendString { MediaFileFilterPreference.toDisplayName(filter) })
                            },
                            shapes = FilterChipDefaults.shapes(),
                            colors = FilterChipDefaults.tonalFilterChipColors(),
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Done,
                                        contentDescription = null,
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }

        },
        confirmButton = {
            val enabled = value.isNotBlank() && runCatching { Regex(value) }.isSuccess
            TextButton(
                enabled = enabled,
                onClick = {
                    onConfirm(value)
                    onDismissRequest()
                },
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(
                    text = stringResource(Res.string.ok),
                    color = if (enabled) {
                        Color.Unspecified
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest, shapes = ButtonDefaults.shapes()) {
                Text(text = stringResource(Res.string.cancel))
            }
        },
    )
}
