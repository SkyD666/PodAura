package com.skyd.podaura.ui.notification

import com.skyd.fundation.di.get
import com.skyd.podaura.ext.onSubList
import com.skyd.podaura.model.bean.ArticleNotificationRuleBean
import com.skyd.podaura.model.bean.article.NewArticle
import com.skyd.podaura.model.db.dao.ArticleDao
import com.skyd.podaura.model.db.dao.ArticleNotificationRuleDao
import com.skyd.podaura.model.db.dao.FeedDao
import com.skyd.podaura.model.repository.download.AutoDownloadStarter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first

object ArticleUpdatedManager {
    const val CHANNEL_ID = "articleNotification"

    private val scope = CoroutineScope(Dispatchers.IO)
    private val batcher = ArticleUpdateBatcher(scope) { articles ->
        deliverArticleUpdates(
            notify = { sendNotification(articles.map { it.articleId }) },
            download = { AutoDownloadStarter.start(articles) },
        )
    }

    internal suspend fun send(articles: List<NewArticle>) = batcher.send(articles)

    suspend fun flush() = batcher.flush()

    internal suspend fun flush(delivery: ArticleUpdateDelivery) = batcher.flush(delivery)

    fun setImmediateDelivery(enabled: Boolean) = batcher.setImmediateDelivery(enabled)

    private suspend fun sendNotification(articleIds: List<String>) {
        val articleNotificationRuleDao = get<ArticleNotificationRuleDao>()
        val articleDao = get<ArticleDao>()

        val rules = articleNotificationRuleDao.getAllArticleNotificationRules().first()
            .mapNotNull { rule -> rule.compileMatcher()?.let { rule to it } }
        if (rules.isEmpty()) return
        val matchedData = mutableListOf<Pair<String, ArticleNotificationRuleBean>>()
        articleIds.onSubList { subArticleIds ->
            val data = articleDao.getArticleWithEnclosureListByIds(subArticleIds)
            val feeds = get<FeedDao>().observeFeeds(data.map { it.article.feedUrl }.distinct())
                .first().associateBy { it.url }
            matchedData += data.mapNotNull { item ->
                val feed = feeds[item.article.feedUrl] ?: return@mapNotNull null
                val matchedRule = rules.firstOrNull { (_, matches) ->
                    matches(item, feed.groupId)
                }?.first
                matchedRule?.let { item.article.articleId to matchedRule }
            }
        }
        if (matchedData.isNotEmpty()) {
            matchedData.onSubList(step = 5000) {
                PlatformArticleNotification.sendNotification(it)
            }
        }
    }
}

internal suspend fun deliverArticleUpdates(
    notify: suspend () -> Unit,
    download: suspend () -> Unit,
) {
    var failure: Exception? = null
    for (deliver in listOf(notify, download)) {
        try {
            deliver()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (failure == null) failure = error else failure.addSuppressed(error)
        }
    }
    failure?.let { throw it }
}

expect object PlatformArticleNotification {
    suspend fun requestPermission(showSettingsIfDenied: Boolean = true)
    suspend fun sendNotification(matchedData: List<Pair<String, ArticleNotificationRuleBean>>)
}
