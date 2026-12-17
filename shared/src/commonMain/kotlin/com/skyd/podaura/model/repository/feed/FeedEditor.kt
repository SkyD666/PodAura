package com.skyd.podaura.model.repository.feed

import androidx.room3.withWriteTransaction
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedField
import com.skyd.podaura.api.model.bean.feed.FeedOverride
import com.skyd.podaura.api.model.bean.feed.FeedWriteError
import com.skyd.podaura.api.model.bean.feed.FeedWriteResult
import com.skyd.podaura.model.bean.article.NewArticle
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.feed.FeedWithArticleBean
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.dao.FeedDao
import com.skyd.podaura.model.repository.download.downloadHttpUrl
import com.skyd.podaura.ui.notification.PlatformArticleNotification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class FeedEditor(
    private val database: AppDatabase,
    private val queries: FeedQueries,
    private val reorder: ReorderFeedRepository,
    private val fetch: suspend (String) -> FeedWithArticleBean,
) {
    private val feeds = database.feedDao()

    suspend fun add(
        url: String,
        changes: FeedChanges,
        allowPartial: Boolean,
    ): FeedWriteResult {
        if (url.downloadHttpUrl() == null) return FeedWriteResult(error = FeedWriteError.INVALID_URL)
        queries.record(url)?.let { return FeedWriteResult(feed = it, error = FeedWriteError.ALREADY_SUBSCRIBED) }
        if (!allowPartial) {
            val errors = validate(changes)
            if (errors.isNotEmpty()) {
                return FeedWriteResult(error = FeedWriteError.INVALID_FIELDS, fieldErrors = errors)
            }
        }
        val fetched = try {
            fetch(url)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return FeedWriteResult(error = FeedWriteError.FETCH_FAILED)
        }
        lateinit var result: FeedWriteResult
        saveFeedAndDispatchUpdates {
            var inserted = emptyList<NewArticle>()
            result = database.withWriteTransaction {
                // Another client could have saved this same URL while it was being fetched.
                queries.record(url)?.let {
                    return@withWriteTransaction FeedWriteResult(feed = it, error = FeedWriteError.ALREADY_SUBSCRIBED)
                }
                write(
                    feed = fetched.feed.copy(url = url),
                    adding = true,
                    changes = changes,
                    allowPartial = allowPartial,
                ) { updated ->
                    inserted = feeds.setFeedWithArticle(fetched.copy(feed = updated))
                }
            }
            inserted
        }
        if (result.error == null && changes.notificationsEnabled == true) {
            PlatformArticleNotification.requestPermission()
        }
        return result
    }

    suspend fun edit(
        url: String,
        changes: FeedChanges,
        allowPartial: Boolean,
    ): FeedWriteResult {
        var replacedIcon: String? = null
        val result = database.withWriteTransaction {
            val current = feeds.getFeed(url)
                ?: return@withWriteTransaction FeedWriteResult(error = FeedWriteError.FEED_NOT_FOUND)
            write(
                feed = current,
                adding = false,
                changes = changes,
                allowPartial = allowPartial,
            ) { updated ->
                feeds.updateFeed(updated)
                val previous = current.customIcon
                if (previous != null && previous != updated.customIcon && feeds.containsByCustomIcon(previous) == 0) {
                    replacedIcon = previous
                }
            }
        }
        replacedIcon?.let { icon -> withContext(Dispatchers.IO) { tryDeleteFeedIconFile(icon) } }
        if (result.error == null && changes.notificationsEnabled == true) {
            PlatformArticleNotification.requestPermission()
        }
        return result
    }

    suspend fun reorderFeed(url: String, position: Int): FeedWriteResult =
        database.withWriteTransaction {
            val current = feeds.getFeed(url)
                ?: return@withWriteTransaction FeedWriteResult(error = FeedWriteError.FEED_NOT_FOUND)
            val ordered = feeds.getFeedUrlsByGroupId(current.groupId)
            if (position !in 1..ordered.size) {
                return@withWriteTransaction FeedWriteResult(error = FeedWriteError.INVALID_POSITION)
            }
            reorder.reorderFeed(
                groupId = current.groupId,
                fromIndex = ordered.indexOf(url),
                toIndex = position - 1,
            ).first()
            FeedWriteResult(feed = queries.record(url))
        }

    /** Validate against the same snapshot that will be committed, including group membership. */
    private suspend fun write(
        feed: FeedBean,
        adding: Boolean,
        changes: FeedChanges,
        allowPartial: Boolean,
        save: suspend (FeedBean) -> Unit,
    ): FeedWriteResult {
        val errors = validate(changes)
        val patch = changes.without(errors.keys)
        val emptyEdit = !adding && patch == FeedChanges()
        if (errors.isNotEmpty() && (!allowPartial || emptyEdit)) {
            return FeedWriteResult(error = FeedWriteError.INVALID_FIELDS, fieldErrors = errors)
        }
        if (emptyEdit) return FeedWriteResult(error = FeedWriteError.NO_CHANGES)

        val groupId = (patch.groupId ?: feed.groupId).storedGroupId()
        val order = if (adding || groupId != feed.groupId) {
            feeds.getMaxOrder(groupId) + FeedDao.ORDER_DELTA
        } else {
            feed.orderPosition
        }
        save(
            feed.copy(
                groupId = groupId,
                orderPosition = order,
                nickname = patch.nickname.applyTo(feed.nickname),
                customDescription = patch.customDescription.applyTo(feed.customDescription),
                customIcon = patch.customIcon.applyTo(feed.customIcon),
                mute = patch.muted ?: feed.mute,
                sortXmlArticlesOnUpdate = patch.sortXmlArticlesOnUpdate ?: feed.sortXmlArticlesOnUpdate,
            )
        )
        // Creation installs a default rule. Apply an explicit override before dispatching articles.
        patch.notificationsEnabled?.let { feeds.updateFeedNotificationsEnabled(feedUrl = feed.url, enabled = it) }
        return FeedWriteResult(feed = queries.record(feed.url), fieldErrors = errors)
    }

    private suspend fun validate(changes: FeedChanges): Map<FeedField, FeedWriteError> = buildMap {
        val groupId = changes.groupId.storedGroupId()
        if (groupId != null && database.groupDao().getGroupByIdOrNull(groupId) == null) {
            put(FeedField.GROUP, FeedWriteError.GROUP_NOT_FOUND)
        }
        if (changes.nickname?.value?.isBlank() == true) {
            put(FeedField.NICKNAME, FeedWriteError.INVALID_NAME)
        }
        val icon = changes.customIcon?.value
        if (icon != null && icon.downloadHttpUrl() == null) {
            put(FeedField.ICON, FeedWriteError.INVALID_URL)
        }
    }

    private fun FeedChanges.without(invalid: Set<FeedField>) = copy(
        nickname = nickname.takeUnless { FeedField.NICKNAME in invalid },
        customIcon = customIcon.takeUnless { FeedField.ICON in invalid },
        groupId = groupId.takeUnless { FeedField.GROUP in invalid },
    )

    private fun FeedOverride?.applyTo(current: String?): String? = if (this == null) current else value
}
