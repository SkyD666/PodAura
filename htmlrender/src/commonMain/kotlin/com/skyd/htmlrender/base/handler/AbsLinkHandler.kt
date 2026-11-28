package com.skyd.htmlrender.base.handler

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.skyd.htmlrender.base.css.model.CSSDeclaration
import com.skyd.htmlrender.base.model.TextStyler
import com.skyd.htmlrender.core.StyleConfig
import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.takeFrom

private val uriScheme = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

fun Element.webHref(): String? {
    val href = attr("href").trim()
    if (href.isEmpty()) return null
    val target = absUrl("href").ifBlank { href }.replace(" ", "%20")
    return runCatching {
        // Ksoup may return a relative reference unchanged when it contains a colon.
        val url = when {
            uriScheme.containsMatchIn(target) -> URLBuilder(target)
            baseUri().isBlank() -> return null
            target.startsWith("//") -> URLBuilder(baseUri().substringBefore(':') + ":" + target)
            else -> {
                val base = baseUri().substringBefore('#')
                URLBuilder(if (target.startsWith('#')) base else base.substringBefore('?')).takeFrom(
                    target
                )
            }
        }
        if (url.host.isBlank()) return null
        when (url.protocolOrNull) {
            URLProtocol.HTTP, URLProtocol.HTTPS -> url.buildString()
            else -> null
        }
    }.getOrNull()
}

abstract class AbsLinkHandler : TagHandler() {

    override fun addTagStylers(
        list: MutableList<TextStyler>,
        node: Node,
        cssDeclarations: List<CSSDeclaration>?,
        styleConfig: StyleConfig
    ) {
        val attribute = if (node.hasAttr("href")) "href" else "src"
        list.add(
            getUrlStyler(
                node.absUrl(attribute).ifBlank { node.attr(attribute) },
                cssDeclarations
            )
        )
    }


    abstract fun getUrlStyler(url: String, cssDeclarations: List<CSSDeclaration>?): TextStyler
}
