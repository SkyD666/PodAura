package com.skyd.podaura.model.preference.data.medialib

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.VIDEO_DIR
import com.skyd.fundation.config.buildScopedStorageName
import com.skyd.podaura.model.preference.BasePreference

abstract class BaseMediaLibLocationPreference : BasePreference<String>() {

    // Imported settings from another build must not redirect downloads into that build's library.
    protected val locationKey = stringPreferencesKey(buildScopedStorageName("mediaLibLocation"))

    override val default: String = Const.VIDEO_DIR
}

expect object MediaLibLocationPreference : BaseMediaLibLocationPreference {
    override val key: Preferences.Key<String>?
}
