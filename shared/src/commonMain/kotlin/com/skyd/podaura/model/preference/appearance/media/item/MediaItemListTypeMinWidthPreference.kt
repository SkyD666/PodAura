package com.skyd.podaura.model.preference.appearance.media.item

import com.skyd.podaura.model.preference.FloatPreference

object MediaItemListTypeMinWidthPreference : FloatPreference("mediaItemListTypeMinWidth") {
    override val default = 360f

    val range = 200f..1000f
}
