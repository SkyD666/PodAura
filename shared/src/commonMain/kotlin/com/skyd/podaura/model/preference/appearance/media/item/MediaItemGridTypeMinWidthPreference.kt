package com.skyd.podaura.model.preference.appearance.media.item

import com.skyd.podaura.model.preference.FloatPreference

object MediaItemGridTypeMinWidthPreference : FloatPreference("mediaItemGridTypeMinWidth") {
    override val default = 120f

    val range = 60f..1000f
}
