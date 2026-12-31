package com.skyd.podaura.model.preference.data.delete.autodelete

import com.skyd.podaura.model.preference.BooleanPreference

object UseAutoDeletePreference : BooleanPreference("useAutoDelete") {
    override val default = true
}
