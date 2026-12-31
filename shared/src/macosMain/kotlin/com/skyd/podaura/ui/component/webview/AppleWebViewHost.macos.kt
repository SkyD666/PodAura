package com.skyd.podaura.ui.component.webview

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.skyd.podaura.ui.component.AppKitView
import com.skyd.podaura.ui.component.rememberAppKitScrollForwarder
import kotlinx.cinterop.ObjCAction
import platform.AppKit.NSEvent
import platform.AppKit.NSEventPhase
import platform.AppKit.NSEventPhaseBegan
import platform.AppKit.NSEventPhaseCancelled
import platform.AppKit.NSEventPhaseEnded
import platform.AppKit.NSEventPhaseMayBegin
import platform.AppKit.NSEventPhaseNone
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.AppKit.NSModalResponse
import platform.AppKit.NSModalResponseOK
import platform.AppKit.NSSavePanel
import platform.Foundation.NSFileManager
import platform.Foundation.NSMakeRect
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.numberWithBool
import platform.Foundation.setValue
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject
import platform.darwin.sel_registerName
import kotlin.math.abs

internal enum class ScrollAxis {
    Horizontal,
    Vertical,
}

internal class MacosWebViewScrollRouter<E> {
    private var gestureAxis: ScrollAxis? = null
    private var momentumAxis: ScrollAxis? = null
    private var pendingBegan: E? = null

    fun route(
        event: E,
        deltaX: Double,
        deltaY: Double,
        phase: NSEventPhase,
        momentumPhase: NSEventPhase,
        deliver: (ScrollAxis, E) -> Unit,
    ) {
        if (phase == NSEventPhaseNone && momentumPhase == NSEventPhaseNone) {
            resetGesture()
            momentumAxis = null
            deliver(axisOf(deltaX = deltaX, deltaY = deltaY), event)
            return
        }
        if (phase != NSEventPhaseNone) {
            routeTouchPhase(
                event = event,
                deltaX = deltaX,
                deltaY = deltaY,
                phase = phase,
                deliver = deliver,
            )
            return
        }
        resetGesture()
        if (momentumPhase == NSEventPhaseEnded || momentumPhase == NSEventPhaseCancelled) {
            val axis = momentumAxis
            momentumAxis = null
            if (axis != null) {
                deliver(axis, event)
            }
            return
        }
        val axis = momentumAxis ?: nonZeroAxisOf(deltaX = deltaX, deltaY = deltaY) ?: return
        momentumAxis = axis
        deliver(axis, event)
    }

    private fun routeTouchPhase(
        event: E,
        deltaX: Double,
        deltaY: Double,
        phase: NSEventPhase,
        deliver: (ScrollAxis, E) -> Unit,
    ) {
        momentumAxis = null
        when (phase) {
            NSEventPhaseMayBegin -> {
                resetGesture()
                return
            }

            NSEventPhaseBegan -> {
                resetGesture()
                if (deltaX == 0.0 && deltaY == 0.0) {
                    pendingBegan = event
                    return
                }
            }

            NSEventPhaseEnded, NSEventPhaseCancelled -> {
                val axis = gestureAxis
                resetGesture()
                momentumAxis = if (phase == NSEventPhaseEnded) axis else null
                if (axis != null) {
                    deliver(axis, event)
                }
                return
            }
        }
        val axis = gestureAxis ?: nonZeroAxisOf(deltaX = deltaX, deltaY = deltaY)?.also { resolved ->
            gestureAxis = resolved
            if (resolved == ScrollAxis.Horizontal) {
                pendingBegan?.let { deliver(ScrollAxis.Horizontal, it) }
            }
            pendingBegan = null
        } ?: return
        deliver(axis, event)
    }

    private fun resetGesture() {
        gestureAxis = null
        pendingBegan = null
    }

    private fun nonZeroAxisOf(deltaX: Double, deltaY: Double): ScrollAxis? =
        if (deltaX == 0.0 && deltaY == 0.0) null else axisOf(deltaX = deltaX, deltaY = deltaY)

    private fun axisOf(deltaX: Double, deltaY: Double): ScrollAxis =
        if (abs(deltaX) > abs(deltaY) && abs(deltaX) > 0.0) {
            ScrollAxis.Horizontal
        } else {
            ScrollAxis.Vertical
        }
}

private const val DOWNLOAD_IMAGE_MENU_ID = "WKMenuItemIdentifierDownloadImage"

private class PodAuraMacosWKWebView(
    configuration: WKWebViewConfiguration,
    private val onVerticalScroll: (NSEvent) -> Unit,
    private val onDownloadImageUrl: (String) -> Unit,
) : WKWebView(frame = NSMakeRect(0.0, 0.0, 1.0, 1.0), configuration = configuration) {
    private val scrollRouter = MacosWebViewScrollRouter<NSEvent>()

    override fun scrollWheel(event: NSEvent) {
        scrollRouter.route(
            event = event,
            deltaX = event.scrollingDeltaX,
            deltaY = event.scrollingDeltaY,
            phase = event.phase,
            momentumPhase = event.momentumPhase,
            deliver = { axis, routedEvent ->
                when (axis) {
                    ScrollAxis.Horizontal -> super.scrollWheel(routedEvent)
                    ScrollAxis.Vertical -> onVerticalScroll(routedEvent)
                }
            },
        )
    }

    override fun willOpenMenu(menu: NSMenu, withEvent: NSEvent) {
        super.willOpenMenu(menu, withEvent)
        menu.itemArray.filterIsInstance<NSMenuItem>().forEach { item ->
            if (item.identifier == DOWNLOAD_IMAGE_MENU_ID) {
                item.target = this
                item.setAction(sel_registerName("podauraDownloadContextImage:"))
            }
        }
    }

    @Suppress("unused")
    @ObjCAction
    fun podauraDownloadContextImage(sender: NSObject?) {
        evaluateJavaScript("window.__podauraContextImage || ''") { value, _ ->
            val url = value as? String
            if (!url.isNullOrBlank()) {
                onDownloadImageUrl(url)
            }
        }
    }
}

private fun presentMacosSavePanel(
    webView: WKWebView,
    suggestedFilename: String,
    onDecision: (NSURL?) -> Unit,
) {
    val panel = NSSavePanel.savePanel().apply {
        nameFieldStringValue = suggestedFilename
        canCreateDirectories = true
    }
    val handleResult: (NSModalResponse) -> Unit = { response ->
        val destination = if (response == NSModalResponseOK) {
            panel.URL?.also { url ->
                val path = url.path
                if (path != null && NSFileManager.defaultManager.fileExistsAtPath(path)) {
                    NSFileManager.defaultManager.removeItemAtURL(url, error = null)
                }
            }
        } else {
            null
        }
        onDecision(destination)
    }
    val hostWindow = webView.window
    if (hostWindow != null) {
        panel.beginSheetModalForWindow(hostWindow, completionHandler = handleResult)
    } else {
        panel.beginWithCompletionHandler(handleResult)
    }
}

@Composable
internal actual fun AppleWebViewHost(
    controller: AppleWebViewController,
    backingColor: Color,
    modifier: Modifier,
    onUpdate: () -> Unit,
) {
    val forwardScrollWheel = rememberAppKitScrollForwarder()
    AppKitView(
        factory = {
            PodAuraMacosWKWebView(
                configuration = controller.configuration,
                onVerticalScroll = forwardScrollWheel,
                onDownloadImageUrl = controller::downloadUrl,
            ).apply {
                wantsLayer = true
                setValue(value = NSNumber.numberWithBool(false), forKey = "drawsBackground")
                allowsMagnification = false
                controller.attach(
                    view = this,
                    onChooseDownloadDestination = { suggestedFilename, onDecision ->
                        presentMacosSavePanel(
                            webView = this,
                            suggestedFilename = suggestedFilename,
                            onDecision = onDecision,
                        )
                    },
                )
            }
        },
        modifier = modifier,
        interactive = true,
        backingColor = backingColor,
        update = { onUpdate() },
        onRelease = { controller.release() },
    )
}
