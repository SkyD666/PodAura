package com.skyd.htmlrender.core.processor

import com.skyd.htmlrender.base.model.HtmlNode
import com.skyd.htmlrender.base.model.NodeProcessor
import com.skyd.htmlrender.base.model.StyleNode
import com.skyd.htmlrender.core.styler.IListItemStyler
import com.skyd.htmlrender.core.styler.ParagraphEndStyler
import com.skyd.htmlrender.core.styler.ParagraphStartStyler
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object ParagraphNodeProcessor : NodeProcessor {

    override suspend fun processNode(node: HtmlNode) {
        currentCoroutineContext().ensureActive()
        if (node !is StyleNode) return
        val children = node.children ?: return
        // Each list item is rendered as its own row.
        if (node.stylers?.any { it is IListItemStyler } == true) {
            (children.firstOrNull() as? StyleNode)?.stylers?.removeAll { it is ParagraphStartStyler }
            (children.lastOrNull() as? StyleNode)?.stylers?.removeAll { it is ParagraphEndStyler }
        }
        for (child in children) {
            if (child is StyleNode) processNode(child)
        }
    }
}
