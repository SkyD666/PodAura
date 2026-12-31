package com.skyd.podaura.model.preference.appearance

internal expect val isDynamicColorAvailable: Boolean
internal expect val supportsFollowSystemDarkMode: Boolean
internal expect fun applyPlatformNightMode(mode: Int)
