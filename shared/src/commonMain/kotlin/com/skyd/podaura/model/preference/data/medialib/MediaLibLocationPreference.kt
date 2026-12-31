package com.skyd.podaura.model.preference.data.medialib

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.VIDEO_DIR
import com.skyd.fundation.config.buildScopedStorageName
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.platform
import com.skyd.podaura.model.preference.BaseStringPreference

object MediaLibLocationPreference : BaseStringPreference() {
    // Imported settings from another build must not redirect downloads into that build's library.
    override val key: Preferences.Key<String>? = if (platform == Platform.iOS) {
        null
    } else {
        stringPreferencesKey(buildScopedStorageName("mediaLibLocation"))
    }

    override val default: String by lazy { Const.VIDEO_DIR }
}
