package com.skyd.podaura.ui.component.webview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ReaderFontSizeTest {
    @Test
    fun resizingAnOpenArticleScalesInheritedAndFixedSizeText() = runComposeUiTest {
        var size by mutableFloatStateOf(16f)
        setContent {
            PodAuraWebView(
                content = "<p>W<span style='font-size:24px'>W</span><span style='font-size:1.5em'>W</span></p>",
                readerFontSize = size,
                lineHeightMultiplier = 1.8f,
            )
        }

        val paragraph = onNodeWithText("WWW", substring = true)
        waitUntil { onAllNodesWithText("WWW", substring = true).fetchSemanticsNodes().isNotEmpty() }
        fun glyphWidths(): List<Float> {
            val layouts = mutableListOf<TextLayoutResult>()
            paragraph.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            return layout.layoutInput.text.indices.filter { layout.layoutInput.text[it] == 'W' }
                .map { layout.getBoundingBox(it).width }
        }

        val original = glyphWidths()
        assertEquals(3, original.size)
        original.drop(1).forEach { assertTrue(it / original.first() in 1.4f..1.6f) }
        runOnIdle { size = 32f }
        original.zip(glyphWidths()).forEach { (before, after) ->
            assertTrue(after / before in 1.8f..2.2f)
        }
    }
}
