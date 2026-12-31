package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object AutoDeleteArticleKeepFavoritePreference : BooleanPreference("autoDeleteArticleKeepFavorite") {
    override val default = true
}
