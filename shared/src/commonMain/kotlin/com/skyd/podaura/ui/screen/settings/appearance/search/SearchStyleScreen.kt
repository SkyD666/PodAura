package com.skyd.podaura.ui.screen.settings.appearance.search

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavKey
import com.skyd.podaura.model.preference.appearance.search.SearchItemMinWidthPreference
import com.skyd.podaura.model.preference.appearance.search.SearchListTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.search.SearchTopBarTonalElevationPreference
import com.skyd.podaura.ui.screen.settings.ItemMinWidthSettingsItem
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.podaura.ui.screen.settings.TonalElevationSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.search_style_screen_name
import podaura.shared.generated.resources.search_style_screen_search_item_category
import podaura.shared.generated.resources.search_style_screen_search_list_category
import podaura.shared.generated.resources.search_style_screen_top_bar_category


@Serializable
data object SearchStyleRoute : NavKey

@Composable
fun SearchStyleScreen(
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    SettingsScreenScaffold(
        title = stringResource(Res.string.search_style_screen_name),
        windowInsets = windowInsets,
    ) {
        group(text = { getString(Res.string.search_style_screen_top_bar_category) }) {
            item {
                TonalElevationSettingsItem(preference = SearchTopBarTonalElevationPreference)
            }
        }
        group(text = { getString(Res.string.search_style_screen_search_list_category) }) {
            item {
                TonalElevationSettingsItem(preference = SearchListTonalElevationPreference)
            }
        }
        group(text = { getString(Res.string.search_style_screen_search_item_category) }) {
            item {
                ItemMinWidthSettingsItem(preference = SearchItemMinWidthPreference)
            }
        }
    }
}