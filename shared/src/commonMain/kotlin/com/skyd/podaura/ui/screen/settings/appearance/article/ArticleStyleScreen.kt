package com.skyd.podaura.ui.screen.settings.appearance.article

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.navigation3.runtime.NavKey
import com.skyd.podaura.model.preference.appearance.article.ArticleItemMinWidthPreference
import com.skyd.podaura.model.preference.appearance.article.ArticleItemTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.article.ArticleListTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.article.ArticleTopBarTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.article.ShowArticlePullRefreshPreference
import com.skyd.podaura.model.preference.appearance.article.ShowArticleTopBarRefreshPreference
import com.skyd.podaura.ui.screen.settings.ItemMinWidthSettingsItem
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.podaura.ui.screen.settings.TonalElevationSettingsItem
import com.skyd.settings.SwitchSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.article_style_screen_article_item_category
import podaura.shared.generated.resources.article_style_screen_article_list_category
import podaura.shared.generated.resources.article_style_screen_name
import podaura.shared.generated.resources.article_style_screen_pull_refresh
import podaura.shared.generated.resources.article_style_screen_pull_refresh_description
import podaura.shared.generated.resources.article_style_screen_top_bar_category
import podaura.shared.generated.resources.article_style_screen_top_bar_refresh
import podaura.shared.generated.resources.article_style_screen_top_bar_refresh_description


@Serializable
data object ArticleStyleRoute : NavKey

@Composable
fun ArticleStyleScreen(
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val scope = rememberCoroutineScope()

    SettingsScreenScaffold(
        title = stringResource(Res.string.article_style_screen_name),
        windowInsets = windowInsets,
    ) {
        group(text = { getString(Res.string.article_style_screen_top_bar_category) }) {
            item {
                TonalElevationSettingsItem(preference = ArticleTopBarTonalElevationPreference)
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Refresh,
                    text = stringResource(Res.string.article_style_screen_top_bar_refresh),
                    description = stringResource(Res.string.article_style_screen_top_bar_refresh_description),
                    checked = ShowArticleTopBarRefreshPreference.current,
                    onCheckedChange = { ShowArticleTopBarRefreshPreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.article_style_screen_article_list_category) }) {
            item {
                TonalElevationSettingsItem(preference = ArticleListTonalElevationPreference)
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Refresh,
                    text = stringResource(Res.string.article_style_screen_pull_refresh),
                    description = stringResource(Res.string.article_style_screen_pull_refresh_description),
                    checked = ShowArticlePullRefreshPreference.current,
                    onCheckedChange = { ShowArticlePullRefreshPreference.put(scope, it) },
                )
            }
        }
        group(text = { getString(Res.string.article_style_screen_article_item_category) }) {
            item {
                TonalElevationSettingsItem(preference = ArticleItemTonalElevationPreference)
            }
            item {
                ItemMinWidthSettingsItem(preference = ArticleItemMinWidthPreference)
            }
        }
    }
}