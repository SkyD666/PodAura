package com.skyd.htmlrender.core

import com.skyd.htmlrender.base.handler.ImageStyler
import com.skyd.htmlrender.core.styler.ImageAnnotatedStyler
import com.skyd.htmlrender.ui.RawHtmlData
import com.skyd.htmlrender.ui.handler.ListItemAnnotatedHandler
import com.skyd.htmlrender.ui.styler.OrderedListStyler
import com.skyd.htmlrender.ui.styler.UnorderedListStyler
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class HtmlAnnotatorWhitespaceTest {

    @Test
    fun preservesSpacesAroundInlineFormatting() = runBlocking {
        val text = render("<span>Before <strong>bold</strong> after</span>")

        assertEquals("Before bold after", text)
    }

    @Test
    fun preservesWhitespaceTextNodesBetweenInlineElements() = runBlocking {
        val text = render("<span>Before</span> <strong>bold</strong> <em>after</em>")

        assertEquals("Before bold after", text)
    }

    @Test
    fun collapsesWhitespaceAcrossInlineFormatting() = runBlocking {
        val text = render("<span>Before <strong> bold </strong> after</span>")

        assertEquals("Before bold after", text)
    }

    @Test
    fun ignoresFormattingWhitespaceBetweenBlockElements() = runBlocking {
        val compact = render("<div><p>First</p><p>Second</p></div>")
        val formatted = render(
            """
            <div>
                <p>First</p>
                <p>Second</p>
            </div>
            """.trimIndent(),
        )

        assertEquals(compact, formatted)
    }

    @Test
    fun stackedImagesUseTheBlockBreakOnlyOnce() = runBlocking {
        val image = "<img src='a'>"
        val picture = ImageStyler.PLACE_HOLDER
        assertEquals(
            listOf("Before\n", picture, "\nAfter\n\n"),
            parts("<p>Before</p><p>$image</p><p>After</p>"),
        )
        assertEquals(listOf(picture, "Caption\n"), parts("<figure>$image<figcaption>Caption</figcaption></figure>"))
        assertEquals(listOf(picture, picture), parts("<div>$image</div><div>$image</div>"))
        assertEquals(listOf(picture, picture), parts("$image $image"))
        assertEquals(listOf(picture, "", picture, ""), parts("<p>$image</p><p>$image</p>"))
        assertEquals(listOf(picture, "\nText"), parts("$image<br><br>Text"))
    }

    @Test
    fun listsKeepTheirOwnBreaksInsideTheirRows() = runBlocking {
        assertEquals(
            listOf("Before", "First", "\nSecond", "After\n"),
            parts("<div>Before</div><ul><li><div><p>First</p></div></li><li><br>Second</li></ul><div>After</div>"),
        )
        assertEquals(
            listOf(ImageStyler.PLACE_HOLDER, "Caption"),
            parts("<ul><li><figure><img src='a'><figcaption>Caption</figcaption></figure></li></ul>"),
        )
        assertEquals(listOf("A", "", "B"), parts("<ul><li>A</li></ul><br><ul><li>B</li></ul>"))
        assertEquals(
            listOf("A", "B"),
            parts("<ul><li><div><p>A</p></div></li><li><div><!-- note --><p>B</p></div></li></ul>"),
        )
        assertEquals(
            listOf("Outer\n\nInner\n\nAfter"),
            parts("<ul><li>Outer<ul><li><div><p>Inner</p></div></li></ul>After</li></ul>"),
        )
    }

    @Test
    fun numberedMarkersStayOnTheFirstPartOfEachItem() = runBlocking {
        val html = "<ol><li><div><p><img src='a'></p></div></li>" +
                "<li><div><p></p></div></li><li>C<img src='b'>More</li></ol>"
        val rows = renderedParts(html)
        assertEquals(listOf(ImageStyler.PLACE_HOLDER, "", "C", ImageStyler.PLACE_HOLDER, "More"), rows.map { it.text })
        assertEquals(listOf("1.", "2.", "3.", "", ""), rows.map {
            it.getStringAnnotations(tag = OrderedListStyler.TAG_NAME, start = 0, end = it.length).single().item
        })
    }

    private suspend fun parts(html: String) = renderedParts(html).map { it.text }

    private suspend fun renderedParts(html: String) =
        HtmlAnnotator(preTagHandlers = mapOf("li" to ListItemAnnotatedHandler())).renderedParts(
            raw = RawHtmlData(html),
            splitTags = listOf(ImageAnnotatedStyler.TAG_NAME, OrderedListStyler.TAG_NAME, UnorderedListStyler.TAG_NAME),
        )

    private suspend fun render(html: String): String =
        HtmlAnnotator().from(RawHtmlData(html)).text
}
