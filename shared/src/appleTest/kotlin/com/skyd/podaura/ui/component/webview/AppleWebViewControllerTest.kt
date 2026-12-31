package com.skyd.podaura.ui.component.webview

import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.NSURLResponse
import platform.WebKit.WKFrameInfo
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationType
import platform.WebKit.WKNavigationTypeOther
import platform.WebKit.WKURLSchemeTaskProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWindowFeatures
import platform.darwin.NSObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppleWebViewControllerTest {

    @Test
    fun unwrapsRefererProxyUrlsAndPassesOtherUrlsThrough() {
        assertEquals(
            "https://cdn.example.com/a b.png?x=1&y=2",
            AppleWebViewController.unwrapRefererProxyUrl(
                "podaura-referer://fetch?url=https%3A%2F%2Fcdn.example.com%2Fa%20b.png%3Fx%3D1%26y%3D2"
            ),
        )
        assertEquals(
            "https://cdn.example.com/plain.png",
            AppleWebViewController.unwrapRefererProxyUrl("https://cdn.example.com/plain.png"),
        )
        assertEquals(
            "podaura-referer://fetch?other=1",
            AppleWebViewController.unwrapRefererProxyUrl("podaura-referer://fetch?other=1"),
        )
    }

    @Test
    fun injectsRefererRetryFlagIntoDocumentHead() {
        val html = "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body></body></html>"
        val enabled = AppleWebViewController.injectRefererRetryFlag(html, enabled = true)
        val disabled = AppleWebViewController.injectRefererRetryFlag(html, enabled = false)

        assertTrue(enabled.contains("<head>\n    <script>window.podauraRefererRetryEnabled = true;</script>"))
        assertTrue(disabled.contains("<head>\n    <script>window.podauraRefererRetryEnabled = false;</script>"))
    }

    @Test
    fun sanitizeRefererResponseStripsEncodingAndUpdatesContentLength() {
        val url = NSURL.URLWithString("https://cdn.example.com/vector.svg")!!
        val original = NSHTTPURLResponse(
            uRL = url,
            statusCode = 200,
            HTTPVersion = "HTTP/1.1",
            headerFields = mapOf(
                "Content-Encoding" to "gzip",
                "content-length" to "42",
                "Transfer-Encoding" to "chunked",
                "Content-Type" to "image/svg+xml",
                "Cache-Control" to "max-age=60",
            ),
        )

        val sanitized = AppleWebViewController.sanitizeRefererResponse(
            response = original,
            dataLength = 128uL,
        ) as NSHTTPURLResponse

        assertEquals(200L, sanitized.statusCode)
        val headers = sanitized.allHeaderFields.entries.associate { (k, v) ->
            k.toString().lowercase() to v.toString()
        }
        assertNull(headers["content-encoding"])
        assertNull(headers["transfer-encoding"])
        assertEquals("128", headers["content-length"])
        assertEquals("image/svg+xml", headers["content-type"])
        assertEquals("max-age=60", headers["cache-control"])
    }

    @Test
    fun refererSchemeHandlerRejectsMissingRefererAndNonHttpTargets() {
        val controller = AppleWebViewController()
        val handler = controller.configuration.urlSchemeHandlerForURLScheme(
            AppleWebViewController.REFERER_SCHEME
        )!!
        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 320.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        try {
            val missingRefererTask = FakeURLSchemeTask(
                "podaura-referer://fetch?url=https%3A%2F%2Fcdn.example.com%2Fimg.png"
            )
            handler.webView(webView, startURLSchemeTask = missingRefererTask)
            assertNotNull(missingRefererTask.failedError)
            assertFalse(missingRefererTask.finished)

            controller.update(
                document = WebViewHtml(
                    css = "",
                    baseUrl = "",
                    imageLinkLabel = "",
                    imagePreviewLabel = "",
                    content = "",
                    script = "",
                ),
                lineHeightMultiplier = null,
                pageZoom = 1.0,
                refererDomain = "https://origin.example",
            )
            for (badTarget in listOf(
                "podaura-referer://fetch?url=file%3A%2F%2F%2Fetc%2Fpasswd",
                "podaura-referer://fetch?url=javascript%3Aalert(1)",
                "podaura-referer://fetch?missing=1",
            )) {
                val task = FakeURLSchemeTask(badTarget)
                handler.webView(webView, startURLSchemeTask = task)
                assertNotNull(task.failedError, "Expected failure for $badTarget")
                assertFalse(task.finished)
            }
        } finally {
            controller.release()
        }
    }

    @Test
    fun configurationAttachAndReleaseManageDelegatesAndHandlersCleanly() {
        val controller = AppleWebViewController()
        assertFalse(controller.configuration.preferences.javaScriptCanOpenWindowsAutomatically)
        assertNotNull(
            controller.configuration.urlSchemeHandlerForURLScheme(
                AppleWebViewController.REFERER_SCHEME
            )
        )
        assertTrue(controller.configuration.userContentController.userScripts.size >= 2)

        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 320.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        assertNotNull(webView.navigationDelegate)
        assertNotNull(webView.UIDelegate)

        controller.release()
        controller.release()
        assertNull(webView.navigationDelegate)
        assertNull(webView.UIDelegate)
        assertTrue(controller.configuration.userContentController.userScripts.isEmpty())
    }

    @Test
    fun resolvesDownloadFilenamesForStandardRefererProxyAndDataImages() {
        assertEquals(
            "cover.png",
            AppleWebViewController.resolveDownloadFilename(
                suggestedFilename = "cover.png",
                requestUrl = "https://cdn.example.com/cover.png",
                responseUrl = "https://cdn.example.com/cover.png",
                mimeType = "image/png",
            ),
        )
        assertEquals(
            "photo.webp",
            AppleWebViewController.resolveDownloadFilename(
                suggestedFilename = "fetch",
                requestUrl = "podaura-referer://fetch?url=https%3A%2F%2Fcdn.example.com%2Fphoto.webp",
                responseUrl = "podaura-referer://fetch?url=https%3A%2F%2Fcdn.example.com%2Fphoto.webp",
                mimeType = "image/webp",
            ),
        )
        assertEquals(
            "image.gif",
            AppleWebViewController.resolveDownloadFilename(
                suggestedFilename = "Unknown",
                requestUrl = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7",
                responseUrl = null,
                mimeType = "image/gif",
            ),
        )
    }

    @Test
    fun newWindowContextMenuActionsOpenImagesAndUnwrapRefererUrls() {
        val controller = AppleWebViewController()
        val openedLinks = mutableListOf<String>()
        val clickedImages = mutableListOf<Pair<String, String>>()
        val clickedTimestamps = mutableListOf<Long>()
        val webView = WKWebView(
            frame = CGRectMake(0.0, 0.0, 320.0, 200.0),
            configuration = controller.configuration,
        )
        controller.attach(webView)
        try {
            controller.update(
                document = WebViewHtml(
                    css = "",
                    baseUrl = "",
                    imageLinkLabel = "",
                    imagePreviewLabel = "",
                    content = "",
                    script = "",
                ),
                lineHeightMultiplier = null,
                pageZoom = 1.0,
                onOpenLink = { url -> openedLinks += url },
                onImageClick = { url, alt -> clickedImages += url to alt },
                onTimestampClick = { seconds -> clickedTimestamps += seconds },
            )
            val uiDelegate = webView.UIDelegate!!
            val navDelegate = webView.navigationDelegate!!
            val features = WKWindowFeatures()

            // Context menu "Open Image in New Window" uses WKNavigationTypeOther and targetFrame == null.
            uiDelegate.webView(
                webView = webView,
                createWebViewWithConfiguration = controller.configuration,
                forNavigationAction = FakeNavigationAction(
                    urlString = "https://cdn.example.com/photo.jpg",
                    navType = WKNavigationTypeOther,
                ),
                windowFeatures = features,
            )
            uiDelegate.webView(
                webView = webView,
                createWebViewWithConfiguration = controller.configuration,
                forNavigationAction = FakeNavigationAction(
                    urlString = "podaura-referer://fetch?url=https%3A%2F%2Fcdn.example.com%2Fretried.png",
                    navType = WKNavigationTypeOther,
                ),
                windowFeatures = features,
            )
            val tinyGif =
                "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7"
            var policy: WKNavigationActionPolicy? = null
            navDelegate.webView(
                webView = webView,
                decidePolicyForNavigationAction = FakeNavigationAction(
                    urlString = tinyGif,
                    navType = WKNavigationTypeOther,
                ),
                decisionHandler = { policy = it },
            )
            assertEquals(WKNavigationActionPolicy.WKNavigationActionPolicyCancel, policy)

            // Non-http/non-image schemes remain blocked for non-link new-window actions.
            uiDelegate.webView(
                webView = webView,
                createWebViewWithConfiguration = controller.configuration,
                forNavigationAction = FakeNavigationAction(
                    urlString = "mailto:blocked@example.com",
                    navType = WKNavigationTypeOther,
                ),
                windowFeatures = features,
            )
            uiDelegate.webView(
                webView = webView,
                createWebViewWithConfiguration = controller.configuration,
                forNavigationAction = FakeNavigationAction(
                    urlString = "podaura://timestamp/99",
                    navType = WKNavigationTypeOther,
                ),
                windowFeatures = features,
            )

            assertEquals(
                listOf("https://cdn.example.com/photo.jpg", "https://cdn.example.com/retried.png"),
                openedLinks,
            )
            assertEquals(listOf(tinyGif to ""), clickedImages)
            assertTrue(clickedTimestamps.isEmpty())
        } finally {
            controller.release()
        }
    }
}

private class FakeNavigationAction(
    urlString: String,
    private val navType: WKNavigationType,
) : WKNavigationAction() {
    private val backingRequest = NSURLRequest.requestWithURL(NSURL.URLWithString(urlString)!!)

    override fun request(): NSURLRequest = backingRequest

    override fun navigationType(): WKNavigationType = navType

    override fun targetFrame(): WKFrameInfo? = null
}

private class FakeURLSchemeTask(
    urlString: String,
) : NSObject(), WKURLSchemeTaskProtocol {
    private val backingRequest = NSURLRequest.requestWithURL(NSURL.URLWithString(urlString)!!)
    var failedError: NSError? = null
    var finished: Boolean = false

    override fun request(): NSURLRequest = backingRequest

    override fun didReceiveResponse(response: NSURLResponse) = Unit

    override fun didReceiveData(data: NSData) = Unit

    override fun didFinish() {
        finished = true
    }

    override fun didFailWithError(error: NSError) {
        failedError = error
    }
}
