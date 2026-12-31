package com.skyd.podaura.ui.component.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.os.Build
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.skyd.podaura.ext.safeOpenUri
import kotlin.math.roundToInt


@Composable
actual fun PodAuraWebView(
    modifier: Modifier,
    content: String,
    baseUrl: String?,
    refererDomain: String?,
    styleMode: HtmlStyleMode,
    horizontalPadding: Float,
    readerFontSize: Float?,
    lineHeightMultiplier: Float?,
    containerColor: Color,
    onImageClick: ((imageUrl: String, alt: String) -> Unit)?,
    onTimestampClick: ((positionSeconds: Long) -> Unit)?,
) {
    val context = LocalContext.current
    val documentSpec = rememberWebViewDocument(
        content = content,
        baseUrl = baseUrl,
        styleMode = styleMode,
        horizontalPadding = horizontalPadding,
        readerFontSize = readerFontSize,
        hasImageClick = onImageClick != null,
    )
    val baseSize = documentSpec.baseSize
    val systemFontScale = LocalConfiguration.current.fontScale
    val textZoom = readerFontSize?.let { (100f * systemFontScale * it / baseSize).roundToInt() }

    val uriHandler = LocalUriHandler.current

    val holderKey = "PodAuraWebView:$currentCompositeKeyHashCode"
    val viewModelStoreOwner = LocalViewModelStoreOwner.current
    // Navigation3 gives every back-stack entry its own ViewModelStoreOwner. Retain the WebView
    // only in that scope; a root Activity owner would otherwise retain short-lived WebViews until
    // the Activity is destroyed.
    val retainInBackStack = viewModelStoreOwner != null && viewModelStoreOwner !is ComponentActivity
    val holder = if (retainInBackStack) {
        viewModel<PodAuraWebViewHolder>(
            viewModelStoreOwner = viewModelStoreOwner,
            key = holderKey,
        ) {
            PodAuraWebViewHolder(context)
        }
    } else {
        remember(holderKey) { PodAuraWebViewHolder(context) }
    }
    val webViewClient = remember(holder, refererDomain, uriHandler, onTimestampClick) {
        WebViewClient(
            refererDomain = refererDomain,
            onOpenLink = { url -> uriHandler.safeOpenUri(url) },
            onTimestampClick = onTimestampClick,
            onPageLoaded = holder::applyLineHeight,
        )
    }
    val javaScriptInterface = remember(onImageClick) {
        JavaScriptInterface(onImageClick = onImageClick)
    }
    val document = documentSpec.document
    AndroidView(
        modifier = modifier,
        factory = {
            holder.attach(context)
            holder.webView
        },
        update = {
            with(it) {
                holder.attach(context)
                this.webViewClient = webViewClient
                removeJavascriptInterface(JavaScriptInterface.NAME)
                addJavascriptInterface(javaScriptInterface, JavaScriptInterface.NAME)
                settings.defaultFontSize = baseSize.toInt()
                if (textZoom != null) settings.textZoom = textZoom
                holder.updateDocument(document, lineHeightMultiplier)
            }
        },
        onRelease = {
            if (retainInBackStack) holder.detach(refererDomain) else holder.release()
        },
    )
}

private class PodAuraWebViewHolder(context: Context) : ViewModel() {
    private val applicationContext = context.applicationContext
    private val contextWrapper = MutableContextWrapper(context)
    private var released = false

    val webView = androidWebView(
        context = contextWrapper,
        webViewClient = WebViewClient(refererDomain = null, onOpenLink = {}),
    )
    private var loadedDocument: WebViewHtml? = null
    private var readerLineHeight: Float? = null

    fun updateDocument(document: WebViewHtml, lineHeightMultiplier: Float?) {
        val previousHeight = readerLineHeight
        readerLineHeight = lineHeightMultiplier
        if (loadedDocument != document) {
            loadedDocument = document
            // Keep the document on an opaque origin. Its escaped <base> resolves relative URLs.
            webView.loadDataWithBaseURL(
                null,
                document.render(lineHeightMultiplier),
                "text/HTML",
                "UTF-8",
                null
            )
        } else if (previousHeight != lineHeightMultiplier) {
            applyLineHeight(webView)
        }
    }

    fun applyLineHeight(view: WebView) {
        view.evaluateJavascript(
            "if (window.podauraSetReaderLineHeight) window.podauraSetReaderLineHeight($readerLineHeight);",
            null,
        )
    }

    fun attach(context: Context) {
        if (released) return
        contextWrapper.baseContext = context
    }

    fun detach(refererDomain: String?) {
        if (released) return
        // Keep handling resource requests while this WebView is retained in the back stack.
        // The link navigation callback belongs to the detached UI.
        webView.webViewClient = WebViewClient(
            refererDomain = refererDomain,
            onOpenLink = {},
            onPageLoaded = ::applyLineHeight,
        )
        webView.removeJavascriptInterface(JavaScriptInterface.NAME)
        contextWrapper.baseContext = applicationContext
    }

    fun release() {
        if (released) return
        detach(refererDomain = null)
        released = true
        webView.stopLoading()
        webView.destroy()
    }

    override fun onCleared() = release()
}

fun androidWebView(
    context: Context,
    webViewClient: WebViewClient,
    onImageClick: ((imageUrl: String, altText: String) -> Unit)? = null,
) = WebView(context).apply {
    this.webViewClient = webViewClient
    scrollBarSize = 0
    isHorizontalScrollBarEnabled = false
    isVerticalScrollBarEnabled = true
    setBackgroundColor(Color.Transparent.toArgb())
    with(settings) {
        domStorageEnabled = true
        @SuppressLint("SetJavaScriptEnabled")
        javaScriptEnabled = true
        addJavascriptInterface(
            JavaScriptInterface(onImageClick = onImageClick),
            JavaScriptInterface.NAME,
        )
        setSupportZoom(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isAlgorithmicDarkeningAllowed = true
        }
    }
}
