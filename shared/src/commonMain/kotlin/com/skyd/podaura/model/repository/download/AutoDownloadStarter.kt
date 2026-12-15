package com.skyd.podaura.model.repository.download

import co.touchlab.kermit.Logger
import com.skyd.downloader.Downloader
import com.skyd.downloader.download.DownloadConstraints
import com.skyd.fundation.di.get
import com.skyd.fundation.util.Platform
import com.skyd.fundation.util.isMac
import com.skyd.fundation.util.platform
import com.skyd.podaura.ext.onSubList
import com.skyd.podaura.model.bean.article.ArticleBean
import com.skyd.podaura.model.bean.article.EnclosureBean
import com.skyd.podaura.model.bean.article.NewArticle
import com.skyd.podaura.model.bean.download.autorule.AutoDownloadRuleBean
import com.skyd.podaura.model.db.dao.ArticleDao
import com.skyd.podaura.model.db.dao.FeedDao
import com.skyd.podaura.model.db.dao.download.AutoDownloadRuleDao
import com.skyd.podaura.model.download.ArticleDownloadSource
import com.skyd.podaura.model.download.encode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal val supportsDesktopAutoDownload: Boolean
    get() = platform.isMac || platform == Platform.Windows

internal object AutoDownloadStarter {
    suspend fun start(articles: List<NewArticle>) {
        if (platform != Platform.Android && !supportsDesktopAutoDownload) return
        val feeds = articles.filter { it.enclosures.isNotEmpty() }.groupBy { it.feedUrl }
        for ((feedUrl, added) in feeds) {
            val rule = get<AutoDownloadRuleDao>().getRuleByFeedUrl(feedUrl).first() ?: continue
            if (!rule.enabled) continue
            val selection = AutoDownloadSelection(rule)
            val articleDao = get<ArticleDao>()
            added.onSubList { batch ->
                val details = articleDao.getArticleListByIds(batch.map { it.articleId })
                selection.add(articles = batch, details = details.associateBy { it.articleId })
            }
            enqueue(
                feedUrl = feedUrl,
                media = selection.selectedMedia(),
                constraints = selection.constraints,
            )
        }
    }

    private suspend fun enqueue(
        feedUrl: String,
        media: List<EnclosureBean>,
        constraints: DownloadConstraints,
    ) {
        if (media.isEmpty()) return
        val downloader = get<Downloader>()
        var directory: String? = null
        for (attachment in media) {
            try {
                if (directory == null) {
                    directory = downloadDirectory(get<FeedDao>().getFeed(feedUrl))
                }
                downloader.enqueueAutomatic(
                    url = attachment.url,
                    path = directory,
                    metadata = ArticleDownloadSource(
                        articleId = attachment.articleId,
                        feedUrl = feedUrl
                    ).encode(),
                    constraints = constraints,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w(throwable = error, tag = "AutoDownload") {
                    "Could not enqueue media for article ${attachment.articleId}"
                }
            }
        }
    }
}

/** Keep only the ranked media across database chunks, never full episode bodies. */
internal class AutoDownloadSelection(private val rule: AutoDownloadRuleBean) {
    private data class Candidate(val updated: Long, val media: EnclosureBean)

    private val candidates = mutableListOf<Candidate>()
    private val filter = rule.filterPattern?.let { runCatching { Regex(it) }.getOrNull() }

    fun add(articles: List<NewArticle>, details: Map<String, ArticleBean>) {
        if (!rule.enabled || rule.maxDownloadCount < 0 || (rule.filterPattern != null && filter == null)) {
            return
        }
        for (inserted in articles) {
            val article = details[inserted.articleId] ?: continue
            if (filter != null && !filter.matches(article.title.orEmpty()) &&
                !filter.matches(article.description.orEmpty()) &&
                !filter.matches(article.content.orEmpty())
            ) {
                continue
            }
            val attachment = inserted.enclosures.firstDownloadableMedia() ?: continue
            candidates += Candidate(updated = article.updateAt ?: 0L, media = attachment)
        }
        if (rule.maxDownloadCount in 1 until candidates.size) {
            candidates.sortByDescending { it.updated }
            candidates.subList(rule.maxDownloadCount, candidates.size).clear()
        }
    }

    val constraints = DownloadConstraints(
        requireUnmetered = rule.requireWifi,
        requiresCharging = rule.requireCharging,
        requiresBatteryNotLow = rule.requireBatteryNotLow,
    )

    fun selectedMedia(): List<EnclosureBean> {
        candidates.sortByDescending { it.updated }
        return candidates.map { it.media }
    }
}
