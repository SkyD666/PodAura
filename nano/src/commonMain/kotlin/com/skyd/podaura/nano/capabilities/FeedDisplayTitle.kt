package com.skyd.podaura.nano.capabilities

import com.fleeksoft.ksoup.Ksoup
import com.skyd.podaura.api.model.bean.feed.FeedRecord

private const val LINK_LABEL = "[link]"
private val feedLinkPattern = Regex("""[a-zA-Z][a-zA-Z0-9+.-]*://[^\s<>"]+""")
private val trailingAsciiPunctuation = setOf('.', ',', ';', ':', '!', '?', '\'')

internal fun FeedRecord.displayTitle() =
    (nickname?.takeIf(String::isNotBlank) ?: title).orEmpty().plainFeedText().takeFeedText(200)

internal fun String.plainFeedText(): String = Ksoup.parse(take(16_384)).text()

// Keep whole links on local cards, counting each as its model placeholder.
internal fun String.takeFeedText(limit: Int): String {
    if (length <= limit) return this
    var end = limit
    for (range in feedLinkRanges(this)) {
        if (range.first >= end) break
        val remaining = (end - range.first - LINK_LABEL.length).coerceAtLeast(0)
        end = range.last + 1 + remaining
    }
    return take(end)
}

/** Only for subscription metadata sent to the model. */
internal fun String.toModelFeedText(limit: Int = 200): String {
    val ranges = feedLinkRanges(this)
    if (ranges.isEmpty()) return take(limit)
    return buildString {
        var cursor = 0
        for (range in ranges) {
            if (range.first > cursor) append(this@toModelFeedText, cursor, range.first)
            append(LINK_LABEL)
            cursor = range.last + 1
        }
        if (cursor < this@toModelFeedText.length) {
            append(this@toModelFeedText, cursor, this@toModelFeedText.length)
        }
    }.take(limit)
}

private fun feedLinkRanges(text: String): List<IntRange> = feedLinkPattern.findAll(text)
    .mapNotNull { match ->
        val start = match.range.first
        var end = match.range.last
        while (end >= start) {
            val ch = text[end]
            val unmatchedClosing = when (ch) {
                ')' -> text.countIn(start..end, '(') < text.countIn(start..end, ')')
                ']' -> text.countIn(start..end, '[') < text.countIn(start..end, ']')
                '}' -> text.countIn(start..end, '{') < text.countIn(start..end, '}')
                else -> false
            }
            if (ch in trailingAsciiPunctuation || unmatchedClosing) {
                end--
            } else {
                break
            }
        }
        val schemeEnd = text.indexOf("://", startIndex = start)
        if (schemeEnd >= 0 && end >= schemeEnd + 3) start..end else null
    }
    .toList()

private fun String.countIn(range: IntRange, target: Char): Int {
    var count = 0
    for (index in range) {
        if (this[index] == target) count++
    }
    return count
}
