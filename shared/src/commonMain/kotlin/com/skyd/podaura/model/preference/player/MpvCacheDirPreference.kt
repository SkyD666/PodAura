package com.skyd.podaura.model.preference.player

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.MPV_CACHE_DIR
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.model.preference.BaseStringPreference

object MpvCacheDirPreference : BaseStringPreference() {
    override val key: Preferences.Key<String>? = if (platform == Platform.iOS) {
        null
    } else {
        stringPreferencesKey("mpvCacheDir")
    }

    override val default: String by lazy { Const.MPV_CACHE_DIR }
}
