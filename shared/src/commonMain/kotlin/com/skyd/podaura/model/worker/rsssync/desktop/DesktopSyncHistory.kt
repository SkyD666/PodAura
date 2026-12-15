package com.skyd.podaura.model.worker.rsssync.desktop

import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.skyd.podaura.model.preference.dataStoreFileName
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM

private suspend fun Path.readPreferences() = if (FileSystem.SYSTEM.exists(this)) {
    FileSystem.SYSTEM.read(this) { PreferencesSerializer.readFrom(this) }
} else {
    emptyPreferences()
}

// A second window can change settings outside this process's DataStore cache.
// Both desktop clients use App.preferences_pb as both the directory and file name.
internal suspend fun readDesktopPreferences(directory: String) =
    directory.toPath().resolve(dataStoreFileName).resolve(dataStoreFileName).readPreferences()

/** Only the worker lease holder reads and replaces this file. Never write the UI preferences. */
internal data class DesktopSyncHistory(
    val lastRun: Long? = null,
    val lastStartingFeed: String? = null,
) {
    suspend fun save(directory: String) {
        val preferences = mutablePreferencesOf()
        lastRun?.let { preferences[lastRunKey] = it }
        lastStartingFeed?.let { preferences[lastStartingFeedKey] = it }
        val temporary = directory.toPath().resolve("$FILE_NAME.tmp")
        FileSystem.SYSTEM.write(temporary) { PreferencesSerializer.writeTo(preferences, this) }
        FileSystem.SYSTEM.atomicMove(temporary, directory.toPath().resolve(FILE_NAME))
    }

    companion object {
        private const val FILE_NAME = "rss-sync.preferences_pb"
        private val lastRunKey = longPreferencesKey("rssSync.lastRun")
        private val lastStartingFeedKey = stringPreferencesKey("rssSync.lastStartingFeed")

        suspend fun read(directory: String): DesktopSyncHistory {
            val preferences = directory.toPath().resolve(FILE_NAME).readPreferences()
            return DesktopSyncHistory(
                lastRun = preferences[lastRunKey],
                lastStartingFeed = preferences[lastStartingFeedKey],
            )
        }
    }
}
