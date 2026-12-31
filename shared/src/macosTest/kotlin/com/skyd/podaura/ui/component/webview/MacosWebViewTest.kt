package com.skyd.podaura.ui.component.webview

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.skyd.podaura.ui.component.Window
import kotlinx.cinterop.get
import kotlinx.cinterop.useContents
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSEvent
import platform.AppKit.NSEventPhaseBegan
import platform.AppKit.NSEventPhaseCancelled
import platform.AppKit.NSEventPhaseChanged
import platform.AppKit.NSEventPhaseEnded
import platform.AppKit.NSEventPhaseMayBegin
import platform.AppKit.NSEventPhaseNone
import platform.AppKit.NSScreen
import platform.AppKit.NSView
import platform.AppKit.nextEventMatchingMask
import platform.AppKit.sendEvent
import platform.CoreFoundation.CFRelease
import platform.CoreGraphics.CGColorGetComponents
import platform.CoreGraphics.CGColorGetNumberOfComponents
import platform.CoreGraphics.CGColorRef
import platform.CoreGraphics.CGEventCreateScrollWheelEvent2
import platform.CoreGraphics.CGEventSetLocation
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGScrollEventUnitPixel
import platform.Foundation.NSDate
import platform.Foundation.NSDefaultRunLoopMode
import platform.Foundation.NSFileManager
import platform.Foundation.NSMakePoint
import platform.Foundation.NSRunLoop
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.date
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.Foundation.timeIntervalSinceNow
import platform.WebKit.WKWebView
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacosWebViewTest {

    @Test
    fun openArticleResizesPlainAndFixedGlyphsWithoutReloadingDocument() {
        val controller = AppleWebViewController()
        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 400.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        try {
            val document = testDocument(
                content = "<p><span id='plain'>W</span><span id='fixed' style='font-size:24px'>W</span></p>",
            )
            controller.update(
                document = document,
                lineHeightMultiplier = 1.8f,
                pageZoom = 1.0,
            )
            await {
                evalJs(webView, "!!document.querySelector('#fixed')") == "true" &&
                    controller.contentHeightDp > 1.dp
            }

            val widthsAt1x = evalJs(
                webView,
                "[document.querySelector('#plain').getBoundingClientRect().width, " +
                    "document.querySelector('#fixed').getBoundingClientRect().width].join(',')",
            ).split(",").map { it.toDouble() }
            assertTrue(widthsAt1x[1] / widthsAt1x[0] in 1.3..1.7, "widths=$widthsAt1x")
            val heightAt1x = controller.contentHeightDp.value

            evalJs(webView, "window.originalArticle = document.querySelector('article'); 'ok'")
            controller.update(
                document = document,
                lineHeightMultiplier = 1.8f,
                pageZoom = 2.0,
            )
            await { controller.contentHeightDp.value >= heightAt1x * 1.7f }
            assertEquals(2.0, webView.pageZoom)
            assertEquals(
                "true",
                evalJs(webView, "window.originalArticle === document.querySelector('article')"),
            )

            controller.update(
                document = document,
                lineHeightMultiplier = 1.8f,
                pageZoom = 1.0,
            )
            await { controller.contentHeightDp.value <= heightAt1x + 2f }
            assertEquals(1.0, webView.pageZoom)
        } finally {
            controller.release()
        }
    }

    @Test
    fun lineHeightOverridesFeedStylesAndUpdatesHeightWithoutReloading() {
        val controller = AppleWebViewController()
        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 400.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        try {
            val document = testDocument(
                content = """
                    <style>.compact { line-height: 1 !important }</style>
                    <h1 style="font-size:28px">Title<br>Title</h1>
                    <p class="plain">Body line one<br>Body line two</p>
                    <p class="compact">Compact line one<br>Compact line two</p>
                    <p id="inline" style="line-height:3 !important">Inline line one<br>Inline line two</p>
                """.trimIndent(),
            )
            controller.update(
                document = document,
                lineHeightMultiplier = null,
                pageZoom = 1.0,
            )
            val ratiosJs = """
                Array.from(document.querySelectorAll('article, h1, p')).map(function(e) {
                    var s = getComputedStyle(e);
                    return (parseFloat(s.lineHeight) / parseFloat(s.fontSize)).toFixed(1);
                }).join(',')
            """.trimIndent()
            await {
                evalJs(webView, "!!document.querySelector('#inline')") == "true" &&
                    controller.contentHeightDp > 1.dp
            }
            evalJs(webView, "window.originalArticle = document.querySelector('article'); 'ok'")

            controller.update(
                document = document,
                lineHeightMultiplier = 1.7f,
                pageZoom = 1.0,
            )
            await { evalJs(webView, ratiosJs) == "1.7,1.7,1.7,1.7,1.7" }
            val heightAt17 = controller.contentHeightDp.value
            assertEquals(
                "true",
                evalJs(webView, "window.originalArticle === document.querySelector('article')"),
            )

            controller.update(
                document = document,
                lineHeightMultiplier = 2.4f,
                pageZoom = 1.0,
            )
            await {
                evalJs(webView, ratiosJs) == "2.4,2.4,2.4,2.4,2.4" &&
                    controller.contentHeightDp.value > heightAt17
            }

            controller.update(
                document = document,
                lineHeightMultiplier = null,
                pageZoom = 1.0,
            )
            await {
                evalJs(
                    webView,
                    "document.querySelector('#inline').getAttribute('style') === 'line-height:3 !important'",
                ) == "true"
            }
            assertEquals(
                "true",
                evalJs(webView, "window.originalArticle === document.querySelector('article')"),
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun imageClickTimestampLinkBlankTargetAndNonClickNavigationGuardsWorkCleanly() {
        val controller = AppleWebViewController()
        val clickedImages = mutableListOf<Pair<String, String>>()
        val clickedTimestamps = mutableListOf<Long>()
        val openedLinks = mutableListOf<String>()

        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 400.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        try {
            val tinyGif =
                "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
            val document = testDocument(
                content = """
                    <meta http-equiv="refresh" content="0;url=https://evil.example/meta">
                    <script>window.open('https://evil.example/inline-popup');</script>
                    <iframe src="podaura://timestamp/99"></iframe>
                    <p>
                        <a id="ts" href="podaura://timestamp/125">02:05</a>
                        <a id="blank-ts" target="_blank" href="podaura://timestamp/42">00:42</a>
                        <a id="ext" href="https://example.com/post">Read</a>
                        <a id="blank-ext" target="_blank" href="https://example.com/newtab">New Tab</a>
                        <img id="pic" src="$tinyGif" alt="Cover" />
                    </p>
                """.trimIndent(),
            )
            controller.update(
                document = document,
                lineHeightMultiplier = null,
                pageZoom = 1.0,
                onImageClick = { url, alt -> clickedImages += url to alt },
                onTimestampClick = { seconds -> clickedTimestamps += seconds },
                onOpenLink = { url -> openedLinks += url },
            )
            await { evalJs(webView, "!!document.querySelector('#pic')") == "true" }

            // Non-click navigations (iframe, meta refresh, location.href, window.open) must be blocked.
            evalJs(
                webView,
                "try { window.open('https://evil.example/popup'); } catch (e) {} " +
                    "try { location.href = 'mailto:blocked@example.com'; } catch (e) {} 'ok'",
            )
            pumpRunLoop(0.2)
            assertTrue(clickedTimestamps.isEmpty(), "Unexpected timestamps: $clickedTimestamps")
            assertTrue(openedLinks.isEmpty(), "Unexpected links: $openedLinks")
            assertEquals("true", evalJs(webView, "!!document.querySelector('#pic')"))

            evalJs(webView, "document.querySelector('#pic').click(); 'ok'")
            await { clickedImages.size == 1 }
            assertEquals(tinyGif to "Cover", clickedImages.single())

            evalJs(webView, "document.querySelector('#ts').click(); 'ok'")
            await { clickedTimestamps == listOf(125L) }
            assertEquals("true", evalJs(webView, "!!document.querySelector('#pic')"))

            evalJs(webView, "document.querySelector('#blank-ts').click(); 'ok'")
            await { clickedTimestamps == listOf(125L, 42L) }
            assertEquals("true", evalJs(webView, "!!document.querySelector('#pic')"))

            evalJs(webView, "document.querySelector('#ext').click(); 'ok'")
            await { openedLinks == listOf("https://example.com/post") }
            assertEquals("true", evalJs(webView, "!!document.querySelector('#pic')"))

            evalJs(webView, "document.querySelector('#blank-ext').click(); 'ok'")
            await { openedLinks == listOf("https://example.com/post", "https://example.com/newtab") }
            assertEquals("true", evalJs(webView, "!!document.querySelector('#pic')"))
        } finally {
            controller.release()
            controller.release()
        }
        assertNull(webView.navigationDelegate)
        assertNull(webView.UIDelegate)
    }

    @Test
    fun refererRetryClearsPictureAndSrcsetOnceAndUnwrapsImageClick() {
        val controller = AppleWebViewController()
        val clickedImages = mutableListOf<Pair<String, String>>()
        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 400.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        try {
            val document = testDocument(
                content = """
                    <picture>
                        <source id="src" srcset="https://blocked.invalid/pic.webp" type="image/webp" />
                        <img id="retry" src="https://blocked.invalid/pic.jpg" srcset="https://blocked.invalid/pic-2x.jpg 2x" alt="Hero" />
                    </picture>
                """.trimIndent(),
            )
            controller.update(
                document = document,
                lineHeightMultiplier = null,
                pageZoom = 1.0,
                refererDomain = "https://origin.example",
                onImageClick = { url, alt -> clickedImages += url to alt },
            )
            await { evalJs(webView, "!!document.querySelector('#retry')") == "true" }

            evalJs(
                webView,
                "var img = document.querySelector('#retry'); " +
                    "if (!img.dataset.podauraRefererRetried) img.dispatchEvent(new Event('error')); 'ok'",
            )
            await {
                evalJs(webView, "document.querySelector('#retry').dataset.podauraRefererRetried || ''") == "1"
            }

            assertEquals("false", evalJs(webView, "document.querySelector('#retry').hasAttribute('srcset')"))
            assertEquals("false", evalJs(webView, "document.querySelector('#src').hasAttribute('srcset')"))
            val retriedSrc = evalJs(webView, "document.querySelector('#retry').src")
            assertTrue(
                retriedSrc.startsWith("${AppleWebViewController.REFERER_SCHEME}://fetch?url="),
                "Expected proxy URL, got $retriedSrc",
            )

            // A subsequent error must not double-wrap the proxy URL.
            evalJs(webView, "document.querySelector('#retry').dispatchEvent(new Event('error')); 'ok'")
            assertEquals(retriedSrc, evalJs(webView, "document.querySelector('#retry').src"))

            evalJs(webView, "document.querySelector('#retry').click(); 'ok'")
            await { clickedImages.size == 1 }
            val (clickedUrl, clickedAlt) = clickedImages.single()
            assertTrue(
                clickedUrl.startsWith("https://blocked.invalid/"),
                "Expected unwrapped original URL, got $clickedUrl",
            )
            assertEquals("Hero", clickedAlt)
        } finally {
            controller.release()
        }
    }

    @Test
    fun scrollRouterLocksTrackpadAxisPreservesPhasesAndRoutesDiscreteWheel() {
        val router = MacosWebViewScrollRouter<String>()
        val delivered = mutableListOf<Pair<ScrollAxis, String>>()
        val deliver: (ScrollAxis, String) -> Unit = { axis, label -> delivered += axis to label }

        // Horizontal trackpad swipe with Began(0,0), diagonal jitter, Ended(0,0), and momentum.
        router.route("may", 0.0, 0.0, NSEventPhaseMayBegin, NSEventPhaseNone, deliver)
        router.route("h-began", 0.0, 0.0, NSEventPhaseBegan, NSEventPhaseNone, deliver)
        router.route("h-move1", 12.0, 2.0, NSEventPhaseChanged, NSEventPhaseNone, deliver)
        router.route("h-jitter", 2.0, 6.0, NSEventPhaseChanged, NSEventPhaseNone, deliver)
        router.route("h-ended", 0.0, 0.0, NSEventPhaseEnded, NSEventPhaseNone, deliver)
        router.route("h-mom1", 8.0, 1.0, NSEventPhaseNone, NSEventPhaseBegan, deliver)
        router.route("h-mom-end", 0.0, 0.0, NSEventPhaseNone, NSEventPhaseEnded, deliver)
        assertEquals(
            listOf(
                ScrollAxis.Horizontal to "h-began",
                ScrollAxis.Horizontal to "h-move1",
                ScrollAxis.Horizontal to "h-jitter",
                ScrollAxis.Horizontal to "h-ended",
                ScrollAxis.Horizontal to "h-mom1",
                ScrollAxis.Horizontal to "h-mom-end",
            ),
            delivered,
        )

        delivered.clear()
        // Vertical trackpad swipe with jitter stays locked to Vertical.
        router.route("v-began", 0.0, 0.0, NSEventPhaseBegan, NSEventPhaseNone, deliver)
        router.route("v-move1", 1.0, 14.0, NSEventPhaseChanged, NSEventPhaseNone, deliver)
        router.route("v-jitter", 6.0, 2.0, NSEventPhaseChanged, NSEventPhaseNone, deliver)
        router.route("v-ended", 0.0, 0.0, NSEventPhaseEnded, NSEventPhaseNone, deliver)
        router.route("v-mom-end", 0.0, 0.0, NSEventPhaseNone, NSEventPhaseCancelled, deliver)
        assertEquals(
            listOf(
                ScrollAxis.Vertical to "v-move1",
                ScrollAxis.Vertical to "v-jitter",
                ScrollAxis.Vertical to "v-ended",
                ScrollAxis.Vertical to "v-mom-end",
            ),
            delivered,
        )

        delivered.clear()
        // Zero-delta touch does not leak stale events, and discrete wheel routes per event.
        router.route("tap-began", 0.0, 0.0, NSEventPhaseBegan, NSEventPhaseNone, deliver)
        router.route("tap-end", 0.0, 0.0, NSEventPhaseEnded, NSEventPhaseNone, deliver)
        router.route("wheel-v", 0.0, -24.0, NSEventPhaseNone, NSEventPhaseNone, deliver)
        router.route("wheel-h", 18.0, 0.0, NSEventPhaseNone, NSEventPhaseNone, deliver)
        assertEquals(
            listOf(
                ScrollAxis.Vertical to "wheel-v",
                ScrollAxis.Horizontal to "wheel-h",
            ),
            delivered,
        )
    }

    @Test
    fun downloadUrlWritesDownloadedImageToChosenDestination() {
        val controller = AppleWebViewController()
        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 400.0, 200.0),
            configuration = controller.configuration,
        )
        val destinationPath =
            "${NSTemporaryDirectory()}podaura-webview-download-${NSUUID.UUID().UUIDString}.gif"
        val destinationUrl = NSURL.fileURLWithPath(destinationPath)
        var promptedFilename: String? = null
        controller.attach(
            view = webView,
            onChooseDownloadDestination = { suggestedFilename, onDecision ->
                promptedFilename = suggestedFilename
                onDecision(destinationUrl)
            },
        )
        try {
            val tinyGif =
                "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
            val document = testDocument(
                content = "<p><img id='dl' src='$tinyGif' alt='Downloadable' /></p>",
            )
            controller.update(
                document = document,
                lineHeightMultiplier = null,
                pageZoom = 1.0,
            )
            await { evalJs(webView, "!!document.querySelector('#dl')") == "true" }

            evalJs(
                webView,
                "document.querySelector('#dl').dispatchEvent(new MouseEvent('contextmenu', { bubbles: true })); 'ok'",
            )
            val contextSrc = evalJs(webView, "window.__podauraContextImage || ''")
            assertEquals(tinyGif, contextSrc)

            controller.downloadUrl(contextSrc)
            await {
                promptedFilename != null &&
                    NSFileManager.defaultManager.fileExistsAtPath(destinationPath)
            }
            assertTrue(promptedFilename!!.endsWith(".gif"), "filename=$promptedFilename")
            val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(destinationPath, error = null)
            val fileSize = (attrs?.get("NSFileSize") as? Number)?.toLong() ?: 0L
            assertTrue(fileSize > 0L, "Expected non-empty downloaded image, got $fileSize bytes")
        } finally {
            controller.release()
            NSFileManager.defaultManager.removeItemAtPath(destinationPath, error = null)
        }
    }

    @Test
    fun podAuraWebViewMountsAutoSizesSyncsBackingColorScrollsAndReleasesInsideWindow() {
        val app = NSApplication.sharedApplication()
        app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
        app.finishLaunching()

        var visible by mutableStateOf(true)
        var backingColor by mutableStateOf(Color(0xFF1A2B3C))
        var capturedScrollState: ScrollState? = null
        val paragraphs = (1..18).joinToString("") {
            "<p>Paragraph $it with enough readable article content to wrap cleanly in the macOS native reader.</p>"
        }
        val host = Window(
            size = DpSize(480.dp, 360.dp),
            transparent = true,
        ) {
            MaterialTheme {
                val scrollState = rememberScrollState()
                capturedScrollState = scrollState
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState),
                ) {
                    if (visible) {
                        PodAuraWebView(
                            modifier = Modifier.fillMaxWidth(),
                            content = paragraphs,
                            readerFontSize = 18f,
                            lineHeightMultiplier = 1.7f,
                            containerColor = backingColor,
                        )
                    }
                }
            }
        }
        try {
            val contentView = host.window.contentView!!
            fun findWebView(view: NSView): WKWebView? {
                if (view is WKWebView) return view
                return view.subviews.filterIsInstance<NSView>().firstNotNullOfOrNull(::findWebView)
            }

            await {
                val webView = findWebView(contentView) ?: return@await false
                webView.frame.useContents { size.height > 400.0 && size.width > 300.0 }
            }
            val webView = findWebView(contentView)!!
            val backdropView = webView.superview!!.superview!!
            assertCgColorMatches(
                expected = Color(0xFF1A2B3C),
                actual = backdropView.layer?.backgroundColor,
            )

            evalJs(webView, "window.originalArticle = document.querySelector('article'); 'ok'")
            backingColor = Color(0xFFF0E0D0)
            await {
                cgColorMatches(
                    expected = Color(0xFFF0E0D0),
                    actual = backdropView.layer?.backgroundColor,
                )
            }
            assertEquals(
                "true",
                evalJs(webView, "window.originalArticle === document.querySelector('article')"),
            )

            val height = contentView.bounds.useContents { size.height }
            val hit = contentView.hitTest(NSMakePoint(120.0, height - 100.0))
            assertTrue(
                hit != null && (hit === webView || hit.isDescendantOf(webView)),
                "Expected hit inside WKWebView, got $hit",
            )

            // Horizontal wheel stays in WebKit (does not scroll outer Column); vertical wheel forwards to Compose.
            val primaryScreenHeight = (NSScreen.screens.firstOrNull() as? NSScreen)
                ?.frame
                ?.useContents { size.height }
                ?: 1000.0
            val eventPointInCoreGraphics = CGPointMake(120.0, primaryScreenHeight - 180.0)
            fun dispatchScroll(wheelY: Int, wheelX: Int) {
                val cgScroll = CGEventCreateScrollWheelEvent2(
                    source = null,
                    units = kCGScrollEventUnitPixel,
                    wheelCount = 2u,
                    wheel1 = wheelY,
                    wheel2 = wheelX,
                    wheel3 = 0,
                )
                assertNotNull(cgScroll)
                try {
                    CGEventSetLocation(cgScroll, eventPointInCoreGraphics)
                    val nsScroll = NSEvent.eventWithCGEvent(cgScroll)
                    assertNotNull(nsScroll)
                    webView.scrollWheel(nsScroll)
                } finally {
                    CFRelease(cgScroll)
                }
            }

            dispatchScroll(wheelY = 0, wheelX = -120)
            pumpRunLoop(0.1)
            assertEquals(0, capturedScrollState?.value)

            dispatchScroll(wheelY = -120, wheelX = 0)
            await { (capturedScrollState?.value ?: 0) > 0 }

            visible = false
            await { findWebView(contentView) == null }
            assertNull(webView.navigationDelegate)
            assertNull(webView.UIDelegate)
        } finally {
            host.close()
        }
    }

    private fun assertCgColorMatches(expected: Color, actual: CGColorRef?) {
        assertTrue(
            cgColorMatches(expected = expected, actual = actual),
            "Expected CGColor matching $expected, got $actual",
        )
    }

    private fun cgColorMatches(expected: Color, actual: CGColorRef?): Boolean {
        if (actual == null) return false
        val count = CGColorGetNumberOfComponents(actual).toInt()
        val components = CGColorGetComponents(actual) ?: return false
        if (count < 4) return false
        val tolerance = 0.02
        return abs(components[0] - expected.red) < tolerance &&
            abs(components[1] - expected.green) < tolerance &&
            abs(components[2] - expected.blue) < tolerance &&
            abs(components[3] - 1.0) < tolerance
    }

    private fun testDocument(content: String): WebViewHtml = WebViewHtml(
        css = WebViewStyle.get(
            fontSize = 16f,
            letterSpacing = 0f,
            horizontalPadding = 16f,
            textColor = 0xFF111111.toInt(),
            textWeight = null,
            textAlign = "start",
            boldTextColor = 0xFF111111.toInt(),
            subheadBold = true,
            subheadUpperCase = false,
            imgMargin = 16f,
            imgBorderRadius = 0,
            imageLinkContainerColor = 0xFFE5E2E3.toInt(),
            imageLinkContentColor = 0xFF1B1B1B.toInt(),
            linkTextColor = 0xFF0000FF.toInt(),
            codeTextColor = 0xFF333333.toInt(),
            codeBgColor = 0xFFEEEEEE.toInt(),
            tablePadding = 16f,
            selectionTextColor = 0xFF000000.toInt(),
            selectionBgColor = 0xFFFFFFFF.toInt(),
        ),
        baseUrl = "",
        imageLinkLabel = "Open",
        imagePreviewLabel = "Preview",
        content = content,
        script = "",
        imageScript = WebViewScript.images(imageClickInterface = WEB_VIEW_IMAGE_CLICK_INTERFACE),
    )

    private fun evalJs(webView: WKWebView, script: String): String {
        var done = false
        var output: String? = null
        var failure: String? = null
        webView.evaluateJavaScript(script) { value, error ->
            if (error != null) {
                failure = error.localizedDescription
            } else {
                output = value?.toString()
            }
            done = true
        }
        await { done }
        assertNull(failure, "JS failed for `$script`: $failure")
        return output.orEmpty()
    }

    private fun pumpRunLoop(seconds: Double) {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(seconds)
        while (deadline.timeIntervalSinceNow > 0) {
            pumpEventsOnce()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = NSDate.dateWithTimeIntervalSinceNow(10.0)
        while (!condition() && deadline.timeIntervalSinceNow > 0) {
            pumpEventsOnce()
        }
        assertTrue(condition(), "Timed out waiting for macOS WKWebView condition")
    }

    private fun pumpEventsOnce() {
        NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
        val app = NSApplication.sharedApplication()
        while (true) {
            val event = app.nextEventMatchingMask(
                ULong.MAX_VALUE,
                untilDate = NSDate.date(),
                inMode = NSDefaultRunLoopMode,
                dequeue = true,
            ) ?: break
            app.sendEvent(event)
        }
    }
}
