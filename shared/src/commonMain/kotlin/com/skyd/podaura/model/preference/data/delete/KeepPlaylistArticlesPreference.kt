package com.skyd.podaura.model.preference.data.delete

import com.skyd.podaura.model.preference.BooleanPreference

object KeepPlaylistArticlesPreference : BooleanPreference("keepPlaylistArticles") {
    override val default = true
}
