package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.LongPreference

object PlayerMaxBackCacheSizePreference : LongPreference("playerMaxBackCacheSize") {
    override val default = 20L * 1024 * 1024 // 20 MB
}
