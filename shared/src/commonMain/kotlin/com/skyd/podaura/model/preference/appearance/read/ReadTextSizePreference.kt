package com.skyd.podaura.model.preference.appearance.read

import androidx.compose.runtime.Composable
import com.skyd.podaura.model.preference.FloatPreference

object ReadTextSizePreference : FloatPreference("readTextSize") {
    override val default = 16f

    val range = 12f..50f

    val size: Float
        @Composable get() = current.takeIf { it in range } ?: default
}
