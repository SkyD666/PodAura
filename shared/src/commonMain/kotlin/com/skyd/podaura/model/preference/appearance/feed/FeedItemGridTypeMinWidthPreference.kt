package com.skyd.podaura.model.preference.appearance.feed

import com.skyd.podaura.model.preference.FloatPreference

object FeedItemGridTypeMinWidthPreference : FloatPreference("feedItemGridTypeMinWidth") {
    override val default = 100f

    val range = 72f..200f
}
