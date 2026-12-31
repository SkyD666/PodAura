package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.LongPreference

object PlayerMaxCacheSizePreference : LongPreference("playerMaxCacheSize") {
    override val default = 10L * 1024 * 1024 // 10 MB
}
