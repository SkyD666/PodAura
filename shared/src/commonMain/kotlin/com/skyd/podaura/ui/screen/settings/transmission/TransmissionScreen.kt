package com.skyd.podaura.ui.screen.settings.transmission

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavKey
import com.skyd.compone.component.DefaultBackClick
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.transmission_screen_config_category
import podaura.shared.generated.resources.transmission_screen_name


@Serializable
data object TransmissionRoute : NavKey

@Composable
fun TransmissionScreen(
    onBack: (() -> Unit)? = DefaultBackClick,
    windowInsets: WindowInsets = WindowInsets.safeDrawing
) {
    SettingsScreenScaffold(
        title = stringResource(Res.string.transmission_screen_name),
        windowInsets = windowInsets,
        onBack = onBack,
    ) {
        group(text = { getString(Res.string.transmission_screen_config_category) }) {

        }
    }
}