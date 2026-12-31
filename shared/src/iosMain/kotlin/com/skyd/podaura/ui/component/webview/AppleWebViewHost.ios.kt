package com.skyd.podaura.ui.component.webview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.UIKit.UIColor
import platform.UIKit.UIScrollViewContentInsetAdjustmentBehavior
import platform.WebKit.WKWebView

@Composable
internal actual fun AppleWebViewHost(
    controller: AppleWebViewController,
    backingColor: Color,
    modifier: Modifier,
    onUpdate: () -> Unit,
) {
    val uiBackingColor = remember(backingColor) {
        UIColor(
            red = backingColor.red.toDouble(),
            green = backingColor.green.toDouble(),
            blue = backingColor.blue.toDouble(),
            alpha = 1.0,
        )
    }
    UIKitView(
        factory = {
            WKWebView(
                frame = CGRectZero.readValue(),
                configuration = controller.configuration,
            ).apply {
                // Keep WKContentView non-opaque so transparent HTML shows the backing surface color
                // beneath Compose's BlendMode.Clear cut-out instead of WebKit's default white canvas.
                opaque = false
                backgroundColor = uiBackingColor
                scrollView.backgroundColor = uiBackingColor
                scrollView.scrollEnabled = false
                scrollView.bounces = false
                scrollView.contentInsetAdjustmentBehavior =
                    UIScrollViewContentInsetAdjustmentBehavior.UIScrollViewContentInsetAdjustmentNever
                controller.attach(this)
            }
        },
        modifier = modifier,
        update = { webView ->
            webView.backgroundColor = uiBackingColor
            webView.scrollView.backgroundColor = uiBackingColor
            onUpdate()
        },
        onRelease = { controller.release() },
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.Cooperative(),
            isNativeAccessibilityEnabled = true,
        ),
    )
}
