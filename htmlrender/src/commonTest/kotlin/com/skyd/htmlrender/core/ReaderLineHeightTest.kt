package com.skyd.htmlrender.core

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.skyd.htmlrender.core.styler.ImageAnnotatedStyler
import com.skyd.htmlrender.core.util.readerLayoutChunks
import com.skyd.htmlrender.ui.RawHtmlData
import com.skyd.htmlrender.ui.handler.ListItemAnnotatedHandler
import com.skyd.htmlrender.ui.styler.UnorderedListStyler
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReaderLineHeightTest {
    private val style = TextStyle(fontSize = 16.sp, lineHeight = 27.2.sp)
    private val config = StyleConfig.Default.copy(textStyle = style, lineHeightMultiplier = 1.7f)

    @Test
    fun styledTableRowsKeepTheirTextSeparatorWithDefaultLineHeight() = runBlocking {
        val html = "<table><tr style='text-align:left'><td>A</td></tr><tr style='text-align:right'><td>B</td></tr></table>"
        assertEquals("A\nB\n", HtmlAnnotator().from(RawHtmlData(html)).text)
    }

    @Test
    fun emptyNestedListItemDoesNotHideOuterContent() = runBlocking {
        val annotator = HtmlAnnotator(preTagHandlers = mapOf("li" to ListItemAnnotatedHandler()))
        val parts = annotator.renderedParts(
            raw = RawHtmlData("<ul><li><ul><li><p></p><p></p></li></ul>B</li></ul>", styleConfig = config),
            splitTags = listOf(UnorderedListStyler.TAG_NAME),
        )
        assertEquals("B", parts.joinToString("") { it.text })
    }

    @Test
    fun nestedBlocksDoNotAddLinesAroundTheirChildren() = runBlocking {
        val html = "<section><div><div>A</div></div></section><section><div><div>B</div></div></section>"
        assertEquals("A\nB\n", render(html).text)
        assertEquals("A\nB\n", HtmlAnnotator().from(RawHtmlData(html)).text)
        assertEquals("A\n\nB\n\n", render("<div><p>A</p></div><div><p>B</p></div>").text)
    }

    @Test
    fun blockEdgesRespectExplicitBreaksAndInlineText() = runBlocking {
        assertEquals("A\nB\n", render("<div>A<br></div><div>B</div>").text)
        assertEquals("A\n\nB\n", render("<div>A<br><br></div><div>B</div>").text)
        assertEquals("A\n\nB\n", render("<div>A</div><div><br></div><div>B</div>").text)
        assertEquals("AXB", render("A<tt>X</tt>B").text)
    }

    @Test
    fun adjacentStyledParagraphsRetainTheirCopyableSeparators() = runBlocking {
        val text = render("<p style='font-size:20px'>Cat</p><p style='font-size:20px'>Dog</p>")
        assertEquals("Cat\n\nDog\n\n", text.text)
        assertEquals(34.sp, text.heightAt("Cat"))
        assertEquals(34.sp, text.heightAt("Dog"))
    }

    @Test
    fun lineBreaksResolveTheLargestEffectiveFontOnEachLine() = runBlocking {
        val text = render(
            "<div><span style='font-size:2em'>Title</span><br>Body<br>" +
                    "<span style='font-size:1.5em'><span style='font-size:.5em'>Small</span></span></div>"
        )
        assertEquals("Title\nBody\nSmall\n", text.text)
        assertEquals(54.4.sp, text.heightAt("Title"))
        assertEquals(27.2.sp, text.heightAt("Body"))
        assertEquals(12.sp * 1.7f, text.heightAt("Small"))
    }

    @Test
    fun differentlySizedCellsKeepOneParagraphStyleForTheirRow() = runBlocking {
        val text = render("<table><tr><td style='font-size:20px'>X</td><td>Y</td></tr></table>")
        assertEquals("XY\n", text.text)
        val row = assertNotNull(text.paragraphAt("X"))
        assertEquals(34.sp, row.item.lineHeight)
        assertEquals(row, text.paragraphAt("Y"))
    }

    @Test
    fun preservesOuterTrimAndOnlyIndentsTheFirstLine() = runBlocking {
        val text = render("<div style='text-indent:24px'><span style='font-size:32px'>A</span><br>B</div>")
        val first = assertNotNull(text.paragraphAt("A")).item
        val second = assertNotNull(text.paragraphAt("B")).item
        assertEquals(LineHeightStyle.Trim.FirstLineTop, first.lineHeightStyle?.trim)
        assertEquals(LineHeightStyle.Trim.LastLineBottom, second.lineHeightStyle?.trim)
        assertEquals(24.sp, first.textIndent?.firstLine)
        assertEquals(0.sp, second.textIndent?.firstLine)
    }

    @Test
    fun handlesNegativeAndAbsoluteSizesWithAnUnspecifiedBase() = runBlocking {
        val text = HtmlAnnotator().from(
            RawHtmlData(
                srcHtml = "<style>p{font-size:20px}</style><p style='font-size:-10px'>Bad</p>" +
                        "<p>Good</p><div>Body<span style='font-size:1px'>x</span></div>",
                styleConfig = StyleConfig.Default.copy(lineHeightMultiplier = 2f),
            )
        )
        assertEquals(40.sp, text.paragraphAt("Good")?.item?.lineHeight)
        assertEquals(40.sp, text.paragraphAt("Bad")?.item?.lineHeight)
        assertEquals(2.em, text.paragraphAt("Body")?.item?.lineHeight)
    }

    @Test
    fun separateListItemsAndTextOnEitherSideOfAnImageUseTheirOwnSize() = runBlocking {
        val annotator = HtmlAnnotator(preTagHandlers = mapOf("li" to ListItemAnnotatedHandler()))
        val pieces = annotator.renderedParts(
            raw = RawHtmlData(
                srcHtml = "<ul><li style='font-size:32px'>First</li><li>Second</li></ul>" +
                        "<span style='font-size:32px'>Left</span><img src='image.png'>Right",
                styleConfig = config,
            ),
            splitTags = listOf(ImageAnnotatedStyler.TAG_NAME, UnorderedListStyler.TAG_NAME),
        )
        for (word in listOf("First", "Left")) assertEquals(54.4.sp, pieces.single { word in it.text }.heightAt(word))
        for (word in listOf("Second", "Right")) assertEquals(27.2.sp, pieces.single { word in it.text }.heightAt(word))
    }

    @Test
    fun limitsTheNumberOfParagraphsPerLayoutForAlternatingSizes() = runBlocking {
        for (html in listOf(
            "<div>" + "<span style='font-size:32px'>A</span><br>B<br>".repeat(256) + "</div>",
            "<div style='text-indent:12px;font-size:32px'>A</div><div style='text-indent:12px'>B</div>".repeat(256),
        )) {
            val text = render(html)
            val chunks = text.readerLayoutChunks()
            assertTrue(chunks.size > 1)
            assertTrue(chunks.all { it.paragraphStyles.size <= 64 })
            assertEquals(text.text, chunks.joinToString("\n") { it.text })
        }
    }

    private suspend fun render(html: String) =
        HtmlAnnotator().from(RawHtmlData(srcHtml = html, styleConfig = config))

    private fun AnnotatedString.paragraphAt(word: String): AnnotatedString.Range<ParagraphStyle>? {
        val offset = text.indexOf(word)
        assertTrue(offset >= 0, word)
        return paragraphStyles.singleOrNull { offset in it.start until it.end }
    }

    private fun AnnotatedString.heightAt(word: String) =
        style.merge(paragraphAt(word)?.item ?: ParagraphStyle()).lineHeight
}
