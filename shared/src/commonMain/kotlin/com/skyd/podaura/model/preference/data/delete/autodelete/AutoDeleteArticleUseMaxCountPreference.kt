package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object AutoDeleteArticleUseMaxCountPreference : BooleanPreference("autoDeleteArticleUseMaxCount") {
    override val default = false
}
