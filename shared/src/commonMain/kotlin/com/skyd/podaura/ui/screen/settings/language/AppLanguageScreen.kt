package com.skyd.podaura.ui.screen.settings.language

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.navigation3.runtime.NavKey
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.model.preference.language.AppLanguage
import com.skyd.podaura.model.preference.language.AppLanguagePreference
import com.skyd.podaura.ui.screen.settings.SettingsScreenScaffold
import com.skyd.settings.BaseSettingsItem
import com.skyd.settings.TipSettingsItem
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.app_language_follow_system
import podaura.shared.generated.resources.app_language_native_dialogs_restart_tip
import podaura.shared.generated.resources.app_language_screen_name

@Serializable
data object AppLanguageRoute : NavKey

@Composable
fun AppLanguageScreen(
    windowInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    val scope = rememberCoroutineScope()
    val selectedLanguage = AppLanguage.fromPreferenceValue(AppLanguagePreference.current)

    SettingsScreenScaffold(
        title = stringResource(Res.string.app_language_screen_name),
        windowInsets = windowInsets,
    ) {
        group {
            AppLanguage.entries.forEach { language ->
                item(key = language.preferenceValue) {
                    val onSelect = { AppLanguagePreference.put(scope, language) }
                    BaseSettingsItem(
                        modifier = Modifier.selectable(
                            selected = selectedLanguage == language,
                            role = Role.RadioButton,
                            onClick = onSelect,
                        ),
                        icon = null,
                        text = language.nativeDisplayName
                            ?: stringResource(Res.string.app_language_follow_system),
                        descriptionText = null,
                    ) {
                        RadioButton(
                            selected = selectedLanguage == language,
                            onClick = null,
                        )
                    }
                }
            }
            if (platform == Platform.macOS_Jvm || platform == Platform.macOS_Native) {
                otherItem {
                    TipSettingsItem(stringResource(Res.string.app_language_native_dialogs_restart_tip))
                }
            }
        }
    }
}
