package com.skyd.podaura.ui.screen.settings.rssconfig

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryFull
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.navigation3.runtime.NavKey
import com.skyd.compone.component.DefaultBackClick
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.podaura.model.preference.rss.ParseLinkTagAsEnclosurePreference
import com.skyd.podaura.model.preference.rss.RssSyncBatteryNotLowConstraintPreference
import com.skyd.podaura.model.preference.rss.RssSyncChargingConstraintPreference
import com.skyd.podaura.model.preference.rss.RssSyncFrequencyPreference
import com.skyd.podaura.model.preference.rss.RssSyncWifiConstraintPreference
import com.skyd.podaura.model.worker.rsssync.desktop.supportsDesktopSync
import com.skyd.podaura.ui.screen.settings.DropdownPreferenceSettingsItem
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.podaura.ui.screen.settings.rssconfig.updatenotification.UpdateNotificationRoute
import com.skyd.settings.BaseSettingsItem
import com.skyd.settings.SwitchSettingsItem
import com.skyd.settings.TipSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.desktop_sync_after_quit
import podaura.shared.generated.resources.desktop_sync_external_power
import podaura.shared.generated.resources.desktop_sync_unmetered
import podaura.shared.generated.resources.rss_config_screen_name
import podaura.shared.generated.resources.rss_config_screen_notification_category
import podaura.shared.generated.resources.rss_config_screen_parse_category
import podaura.shared.generated.resources.rss_config_screen_parse_link_tag_as_enclosure
import podaura.shared.generated.resources.rss_config_screen_parse_link_tag_as_enclosure_description
import podaura.shared.generated.resources.rss_config_screen_sync_battery_not_low_constraint
import podaura.shared.generated.resources.rss_config_screen_sync_category
import podaura.shared.generated.resources.rss_config_screen_sync_charging_constraint
import podaura.shared.generated.resources.rss_config_screen_sync_frequency
import podaura.shared.generated.resources.rss_config_screen_sync_wifi_constraint
import podaura.shared.generated.resources.rss_config_screen_update_notification_description
import podaura.shared.generated.resources.update_notification_screen_name


@Serializable
data object RssConfigRoute : NavKey

@Composable
fun RssConfigScreen(
    onBack: (() -> Unit)? = DefaultBackClick,
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    val navBackStack = LocalNavBackStack.current
    val scope = rememberCoroutineScope()

    SettingsScreenScaffold(
        title = stringResource(Res.string.rss_config_screen_name),
        windowInsets = windowInsets,
        onBack = onBack,
    ) {
        group(text = { getString(Res.string.rss_config_screen_sync_category) }) {
            item {
                DropdownPreferenceSettingsItem(
                    icon = rememberVectorPainter(image = Icons.Outlined.Timer),
                    text = stringResource(Res.string.rss_config_screen_sync_frequency),
                    preference = RssSyncFrequencyPreference,
                    values = RssSyncFrequencyPreference.frequencies,
                    displayName = { RssSyncFrequencyPreference.toDisplayName(it) },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Wifi,
                    text = stringResource(
                        if (supportsDesktopSync) {
                            Res.string.desktop_sync_unmetered
                        } else {
                            Res.string.rss_config_screen_sync_wifi_constraint
                        }
                    ),
                    checked = RssSyncWifiConstraintPreference.current,
                    onCheckedChange = { RssSyncWifiConstraintPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Bolt,
                    text = stringResource(
                        if (supportsDesktopSync) {
                            Res.string.desktop_sync_external_power
                        } else {
                            Res.string.rss_config_screen_sync_charging_constraint
                        }
                    ),
                    checked = RssSyncChargingConstraintPreference.current,
                    onCheckedChange = { RssSyncChargingConstraintPreference.put(scope, it) },
                )
            }
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.BatteryFull,
                    text = stringResource(Res.string.rss_config_screen_sync_battery_not_low_constraint),
                    checked = RssSyncBatteryNotLowConstraintPreference.current,
                    onCheckedChange = {
                        RssSyncBatteryNotLowConstraintPreference.put(scope, it)
                    },
                )
            }
            if (supportsDesktopSync) {
                otherItem {
                    TipSettingsItem(text = stringResource(Res.string.desktop_sync_after_quit))
                }
            }
        }
        group(text = { getString(Res.string.rss_config_screen_notification_category) }) {
            item {
                BaseSettingsItem(
                    icon = rememberVectorPainter(image = Icons.Outlined.Notifications),
                    text = stringResource(Res.string.update_notification_screen_name),
                    descriptionText = stringResource(Res.string.rss_config_screen_update_notification_description),
                    onClick = { navBackStack.add(UpdateNotificationRoute) },
                )
            }
        }
        group(text = { getString(Res.string.rss_config_screen_parse_category) }) {
            item {
                SwitchSettingsItem(
                    imageVector = Icons.Outlined.Link,
                    text = stringResource(Res.string.rss_config_screen_parse_link_tag_as_enclosure),
                    description = stringResource(Res.string.rss_config_screen_parse_link_tag_as_enclosure_description),
                    checked = ParseLinkTagAsEnclosurePreference.current,
                    onCheckedChange = { ParseLinkTagAsEnclosurePreference.put(scope, it) },
                )
            }
        }
    }
}