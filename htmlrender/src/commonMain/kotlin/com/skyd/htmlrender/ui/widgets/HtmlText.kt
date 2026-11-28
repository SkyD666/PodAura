package com.skyd.htmlrender.ui.widgets

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.core.util.readerBreakInlineContent
import com.skyd.htmlrender.core.util.readerLayoutChunks
import com.skyd.htmlrender.ui.RawHtmlData
import com.skyd.htmlrender.ui.state.HtmlTextState
import com.skyd.htmlrender.ui.state.rememberHtmlTextState


@Composable
fun HtmlText(
    html: String?,
    modifier: Modifier = Modifier,
    styleConfig: StyleConfig = StyleConfig.Default,
    state: HtmlTextState = rememberHtmlTextState(),
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
    onTextLayout: (TextLayoutResult) -> Unit = {},
): Unit = with(state) {
    Box(modifier) {
        rawHtmlData = html?.let { RawHtmlData(it, styleConfig) }
        resultHtml?.also { annotated ->
            BasicText(
                text = annotated,
                modifier = Modifier.fillMaxWidth(),
                style = styleConfig.textStyle,
                onTextLayout = onTextLayout,
                overflow = overflow,
                softWrap = softWrap,
                maxLines = maxLines,
                minLines = minLines,
                inlineContent = if (inlineContent.isEmpty()) {
                    readerBreakInlineContent
                } else {
                    inlineContent + readerBreakInlineContent
                },
            )
        }
    }
}

@Composable
fun HtmlText(text: AnnotatedString, modifier: Modifier, style: TextStyle) {
    val chunks = remember(text) { text.readerLayoutChunks() }
    if (chunks.size == 1) {
        BasicText(
            text = text,
            modifier = modifier,
            style = style,
            inlineContent = readerBreakInlineContent
        )
    } else {
        Column(modifier) {
            for (chunk in chunks) {
                BasicText(
                    text = chunk,
                    modifier = Modifier.fillMaxWidth(),
                    style = style,
                    inlineContent = readerBreakInlineContent,
                )
            }
        }
    }
}
