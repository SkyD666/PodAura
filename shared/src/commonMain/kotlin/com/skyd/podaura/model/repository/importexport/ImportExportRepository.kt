package com.skyd.podaura.model.repository.importexport

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.skyd.podaura.model.preference.BasePreference
import com.skyd.podaura.model.preference.dataStore
import com.skyd.podaura.model.preference.preferences
import com.skyd.podaura.model.repository.BaseRepository
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.sink
import io.github.vinceglb.filekit.source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.measureTime

class ImportExportRepository : BaseRepository() {

    fun importPreferMeasureTime(jsonFile: PlatformFile): Flow<Long> = flow {
        val time = measureTime {
            jsonFile.source().buffered().use { importPreferences(it) }
        }.inWholeMilliseconds
        emit(time)
    }.flowOn(Dispatchers.IO)

    internal suspend fun importPreferences(
        source: Source,
        targetDataStore: DataStore<Preferences> = dataStore,
        registry: List<BasePreference<*>> = preferences,
    ) {
        val jsonObject = Json.decodeFromString<JsonObject>(source.readString())
        targetDataStore.edit { dsPreferences ->
            registry.forEach { pref ->
                pref.readFromJson(dsPreferences, jsonObject)
            }
        }
    }

    fun exportPreferMeasureTime(outputFile: PlatformFile): Flow<Long> = flow {
        val time = measureTime {
            outputFile.sink().buffered().use { exportPreferences(it) }
        }.inWholeMilliseconds
        emit(time)
    }.flowOn(Dispatchers.IO)

    internal suspend fun exportPreferences(
        sink: Sink,
        sourceDataStore: DataStore<Preferences> = dataStore,
        registry: List<BasePreference<*>> = preferences,
    ) {
        val dataStorePreferences = sourceDataStore.data.first()
        val json = buildJsonObject {
            registry.forEach { pref ->
                pref.writeToJson(this, dataStorePreferences)
            }
        }
        sink.writeString(Json.encodeToString(json))
    }
}
