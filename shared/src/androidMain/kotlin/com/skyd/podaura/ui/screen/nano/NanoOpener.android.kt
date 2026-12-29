package com.skyd.podaura.ui.screen.nano

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.skyd.compone.component.navigation.LocalNavBackStack

@Composable
internal actual fun rememberNanoOpener(): NanoOpener {
    val navBackStack = LocalNavBackStack.current
    return remember(navBackStack) {
        object : NanoOpener {
            override fun open() {
                navBackStack.add(NanoRoute)
            }
        }
    }
}
