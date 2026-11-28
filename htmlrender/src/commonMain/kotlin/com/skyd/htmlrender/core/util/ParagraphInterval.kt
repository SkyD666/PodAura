package com.skyd.htmlrender.core.util

import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.TextUnit

data class ParagraphInterval(
    val start: Int,
    val end: Int,
    val style: ParagraphStyle
) {
    var priority: Int = 0
}

/**
 * Additional line breaks may be introduced
 * @see ParagraphStyle Once a portion of the text is marked with a ParagraphStyle, that portion will be separated from the remaining as if a line feed character was added.
 */
fun List<ParagraphInterval>.buildNotOverlapList(totalLength: Int): List<ParagraphInterval> {
    if (size <= 1) {
        return this
    }

    val sorted = sortedBy { it.start }
    if (sorted.all { it.start < it.end } &&
        (1 until sorted.size).all { sorted[it - 1].end <= sorted[it].start }
    ) {
        return sorted
    }

    val boundaries = buildSet {
        add(0)
        add(totalLength)
        for (interval in sorted) {
            add(interval.start)
            add(interval.end)
        }
    }.sorted()
    val active = mutableListOf<ParagraphInterval>()
    var next = 0
    return buildList {
        for (i in 0 until boundaries.lastIndex) {
            val start = boundaries[i]
            val end = boundaries[i + 1]
            active.removeAll { it.end <= start }
            while (next < sorted.size && sorted[next].start <= start) {
                val interval = sorted[next++]
                if (interval.end > start) active.add(interval)
            }
            active.mergeWithPriority(start, end)?.let(::add)
        }
    }
}

internal fun List<ParagraphInterval>.mergeWithPriority(
    start: Int,
    end: Int
): ParagraphInterval? {
    if (isEmpty()) {
        return null
    }
    if (size == 1) {
        return ParagraphInterval(start, end, first().style)
    }

    val sorted = sortedByDescending { it.priority }

    val textAlign = sorted.getFirstValidOrNull(TextAlign.Unspecified) { textAlign }
    val textDirection = sorted.getFirstValidOrNull(TextDirection.Unspecified) { textDirection }
    val lineHeight = sorted.getFirstValidOrNull(TextUnit.Unspecified) { lineHeight }
    val textIndent = sorted.getFirstValidOrNull(null) { textIndent }
    val platformStyle = sorted.getFirstValidOrNull(null) { platformStyle }
    val lineHeightStyle = sorted.getFirstValidOrNull(null) { lineHeightStyle }
    val lineBreak = sorted.getFirstValidOrNull(LineBreak.Unspecified) { lineBreak }
    val hyphens = sorted.getFirstValidOrNull(Hyphens.Unspecified) { hyphens }
    val textMotion = sorted.getFirstValidOrNull(null) { textMotion }


    if (textAlign == null && textDirection == null && lineHeight == null && textIndent == null && platformStyle == null && lineHeightStyle == null && lineBreak == null && hyphens == null && textMotion == null) {
        return null
    }

    return ParagraphInterval(
        start = start,
        end = end,
        style = ParagraphStyle(
            textAlign = textAlign ?: TextAlign.Unspecified,
            textDirection = textDirection ?: TextDirection.Unspecified,
            lineHeight = lineHeight ?: TextUnit.Unspecified,
            textIndent = textIndent,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
            lineBreak = lineBreak ?: LineBreak.Unspecified,
            hyphens = hyphens ?: Hyphens.Unspecified,
            textMotion = textMotion
        )
    )
}

internal inline fun <T> List<ParagraphInterval>.getFirstValidOrNull(
    defaultValue: T,
    map: ParagraphStyle.() -> T
): T? {
    for (e in this) {
        val value = e.style.map()
        if (value != defaultValue) {
            return value
        }
    }
    return null
}