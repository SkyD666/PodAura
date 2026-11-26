package com.skyd.podaura.model.preference.appearance.read

import androidx.compose.runtime.Composable
import androidx.datastore.preferences.core.floatPreferencesKey
import com.skyd.ksp.annotation.Preference
import com.skyd.podaura.model.preference.BasePreference

@Preference
object ReadTextSizePreference : BasePreference<Float>() {
    private const val READ_TEXT_SIZE = "readTextSize"

    override val default = 16f
    override val key = floatPreferencesKey(READ_TEXT_SIZE)
    val range = 12f..50f

    val size: Float
        @Composable get() = current.takeIf { it in range } ?: default
}
