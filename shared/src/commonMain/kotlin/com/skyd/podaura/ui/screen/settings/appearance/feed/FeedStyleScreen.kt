package com.skyd.podaura.ui.screen.settings.appearance.feed

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.navigation3.runtime.NavKey
import com.skyd.podaura.model.preference.appearance.feed.FeedListTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.feed.FeedNumberBadgePreference
import com.skyd.podaura.model.preference.appearance.feed.FeedTopBarTonalElevationPreference
import com.skyd.podaura.ui.screen.settings.DropdownPreferenceSettingsItem
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.podaura.ui.screen.settings.TonalElevationSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.feed_style_screen_group_list_category
import podaura.shared.generated.resources.feed_style_screen_name
import podaura.shared.generated.resources.feed_style_screen_number_badge
import podaura.shared.generated.resources.feed_style_screen_top_bar_category


@Serializable
data object FeedStyleRoute : NavKey

@Composable
fun FeedStyleScreen(
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    SettingsScreenScaffold(
        title = stringResource(Res.string.feed_style_screen_name),
        windowInsets = windowInsets,
    ) {
        group(text = { getString(Res.string.feed_style_screen_top_bar_category) }) {
            item {
                TonalElevationSettingsItem(preference = FeedTopBarTonalElevationPreference)
            }
        }
        group(text = { getString(Res.string.feed_style_screen_group_list_category) }) {
            item {
                TonalElevationSettingsItem(preference = FeedListTonalElevationPreference)
            }
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(Icons.Outlined.Pin),
                    text = stringResource(Res.string.feed_style_screen_number_badge),
                    preference = FeedNumberBadgePreference,
                    values = FeedNumberBadgePreference.values,
                    displayName = { FeedNumberBadgePreference.toDisplayName(it) },
                )
            }
        }
    }
}
