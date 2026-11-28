package com.skyd.htmlrender.ui.widgets

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.core.styler.ImageAnnotatedStyler
import com.skyd.htmlrender.core.styler.LinkAnnotatedStyler
import com.skyd.htmlrender.ui.handler.AnnotatedMarginHandler
import com.skyd.htmlrender.ui.handler.ListItemAnnotatedHandler
import com.skyd.htmlrender.ui.listItemTags
import com.skyd.htmlrender.ui.state.HtmlContentState
import com.skyd.htmlrender.ui.state.rememberHtmlAnnotator
import com.skyd.htmlrender.ui.state.rememberHtmlContentState
import com.skyd.htmlrender.ui.styler.MarginStyler
import com.skyd.htmlrender.ui.styler.OrderedListStyler
import com.skyd.htmlrender.ui.styler.UnorderedListStyler

@Composable
fun BasicHtmlImageText(
    html: String?,
    imageContent: @Composable (ColumnScope.(imgUrl: String, linkUrl: String?) -> Unit),
    linkContent: @Composable (ColumnScope.(link: AnnotatedString) -> Unit),
    modifier: Modifier = Modifier,
    styleConfig: StyleConfig = StyleConfig.Default,
    splitTags: List<String> = listOf(
        ImageAnnotatedStyler.TAG_NAME,
        OrderedListStyler.TAG_NAME,
        UnorderedListStyler.TAG_NAME,
        MarginStyler.TOP,
        MarginStyler.LEFT,
        MarginStyler.RIGHT,
        MarginStyler.BOTTOM,
    ),
    state: HtmlContentState = rememberHtmlContentState(
        splitTags = splitTags,
        annotator = rememberHtmlAnnotator(
            preTagHandlers = mapOf(
                "li" to ListItemAnnotatedHandler(),
                "ul" to AnnotatedMarginHandler {
                    listOf(MarginStyler.Left("4em"))
                },
                "ol" to AnnotatedMarginHandler {
                    listOf(MarginStyler.Left("4em"))
                }
            ),
        )
    ),
    baseUri: String = "",
    renderDefault: @Composable ColumnScope.(AnnotatedString) -> Unit = { text ->
        HtmlText(
            text = text,
            modifier = Modifier.fillMaxWidth(),
            style = styleConfig.textStyle,
        )
    },
    renderTag: @Composable ColumnScope.(annotation: AnnotatedString.Range<String>, AnnotatedString) -> Unit = { annotation, string ->
        defaultImageTextRenderTag(
            annotation = annotation,
            string = string,
            imageContent = imageContent,
            linkContent = linkContent,
            defaultStyle = styleConfig.textStyle,
            renderDefault = renderDefault,
        )
    }
) = BasicHtmlContent(
    html = html,
    baseUri = baseUri,
    state = state,
    styleConfig = styleConfig,
    renderTag = renderTag,
    modifier = modifier,
    renderDefault = renderDefault
)

@Composable
fun ColumnScope.defaultImageTextRenderTag(
    annotation: AnnotatedString.Range<String>,
    string: AnnotatedString,
    imageContent: @Composable (ColumnScope.(imgUrl: String, linkUrl: String?) -> Unit),
    linkContent: @Composable (ColumnScope.(link: AnnotatedString) -> Unit),
    defaultStyle: TextStyle = TextStyle.Default,
    renderDefault: @Composable (ColumnScope.(AnnotatedString) -> Unit)
) {
    when (annotation.tag) {
        ImageAnnotatedStyler.TAG_NAME -> {
            val linkUrl = string.getStringAnnotations(
                tag = ImageAnnotatedStyler.LINK_TAG,
                start = annotation.start,
                end = annotation.end,
            ).firstOrNull()?.item
            val marker = listItemTags.firstNotNullOfOrNull { tag ->
                string.getStringAnnotations(tag = tag, start = 0, end = string.length).firstOrNull()
            }
            if (marker == null) {
                imageContent(annotation.item, linkUrl)
            } else {
                ListItemRow(string = string, marker = marker.item, style = defaultStyle) {
                    Column { imageContent(annotation.item, linkUrl) }
                }
            }
        }

        LinkAnnotatedStyler.TAG_NAME -> {
            linkContent(string)
        }

        OrderedListStyler.TAG_NAME, UnorderedListStyler.TAG_NAME -> {
            ListItemRow(string = string, marker = annotation.item, style = defaultStyle) {
                HtmlText(
                    text = string,
                    modifier = Modifier
                        .fillMaxWidth()
                        .alignByBaseline(),
                    style = defaultStyle,
                )
            }
        }

        MarginStyler.TOP, MarginStyler.LEFT, MarginStyler.RIGHT, MarginStyler.BOTTOM -> {
            MarginWrapper(string, defaultStyle) {
                this@defaultImageTextRenderTag.renderDefault(string)
            }
        }
    }
}

@Composable
private fun ListItemRow(
    string: AnnotatedString,
    marker: String,
    style: TextStyle,
    content: @Composable RowScope.() -> Unit,
) {
    MarginWrapper(string, style) {
        Row(modifier = Modifier.fillMaxWidth()) {
            if (marker.isEmpty()) {
                Spacer(Modifier.width(20.dp))
            } else {
                BasicText(
                    text = marker,
                    modifier = Modifier
                        .width(20.dp)
                        .alignByBaseline(),
                    style = style.copy(textAlign = TextAlign.Center),
                )
            }
            content()
        }
    }
}
