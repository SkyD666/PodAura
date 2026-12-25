package com.skyd.podaura.ui.component.webview

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.use
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.skyd.podaura.ui.component.initializeAppleUiTestApp
import platform.Foundation.NSDate
import platform.Foundation.NSRunLoop
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import kotlin.test.Test
import kotlin.test.assertTrue

class AppleReaderFontSizeTest {
    @Test
    fun openArticleResizesPlainAndFixedGlyphs() {
        initializeAppleUiTestApp()
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        var size by mutableFloatStateOf(16f)
        ImageComposeScene(width = 400, height = 200) {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                PodAuraWebView(
                    content = "<p>W<span style='font-size:24px'>W</span></p>",
                    readerFontSize = size,
                    lineHeightMultiplier = 1.8f,
                )
            }
        }.use { scene ->
            fun glyphWidths(previousPlain: Float = 0f): List<Float> {
                repeat(200) {
                    NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.01))
                    scene.render().close()
                    val layouts = mutableListOf<TextLayoutResult>()
                    for (node in scene.semanticsOwners.single().getAllSemanticsNodes(mergingEnabled = false)) {
                        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                    }
                    val layout = layouts.singleOrNull() ?: return@repeat
                    val widths = layout.layoutInput.text.indices
                        .filter { layout.layoutInput.text[it] == 'W' }
                        .map { layout.getBoundingBox(it).width }
                    if (widths.size == 2 && widths.first() > previousPlain) return widths
                }
                error("No updated glyph layout at ${size}sp")
            }

            val original = glyphWidths()
            assertTrue(original[1] / original[0] in 1.4f..1.6f)
            size = 32f
            original.zip(glyphWidths(previousPlain = original.first())).forEach { (before, after) ->
                assertTrue(after / before in 1.8f..2.2f)
            }
        }
    }
}
