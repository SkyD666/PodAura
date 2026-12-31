package com.skyd.podaura.ui.screen.settings.appearance

import androidx.compose.runtime.Composable

interface PlatformThemeOperator {
    fun onThemeChanged()
}

object DefaultPlatformThemeOperator : PlatformThemeOperator {
    override fun onThemeChanged() = Unit
}

@Composable
expect fun rememberPlatformThemeOperator(): PlatformThemeOperator
