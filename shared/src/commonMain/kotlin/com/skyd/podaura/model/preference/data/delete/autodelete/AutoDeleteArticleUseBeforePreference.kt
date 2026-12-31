package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object AutoDeleteArticleUseBeforePreference : BooleanPreference("autoDeleteArticleUseBefore") {
    override val default = true
}
