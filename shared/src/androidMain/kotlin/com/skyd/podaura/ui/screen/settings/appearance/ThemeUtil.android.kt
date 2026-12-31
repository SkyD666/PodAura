package com.skyd.podaura.ui.screen.settings.appearance

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
actual fun rememberPlatformThemeOperator(): PlatformThemeOperator {
    val activity = LocalActivity.current

    return remember(activity) {
        object : PlatformThemeOperator {
            override fun onThemeChanged() {
                activity?.recreate()
            }
        }
    }
}
