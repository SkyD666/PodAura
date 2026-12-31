package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object AutoDeleteArticleKeepPlaylistPreference : BooleanPreference("autoDeleteArticleKeepPlaylist") {
    override val default = true
}
