package com.skyd.podaura.ui.component

import platform.AppKit.NSApplication

internal actual fun initializeAppleUiTestApp() {
    // Initialize AppKit before ImageComposeScene touches PointerIcon.Default (NSCursor.arrowCursor).
    NSApplication.sharedApplication()
}
