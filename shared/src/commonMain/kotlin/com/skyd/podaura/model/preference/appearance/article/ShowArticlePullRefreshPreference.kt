package com.skyd.podaura.model.preference.appearance.article

import com.skyd.podaura.model.preference.BooleanPreference

object ShowArticlePullRefreshPreference : BooleanPreference("showArticlePullRefresh") {
    override val default = true
}
