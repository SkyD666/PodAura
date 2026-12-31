package com.skyd.podaura.ui.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSEvent
import platform.AppKit.NSEventTypeLeftMouseDown
import platform.AppKit.NSView
import platform.AppKit.nextEventMatchingMask
import platform.AppKit.sendEvent
import platform.Foundation.NSDate
import platform.Foundation.NSDefaultRunLoopMode
import platform.Foundation.NSMakePoint
import platform.Foundation.NSMakeRect
import platform.Foundation.NSRunLoop
import platform.Foundation.date
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.timeIntervalSinceNow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppKitViewTest {
    @Test fun observesUpdatesAndReleasesEachViewOnce() {
        val app = NSApplication.sharedApplication()
        app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
        app.finishLaunching()
        var visible by mutableStateOf(true)
        var value by mutableStateOf(1)
        val views = mutableListOf<NSView>()
        val released = mutableListOf<NSView>()
        val observed = mutableListOf<Int>()
        val window = Window(transparent = true) {
            Box {
                if (visible) AppKitView(
                    factory = { NSView(NSMakeRect(0.0, 0.0, 1.0, 1.0)).also(views::add) },
                    modifier = Modifier.size(100.dp),
                    update = { observed += value },
                    onRelease = { released += it },
                )
            }
        }
        try {
            await { observed.lastOrNull() == 1 }
            assertEquals(1, views.size)
            assertTrue(views.single().window == window.window)
            value = 2
            await { observed.lastOrNull() == 2 }
            assertEquals(1, views.size, "updates must retain the native view")
            visible = false
            await { released.size == 1 }
            assertNull(views.first().superview?.superview, "released wrapper must leave its host")
            visible = true
            await { views.size == 2 && views.last().window != null }
            assertEquals(1, released.size)
        } finally {
            window.close()
        }
        assertEquals(views, released, "closing the window must flush pending releases exactly once")
    }

    @Test fun interactiveAppKitViewRespectsComposeHitTestOverlaysAndRestoresFocus() {
        val app = NSApplication.sharedApplication()
        app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
        app.finishLaunching()
        var coverWithComposeButton by mutableStateOf(false)
        var showDialog by mutableStateOf(false)
        var showNestedDialog by mutableStateOf(false)
        var showNativeView by mutableStateOf(true)
        var nativeView: NSView? = null
        var dialogNativeView: NSView? = null
        var scrollState: ScrollState? = null
        var coroutineScope: CoroutineScope? = null
        val host = Window(
            size = DpSize(400.dp, 300.dp),
            transparent = true,
        ) {
            val state = rememberScrollState()
            scrollState = state
            coroutineScope = rememberCoroutineScope()
            Box(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(state),
                ) {
                    if (showNativeView) {
                        AppKitView(
                            factory = {
                                object : NSView(NSMakeRect(0.0, 0.0, 1.0, 1.0)) {
                                    override fun acceptsFirstResponder() = true
                                }.also { nativeView = it }
                            },
                            modifier = Modifier.size(160.dp),
                            interactive = true,
                        )
                    }
                    Spacer(Modifier.height(600.dp))
                }
                if (coverWithComposeButton) {
                    Box(
                        modifier = Modifier
                            .size(160.dp)
                            .clickable {},
                    )
                }
                if (showDialog) {
                    Dialog(onDismissRequest = { showDialog = false }) {
                        AppKitView(
                            factory = {
                                object : NSView(NSMakeRect(0.0, 0.0, 1.0, 1.0)) {
                                    override fun acceptsFirstResponder() = true
                                }.also { dialogNativeView = it }
                            },
                            modifier = Modifier.size(120.dp),
                            interactive = true,
                        )
                    }
                }
                if (showNestedDialog) {
                    Dialog(onDismissRequest = { showNestedDialog = false }) {
                        Box(Modifier.size(80.dp))
                    }
                }
            }
        }
        try {
            await { nativeView?.window == host.window }
            val contentView = host.window.contentView!!
            val composeView = contentView.subviews.filterIsInstance<NSView>().last()
            val target = nativeView!!
            fun hitAtTopLeft(): NSView? {
                val height = contentView.bounds.useContents { size.height }
                return contentView.hitTest(NSMakePoint(40.0, height - 40.0))
            }

            await { hitAtTopLeft() === target }

            // Clicking the Compose area must restore firstResponder from the native view to Compose.
            host.window.makeFirstResponder(target)
            assertEquals(target, host.window.firstResponder)
            val clickEvent = NSEvent.mouseEventWithType(
                type = NSEventTypeLeftMouseDown,
                location = NSMakePoint(250.0, 150.0),
                modifierFlags = 0uL,
                timestamp = 0.0,
                windowNumber = host.window.windowNumber,
                context = null,
                eventNumber = 0,
                clickCount = 1,
                pressure = 1f,
            )
            assertNotNull(clickEvent)
            composeView.mouseDown(clickEvent)
            assertEquals(composeView, host.window.firstResponder)

            // Giving focus to the interactive NSView and opening a Dialog must restore Compose focus
            // and stop hits from reaching the native view underneath.
            host.window.makeFirstResponder(target)
            assertEquals(target, host.window.firstResponder)

            showDialog = true
            await { hitAtTopLeft() !== target && host.window.firstResponder === composeView }
            await { dialogNativeView?.window == host.window }

            // Opening a second focusable Dialog on top must also restore focus from the dialog's NSView.
            val dialogTarget = dialogNativeView!!
            host.window.makeFirstResponder(dialogTarget)
            assertEquals(dialogTarget, host.window.firstResponder)
            showNestedDialog = true
            await { host.window.firstResponder === composeView }

            showNestedDialog = false
            showDialog = false
            await { hitAtTopLeft() === target }

            // A Compose clickable node drawn above the interactive view must also intercept hit-testing.
            coverWithComposeButton = true
            await { hitAtTopLeft() !== target }

            coverWithComposeButton = false
            await { hitAtTopLeft() === target }

            // Scrolling the interactive view completely offscreen (clip.isEmpty) must restore Compose focus.
            val capturedScrollState = scrollState!!
            val capturedScope = coroutineScope!!
            host.window.makeFirstResponder(target)
            assertEquals(target, host.window.firstResponder)
            capturedScope.launch { capturedScrollState.scrollTo(capturedScrollState.maxValue) }
            await { target.superview?.hidden == true }
            assertEquals(composeView, host.window.firstResponder)
            capturedScope.launch { capturedScrollState.scrollTo(0) }
            await { target.superview?.hidden == false }

            // Removing the interactive view while it owns firstResponder must restore focus to Compose.
            host.window.makeFirstResponder(target)
            assertEquals(target, host.window.firstResponder)
            showNativeView = false
            await { target.superview?.superview == null }
            assertEquals(composeView, host.window.firstResponder)
        } finally {
            host.close()
        }
    }

    @Test fun backingColorTrailsScrollAndSettlesWithoutExpandingHitTest() {
        val app = NSApplication.sharedApplication()
        app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
        app.finishLaunching()
        var nativeView: NSView? = null
        var scrollState: ScrollState? = null
        var coroutineScope: CoroutineScope? = null
        val host = Window(
            size = DpSize(400.dp, 300.dp),
            transparent = true,
        ) {
            val state = rememberScrollState()
            scrollState = state
            coroutineScope = rememberCoroutineScope()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(state),
            ) {
                Spacer(Modifier.height(120.dp))
                AppKitView(
                    factory = {
                        NSView(NSMakeRect(0.0, 0.0, 1.0, 1.0)).also { nativeView = it }
                    },
                    modifier = Modifier.size(width = 400.dp, height = 400.dp),
                    interactive = true,
                    backingColor = Color(0xFF1A2B3C),
                )
            }
        }
        try {
            await { nativeView?.window == host.window }
            val contentView = host.window.contentView!!
            val target = nativeView!!
            val clipView = target.superview!!
            val backdropView = clipView.superview!!
            val capturedScrollState = scrollState!!
            val capturedScope = coroutineScope!!
            fun hitAtYFromTop(yFromTop: Double): NSView? {
                val height = contentView.bounds.useContents { size.height }
                return contentView.hitTest(NSMakePoint(100.0, height - yFromTop))
            }

            // Scroll down so the native view reaches the top, then scroll back up to expose the splice.
            capturedScope.launch { capturedScrollState.scrollTo(capturedScrollState.maxValue) }
            await { backdropView.frame.useContents { origin.y <= 1.0 && size.height >= 299.0 } }
            assertEquals(target, hitAtYFromTop(40.0))

            capturedScope.launch { capturedScrollState.scrollTo(0) }
            // Wait until clipView has moved back down to y=120 and confirm backdrop kept trailing or settled cleanly.
            var sawTrailingBackdrop = false
            await {
                val backdropTop = backdropView.frame.useContents { origin.y }
                val clipTopOffset = clipView.frame.useContents { origin.y }
                val clipTopInRoot = backdropTop + clipTopOffset
                if (clipTopInRoot in 119.0..121.0 && backdropTop <= 1.0) {
                    sawTrailingBackdrop = true
                }
                clipTopInRoot in 119.0..121.0
            }
            assertTrue(sawTrailingBackdrop, "Backdrop must trail previous top while scrolling up")
            // Hit-testing above clipView must not hit the native view even inside the backdrop region.
            assertTrue(hitAtYFromTop(40.0) !== target)
            await { backdropView.frame.useContents { origin.y in 118.0..120.5 } }
            assertEquals(target, hitAtYFromTop(160.0))
        } finally {
            host.close()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(5.0)
        while (!condition() && deadline.timeIntervalSinceNow > 0) {
            NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
            val app = NSApplication.sharedApplication()
            while (true) {
                val event = app.nextEventMatchingMask(ULong.MAX_VALUE, untilDate = NSDate.date(),
                    inMode = NSDefaultRunLoopMode, dequeue = true) ?: break
                app.sendEvent(event)
            }
        }
        assertTrue(condition(), "AppKit/Compose update timed out")
    }
}
