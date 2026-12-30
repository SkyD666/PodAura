package com.skyd.podaura.ui.screen.settings.data.deleteconstraint

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation3.runtime.NavKey
import com.skyd.podaura.model.preference.data.delete.KeepArticlesWithDownloadTasksPreference
import com.skyd.podaura.model.preference.data.delete.KeepFavoriteArticlesPreference
import com.skyd.podaura.model.preference.data.delete.KeepPlaylistArticlesPreference
import com.skyd.podaura.model.preference.data.delete.KeepUnreadArticlesPreference
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.settings.SwitchSettingsItem
import com.skyd.settings.TipSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.delete_constraint_screen_keep_download_task_articles
import podaura.shared.generated.resources.delete_constraint_screen_keep_download_task_articles_description
import podaura.shared.generated.resources.delete_constraint_screen_keep_favorite_articles
import podaura.shared.generated.resources.delete_constraint_screen_keep_playlist_articles
import podaura.shared.generated.resources.delete_constraint_screen_keep_playlist_articles_description
import podaura.shared.generated.resources.delete_constraint_screen_keep_unread_articles
import podaura.shared.generated.resources.delete_constraint_screen_name
import podaura.shared.generated.resources.delete_constraint_screen_options_tip


@Serializable
data object DeleteConstraintRoute : NavKey

@Composable
fun DeleteConstraintScreen(
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val scope = rememberCoroutineScope()

    SettingsScreenScaffold(
        title = stringResource(Res.string.delete_constraint_screen_name),
        windowInsets = windowInsets,
    ) {
        group {
            item {
                SwitchSettingsItem(
                    checked = KeepUnreadArticlesPreference.current,
                    imageVector = Icons.Outlined.MarkEmailUnread,
                    text = stringResource(Res.string.delete_constraint_screen_keep_unread_articles),
                    onCheckedChange = { KeepUnreadArticlesPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    checked = KeepFavoriteArticlesPreference.current,
                    imageVector = Icons.Outlined.Favorite,
                    text = stringResource(Res.string.delete_constraint_screen_keep_favorite_articles),
                    onCheckedChange = { KeepFavoriteArticlesPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    checked = KeepPlaylistArticlesPreference.current,
                    imageVector = Icons.AutoMirrored.Outlined.PlaylistPlay,
                    text = stringResource(Res.string.delete_constraint_screen_keep_playlist_articles),
                    description = stringResource(Res.string.delete_constraint_screen_keep_playlist_articles_description),
                    onCheckedChange = { KeepPlaylistArticlesPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    checked = KeepArticlesWithDownloadTasksPreference.current,
                    imageVector = Icons.Outlined.Download,
                    text = stringResource(Res.string.delete_constraint_screen_keep_download_task_articles),
                    description = stringResource(Res.string.delete_constraint_screen_keep_download_task_articles_description),
                    onCheckedChange = {
                        KeepArticlesWithDownloadTasksPreference.put(scope, it)
                    },
                )
            }
            otherItem {
                TipSettingsItem(stringResource(Res.string.delete_constraint_screen_options_tip))
            }
        }
    }
}
