package com.skyd.podaura.ui.screen.settings.appearance.read

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.navigation3.runtime.NavKey
import com.skyd.fundation.ext.format
import com.skyd.podaura.model.preference.appearance.read.ReadContentTonalElevationPreference
import com.skyd.podaura.model.preference.appearance.read.ReadLineHeightPreference
import com.skyd.podaura.model.preference.appearance.read.ReadTextSizePreference
import com.skyd.podaura.model.preference.appearance.read.ReadTopBarTonalElevationPreference
import com.skyd.podaura.ui.component.dialog.ReadTextSettingsDialog
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.podaura.ui.screen.settings.TonalElevationSettingsItem
import com.skyd.settings.BaseSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.read_screen_text_settings
import podaura.shared.generated.resources.read_style_screen_content_category
import podaura.shared.generated.resources.read_style_screen_name
import podaura.shared.generated.resources.read_style_screen_top_bar_category


@Serializable
data object ReadStyleRoute : NavKey

@Composable
fun ReadStyleScreen(
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    var openReadTextSettingsDialog by rememberSaveable { mutableStateOf(false) }

    SettingsScreenScaffold(
        title = stringResource(Res.string.read_style_screen_name),
        windowInsets = windowInsets,
    ) {
        group(text = { getString(Res.string.read_style_screen_top_bar_category) }) {
            item {
                TonalElevationSettingsItem(preference = ReadTopBarTonalElevationPreference)
            }
        }
        group(text = { getString(Res.string.read_style_screen_content_category) }) {
            item {
                val textSize = ReadTextSizePreference.size.format(1)
                val lineHeight = ReadLineHeightPreference.multiplier.format(1)
                BaseSettingsItem(
                    icon = rememberVectorPainter(Icons.Outlined.FormatSize),
                    text = stringResource(Res.string.read_screen_text_settings),
                    descriptionText = "$textSize sp · $lineHeight×",
                    onClick = { openReadTextSettingsDialog = true },
                )
            }
            item {
                TonalElevationSettingsItem(preference = ReadContentTonalElevationPreference)
            }
        }
    }

    ReadTextSettingsDialog(
        visible = openReadTextSettingsDialog,
        onDismissRequest = { openReadTextSettingsDialog = false },
    )
}
