package com.skyd.podaura.model.preference.appearance.read

import androidx.compose.runtime.Composable
import com.skyd.podaura.model.preference.FloatPreference

object ReadLineHeightPreference : FloatPreference("readLineHeight") {
    override val default = 1.7f

    val range = 1f..3f

    val multiplier: Float
        @Composable get() = current.takeIf { it in range } ?: default
}
