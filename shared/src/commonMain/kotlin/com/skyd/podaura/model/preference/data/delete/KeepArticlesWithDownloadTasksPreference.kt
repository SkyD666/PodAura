package com.skyd.podaura.model.preference.data.delete

import com.skyd.podaura.model.preference.BooleanPreference

object KeepArticlesWithDownloadTasksPreference : BooleanPreference("keepArticlesWithDownloadTasks") {
    override val default = true
}
