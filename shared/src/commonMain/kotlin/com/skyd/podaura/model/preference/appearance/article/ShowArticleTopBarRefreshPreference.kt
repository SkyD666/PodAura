package com.skyd.podaura.model.preference.appearance.article

import com.skyd.fundation.util.isPhone
import com.skyd.fundation.util.platform
import com.skyd.podaura.model.preference.BooleanPreference

object ShowArticleTopBarRefreshPreference : BooleanPreference("showArticleTopBarRefresh") {
    override val default = !platform.isPhone
}
