package com.skyd.podaura.ui.component.webview

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.rememberSelectionState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.asAwtTransferable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.skyd.htmlrender.core.HtmlAnnotator
import com.skyd.htmlrender.core.StyleConfig
import com.skyd.htmlrender.ui.RawHtmlData
import com.skyd.htmlrender.ui.widgets.HtmlText
import kotlinx.coroutines.runBlocking
import java.awt.datatransfer.DataFlavor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ReaderFontSizeTest {
    @Test
    fun paragraphStylesDoNotIntroduceExtraVisualLines() = runComposeUiTest {
        setContent {
            Column {
                PodAuraWebView(
                    content = "<p style='text-align:left'>Left</p><p style='text-align:right'>Right</p>",
                    readerFontSize = 16f,
                )
                PodAuraWebView(
                    content = "<div>Before</div><div style='text-align:center'></div><div>After</div>",
                    readerFontSize = 16f,
                    lineHeightMultiplier = 1.7f,
                )
            }
        }
        for ((word, expectedLine) in listOf("Right" to 2, "After" to 1)) {
            waitUntil { onAllNodesWithText(word, substring = true).fetchSemanticsNodes().isNotEmpty() }
            val results = mutableListOf<TextLayoutResult>()
            onNodeWithText(word, substring = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                it(results)
            }
            val layout = results.single()
            assertEquals(expectedLine, layout.getLineForOffset(layout.layoutInput.text.text.indexOf(word)))
        }
    }

    @Test
    fun showNoteWrappersDoNotAddBlankLinesBetweenCredits() = runComposeUiTest {
        val paragraphs = listOf(
            "<p style='text-align:justify'>Intro</p>",
            "<p style='text-align:justify'><br></p>",
            "<p>Writer</p>", "<p>Host</p>", "<p>Editor</p>",
        )
        setContent {
            PodAuraWebView(
                content = paragraphs.joinToString("") { "<myfont>\n $it\n</myfont>" },
                readerFontSize = 16f,
                lineHeightMultiplier = 1.7f,
            )
        }
        fun lineNumbers(): List<Int> {
            val results = mutableListOf<TextLayoutResult>()
            onNodeWithText("Writer", substring = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                it(results)
            }
            val layout = results.single()
            return listOf("Intro", "Writer", "Host", "Editor").map {
                layout.getLineForOffset(layout.layoutInput.text.text.indexOf(it))
            }
        }
        waitUntil { onAllNodesWithText("Writer", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf(0, 3, 5, 7), lineNumbers())
    }

    @Test
    fun copyingAcrossLayoutChunksPreservesEveryParagraphSeparator() = runComposeUiTest {
        val config = StyleConfig.Default.copy(textStyle = TextStyle(fontSize = 16.sp), lineHeightMultiplier = 2f)
        val text = runBlocking {
            HtmlAnnotator().from(RawHtmlData(
                srcHtml = "<div>" + "<span style='font-size:28px'>A</span><br>B<br>".repeat(96) + "</div>",
                styleConfig = config,
            ))
        }
        val focus = FocusRequester()
        lateinit var selection: SelectionState
        var copied: String? = null
        setContent {
            val clipboard = object : Clipboard by LocalClipboard.current {
                override suspend fun setClipEntry(clipEntry: ClipEntry?) {
                    copied = clipEntry?.asAwtTransferable?.getTransferData(DataFlavor.stringFlavor) as? String
                }
            }
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                selection = rememberSelectionState()
                SelectionContainer(
                    state = selection,
                    modifier = Modifier
                        .testTag("selected article")
                        .focusRequester(focus),
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        HtmlText(text = text, modifier = Modifier, style = config.textStyle)
                    }
                }
            }
        }
        runOnIdle {
            focus.requestFocus()
            selection.selectAll()
            assertTrue(selection.selectedTexts.size > 1)
        }
        onNodeWithTag("selected article").performKeyInput { pressKey(Key.Copy) }
        runOnIdle { assertEquals(text.text, copied) }
    }

    @Test
    fun changingLineHeightAtABreakKeepsOneVisualBreakAndTheCopyableNewline() = runComposeUiTest {
        var multiplier by mutableFloatStateOf(1.7f)
        setContent {
            PodAuraWebView(
                content = "<div><span style='font-size:32px'>Title</span><br>Body<br><span style='font-size:32px'>End</span></div>",
                readerFontSize = 16f,
                lineHeightMultiplier = multiplier,
            )
        }
        waitUntil { onAllNodesWithText("Title", substring = true).fetchSemanticsNodes().isNotEmpty() }
        fun layout(): TextLayoutResult {
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithText("Title", substring = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                it(layouts)
            }
            return layouts.single()
        }
        val initial = layout()
        val text = initial.layoutInput.text.text
        assertEquals("Title\nBody\nEnd\n", text)
        assertEquals(1, initial.getLineForOffset(text.indexOf("Body")))
        assertEquals(2, initial.getLineForOffset(text.indexOf("End")))
        fun baselineDistance(result: TextLayoutResult) =
            result.multiParagraph.getLineBaseline(2) - result.multiParagraph.getLineBaseline(0)

        runOnIdle { multiplier = 3f }
        waitUntil {
            onAllNodesWithText("Title", substring = true).fetchSemanticsNodes().isNotEmpty() &&
                    baselineDistance(layout()) > baselineDistance(initial) * 1.3f
        }
    }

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
