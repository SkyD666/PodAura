package com.skyd.podaura.model.preference.player

import com.skyd.fundation.config.Const
import com.skyd.fundation.config.MPV_CONFIG_DIR
import com.skyd.podaura.model.preference.StringPreference

object MpvConfigDirPreference : StringPreference("mpvConfigDir") {
    override val default: String by lazy { Const.MPV_CONFIG_DIR }
}
