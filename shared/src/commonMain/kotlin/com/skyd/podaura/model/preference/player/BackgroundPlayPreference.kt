package com.skyd.podaura.model.preference.player

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.edit
import com.skyd.podaura.model.preference.BooleanPreference
import com.skyd.podaura.model.preference.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object BackgroundPlayPreference : BooleanPreference("backgroundPlay") {
    override val default = true

    override fun put(scope: CoroutineScope, value: Boolean) {
        scope.launch {
            dataStore.edit { update(it, value) }
        }
    }

    internal fun update(preferences: MutablePreferences, value: Boolean) {
        preferences[key] = value
        if (!value) preferences[DirectBackgroundPlayPreference.key] = false
    }
}
