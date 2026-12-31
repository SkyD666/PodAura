package com.skyd.podaura.ui.component.webview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import kotlinx.cinterop.ObjCSignatureOverride
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLComponents
import platform.Foundation.NSURLQueryItem
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionDataTask
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setValue
import platform.WebKit.WKDownload
import platform.WebKit.WKDownloadDelegateProtocol
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationTypeLinkActivated
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUIDelegateProtocol
import platform.WebKit.WKURLSchemeHandlerProtocol
import platform.WebKit.WKURLSchemeTaskProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWindowFeatures
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.math.ceil

internal class AppleWebViewController {
    private val log = Logger.withTag("AppleWebView")

    private var webView: WKWebView? = null
    private var released = false
    private var loadedDocument: WebViewHtml? = null
    private var readerLineHeight: Float? = null
    private var currentPageZoom: Double = 1.0
    private var lastCssHeight: Double = 1.0
    private var refererDomain: String? = null
    private var syncedRefererRetryEnabled: Boolean? = null
    private val activeDownloads = mutableSetOf<WKDownload>()
    private var onChooseDownloadDestination:
        ((suggestedFilename: String, onDecision: (NSURL?) -> Unit) -> Unit)? = null

    private var onOpenLink: (String) -> Unit = {}
    private var onImageClick: ((imageUrl: String, alt: String) -> Unit)? = null
    private var onTimestampClick: ((positionSeconds: Long) -> Unit)? = null

    var contentHeightDp: Dp by mutableStateOf(1.dp)
        private set

    private val messageHandler = AppleScriptMessageHandler(
        onImageClick = { url, alt ->
            onImageClick?.invoke(unwrapRefererProxyUrl(url), alt)
        },
        onHeightReported = { cssHeight ->
            if (!released && cssHeight.isFinite() && cssHeight > 0.0) {
                lastCssHeight = cssHeight
                updateContentHeight()
            }
        },
    )

    private val schemeHandler = AppleRefererSchemeHandler(log)

    private val webViewDelegate = AppleWebViewDelegate(
        onTimestampClick = { seconds -> onTimestampClick?.invoke(seconds) },
        onOpenLink = { url -> onOpenLink(url) },
        onImageClick = { url, alt -> onImageClick?.invoke(url, alt) },
        canDownload = { !released && onChooseDownloadDestination != null },
        onDownloadCreated = ::attachDownload,
        onDecideDownloadDestination = ::decideDownloadDestination,
        onDownloadEnded = { download, error ->
            activeDownloads.remove(download)
            if (error != null) {
                log.e("WebView download failed: ${error.localizedDescription}")
            }
        },
        onPageFinished = { view ->
            if (!released) {
                val retryEnabled = !refererDomain.isNullOrBlank()
                syncedRefererRetryEnabled = retryEnabled
                syncRefererRetryFlag(view = view, enabled = retryEnabled)
                applyLineHeight(view)
                requestHeightReport(view)
            }
        },
    )

    val configuration: WKWebViewConfiguration = WKWebViewConfiguration().apply {
        preferences.javaScriptCanOpenWindowsAutomatically = false
        userContentController = WKUserContentController().apply {
            addScriptMessageHandler(
                scriptMessageHandler = messageHandler,
                name = IMAGE_CLICK_HANDLER,
            )
            addScriptMessageHandler(
                scriptMessageHandler = messageHandler,
                name = HEIGHT_HANDLER,
            )
            addUserScript(
                WKUserScript(
                    source = DOCUMENT_START_SCRIPT,
                    injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                    forMainFrameOnly = true,
                )
            )
            addUserScript(
                WKUserScript(
                    source = DOCUMENT_END_SCRIPT,
                    injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentEnd,
                    forMainFrameOnly = true,
                )
            )
        }
        setURLSchemeHandler(
            urlSchemeHandler = schemeHandler,
            forURLScheme = REFERER_SCHEME,
        )
    }

    fun attach(
        view: WKWebView,
        onChooseDownloadDestination:
            ((suggestedFilename: String, onDecision: (NSURL?) -> Unit) -> Unit)? = null,
    ) {
        if (released) return
        webView = view
        this.onChooseDownloadDestination = onChooseDownloadDestination
        view.navigationDelegate = webViewDelegate
        view.UIDelegate = webViewDelegate
        view.pageZoom = currentPageZoom
    }

    fun downloadUrl(urlString: String) {
        val view = webView ?: return
        if (released || onChooseDownloadDestination == null) return
        val unwrapped = unwrapRefererProxyUrl(urlString)
        val targetUrl = NSURL.URLWithString(unwrapped) ?: return
        val scheme = targetUrl.scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "data") return
        val request = NSMutableURLRequest(uRL = targetUrl).apply {
            val referer = refererDomain?.takeIf { it.isNotBlank() }
            if (referer != null && (scheme == "http" || scheme == "https")) {
                setValue(value = referer, forHTTPHeaderField = "Referer")
            }
        }
        view.startDownloadUsingRequest(request) { download ->
            if (download != null) {
                attachDownload(download)
            }
        }
    }

    private fun attachDownload(download: WKDownload) {
        if (released || onChooseDownloadDestination == null) {
            download.cancel(null)
            return
        }
        activeDownloads += download
        download.delegate = webViewDelegate
    }

    private fun decideDownloadDestination(
        download: WKDownload,
        response: NSURLResponse,
        suggestedFilename: String,
        completionHandler: (NSURL?) -> Unit,
    ) {
        val picker = onChooseDownloadDestination
        if (released || picker == null) {
            activeDownloads.remove(download)
            completionHandler(null)
            return
        }
        val filename = resolveDownloadFilename(
            suggestedFilename = suggestedFilename,
            requestUrl = download.originalRequest?.URL?.absoluteString,
            responseUrl = response.URL?.absoluteString,
            mimeType = response.MIMEType,
        )
        picker(filename) { destination ->
            if (released || destination == null) {
                activeDownloads.remove(download)
                completionHandler(null)
            } else {
                completionHandler(destination)
            }
        }
    }

    fun update(
        document: WebViewHtml,
        lineHeightMultiplier: Float?,
        pageZoom: Double,
        refererDomain: String? = this.refererDomain,
        onOpenLink: (String) -> Unit = this.onOpenLink,
        onImageClick: ((imageUrl: String, alt: String) -> Unit)? = this.onImageClick,
        onTimestampClick: ((positionSeconds: Long) -> Unit)? = this.onTimestampClick,
    ) {
        val view = webView ?: return
        if (released) return
        this.refererDomain = refererDomain
        schemeHandler.refererDomain = refererDomain
        this.onOpenLink = onOpenLink
        this.onImageClick = onImageClick
        this.onTimestampClick = onTimestampClick

        val previousLineHeight = readerLineHeight
        val previousZoom = currentPageZoom
        readerLineHeight = lineHeightMultiplier
        currentPageZoom = pageZoom
        if (previousZoom != pageZoom) {
            view.pageZoom = pageZoom
            updateContentHeight()
        }
        val retryEnabled = !refererDomain.isNullOrBlank()
        if (loadedDocument != document) {
            loadedDocument = document
            syncedRefererRetryEnabled = retryEnabled
            val html = injectRefererRetryFlag(
                html = document.render(lineHeightMultiplier),
                enabled = retryEnabled,
            )
            // Keep the document on an opaque origin. Its escaped <base> resolves relative URLs.
            view.loadHTMLString(
                string = html,
                baseURL = null,
            )
        } else {
            if (syncedRefererRetryEnabled != retryEnabled) {
                syncedRefererRetryEnabled = retryEnabled
                syncRefererRetryFlag(view = view, enabled = retryEnabled)
            }
            if (previousLineHeight != lineHeightMultiplier) {
                applyLineHeight(view)
                requestHeightReport(view)
            } else if (previousZoom != pageZoom) {
                requestHeightReport(view)
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        val view = webView
        webView = null
        refererDomain = null
        syncedRefererRetryEnabled = null
        schemeHandler.refererDomain = null
        onOpenLink = {}
        onImageClick = null
        onTimestampClick = null
        onChooseDownloadDestination = null
        val pendingDownloads = activeDownloads.toList()
        activeDownloads.clear()
        pendingDownloads.forEach {
            it.delegate = null
            it.cancel(null)
        }
        schemeHandler.cancelAll()
        val viewController = view?.configuration?.userContentController
        if (view != null) {
            view.stopLoading()
            view.navigationDelegate = null
            view.UIDelegate = null
        }
        setOfNotNull(
            configuration.userContentController,
            viewController,
        ).forEach(::clearUserContentController)
    }

    private fun clearUserContentController(controller: WKUserContentController) {
        controller.removeScriptMessageHandlerForName(IMAGE_CLICK_HANDLER)
        controller.removeScriptMessageHandlerForName(HEIGHT_HANDLER)
        controller.removeAllUserScripts()
    }

    private fun updateContentHeight() {
        val scaledHeight = ceil(lastCssHeight * currentPageZoom).coerceAtLeast(1.0)
        val newHeight = scaledHeight.dp
        if (contentHeightDp != newHeight) {
            contentHeightDp = newHeight
        }
    }

    private fun applyLineHeight(view: WKWebView) {
        view.evaluateJavaScript(
            javaScriptString = "if (window.podauraSetReaderLineHeight) window.podauraSetReaderLineHeight($readerLineHeight);",
            completionHandler = null,
        )
    }

    private fun syncRefererRetryFlag(view: WKWebView, enabled: Boolean) {
        view.evaluateJavaScript(
            javaScriptString = "window.podauraRefererRetryEnabled = $enabled;",
            completionHandler = null,
        )
    }

    private fun requestHeightReport(view: WKWebView) {
        view.evaluateJavaScript(
            javaScriptString = "if (window.podauraReportHeight) window.podauraReportHeight();",
            completionHandler = null,
        )
    }

    companion object {
        internal const val IMAGE_CLICK_HANDLER = "podauraImageClick"
        internal const val HEIGHT_HANDLER = "podauraHeight"
        internal const val REFERER_SCHEME = "podaura-referer"

        internal fun unwrapRefererProxyUrl(url: String): String {
            if (!url.startsWith("$REFERER_SCHEME://")) return url
            val components = NSURLComponents.componentsWithString(url) ?: return url
            val items = components.queryItems?.filterIsInstance<NSURLQueryItem>().orEmpty()
            return items.firstOrNull { it.name == "url" }?.value ?: url
        }

        internal fun injectRefererRetryFlag(html: String, enabled: Boolean): String {
            val scriptTag = "<script>window.podauraRefererRetryEnabled = $enabled;</script>"
            return if ("<head>" in html) {
                html.replaceFirst("<head>", "<head>\n    $scriptTag")
            } else {
                scriptTag + html
            }
        }

        internal fun sanitizeRefererResponse(
            response: NSURLResponse,
            dataLength: ULong,
        ): NSURLResponse {
            val httpResponse = response as? NSHTTPURLResponse ?: return response
            val url = httpResponse.URL ?: return response
            val filteredHeaders = buildMap<Any?, Any?> {
                httpResponse.allHeaderFields.forEach { (key, value) ->
                    val headerName = key as? String
                    if (
                        headerName == null ||
                        (
                                !headerName.equals("Content-Encoding", ignoreCase = true) &&
                                        !headerName.equals("Content-Length", ignoreCase = true) &&
                                        !headerName.equals("Transfer-Encoding", ignoreCase = true)
                                )
                    ) {
                        put(key, value)
                    }
                }
                put("Content-Length", dataLength.toString())
            }
            return NSHTTPURLResponse(
                uRL = url,
                statusCode = httpResponse.statusCode,
                HTTPVersion = "HTTP/1.1",
                headerFields = filteredHeaders,
            )
        }

        internal fun resolveDownloadFilename(
            suggestedFilename: String,
            requestUrl: String?,
            responseUrl: String?,
            mimeType: String?,
        ): String {
            val cleaned = suggestedFilename.trim()
            val isRefererProxy = requestUrl?.startsWith("$REFERER_SCHEME://") == true ||
                responseUrl?.startsWith("$REFERER_SCHEME://") == true
            if (
                cleaned.isNotEmpty() &&
                !cleaned.equals("Unknown", ignoreCase = true) &&
                !(isRefererProxy && cleaned == "fetch")
            ) {
                return cleaned
            }
            val candidateUrl = requestUrl?.let(::unwrapRefererProxyUrl)
                ?: responseUrl?.let(::unwrapRefererProxyUrl)
            val fromPath = candidateUrl
                ?.takeIf {
                    it.startsWith("http://", ignoreCase = true) ||
                        it.startsWith("https://", ignoreCase = true)
                }
                ?.let(NSURL::URLWithString)
                ?.lastPathComponent
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != "/" }
            if (fromPath != null) return fromPath
            val ext = extensionForMimeType(mimeType)
            return if (ext != null) "image.$ext" else "image"
        }

        private fun extensionForMimeType(mimeType: String?): String? = when (
            mimeType?.substringBefore(';')?.trim()?.lowercase()
        ) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            "image/avif" -> "avif"
            "image/heic" -> "heic"
            "image/bmp" -> "bmp"
            else -> null
        }

        private const val DOCUMENT_START_SCRIPT = """
(function() {
    try {
        Object.defineProperty(window, "open", {
            value: function() { return null; },
            writable: false,
            configurable: false
        });
    } catch (e) {}
    document.addEventListener("contextmenu", function(event) {
        var img = event.target && event.target.tagName === "IMG" ? event.target : null;
        window.__podauraContextImage = img ? (img.currentSrc || img.src || "") : "";
    }, true);
    window.$WEB_VIEW_IMAGE_CLICK_INTERFACE = {
        onImageClick: function(url, alt) {
            var handler = window.webkit &&
                window.webkit.messageHandlers &&
                window.webkit.messageHandlers.$IMAGE_CLICK_HANDLER;
            if (handler) {
                handler.postMessage({ url: url || "", alt: alt || "" });
            }
        }
    };
    document.addEventListener("error", function(event) {
        if (!window.podauraRefererRetryEnabled) return;
        var img = event.target;
        if (!img || img.tagName !== "IMG" || img.dataset.podauraRefererRetried) return;
        var src = img.currentSrc || img.src;
        if (!src || (src.indexOf("http://") !== 0 && src.indexOf("https://") !== 0)) return;
        img.dataset.podauraRefererRetried = "1";
        img.removeAttribute("srcset");
        var parent = img.parentElement;
        if (parent && parent.tagName === "PICTURE") {
            var sources = parent.querySelectorAll("source[srcset]");
            for (var i = 0; i < sources.length; i++) {
                sources[i].removeAttribute("srcset");
            }
        }
        img.src = "$REFERER_SCHEME://fetch?url=" + encodeURIComponent(src);
    }, true);
})();
"""

        private const val DOCUMENT_END_SCRIPT = """
(function() {
    var style = document.createElement("style");
    style.textContent = "html, body { overflow-y: hidden !important; background: transparent !important; } body > main { display: flow-root !important; }";
    if (document.head) document.head.appendChild(style);

    var lastHeight = -1;
    var heightPending = false;
    function measureAndReport() {
        heightPending = false;
        var main = document.querySelector("body > main");
        var height = 0;
        if (main) {
            var rect = main.getBoundingClientRect();
            height = Math.ceil(Math.max(rect.height + Math.max(0, rect.top), main.scrollHeight));
        } else if (document.body) {
            height = Math.ceil(document.body.scrollHeight);
        }
        if (height < 1) height = 1;
        if (height === lastHeight) return;
        lastHeight = height;
        var handler = window.webkit &&
            window.webkit.messageHandlers &&
            window.webkit.messageHandlers.$HEIGHT_HANDLER;
        if (handler) {
            handler.postMessage(height);
        }
    }
    function scheduleHeight() {
        if (heightPending) return;
        heightPending = true;
        window.requestAnimationFrame(measureAndReport);
    }
    window.podauraReportHeight = function() {
        lastHeight = -1;
        measureAndReport();
    };

    var main = document.querySelector("body > main");
    var article = document.querySelector("body > main > article");
    if (window.ResizeObserver) {
        var ro = new ResizeObserver(scheduleHeight);
        if (main) ro.observe(main);
        if (article) ro.observe(article);
    }
    if (article) {
        new MutationObserver(scheduleHeight).observe(article, {
            childList: true, subtree: true, attributes: true, characterData: true
        });
        article.addEventListener("load", scheduleHeight, true);
    }
    window.addEventListener("load", scheduleHeight);
    window.addEventListener("resize", scheduleHeight);
    measureAndReport();
})();
"""
    }
}

private class AppleScriptMessageHandler(
    private val onImageClick: (url: String, alt: String) -> Unit,
    private val onHeightReported: (cssHeight: Double) -> Unit,
) : NSObject(), WKScriptMessageHandlerProtocol {
    override fun userContentController(
        userContentController: WKUserContentController,
        didReceiveScriptMessage: WKScriptMessage,
    ) {
        when (didReceiveScriptMessage.name) {
            AppleWebViewController.IMAGE_CLICK_HANDLER -> {
                val body = didReceiveScriptMessage.body as? Map<*, *> ?: return
                val url = body["url"] as? String ?: return
                val alt = body["alt"] as? String ?: ""
                if (url.isNotEmpty()) {
                    onImageClick(url, alt)
                }
            }

            AppleWebViewController.HEIGHT_HANDLER -> {
                val height = when (val body = didReceiveScriptMessage.body) {
                    is NSNumber -> body.doubleValue
                    is Number -> body.toDouble()
                    else -> return
                }
                onHeightReported(height)
            }
        }
    }
}

private class AppleWebViewDelegate(
    private val onTimestampClick: (Long) -> Unit,
    private val onOpenLink: (String) -> Unit,
    private val onImageClick: (imageUrl: String, alt: String) -> Unit,
    private val canDownload: () -> Boolean,
    private val onDownloadCreated: (WKDownload) -> Unit,
    private val onDecideDownloadDestination: (
        download: WKDownload,
        response: NSURLResponse,
        suggestedFilename: String,
        completionHandler: (NSURL?) -> Unit,
    ) -> Unit,
    private val onDownloadEnded: (WKDownload, NSError?) -> Unit,
    private val onPageFinished: (WKWebView) -> Unit,
) : NSObject(), WKNavigationDelegateProtocol, WKUIDelegateProtocol, WKDownloadDelegateProtocol {

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        if (decidePolicyForNavigationAction.shouldPerformDownload) {
            decisionHandler(
                if (canDownload()) {
                    WKNavigationActionPolicy.WKNavigationActionPolicyDownload
                } else {
                    WKNavigationActionPolicy.WKNavigationActionPolicyCancel
                }
            )
            return
        }
        val url = decidePolicyForNavigationAction.request.URL?.absoluteString.orEmpty()
        if (decidePolicyForNavigationAction.navigationType == WKNavigationTypeLinkActivated) {
            handleLink(url)
            decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
            return
        }
        val targetFrame = decidePolicyForNavigationAction.targetFrame
        if (targetFrame == null) {
            handleNewWindowUrl(url)
            decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
            return
        }
        val allowed = if (targetFrame.isMainFrame()) {
            url.equals("about:blank", ignoreCase = true)
        } else {
            url.equals("about:blank", ignoreCase = true) ||
                url.equals("about:srcdoc", ignoreCase = true) ||
                isHttpUrl(url)
        }
        decisionHandler(
            if (allowed) {
                WKNavigationActionPolicy.WKNavigationActionPolicyAllow
            } else {
                WKNavigationActionPolicy.WKNavigationActionPolicyCancel
            }
        )
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        navigationAction: WKNavigationAction,
        didBecomeDownload: WKDownload,
    ) {
        onDownloadCreated(didBecomeDownload)
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        navigationResponse: WKNavigationResponse,
        didBecomeDownload: WKDownload,
    ) {
        onDownloadCreated(didBecomeDownload)
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        onPageFinished(webView)
    }

    override fun webView(
        webView: WKWebView,
        createWebViewWithConfiguration: WKWebViewConfiguration,
        forNavigationAction: WKNavigationAction,
        windowFeatures: WKWindowFeatures,
    ): WKWebView? {
        val url = forNavigationAction.request.URL?.absoluteString.orEmpty()
        if (forNavigationAction.navigationType == WKNavigationTypeLinkActivated) {
            handleLink(url)
        } else {
            handleNewWindowUrl(url)
        }
        return null
    }

    override fun download(
        download: WKDownload,
        decideDestinationUsingResponse: NSURLResponse,
        suggestedFilename: String,
        completionHandler: (NSURL?) -> Unit,
    ) {
        onDecideDownloadDestination(
            download,
            decideDestinationUsingResponse,
            suggestedFilename,
            completionHandler,
        )
    }

    override fun downloadDidFinish(download: WKDownload) {
        onDownloadEnded(download, null)
    }

    override fun download(
        download: WKDownload,
        didFailWithError: NSError,
        resumeData: NSData?,
    ) {
        onDownloadEnded(download, didFailWithError)
    }

    private fun handleLink(url: String) {
        val seconds = timestampSecondsFromUri(url)
        if (seconds != null) {
            onTimestampClick(seconds)
        } else if (url.isNotEmpty()) {
            onOpenLink(url)
        }
    }

    private fun handleNewWindowUrl(url: String) {
        val unwrapped = AppleWebViewController.unwrapRefererProxyUrl(url)
        if (isHttpUrl(unwrapped)) {
            onOpenLink(unwrapped)
        } else if (url.startsWith("data:image/", ignoreCase = true)) {
            onImageClick(url, "")
        }
    }

    private fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
}

private class AppleRefererSchemeHandler(
    private val log: Logger,
) : NSObject(), WKURLSchemeHandlerProtocol {
    var refererDomain: String? = null
    private val activeTasks = mutableMapOf<WKURLSchemeTaskProtocol, NSURLSessionDataTask>()

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        startURLSchemeTask: WKURLSchemeTaskProtocol,
    ) {
        val referer = refererDomain?.takeIf { it.isNotBlank() }
        val requestUrl = startURLSchemeTask.request.URL?.absoluteString.orEmpty()
        val targetString = AppleWebViewController.unwrapRefererProxyUrl(requestUrl)
        val targetUrl = NSURL.URLWithString(targetString)
        val scheme = targetUrl?.scheme?.lowercase()
        if (referer == null || targetUrl == null || (scheme != "http" && scheme != "https")) {
            startURLSchemeTask.didFailWithError(
                NSError.errorWithDomain(
                    domain = "com.skyd.podaura.webview",
                    code = -1,
                    userInfo = null,
                )
            )
            return
        }
        val request = NSMutableURLRequest(uRL = targetUrl).apply {
            setValue(value = referer, forHTTPHeaderField = "Referer")
            setValue(value = "identity", forHTTPHeaderField = "Accept-Encoding")
        }
        val dataTask =
            NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
                dispatch_async(dispatch_get_main_queue()) {
                    if (activeTasks.remove(startURLSchemeTask) == null) return@dispatch_async
                    when {
                        error != null -> {
                            log.e("Referer scheme load failed: ${error.localizedDescription}")
                            startURLSchemeTask.didFailWithError(error)
                        }

                        response != null -> {
                            val sanitized = AppleWebViewController.sanitizeRefererResponse(
                                response = response,
                                dataLength = data?.length ?: 0uL,
                            )
                            startURLSchemeTask.didReceiveResponse(sanitized)
                            if (data != null) {
                                startURLSchemeTask.didReceiveData(data)
                            }
                            startURLSchemeTask.didFinish()
                        }

                        else -> {
                            startURLSchemeTask.didFailWithError(
                                NSError.errorWithDomain(
                                    domain = "com.skyd.podaura.webview",
                                    code = -2,
                                    userInfo = null,
                                )
                            )
                        }
                    }
                }
            }
        activeTasks[startURLSchemeTask] = dataTask
        dataTask.resume()
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        stopURLSchemeTask: WKURLSchemeTaskProtocol,
    ) {
        activeTasks.remove(stopURLSchemeTask)?.cancel()
    }

    fun cancelAll() {
        val pending = activeTasks.values.toList()
        activeTasks.clear()
        pending.forEach { it.cancel() }
    }
}
