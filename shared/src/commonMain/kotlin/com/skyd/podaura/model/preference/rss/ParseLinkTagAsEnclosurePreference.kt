package com.skyd.podaura.model.preference.rss

import com.skyd.podaura.model.preference.BooleanPreference

object ParseLinkTagAsEnclosurePreference : BooleanPreference("parseLinkTagAsEnclosure") {
    override val default = true
}
