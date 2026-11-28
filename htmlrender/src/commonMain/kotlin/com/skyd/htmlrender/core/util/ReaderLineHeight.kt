package com.skyd.htmlrender.core.util

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.resolveDefaults
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.sp
import com.skyd.htmlrender.core.StyleConfig
import kotlin.math.abs

private const val READER_BREAK = "podaura-reader-break"
private val defaultFontSize =
    resolveDefaults(style = TextStyle.Default, direction = LayoutDirection.Ltr).fontSize.value
private val breakAnnotation = buildAnnotatedString {
    appendInlineContent(id = READER_BREAK, alternateText = "\n")
}.getStringAnnotations(0, 1).single()

// A paragraph style already supplies a visual break. Keep the original newline selectable.
val readerBreakInlineContent = mapOf(
    READER_BREAK to InlineTextContent(
        Placeholder(
            width = 0.sp,
            height = 0.sp,
            placeholderVerticalAlign = PlaceholderVerticalAlign.AboveBaseline
        )
    ) {}
)

private fun AnnotatedString.Builder.markReaderBreak(offset: Int) {
    addStringAnnotation(
        tag = breakAnnotation.tag,
        annotation = READER_BREAK,
        start = offset,
        end = offset + 1
    )
}

// Compose already inserts a visual break at either edge of a paragraph style.
private fun AnnotatedString.Builder.markParagraphBreaks(source: AnnotatedString) {
    var lastBreak = 0
    fun mark(offset: Int) {
        if (offset > lastBreak && offset < source.length && source[offset - 1] == '\n') {
            markReaderBreak(offset - 1)
            lastBreak = offset
        }
    }
    for (paragraph in source.paragraphStyles) {
        mark(paragraph.start)
        mark(paragraph.end)
    }
}

/** Apply reader typography to one independently laid-out piece of the rendered document. */
internal fun AnnotatedString.readerLineHeights(config: StyleConfig): AnnotatedString {
    val multiplier = config.lineHeightMultiplier
    if (multiplier == null || !multiplier.isFinite() || multiplier <= 0f) {
        if (paragraphStyles.isEmpty()) return this
        return AnnotatedString.Builder(this).apply {
            markParagraphBreaks(this@readerLineHeights)
        }.toAnnotatedString()
    }
    if (isEmpty()) return this
    val base = config.textStyle
    // Unknown inherited size stays relative to the actual font used for layout.
    val sizes = FloatArray(length) { if (base.fontSize.isSp) base.fontSize.value else 1f }
    val relative = if (base.fontSize.isSp) null else BooleanArray(length) { true }
    val inheritedSp =
        if (base.fontSize.isEm) defaultFontSize * base.fontSize.value else defaultFontSize

    fun sizeAt(index: Int): TextUnit =
        if (relative?.get(index) == true) sizes[index].em else sizes[index].sp
    for ((span, start, end) in spanStyles) {
        val size = span.fontSize
        if (!size.value.isFinite() || size.value < 0f) continue
        if (size.isSp) {
            sizes.fill(element = size.value, fromIndex = start, toIndex = end)
            relative?.fill(element = false, fromIndex = start, toIndex = end)
        } else if (size.isEm) {
            for (i in start until end) {
                val scaled = sizes[i] * size.value
                if (scaled.isFinite()) sizes[i] = scaled
            }
        }
    }

    val paragraphs = paragraphStyles
    val content = if (paragraphs.isEmpty()) {
        this
    } else {
        flatMapAnnotations { if (it.item is ParagraphStyle) emptyList() else listOf(it) }
    }
    val builder = AnnotatedString.Builder(content)
    fun addLines(start: Int, end: Int, sourceStyle: ParagraphStyle?) {
        if (start == end) {
            if (sourceStyle != null) builder.addStyle(style = sourceStyle, start = start, end = end)
            return
        }
        var runStart = start
        var runSize = TextUnit.Unspecified
        fun finishRun(until: Int) {
            val height = runSize * multiplier
            val original = sourceStyle ?: ParagraphStyle()
            val indent = original.textIndent ?: base.textIndent
            val lineStyle =
                original.lineHeightStyle ?: base.lineHeightStyle ?: LineHeightStyle.Default
            val split = runStart != 0 || until != length
            if (split || sourceStyle != null || height != base.lineHeight) {
                builder.addStyle(
                    style = original.copy(
                        lineHeight = height,
                        lineHeightStyle = if (split) {
                            lineStyle.copy(
                                trim = lineStyle.trim.atEdges(
                                    first = runStart == 0,
                                    last = until == length
                                )
                            )
                        } else {
                            original.lineHeightStyle
                        },
                        textIndent = if (indent != null && runStart != start) {
                            TextIndent(firstLine = indent.restLine, restLine = indent.restLine)
                        } else {
                            indent
                        },
                    ),
                    start = runStart,
                    end = until,
                )
            }
        }

        var offset = start
        while (offset < end) {
            val lineStart = offset
            var largest = TextUnit.Unspecified
            var largestSp = -1f
            while (offset < end && text[offset] != '\n') {
                val size = sizeAt(offset++)
                val sp = if (size.isEm) size.value * inheritedSp else size.value
                if (sp > largestSp) {
                    largest = size
                    largestSp = sp
                }
            }
            if (largest.isUnspecified) largest =
                if (runSize.isUnspecified) sizeAt(lineStart) else runSize
            if (offset < end) offset++
            if (lineStart != start && largest != runSize) {
                finishRun(lineStart)
                builder.markReaderBreak(lineStart - 1)
                runStart = lineStart
            }
            runSize = largest
        }
        finishRun(end)
    }

    var start = 0
    for (paragraph in paragraphs) {
        addLines(start = start, end = paragraph.start, sourceStyle = null)
        addLines(start = paragraph.start, end = paragraph.end, sourceStyle = paragraph.item)
        start = paragraph.end
    }
    addLines(start = start, end = length, sourceStyle = null)
    builder.markParagraphBreaks(this)
    return builder.toAnnotatedString()
}

private fun LineHeightStyle.Trim.atEdges(first: Boolean, last: Boolean): LineHeightStyle.Trim {
    val trimTop =
        first && (this == LineHeightStyle.Trim.Both || this == LineHeightStyle.Trim.FirstLineTop)
    val trimBottom =
        last && (this == LineHeightStyle.Trim.Both || this == LineHeightStyle.Trim.LastLineBottom)
    return when {
        trimTop && trimBottom -> LineHeightStyle.Trim.Both
        trimTop -> LineHeightStyle.Trim.FirstLineTop
        trimBottom -> LineHeightStyle.Trim.LastLineBottom
        else -> LineHeightStyle.Trim.None
    }
}

// MultiParagraph filters all annotations and placeholders for each paragraph it lays out.
internal fun AnnotatedString.readerLayoutChunks(): List<AnnotatedString> {
    val limit = 64
    if (paragraphStyles.size <= limit) return listOf(this)
    return buildList {
        fun split(text: AnnotatedString) {
            val paragraphs = text.paragraphStyles
            // SelectionContainer inserts a newline between sibling BasicTexts when copying.
            val middle = if (paragraphs.size > limit) {
                val half = paragraphs.size / 2
                paragraphs.indices.minByOrNull { index ->
                    val offset = paragraphs[index].start
                    if (offset > 1 && text[offset - 1] == '\n') abs(index - half) else Int.MAX_VALUE
                }?.let { paragraphs[it].start } ?: 0
            } else {
                0
            }
            if (middle in 2 until text.length && text[middle - 1] == '\n') {
                split(text.subSequence(0, middle - 1))
                split(text.subSequence(middle, text.length))
            } else {
                add(text)
            }
        }
        split(this@readerLayoutChunks)
    }
}
