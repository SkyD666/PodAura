package com.skyd.podaura.model.preference.appearance.read

import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.floatPreferencesKey
import com.skyd.ksp.annotation.Preference
import com.skyd.podaura.model.preference.BasePreference

@Preference
object ReadLineHeightPreference : BasePreference<Float>() {
    private const val READ_LINE_HEIGHT = "readLineHeight"

    override val default = 1.7f
    override val key = floatPreferencesKey(READ_LINE_HEIGHT)
    val range = 1f..3f

    val multiplier: Float
        @Composable get() = current.takeIf { it in range } ?: default
}
