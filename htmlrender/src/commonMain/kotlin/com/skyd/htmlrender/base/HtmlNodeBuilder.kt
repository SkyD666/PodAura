package com.skyd.htmlrender.base

import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import co.touchlab.kermit.Logger
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode
import com.skyd.htmlrender.base.css.CSSHandler
import com.skyd.htmlrender.base.css.model.CSSDeclaration
import com.skyd.htmlrender.base.css.model.CSSDeclarationWithPriority
import com.skyd.htmlrender.base.css.model.CSSRuleSet
import com.skyd.htmlrender.base.css.model.StyleOrigin
import com.skyd.htmlrender.base.css.parseCssDeclarations
import com.skyd.htmlrender.base.css.parseCssRuleBlock
import com.skyd.htmlrender.base.handler.AbsImageHandler
import com.skyd.htmlrender.base.handler.TagHandler
import com.skyd.htmlrender.base.model.HtmlNode
import com.skyd.htmlrender.base.model.StringNode
import com.skyd.htmlrender.base.model.StyleNode
import com.skyd.htmlrender.base.model.TextStyler
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.core.styler.ISpanStyleStyler
import com.skyd.htmlrender.core.styler.ParagraphStyleStyler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val TAG = "HtmlAnnotationBuilder"

suspend fun toHtmlNode(
    doc: Document,
    tagHandles: Map<String, TagHandler>,
    cssHandles: Map<String, CSSHandler>,
    getExternalCSS: (suspend (link: String) -> String)?,
    styleConfig: StyleConfig,
): HtmlNode = withContext(Dispatchers.Default) {
    val body = doc.body()
    ensureActive()
    val externalCssJob = async {
        getExternalCSS?.let { get ->
            buildExternalCSSBlock(get, doc)
        }
    }
    val internalCSS = buildInternalCSSBlock(doc)
    val externalCss = externalCssJob.await()
    val cssMap = if (internalCSS != null || externalCss != null) {
        val map = mutableMapOf<Element, MutableList<CSSRuleSet>>()
        fun List<CSSRuleSet>.putToCssMap() {
            forEach { rule ->
                runCatching {
                    body.select(rule.selector).forEach { e ->
                        map.getOrPut(e) { mutableListOf() }.add(rule)
                    }
                }.onFailure {
                    Logger.e(
                        throwable = it,
                        tag = TAG
                    ) { "unsupported css selector: ${rule.selector}" }
                }
            }
        }
        internalCSS?.putToCssMap()
        externalCss?.putToCssMap()
        ensureActive()
        map
    } else {
        null
    }

    val textFlow = TextFlowState()

    val multiplier = styleConfig.lineHeightMultiplier
    val baseFontSize = styleConfig.textStyle.fontSize
    fun handleNode(
        node: Node,
        inheritedFontSize: TextUnit,
        recordTextSize: (TextUnit) -> Unit,
    ): HtmlNode? {
        ensureActive()
        if (node is TextNode) {
            return textFlow.normalize(node.text())?.let { text ->
                if (multiplier != null) recordTextSize(inheritedFontSize)
                StringNode(text)
            }
        }

        val name = node.nodeName()
        val handler = tagHandles[name]
        val isTextBoundary = node is Element && (!node.tag().isInline() || node.nameIs("br"))
        if (isTextBoundary) {
            textFlow.reset()
        }
        if (handler == null && name != "body" && name != "#comment") {
            Logger.w(tag = TAG) { "unsupported node:${node.nodeName()}" }
        }
        val cssDeclarations = buildFinalCSS(cssMap, node)

        val stylers = ArrayList<TextStyler>().apply {
            handler?.run {
                addTagStylers(this@apply, node, cssDeclarations, styleConfig)
            }
            cssDeclarations?.let { declarations ->
                declarations.forEach { css ->
                    if (multiplier != null && css.property == "line-height") return@forEach
                    cssHandles[css.property]?.run {
                        addStyle(this@apply, css.value)
                    }
                }
            }
        }

        // Compose applies line height to a whole paragraph, including its inline text runs.
        val isReadingBlock = multiplier != null && node is Element && node.tag().isBlock()
        var fontSize = inheritedFontSize
        if (multiplier != null) {
            for (styler in stylers.filterIsInstance<ISpanStyleStyler>()) {
                val size = styler.getSpanStyler().fontSize
                if (size.isSp) fontSize = size
                else if (size.isEm && fontSize.isSp) fontSize *= size.value
            }
        }
        var largestTextSize = 0f
        val recordChildTextSize: (TextUnit) -> Unit = if (isReadingBlock) {
            { size -> largestTextSize = maxOf(largestTextSize, size.value) }
        } else {
            recordTextSize
        }

        val children = ArrayList<HtmlNode>().apply {
            var runStart = 0
            fun finishTextRun(wholeBlock: Boolean = false) {
                if (multiplier != null && largestTextSize > 0f && largestTextSize != baseFontSize.value) {
                    val lineHeight = (largestTextSize * multiplier).sp
                    val lineStyle = ParagraphStyleStyler { ParagraphStyle(lineHeight = lineHeight) }
                    if (wholeBlock) {
                        stylers.add(lineStyle)
                    } else {
                        val run = subList(runStart, size)
                        val group =
                            StyleNode(stylers = mutableListOf(lineStyle), children = ArrayList(run))
                        run.clear()
                        add(group)
                    }
                }
                largestTextSize = 0f
            }

            handler?.handleChildrenNode.let { handle ->
                if (handle != null) {
                    handle(node, cssDeclarations)
                } else {
                    for (childNode in node.childNodes()) {
                        val nestedBlock =
                            isReadingBlock && childNode is Element && childNode.tag().isBlock()
                        if (nestedBlock) finishTextRun()
                        val childHandler = tagHandles[childNode.nodeName()]
                        val isImage = childNode is Element && childHandler is AbsImageHandler
                        if (isImage) textFlow.consumeWhitespace()?.let { add(StringNode(it)) }
                        handleNode(
                            node = childNode,
                            inheritedFontSize = fontSize,
                            recordTextSize = recordChildTextSize,
                        )?.also(::add)
                        if (isImage) textFlow.markContent()
                        if (nestedBlock) runStart = size
                    }
                }
            }
            if (isReadingBlock) finishTextRun(wholeBlock = runStart == 0)
        }
        return StyleNode(stylers.ifEmpty { null }, children).also {
            if (isTextBoundary) {
                textFlow.reset()
            }
        }
    }

    requireNotNull(handleNode(node = body, inheritedFontSize = baseFontSize, recordTextSize = {}))
}

private class TextFlowState {
    private var hasContent = false
    private var whitespacePending = false

    fun normalize(text: String): String? {
        val content = text.trim(' ')
        if (content.isEmpty()) {
            if (hasContent && text.isNotEmpty()) {
                whitespacePending = true
            }
            return null
        }

        val needsLeadingSpace = hasContent && (whitespacePending || text.startsWith(' '))
        hasContent = true
        whitespacePending = text.endsWith(' ')
        return if (needsLeadingSpace) " $content" else content
    }

    fun consumeWhitespace(): String? {
        if (!hasContent || !whitespacePending) return null
        whitespacePending = false
        return " "
    }

    fun markContent() {
        hasContent = true
    }

    fun reset() {
        hasContent = false
        whitespacePending = false
    }
}

private suspend fun buildExternalCSSBlock(
    getExternalCSS: (suspend (link: String) -> String),
    doc: Document
): List<CSSRuleSet> = withContext(Dispatchers.Default) {
    doc.select("link[rel=stylesheet]").map { e ->
        async(Dispatchers.IO) {
            getExternalCSS(e.attr("href"))
        }
    }.awaitAll().joinToString("\n").let { css ->
        parseCssRuleBlock(StyleOrigin.EXTERNAL, css)
    }
}

private fun buildInternalCSSBlock(doc: Document): List<CSSRuleSet>? =
    parseCssRuleBlock(StyleOrigin.INTERNAL, doc.select("style").joinToString("\n") {
        it.html()
    }).ifEmpty { null }

private fun buildFinalCSS(
    cssMap: Map<Element, MutableList<CSSRuleSet>>?,
    node: Node
): List<CSSDeclaration>? {
    val noInlineCSS = cssMap?.get(node)
    val inlineCSS = node.attr("style").ifBlank { null }?.let(::parseCssDeclarations)

    if (inlineCSS == null && noInlineCSS == null) {
        return null
    } else if (inlineCSS != null && noInlineCSS == null) {
        return inlineCSS
    }

    val finalCssMap = mutableMapOf<String, CSSDeclarationWithPriority>()

    fun CSSDeclarationWithPriority.compareAndPutMap() {
        val mapValue = finalCssMap[property]
        if (mapValue == null || this >= mapValue) {
            finalCssMap[property] = this
        }
    }

    inlineCSS?.forEach { declaration ->
        CSSDeclarationWithPriority(declaration, StyleOrigin.INLINE).compareAndPutMap()
    }
    noInlineCSS?.mapIndexed { index, ruleSet ->
        ruleSet.declarations.forEach { declaration ->
            CSSDeclarationWithPriority(
                declaration,
                ruleSet.origin,
                ruleSet.selector,
                index
            ).compareAndPutMap()
        }
    }
    return finalCssMap.values.toList()
}
