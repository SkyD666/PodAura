package com.skyd.podaura.model.preference.data.delete

import com.skyd.podaura.model.preference.BooleanPreference

object KeepUnreadArticlesPreference : BooleanPreference("keepUnreadArticles") {
    override val default = true
}
