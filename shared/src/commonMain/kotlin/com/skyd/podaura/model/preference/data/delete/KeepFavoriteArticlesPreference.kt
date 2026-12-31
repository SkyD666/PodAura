package com.skyd.podaura.model.preference.data.delete

import com.skyd.podaura.model.preference.BooleanPreference

object KeepFavoriteArticlesPreference : BooleanPreference("keepFavoriteArticles") {
    override val default = true
}
