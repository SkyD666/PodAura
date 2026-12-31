package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object AutoDeleteArticleKeepDownloadTasksPreference : BooleanPreference("autoDeleteArticleKeepDownloadTasks") {
    override val default = true
}
