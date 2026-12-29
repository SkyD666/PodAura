package com.skyd.podaura.ui.screen.nano

import androidx.compose.runtime.Composable

internal interface NanoOpener {
    fun open()
}

@Composable
internal expect fun rememberNanoOpener(): NanoOpener
