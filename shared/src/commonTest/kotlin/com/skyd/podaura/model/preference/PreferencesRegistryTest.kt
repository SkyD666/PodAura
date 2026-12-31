package com.skyd.podaura.model.preference

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.skyd.fundation.config.buildScopedStorageName
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.ext.get
import com.skyd.podaura.model.preference.appearance.AmoledDarkModePreference
import com.skyd.podaura.model.preference.appearance.DarkModePreference
import com.skyd.podaura.model.preference.appearance.ThemePreference
import com.skyd.podaura.model.preference.appearance.article.ArticleItemMinWidthPreference
import com.skyd.podaura.model.preference.data.medialib.MediaLibLocationPreference
import com.skyd.podaura.model.preference.player.MpvCacheDirPreference
import com.skyd.podaura.model.preference.player.MpvConfigDirPreference
import com.skyd.podaura.model.repository.importexport.ImportExportRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PreferencesRegistryTest {

    @Test
    fun registryHasUniqueKeysExcludesAcceptTermsAndUsesTypedPreferences() {
        assertTrue(preferences.isNotEmpty())
        assertEquals(preferences.size, preferences.toSet().size)
        assertFalse(AcceptTermsPreference in preferences)

        val keyNames = preferences.mapNotNull { it.key?.name }
        assertEquals(keyNames.size, keyNames.toSet().size)
        assertFalse(AcceptTermsPreference.key.name in keyNames)

        preferences.forEach { pref ->
            assertTrue(
                pref is BooleanPreference ||
                    pref is IntPreference ||
                    pref is LongPreference ||
                    pref is FloatPreference ||
                    pref is BaseStringPreference,
                "Unexpected untyped preference in registry: $pref",
            )
        }
    }

    @Test
    fun directoryPreferenceKeysMatchPlatformRules() {
        assertEquals("mpvConfigDir", MpvConfigDirPreference.key.name)
        if (platform == Platform.iOS) {
            assertNull(MediaLibLocationPreference.key)
            assertNull(MpvCacheDirPreference.key)
        } else {
            assertEquals(
                buildScopedStorageName("mediaLibLocation"),
                assertNotNull(MediaLibLocationPreference.key).name,
            )
            assertEquals(
                "mpvCacheDir",
                assertNotNull(MpvCacheDirPreference.key).name,
            )
        }
    }

    @Test
    fun darkModeAndThemeDefaultsAndValidationMatchPlatformRules() {
        if (platform == Platform.Android) {
            assertEquals(
                listOf(DarkModePreference.MODE_NIGHT_NO, DarkModePreference.MODE_NIGHT_YES),
                DarkModePreference.values.take(2),
            )
        } else {
            assertEquals(
                listOf(
                    DarkModePreference.MODE_NIGHT_FOLLOW_SYSTEM,
                    DarkModePreference.MODE_NIGHT_NO,
                    DarkModePreference.MODE_NIGHT_YES,
                ),
                DarkModePreference.values,
            )
            assertEquals(DarkModePreference.MODE_NIGHT_FOLLOW_SYSTEM, DarkModePreference.default)
            assertEquals(ThemePreference.PINK, ThemePreference.default)
        }
        assertTrue(DarkModePreference.default in DarkModePreference.values)
        assertFailsWith<IllegalArgumentException> {
            DarkModePreference.put(CoroutineScope(Dispatchers.Unconfined), value = 999)
        }
    }

    @Test
    fun exportAndImportRoundTripPreservesAllPreferenceTypesAndSkipsExcludedOrNullKeys() = runTest {
        val disabledOnPlatformPreference = object : BaseStringPreference() {
            override val key: Preferences.Key<String>? = null
            override val default: String = "unused"
        }
        val sourcePrefs = mutablePreferencesOf(
            AcceptTermsPreference.key to true,
            AmoledDarkModePreference.key to true,
            DarkModePreference.key to DarkModePreference.MODE_NIGHT_YES,
            IgnoreUpdateVersionPreference.key to 42L,
            ArticleItemMinWidthPreference.key to 412.5f,
            ThemePreference.key to ThemePreference.MAHIRO,
            MpvConfigDirPreference.key to "/tmp/mpv-config",
        )
        MediaLibLocationPreference.key?.let { sourcePrefs[it] = "/tmp/media-lib" }
        MpvCacheDirPreference.key?.let { sourcePrefs[it] = "/tmp/mpv-cache" }

        val sourceStore = FakePreferencesDataStore(sourcePrefs)
        val repository = ImportExportRepository()
        val registry = preferences + disabledOnPlatformPreference

        val exportedBuffer = Buffer()
        repository.exportPreferences(
            sink = exportedBuffer,
            sourceDataStore = sourceStore,
            registry = registry,
        )
        val exportedJsonText = exportedBuffer.readString()
        val exportedJson = Json.parseToJsonElement(exportedJsonText).jsonObject

        assertEquals(registry.count { it.key != null }, exportedJson.size)
        assertFalse(AcceptTermsPreference.key.name in exportedJson)

        val amoledPrimitive = exportedJson.getValue(AmoledDarkModePreference.key.name).jsonPrimitive
        assertFalse(amoledPrimitive.isString)
        assertEquals(true, amoledPrimitive.boolean)

        val darkModePrimitive = exportedJson.getValue(DarkModePreference.key.name).jsonPrimitive
        assertFalse(darkModePrimitive.isString)
        assertEquals(DarkModePreference.MODE_NIGHT_YES, darkModePrimitive.int)

        val ignoreUpdatePrimitive =
            exportedJson.getValue(IgnoreUpdateVersionPreference.key.name).jsonPrimitive
        assertFalse(ignoreUpdatePrimitive.isString)
        assertEquals(42L, ignoreUpdatePrimitive.long)

        val articleWidthPrimitive =
            exportedJson.getValue(ArticleItemMinWidthPreference.key.name).jsonPrimitive
        assertFalse(articleWidthPrimitive.isString)
        assertEquals(412.5f, articleWidthPrimitive.float)

        val themePrimitive = exportedJson.getValue(ThemePreference.key.name).jsonPrimitive
        assertTrue(themePrimitive.isString)
        assertEquals(ThemePreference.MAHIRO, themePrimitive.content)

        val mpvConfigDirPrimitive =
            exportedJson.getValue(MpvConfigDirPreference.key.name).jsonPrimitive
        assertTrue(mpvConfigDirPrimitive.isString)
        assertEquals("/tmp/mpv-config", mpvConfigDirPrimitive.content)

        val targetStore = FakePreferencesDataStore()
        val importBuffer = Buffer().apply { writeString(exportedJsonText) }
        repository.importPreferences(
            source = importBuffer,
            targetDataStore = targetStore,
            registry = registry,
        )

        val imported = targetStore.data.first()
        assertFalse(imported[AcceptTermsPreference])
        assertTrue(imported[AmoledDarkModePreference])
        assertEquals(DarkModePreference.MODE_NIGHT_YES, imported[DarkModePreference])
        assertEquals(42L, imported[IgnoreUpdateVersionPreference])
        assertEquals(412.5f, imported[ArticleItemMinWidthPreference])
        assertEquals(ThemePreference.MAHIRO, imported[ThemePreference])
        assertEquals("/tmp/mpv-config", imported[MpvConfigDirPreference])
        MediaLibLocationPreference.key?.let {
            assertEquals("/tmp/media-lib", imported[MediaLibLocationPreference])
        }
        MpvCacheDirPreference.key?.let {
            assertEquals("/tmp/mpv-cache", imported[MpvCacheDirPreference])
        }
    }

    @Test
    fun importIgnoresExcludedAndUnknownKeysAndParsesLegacyPayload() = runTest {
        val legacyJson = """
            {
              "agreeTerms": true,
              "unknownFutureKey": "ignored",
              "amoledDarkMode": true,
              "darkMode": 1,
              "ignoreUpdateVersion": 99,
              "articleItemMinWidth": 320.5,
              "theme": "Green"
            }
        """.trimIndent()

        val targetStore = FakePreferencesDataStore()
        val repository = ImportExportRepository()
        val buffer = Buffer().apply { writeString(legacyJson) }

        repository.importPreferences(
            source = buffer,
            targetDataStore = targetStore,
        )

        val imported = targetStore.data.first()
        assertFalse(imported[AcceptTermsPreference])
        assertTrue(imported[AmoledDarkModePreference])
        assertEquals(DarkModePreference.MODE_NIGHT_NO, imported[DarkModePreference])
        assertEquals(99L, imported[IgnoreUpdateVersionPreference])
        assertEquals(320.5f, imported[ArticleItemMinWidthPreference])
        assertEquals(ThemePreference.GREEN, imported[ThemePreference])
    }

    private class FakePreferencesDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }
}
