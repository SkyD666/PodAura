package com.skyd.podaura.model.preference

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.skyd.podaura.ext.get
import com.skyd.podaura.ext.put
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

abstract class BasePreference<T> {
    abstract val key: Preferences.Key<T>?
    abstract val default: T
    val local: ProvidableCompositionLocal<T> = compositionLocalOf { default }

    val current: T
        @ReadOnlyComposable
        @Composable
        get() = local.current

    infix fun provide(pref: Preferences?): ProvidedValue<T> {
        val value = key?.let { pref?.get(it) } ?: default
        return local provides value
    }

    open fun put(scope: CoroutineScope, value: T) {
        val key = key ?: return
        scope.launch(Dispatchers.IO) {
            dataStore.put(key, value)
        }
    }

    internal fun writeToJson(builder: JsonObjectBuilder, preferences: Preferences) {
        val key = key ?: return
        toJsonPrimitive(preferences[this])?.let { builder.put(key.name, it) }
    }

    internal fun readFromJson(preferences: MutablePreferences, json: JsonObject) {
        val key = key ?: return
        val element = json[key.name] ?: return
        fromJsonPrimitive(element.jsonPrimitive)?.let { preferences[key] = it }
    }

    protected open fun toJsonPrimitive(value: T): JsonPrimitive? = null

    protected open fun fromJsonPrimitive(value: JsonPrimitive): T? = null
}

abstract class BooleanPreference(keyName: String) : BasePreference<Boolean>() {
    override val key: Preferences.Key<Boolean> = booleanPreferencesKey(keyName)
    override fun toJsonPrimitive(value: Boolean) = JsonPrimitive(value)
    override fun fromJsonPrimitive(value: JsonPrimitive) = value.content.toBoolean()
}

abstract class IntPreference(keyName: String) : BasePreference<Int>() {
    override val key: Preferences.Key<Int> = intPreferencesKey(keyName)
    override fun toJsonPrimitive(value: Int) = JsonPrimitive(value)
    override fun fromJsonPrimitive(value: JsonPrimitive) = value.content.toInt()
}

abstract class LongPreference(keyName: String) : BasePreference<Long>() {
    override val key: Preferences.Key<Long> = longPreferencesKey(keyName)
    override fun toJsonPrimitive(value: Long) = JsonPrimitive(value)
    override fun fromJsonPrimitive(value: JsonPrimitive) = value.content.toLong()
}

abstract class FloatPreference(keyName: String) : BasePreference<Float>() {
    override val key: Preferences.Key<Float> = floatPreferencesKey(keyName)
    override fun toJsonPrimitive(value: Float) = JsonPrimitive(value)
    override fun fromJsonPrimitive(value: JsonPrimitive) = value.content.toFloat()
}

abstract class BaseStringPreference : BasePreference<String>() {
    override fun toJsonPrimitive(value: String) = JsonPrimitive(value)
    override fun fromJsonPrimitive(value: JsonPrimitive) = value.content
}

abstract class StringPreference(keyName: String) : BaseStringPreference() {
    override val key: Preferences.Key<String> = stringPreferencesKey(keyName)
}
