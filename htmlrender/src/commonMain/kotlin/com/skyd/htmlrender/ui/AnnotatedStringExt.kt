package com.skyd.htmlrender.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import com.skyd.htmlrender.ui.styler.OrderedListStyler
import com.skyd.htmlrender.ui.styler.UnorderedListStyler


internal val listItemTags = setOf(OrderedListStyler.TAG_NAME, UnorderedListStyler.TAG_NAME)

internal fun AnnotatedString.splitForLayout(
    tags: List<String>,
    blockBreaks: Set<Int>
): List<AnnotatedString> {
    val (listTags, contentTags) = tags.partition { it in listItemTags }
    val rows = splitByAnnotation(listTags)
    return buildList {
        var offset = 0
        for ((index, row) in rows.withIndex()) {
            // Empty items get their own row. Their point annotations can also touch the next slice.
            val marker = listTags.firstNotNullOfOrNull { tag ->
                row.getStringAnnotations(tag = tag, start = 0, end = row.length).firstOrNull {
                    row.isEmpty() || it.start < it.end
                }
            }
            var start = 0
            var end = row.length
            if (marker != null) {
                // The list row supplies its own block boundaries, regardless of paragraph wrappers.
                while (start < end && offset + start in blockBreaks) start++
                while (end > start && offset + end - 1 in blockBreaks) end--
            }
            val slice = row.subSequence(start, end)
            val content = if (marker != null || rows.size > 1) {
                slice.flatMapAnnotations { if (it.tag in listItemTags) emptyList() else listOf(it) }
            } else {
                slice
            }
            val parts = content.splitByAnnotation(contentTags).stackedParts(
                afterBlock = marker == null && index > 0 && offset in blockBreaks,
                beforeBlock = marker == null && index < rows.lastIndex,
            )
            for ((partIndex, part) in parts.withIndex()) {
                if (marker == null) {
                    add(part)
                } else {
                    // All parts share the indentation, but only the first displays the marker.
                    add(buildAnnotatedString {
                        append(part)
                        addStringAnnotation(
                            tag = marker.tag,
                            annotation = if (partIndex == 0) marker.item else "",
                            start = 0,
                            end = length,
                        )
                    })
                }
            }
            offset += row.length
        }
    }
}

private fun List<AnnotatedString>.stackedParts(
    afterBlock: Boolean,
    beforeBlock: Boolean
): List<AnnotatedString> {
    if (size == 1 && !afterBlock && !beforeBlock) return this
    return mapIndexedNotNull { index, part ->
        if (part.text == " ") return@mapIndexedNotNull null
        // A stacked widget already breaks the line once. A separate <br> between lists still
        // occupies its own line, whereas a structural newline between two images does not.
        val startsRow = if (index == 0) afterBlock else !this[index - 1].endsWith('\n')
        val start = if (startsRow && part.startsWith('\n')) 1 else 0
        val endsRow = index < lastIndex || beforeBlock || part.all { it == '\n' }
        val end = if (endsRow && part.endsWith('\n')) part.length - 1 else part.length
        if (start > end) null else part.subSequence(start, end)
    }
}

/**
 * Splits the annotated string into a list of annotated substrings based on the specified list of tags.
 * The tags are processed in the order they appear in the list, and the result of each tag processing is used as the input for the next tag processing.
 *
 * @param tags The list of tags to split the annotated string by, in order of priority.
 */
fun AnnotatedString.splitByAnnotation(tags: List<String>): List<AnnotatedString> =
    when (tags.size) {
        0 -> listOf(this)
        1 -> splitByAnnotation(tags.first())
        else -> {
            tags.fold(listOf(this)) { acc, tag ->
                acc.flatMap { annotatedString ->
                    annotatedString.splitByAnnotation(tag)
                }
            }.toList()
        }
    }


/**
 * It is assumed that the annotations are in ascending order.
 * When annotations overlap or cover each other,the following rules are applied:
 * - If an annotation is fully covered by a previous annotation, they are merged into a single annotation.
 * - If an annotation partially overlaps with a previous annotation, the string is split at the start
 *   of the overlapping portion, and each annotation is applied to its respective part.
 *
 * @param tag The tag to split the annotated string by.
 */
fun AnnotatedString.splitByAnnotation(tag: String): List<AnnotatedString> {
    if (isEmpty()) {
        return listOf(this)
    }

    // +1 to including annotation at last
    val ranges = getStringAnnotations(tag, 0, length + 1)

    if (ranges.isEmpty()) {
        return listOf(this)
    }


    return sequence {
        var index = 0
        for (range in ranges) {
            if (index < range.start) {
                yield(subSequence(index, range.start))
            } else if (index > range.end || (index == range.end && range.start != range.end)) {
                // An empty range behind the cursor was already covered by its parent.
                continue
            }
            // Yield the substring for the current range, starting from the maximum of the current index
            // and the range start to handle the partially overlapping case
            yield(subSequence(maxOf(range.start, index), range.end))
            index = range.end
        }

        // Yield the remaining substring after the last range if there is any
        if (index < length) {
            yield(subSequence(index, length))
        }
    }.toList()
}

fun AnnotatedString.sortAnnotations(
    comparator: Comparator<AnnotatedString.Range<String>> = Comparator { o1, o2 ->
        if (o1.start != o2.start) {
            o1.start.compareTo(o2.start)
        } else {
            o1.end.compareTo(o2.end)

        }
    }
): AnnotatedString = buildAnnotatedString {
    append(AnnotatedString(text, spanStyles, paragraphStyles))
    getStringAnnotations(0, length + 1).sortedWith(comparator).forEach {
        addStringAnnotation(it.tag, it.item, it.start, it.end)
    }
}
