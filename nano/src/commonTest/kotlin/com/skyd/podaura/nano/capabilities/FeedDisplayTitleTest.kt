package com.skyd.podaura.nano.capabilities

import kotlin.test.Test
import kotlin.test.assertEquals

class FeedDisplayTitleTest {
    @Test
    fun toModelFeedTextRedactsLinksAcrossPunctuationBracketsAndCjk() {
        assertEquals(
            "See ([link]), and {[link]}!",
            "See (https://example.test/a), and {https://example.test/b}!".toModelFeedText(),
        )
        assertEquals(
            "Wiki [link].",
            "Wiki https://en.wikipedia.org/wiki/Podcast_(media).".toModelFeedText(),
        )
        assertEquals(
            "Show [link] 周一更新",
            "Show https://private.test/?token=前缀，hidden 周一更新".toModelFeedText(),
        )
        assertEquals(
            "Bare https:// stays text",
            "Bare https:// stays text".toModelFeedText(),
        )
        assertEquals(
            "One [link] two [link]",
            "One https://a.test/1?k=v two https://b.test/2?k=v".toModelFeedText(),
        )
    }

    @Test
    fun takeFeedTextPreservesWholeLinksWhenBudgetCountsPlaceholderWidth() {
        val text = "A https://private.example/very-long-secret-path-1 B https://private.example/very-long-secret-path-2 tail"
        val shortened = text.takeFeedText(limit = 16)
        assertEquals(
            "A https://private.example/very-long-secret-path-1 B https://private.example/very-long-secret-path-2",
            shortened,
        )
        assertEquals("A [link] B [link]", shortened.toModelFeedText())
    }
}
