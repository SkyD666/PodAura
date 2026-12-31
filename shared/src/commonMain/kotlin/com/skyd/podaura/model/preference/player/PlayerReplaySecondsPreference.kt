package com.skyd.podaura.model.preference.player

import com.skyd.podaura.model.preference.IntPreference

object PlayerReplaySecondsPreference : IntPreference("playerReplaySeconds") {
    override val default = -10

    val range = -300f..-2f
}
