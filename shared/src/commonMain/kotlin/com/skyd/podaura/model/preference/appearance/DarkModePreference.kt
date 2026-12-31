package com.skyd.podaura.model.preference.appearance

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.ext.put
import com.skyd.podaura.model.preference.IntPreference
import com.skyd.podaura.model.preference.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.dark_mode_dark
import podaura.shared.generated.resources.dark_mode_follow_system
import podaura.shared.generated.resources.dark_mode_light
import podaura.shared.generated.resources.unknown

object DarkModePreference : IntPreference("darkMode") {
    override val default = if (supportsFollowSystemDarkMode) MODE_NIGHT_FOLLOW_SYSTEM else MODE_NIGHT_NO

    const val MODE_NIGHT_FOLLOW_SYSTEM = 0
    const val MODE_NIGHT_NO = 1
    const val MODE_NIGHT_YES = 2

    val values: List<Int> = buildList {
        if (platform == Platform.Android) {
            add(MODE_NIGHT_NO)
            add(MODE_NIGHT_YES)
            if (supportsFollowSystemDarkMode) {
                add(MODE_NIGHT_FOLLOW_SYSTEM)
            }
        } else {
            add(MODE_NIGHT_FOLLOW_SYSTEM)
            add(MODE_NIGHT_NO)
            add(MODE_NIGHT_YES)
        }
    }

    suspend fun toDisplayName(value: Int): String = getString(
        when (value) {
            MODE_NIGHT_NO -> Res.string.dark_mode_light
            MODE_NIGHT_YES -> Res.string.dark_mode_dark
            MODE_NIGHT_FOLLOW_SYSTEM -> Res.string.dark_mode_follow_system
            else -> Res.string.unknown
        }
    )

    override fun put(scope: CoroutineScope, value: Int) {
        if (value != MODE_NIGHT_YES &&
            value != MODE_NIGHT_NO &&
            value != MODE_NIGHT_FOLLOW_SYSTEM
        ) {
            throw IllegalArgumentException("darkMode value invalid!!!")
        }
        scope.launch(Dispatchers.IO) {
            dataStore.put(key, value)
            withContext(Dispatchers.Main) {
                onChangeNightMode(value)
            }
        }
    }

    fun onChangeNightMode(mode: Int) = applyPlatformNightMode(mode)

    @Composable
    @ReadOnlyComposable
    fun inDark(value: Int) = when (value) {
        MODE_NIGHT_YES -> true
        MODE_NIGHT_NO -> false
        else -> isSystemInDarkTheme()
    }
}
