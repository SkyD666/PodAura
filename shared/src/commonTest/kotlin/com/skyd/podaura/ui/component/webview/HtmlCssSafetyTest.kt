package com.skyd.podaura.ui.component.webview

import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.skyd.htmlrender.base.model.TextStyler
import com.skyd.htmlrender.core.HtmlAnnotator
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.core.css.LineHeightCssAnnotatedHandler
import com.skyd.htmlrender.core.styler.IParagraphStyleStyler
import com.skyd.htmlrender.ui.RawHtmlData
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class HtmlCssSafetyTest {

    @Test
    fun rejectsNegativeAndNonFiniteLineHeights() {
        listOf("-1", "-1em", "1e100", "1e100em").forEach { value ->
            val stylers = mutableListOf<TextStyler>()

            LineHeightCssAnnotatedHandler().addStyle(stylers, value)

            assertTrue(stylers.isEmpty(), "Expected '$value' to be rejected")
        }
    }

    @Test
    fun readerCanOverrideInlineLineHeight() = runTest {
        val annotator = HtmlAnnotator()
        val html = "<p style='font-size: 32px; line-height: 3'>Article text</p>"
        val config = StyleConfig.Default.copy(textStyle = TextStyle(fontSize = 16.sp, lineHeight = 22.4.sp))
        val source = annotator.from(RawHtmlData(srcHtml = html, styleConfig = config))
        val reader = annotator.from(
            RawHtmlData(srcHtml = html, styleConfig = config.copy(lineHeightMultiplier = 1.4f))
        )

        assertTrue(source.paragraphStyles.any { it.item.lineHeight == 3.em })
        assertTrue(reader.paragraphStyles.any { it.item.lineHeight == 44.8.sp })
    }

    @Test
    fun readerSizesNestedParagraphsAndPreservesQuoteIndent() = runTest {
        val style = TextStyle(fontSize = 16.sp, lineHeight = 22.4.sp)
        val reader = HtmlAnnotator().from(
            RawHtmlData(
                srcHtml = "<div style='font-size:32px'>A<p style='font-size:16px'>B</p></div>" +
                        "<blockquote style='font-size:32px'>C</blockquote>",
                styleConfig = StyleConfig.Default.copy(textStyle = style, lineHeightMultiplier = 1.4f),
            )
        )
        fun paragraphAt(character: Char) = reader.paragraphStyles.singleOrNull {
            reader.text.indexOf(character) in it.start until it.end
        }?.item

        assertEquals(44.8.sp, paragraphAt('A')?.lineHeight)
        assertEquals(22.4.sp, style.merge(paragraphAt('B') ?: ParagraphStyle()).lineHeight)
        val quote = assertNotNull(paragraphAt('C'))
        assertEquals(44.8.sp, quote.lineHeight)
        assertNotNull(quote.textIndent)
    }

    @Test
    fun acceptsValidUnitlessLineHeight() {
        val stylers = mutableListOf<TextStyler>()

        LineHeightCssAnnotatedHandler().addStyle(stylers, "1.5")

        val paragraphStyler = assertIs<IParagraphStyleStyler>(stylers.single())
        assertEquals(1.5f, paragraphStyler.getParagraphStyle().lineHeight.value)
    }
}
