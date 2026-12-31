package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object AutoDeleteArticleKeepUnreadPreference : BooleanPreference("autoDeleteArticleKeepUnread") {
    override val default = true
}
