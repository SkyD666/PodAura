package com.skyd.podaura.model.preference.appearance

import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import com.skyd.podaura.util.DynamicColorUtil

internal actual val isDynamicColorAvailable: Boolean
    get() = DynamicColorUtil.isDynamicColorAvailable()

internal actual val supportsFollowSystemDarkMode: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

internal actual fun applyPlatformNightMode(mode: Int) {
    val androidNightMode = when (mode) {
        DarkModePreference.MODE_NIGHT_NO -> AppCompatDelegate.MODE_NIGHT_NO
        DarkModePreference.MODE_NIGHT_YES -> AppCompatDelegate.MODE_NIGHT_YES
        DarkModePreference.MODE_NIGHT_FOLLOW_SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    }
    AppCompatDelegate.setDefaultNightMode(androidNightMode)
}
