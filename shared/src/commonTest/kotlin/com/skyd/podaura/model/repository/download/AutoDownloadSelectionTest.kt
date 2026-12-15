package com.skyd.podaura.model.repository.download

import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.model.bean.article.NewArticle
import com.skyd.podaura.model.bean.download.autorule.AutoDownloadRuleBean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoDownloadSelectionTest {
    private val rule = AutoDownloadRuleBean(
        feedUrl = "https://example.org/feed",
        requireWifi = true,
        requireBatteryNotLow = true,
        requireCharging = false,
        enabled = true,
        maxDownloadCount = 2,
        filterPattern = null,
    )

    private fun attachment(url: String, type: String? = null, id: String = "a") =
        EnclosureBean(articleId = id, url = url, length = 0, type = type)

    @Test
    fun choosesFirstDirectMediaInFeedOrderIgnoringNonMediaAndPlaylists() {
        val invalid = listOf(
            attachment("file:///episode.mp3"),
            attachment("https:///episode.mp3"),
            attachment("https://:8080/episode.mp3"),
            attachment("https://example.org/file.mp3", "application/pdf"),
            attachment("https://example.org/document.PDF?sig=1", "audio/mpeg"),
            attachment("https://example.org/photo.jpg", "video/mp4"),
            attachment("ftp://example.org/podcast", "audio/mpeg"),
            attachment("https://example.org/index.m3u8?token=1", "video/mp4"),
            attachment("https://example.org/playlist", "audio/x-mpegurl"),
            attachment("https://example.org/cover.png", "image/png"),
            attachment("not a URL", "audio/mpeg"),
        )
        assertNull(invalid.firstDownloadableMedia())
        val audio = attachment("https://example.org/episode.MP3?token=1", "application/octet-stream")
        val video = attachment("https://example.org/direct", "Video/MP4; charset=utf-8")
        assertEquals(audio, (invalid + audio + video).firstDownloadableMedia())
        assertEquals(video, listOf(video, audio).firstDownloadableMedia())
    }

    @Test
    fun quotaCountsOnlyMatchingMediaAndZeroDoesNotCapTheBatch() {
        val articles = (1..6).map {
            ArticleBean(
                articleId = it.toString(),
                feedUrl = rule.feedUrl,
                title = if (it == 5) "unrelated" else "Episode $it",
                updateAt = it.toLong(),
            )
        }
        val inserted = articles.map {
            val cover = attachment(url = "https://example.org/cover.png", id = it.articleId)
            val audio = attachment(url = "https://example.org/${it.articleId}.mp3", id = it.articleId)
            NewArticle(
                articleId = it.articleId,
                feedUrl = it.feedUrl,
                enclosures = if (it.articleId == "6") listOf(cover) else listOf(cover, audio),
            )
        }
        val details = articles.associateBy { it.articleId }
        fun AutoDownloadRuleBean.selectDownloads(): AutoDownloadSelection {
            val selection = AutoDownloadSelection(this)
            inserted.chunked(2).forEach { selection.add(articles = it, details = details) }
            return selection
        }
        val filtered = rule.copy(filterPattern = "Episode .*")
        val selection = filtered.selectDownloads()
        assertEquals(listOf("4", "3"), selection.selectedMedia().map { it.articleId })
        assertTrue(selection.constraints.requireUnmetered && selection.constraints.requiresBatteryNotLow)
        assertFalse(selection.constraints.requiresCharging)
        assertEquals(4, filtered.copy(maxDownloadCount = 0).selectDownloads().selectedMedia().size)
        assertTrue(rule.copy(enabled = false).selectDownloads().selectedMedia().isEmpty())
        assertTrue(rule.copy(filterPattern = "[").selectDownloads().selectedMedia().isEmpty())
    }

    @Test
    fun equalTimestampsKeepFeedOrderAndFirstMediaAcrossRepeatedEntries() {
        val articles = listOf("z", "a").map { id ->
            NewArticle(
                articleId = id,
                feedUrl = rule.feedUrl,
                enclosures = listOf(
                    attachment(url = "https://example.org/cover.png", id = id),
                    attachment(url = "https://example.org/first.mp3", id = id),
                    attachment(url = "https://example.org/next.mp3", id = id),
                ),
            )
        }
        val selection = AutoDownloadSelection(rule.copy(maxDownloadCount = 1))
        selection.add(
            articles = articles,
            details = articles.reversed().associate {
                it.articleId to ArticleBean(articleId = it.articleId, feedUrl = it.feedUrl)
            },
        )
        assertEquals(listOf(articles.first().enclosures[1]), selection.selectedMedia())
    }
}
