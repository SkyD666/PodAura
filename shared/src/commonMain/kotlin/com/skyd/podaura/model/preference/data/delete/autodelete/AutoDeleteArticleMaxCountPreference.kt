package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.IntPreference

object AutoDeleteArticleMaxCountPreference : IntPreference("autoDeleteArticleMaxCount") {
    override val default = 500
}
