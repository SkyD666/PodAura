package com.skyd.podaura.model.repository.feed

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.skyd.fundation.config.Const
import com.skyd.fundation.config.FEED_ICON_DIR
import com.skyd.fundation.ext.isFile
import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.DEFAULT_FEED_GROUP_ID
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRefreshResult
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction.CLEAR_ARTICLES
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction.DELETE_FEED
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction.DELETE_GROUP
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.ext.flowOf
import com.skyd.podaura.ext.get
import com.skyd.podaura.ext.isNetworkUrl
import com.skyd.podaura.ext.put
import com.skyd.podaura.model.bean.article.ArticleDeleteResult
import com.skyd.podaura.model.bean.article.NewArticle
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.feed.FeedViewBean
import com.skyd.podaura.model.bean.group.GroupVo
import com.skyd.podaura.model.bean.group.GroupWithFeedCount
import com.skyd.podaura.model.db.AppDatabase
import com.skyd.podaura.model.db.dao.playlist.PlaylistDao.Companion.ORDER_DELTA
import com.skyd.podaura.model.preference.appearance.feed.FeedDefaultGroupExpandPreference
import com.skyd.podaura.model.preference.behavior.feed.HideEmptyDefaultPreference
import com.skyd.podaura.model.preference.behavior.feed.HideMutedFeedPreference
import com.skyd.podaura.model.preference.data.delete.KeepArticlesWithDownloadTasksPreference
import com.skyd.podaura.model.preference.data.delete.KeepFavoriteArticlesPreference
import com.skyd.podaura.model.preference.data.delete.KeepPlaylistArticlesPreference
import com.skyd.podaura.model.preference.data.delete.KeepUnreadArticlesPreference
import com.skyd.podaura.model.repository.BaseRepository
import com.skyd.podaura.model.repository.article.ArticleRepository.RefreshFeedsException
import com.skyd.podaura.model.repository.article.DownloadArticleProtectionResolver
import com.skyd.podaura.model.repository.article.IArticleRepository
import com.skyd.podaura.model.repository.feed.sheet.IFeedSheetRepository
import com.skyd.podaura.ui.notification.ArticleUpdatedManager
import io.ktor.http.Url
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.Json
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import okio.use
import org.jetbrains.compose.resources.getString
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.default_feed_group
import podaura.shared.generated.resources.feed_screen_name

class FeedRepository(
    private val database: AppDatabase,
    private val dataStore: DataStore<Preferences>,
    private val rssHelper: RssHelper,
    private val pagingConfig: PagingConfig,
    feedSheetRepository: IFeedSheetRepository,
    reorder: ReorderFeedRepository,
    private val downloadArticleProtectionResolver: DownloadArticleProtectionResolver,
    private val articleRepo: IArticleRepository,
    private val refreshes: FeedRefreshCoordinator,
) : BaseRepository(), IFeedRepository, IFeedSheetRepository by feedSheetRepository {
    private val groupDao = database.groupDao()
    private val feedDao = database.feedDao()
    private val articleDao = database.articleDao()
    private val queries = FeedQueries(feedDao)
    private val editor = FeedEditor(
        database = database,
        queries = queries,
        reorder = reorder,
        fetch = rssHelper::searchFeed,
    )

    override suspend fun query(query: FeedQuery) = queries.query(query)

    override suspend fun add(url: String, changes: FeedChanges, allowPartial: Boolean) =
        editor.add(url = url, changes = changes, allowPartial = allowPartial)

    override suspend fun edit(url: String, changes: FeedChanges, allowPartial: Boolean) =
        editor.edit(url = url, changes = changes, allowPartial = allowPartial)

    override suspend fun reorderFeed(url: String, position: Int) = editor.reorderFeed(url, position)

    val refreshing = refreshes.refreshing

    override suspend fun refresh(
        target: FeedTarget?,
        full: Boolean,
        includeMuted: Boolean,
    ): FeedRefreshResult? {
        var count = 0
        val failures = try {
            if (target == null) {
                refreshes.run(
                    feedUrls = {
                        val urls = if (includeMuted) {
                            feedDao.getAllFeedUrl()
                        } else {
                            feedDao.getAllUnmutedFeedUrl()
                        }
                        count = urls.size
                        urls
                    },
                    full = full,
                ) { urls ->
                    articleRepo.refreshArticleList(feedUrls = urls, full = full).collect()
                }
            } else {
                val urls = target.urlsToRefresh(includeMuted) ?: return null
                count = urls.size
                if (urls.isNotEmpty()) {
                    articleRepo.refreshArticleList(feedUrls = urls, full = full).collect()
                }
            }
            emptyList()
        } catch (error: RefreshFeedsException) {
            error.failedUrls
        }
        return FeedRefreshResult(feedCount = count, failedUrls = failures)
    }

    private suspend fun FeedTarget.urlsToRefresh(includeMuted: Boolean): List<String>? =
        database.withReadTransaction {
            if (!exists()) return@withReadTransaction null
            val url = feedUrl
            when {
                url == null -> feedDao.getFeedUrlsByGroupId(
                    groupId = groupId.storedGroupId(),
                    includeMuted = includeMuted,
                )

                includeMuted || feedDao.getFeed(url)?.mute == false -> listOf(url)
                else -> emptyList()
            }
        }

    private suspend fun FeedTarget.exists(): Boolean {
        val url = feedUrl
        val id = groupId
        return when {
            url != null -> id == null && url.isNotBlank() && feedDao.containsByUrl(url) != 0
            id.isNullOrBlank() -> false
            else -> id == DEFAULT_FEED_GROUP_ID || groupDao.getGroupByIdOrNull(id) != null
        }
    }

    suspend fun refreshAll(onStarted: suspend () -> Unit): Boolean =
        refreshUnmuted(onStarted = onStarted, order = { it })

    internal suspend fun refreshAllOrJoin(
        order: suspend (List<String>) -> List<String> = { it },
    ) {
        refreshUnmuted(onStarted = null, order = order)
    }

    private suspend fun refreshUnmuted(
        onStarted: (suspend () -> Unit)?,
        order: suspend (List<String>) -> List<String>,
    ): Boolean = refreshes.run(
        feedUrls = feedDao::getAllUnmutedFeedUrl,
        onStarted = onStarted
    ) { urls ->
        articleRepo.refreshArticleList(feedUrls = order(urls), full = false).collect()
    }

    fun allGroupCollapsed(): Flow<Boolean> = combine(
        groupDao.existsExpandedGroup(),
        dataStore.flowOf(FeedDefaultGroupExpandPreference),
    ) { existsExpandedGroup, defaultGroupExpanded ->
        existsExpandedGroup == 0 && !defaultGroupExpanded
    }.flowOn(Dispatchers.IO)

    fun observeFilterGroups(): Flow<List<GroupWithFeedCount>> = combine(
        groupDao.observeAllGroups(),
        groupDao.observeFeedCounts(),
        dataStore.flowOf(HideEmptyDefaultPreference),
    ) { groups, counts, hideEmptyDefault ->
        val countsByGroupId = counts.associateBy { it.groupId }
        val defaultCount = countsByGroupId[null]
        buildList {
            if (!hideEmptyDefault || (defaultCount?.feedCount ?: 0) > 0) {
                add(
                    GroupWithFeedCount(
                        group = GroupVo.DefaultGroup,
                        feedCount = defaultCount?.feedCount ?: 0,
                        mutedFeedCount = defaultCount?.mutedCount ?: 0,
                    )
                )
            }
            groups.forEach { group ->
                val groupCount = countsByGroupId[group.groupId]
                add(
                    GroupWithFeedCount(
                        group = group.toVo(),
                        feedCount = groupCount?.feedCount ?: 0,
                        mutedFeedCount = groupCount?.mutedCount ?: 0,
                    )
                )
            }
        }
    }.flowOn(Dispatchers.IO)

    private data class FeedPagingQuery(
        val defaultGroupExpand: Boolean,
        val hideEmptyDefault: Boolean,
        val hideMutedFeed: Boolean,
        val selectedGroupId: String?,
    )

    fun requestGroupAnyPaging(
        selectedGroupId: Flow<String?> = flowOf(null),
    ): Flow<PagingData<Any>> = combine(
        dataStore.flowOf(FeedDefaultGroupExpandPreference),
        dataStore.flowOf(HideEmptyDefaultPreference),
        dataStore.flowOf(HideMutedFeedPreference),
        selectedGroupId,
        refreshes.joinedRefreshes,
    ) { defaultGroupExpand, hideEmptyDefault, hideMutedFeed, groupId, _ ->
        FeedPagingQuery(
            defaultGroupExpand = defaultGroupExpand,
            hideEmptyDefault = hideEmptyDefault,
            hideMutedFeed = hideMutedFeed,
            selectedGroupId = groupId,
        )
    }.flatMapLatest { query ->
        val filterGroupId = query.selectedGroupId
        if (filterGroupId != null) {
            Pager(pagingConfig) {
                feedDao.getFeedViewPagingSourceInGroup(
                    groupId = filterGroupId.storedGroupId(),
                    hideMutedFeed = query.hideMutedFeed,
                )
            }.flow.map { pagingData ->
                pagingData.map<FeedViewBean, Any> { it }
            }
        } else {
            Pager(pagingConfig) {
                groupDao.getGroupsAndFeeds(
                    defaultGroupIsExpanded = query.defaultGroupExpand,
                    hideEmptyDefaultGroup = query.hideEmptyDefault,
                    hideMutedFeed = query.hideMutedFeed,
                )
            }.flow.map { pagingData ->
                pagingData.map { entity ->
                    entity.feed ?: GroupWithFeedCount(
                        group = entity.group?.toVo() ?: GroupVo.DefaultGroup,
                        feedCount = entity.feedCount,
                        mutedFeedCount = entity.mutedFeedCount,
                    )
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    fun requestGroupAnyList(): Flow<List<Any>> = combine(
        groupDao.getGroupWithFeeds(),
        feedDao.getFeedsInDefaultGroup(),
        dataStore.flowOf(HideMutedFeedPreference),
    ) { groupList, defaultFeeds, hideMute ->
        mutableListOf<Any>().apply {
            add(GroupVo.DefaultGroup)
            addAll(defaultFeeds.run { if (hideMute) filter { !it.feed.mute } else this })
            groupList.forEach { group ->
                add(group.group.toVo())
                addAll(group.feeds.run { if (hideMute) filter { !it.feed.mute } else this })
            }
        }
    }.flowOn(Dispatchers.IO)

    fun requestAllFeedList(): Flow<List<FeedBean>> = feedDao.getAllFeedList()
        .map { list -> list.sortedBy { it.title } }
        .flowOn(Dispatchers.IO)

    fun clearGroupArticles(groupId: String): Flow<ArticleDeleteResult> = flow {
        val keep = resolveProtection(ArticleProtection())
        val downloadProtectedArticleIds =
            downloadArticleProtectionResolver.getProtectedArticleIds(
                enabled = keep.keepDownloads == true,
            )
        val result = articleDao.deleteArticlesInGroup(
            groupId = groupId.storedGroupId(),
            keepPlaylistArticles = keep.keepPlaylist == true,
            keepUnread = keep.keepUnread == true,
            keepFavorite = keep.keepFavorite == true,
            downloadProtectedArticleIds = downloadProtectedArticleIds,
        )
        emit(result)
    }

    fun deleteGroup(groupId: String): Flow<Int> = flow {
        if (groupId == GroupVo.DEFAULT_GROUP_ID) {
            emit(0)
        } else {
            val (deleted, orphanedIcons) = database.withWriteTransaction {
                val icons = feedDao.getFeedsInGroup(listOf(groupId))
                    .mapNotNull { it.feed.customIcon }
                    .distinct()
                val removed = groupDao.removeGroupWithFeed(groupId)
                removed to icons.filter { feedDao.containsByCustomIcon(it) == 0 }
            }
            orphanedIcons.forEach(::tryDeleteFeedIconFile)
            emit(deleted)
        }
    }.flowOn(Dispatchers.IO)

    fun renameGroup(groupId: String, name: String): Flow<GroupVo> = flow {
        if (groupId == GroupVo.DEFAULT_GROUP_ID) {
            emit(GroupVo.DefaultGroup)
        } else {
            groupDao.renameGroup(groupId, name)
            emit(groupDao.getGroupById(groupId).toVo())
        }
    }.flowOn(Dispatchers.IO)

    fun moveGroupFeedsTo(fromGroupId: String, toGroupId: String): Flow<Int> = flow {
        val realFromGroupId = if (fromGroupId == GroupVo.DEFAULT_GROUP_ID) null else fromGroupId
        val realToGroupId = if (toGroupId == GroupVo.DEFAULT_GROUP_ID) null else toGroupId
        emit(groupDao.moveGroupFeedsTo(realFromGroupId, realToGroupId))
    }.flowOn(Dispatchers.IO)

    fun getFeedViewsByGroupId(groupId: String?) = flow {
        emit(feedDao.getFeedsByGroupId(groupId))
    }.flowOn(Dispatchers.IO)

    fun setFeed(
        url: String,
        groupId: String?,
        nickname: String?,
        onSaving: suspend () -> Unit = {},
    ): Flow<FeedViewBean> = flow {
        val realNickname = if (nickname.isNullOrBlank()) null else nickname
        val realGroupId =
            if (groupId.isNullOrBlank() || groupId == GroupVo.DEFAULT_GROUP_ID) null else groupId
        val oldFeed = feedDao.getFeed(url)
        val feedWithArticleBean = rssHelper.searchFeed(url = url).run {
            copy(
                feed = feed.copy(
                    groupId = realGroupId,
                    nickname = realNickname,
                    orderPosition = oldFeed?.orderPosition
                        ?: (feedDao.getMaxOrder(realGroupId) + ORDER_DELTA)
                )
            )
        }
        currentCoroutineContext().ensureActive()
        onSaving()
        saveFeedAndDispatchUpdates { feedDao.setFeedWithArticle(feedWithArticleBean) }
        emit(feedDao.getFeedView(url))
    }.flowOn(Dispatchers.IO)

    fun changeGroupExpanded(groupId: String?, expanded: Boolean): Flow<Unit> = flow {
        if (groupId == null || groupId == GroupVo.DEFAULT_GROUP_ID) {
            dataStore.put(
                FeedDefaultGroupExpandPreference.key,
                value = expanded,
            )
        } else {
            groupDao.changeGroupExpanded(groupId, expanded)
        }
        emit(Unit)
    }.flowOn(Dispatchers.IO)

    override suspend fun markRead(target: FeedTarget): Int? = database.withWriteTransaction {
        if (!target.exists()) return@withWriteTransaction null
        val url = target.feedUrl
        if (url != null) {
            articleDao.readAllInFeed(url)
        } else {
            articleDao.readAllInGroup(target.groupId.storedGroupId())
        }
    }

    fun readAllInGroup(groupId: String?): Flow<Int> = flow {
        emit(articleDao.readAllInGroup(groupId.storedGroupId()))
    }.flowOn(Dispatchers.IO)

    fun muteFeedsInGroup(groupId: String?, mute: Boolean): Flow<Int> = flow {
        val realGroupId = if (groupId == GroupVo.DefaultGroup.groupId) null else groupId
        emit(feedDao.muteFeedsInGroup(realGroupId, mute))
    }.flowOn(Dispatchers.IO)

    fun collapseAllGroup(collapse: Boolean): Flow<Int> = flow {
        dataStore.put(FeedDefaultGroupExpandPreference.key, !collapse)
        emit(groupDao.collapseAllGroup(collapse) + 1)
    }.flowOn(Dispatchers.IO)

    override suspend fun articleProtection(): ArticleProtection =
        resolveProtection(ArticleProtection())

    private suspend fun resolveProtection(overrides: ArticleProtection): ArticleProtection {
        val values = dataStore.data.first()
        return ArticleProtection(
            keepUnread = overrides.keepUnread ?: values[KeepUnreadArticlesPreference],
            keepFavorite = overrides.keepFavorite ?: values[KeepFavoriteArticlesPreference],
            keepPlaylist = overrides.keepPlaylist ?: values[KeepPlaylistArticlesPreference],
            keepDownloads = overrides.keepDownloads
                ?: values[KeepArticlesWithDownloadTasksPreference],
        )
    }

    private data class RemovalContext(
        val defaultGroupName: String,
        val defaultFeedName: String,
        val keep: ArticleProtection?,
        val downloadProtectedArticleIds: Set<String>,
    )

    private suspend fun removalContext(request: FeedRemovalRequest): RemovalContext {
        val keep = if (request.action == CLEAR_ARTICLES) resolveProtection(request.keep) else null
        val protectedDownloads = if (keep?.keepDownloads == true) {
            downloadArticleProtectionResolver.getProtectedArticleIds(enabled = true).toHashSet()
        } else {
            emptySet()
        }
        return RemovalContext(
            defaultGroupName = getString(Res.string.default_feed_group),
            defaultFeedName = getString(Res.string.feed_screen_name),
            keep = keep,
            downloadProtectedArticleIds = protectedDownloads,
        )
    }

    override suspend fun previewRemoval(request: FeedRemovalRequest): FeedRemovalPreview? {
        if (!request.hasValidOptions()) return null
        val context = removalContext(request)
        return database.withReadTransaction { planRemoval(request = request, context = context)?.preview }
    }

    override suspend fun executeRemoval(preview: FeedRemovalPreview): Boolean {
        if (!preview.request.hasValidOptions()) return false
        val context = removalContext(preview.request)
        val orphanedIcons = database.withWriteTransaction<List<String>?> {
            val plan = planRemoval(request = preview.request, context = context)
                ?: return@withWriteTransaction null
            if (plan.preview != preview) return@withWriteTransaction null
            val request = preview.request
            when (request.action) {
                CLEAR_ARTICLES -> {
                    val removed = articleDao.deleteCandidateArticles(
                        candidateArticleIds = plan.articleIds,
                        downloadProtectedArticleIds = emptyList(),
                    )
                    check(removed.deletedCount == preview.articleCount)
                }

                DELETE_FEED -> check(feedDao.removeFeed(checkNotNull(request.target.feedUrl)) == 1)
                DELETE_GROUP -> {
                    val id = checkNotNull(request.target.groupId)
                    if (request.moveToGroupId != null) {
                        val moved = groupDao.moveGroupFeedsTo(
                            fromGroupId = id,
                            toGroupId = request.moveToGroupId.storedGroupId(),
                        )
                        check(moved == preview.feedCount)
                        check(groupDao.innerRemoveGroup(id) == 1)
                    } else {
                        check(groupDao.removeGroupWithFeed(id) == preview.feedCount)
                    }
                }
            }
            plan.icons.filter { feedDao.containsByCustomIcon(it) == 0 }
        } ?: return false
        // Touch files only after a successful commit. A stale preview must never discard an icon.
        if (orphanedIcons.isNotEmpty()) {
            withContext(Dispatchers.IO) { orphanedIcons.forEach(::tryDeleteFeedIconFile) }
        }
        return true
    }

    private data class RemovalPlan(
        val preview: FeedRemovalPreview,
        val articleIds: List<String>,
        val icons: List<String>,
    )

    private fun FeedRemovalRequest.hasValidOptions(): Boolean = when (action) {
        CLEAR_ARTICLES -> moveToGroupId == null
        DELETE_FEED -> target.feedUrl != null && moveToGroupId == null && keep == ArticleProtection()
        DELETE_GROUP -> target.groupId != null &&
                target.groupId != DEFAULT_FEED_GROUP_ID &&
                target.groupId != moveToGroupId &&
                keep == ArticleProtection()
    }

    private suspend fun planRemoval(
        request: FeedRemovalRequest,
        context: RemovalContext,
    ): RemovalPlan? {
        val target = resolveRemovalTarget(target = request.target, context = context) ?: return null
        val moveToGroupId = request.moveToGroupId

        return when {
            request.action == CLEAR_ARTICLES -> {
                val keep = checkNotNull(context.keep)
                target.buildRemovalPlan(
                    request = request,
                    articleIds = deletableIds(
                        target = request.target,
                        keep = keep,
                        downloadProtectedArticleIds = context.downloadProtectedArticleIds,
                    ),
                    keep = keep,
                )
            }

            moveToGroupId != null -> target.buildRemovalPlan(
                request = request,
                articleIds = emptyList(),
                moveToGroupName = groupName(id = moveToGroupId, defaultGroupName = context.defaultGroupName)
                    ?: return null,
            )

            else -> target.buildRemovalPlan(
                request = request,
                articleIds = deletableIds(
                    target = request.target,
                    keep = null,
                    downloadProtectedArticleIds = emptySet(),
                ),
                icons = target.members.mapNotNull { it.feed.customIcon }.distinct(),
            )
        }
    }

    private fun RemovalTarget.buildRemovalPlan(
        request: FeedRemovalRequest,
        articleIds: List<String>,
        keep: ArticleProtection? = null,
        moveToGroupName: String? = null,
        icons: List<String> = emptyList(),
    ): RemovalPlan {
        val preview = FeedRemovalPreview(
            request = request,
            targetName = name,
            feedCount = members.size,
            articleCount = articleIds.size,
            protectedCount = if (keep != null) {
                members.sumOf { it.articleCount } - articleIds.size
            } else {
                0
            },
            moveToGroupName = moveToGroupName,
            keep = keep,
            fingerprint = fingerprint(request = request, members = members, articleIds = articleIds),
        )
        return RemovalPlan(preview = preview, articleIds = articleIds, icons = icons)
    }

    private data class RemovalTarget(val name: String, val members: List<FeedViewBean>)

    private suspend fun groupName(id: String, defaultGroupName: String): String? = when {
        id.isBlank() -> null
        id == DEFAULT_FEED_GROUP_ID -> defaultGroupName
        else -> groupDao.getGroupByIdOrNull(id)?.name
    }

    private suspend fun resolveRemovalTarget(
        target: FeedTarget,
        context: RemovalContext,
    ): RemovalTarget? {
        val url = target.feedUrl
        if (url != null) {
            if (url.isBlank() || target.groupId != null) return null
            val members = feedDao.getFeedsIn(listOf(url))
            val feed = members.singleOrNull()?.feed ?: return null
            return RemovalTarget(
                name = feed.displayName(defaultFeedName = context.defaultFeedName),
                members = members,
            )
        }
        val id = target.groupId ?: return null
        val name = groupName(id = id, defaultGroupName = context.defaultGroupName) ?: return null
        return RemovalTarget(name = name, members = feedDao.getFeedsByGroupId(id.storedGroupId()))
    }

    private fun FeedBean.displayName(defaultFeedName: String): String {
        val name = nickname?.takeIf(String::isNotBlank) ?: title?.takeIf(String::isNotBlank)
        // Keep embedded addresses intact so a caller can redact the entire link, including its query.
        if (name != null && name != url) return name
        return runCatching { Url(url).host }.getOrNull()?.takeIf(String::isNotBlank)
            ?: defaultFeedName
    }

    private suspend fun deletableIds(
        target: FeedTarget,
        keep: ArticleProtection?,
        downloadProtectedArticleIds: Set<String>,
    ): List<String> {
        val url = target.feedUrl
        val ids = if (url != null) {
            articleDao.getArticleIdsToDeleteInFeed(
                feedUrl = url,
                keepPlaylistArticles = keep?.keepPlaylist == true,
                keepUnread = keep?.keepUnread == true,
                keepFavorite = keep?.keepFavorite == true,
            )
        } else {
            articleDao.getArticleIdsToDeleteInGroup(
                groupId = target.groupId.storedGroupId(),
                keepPlaylistArticles = keep?.keepPlaylist == true,
                keepUnread = keep?.keepUnread == true,
                keepFavorite = keep?.keepFavorite == true,
            )
        }
        if (downloadProtectedArticleIds.isEmpty() || ids.isEmpty()) return ids
        return ids.filterNot { it in downloadProtectedArticleIds }
    }

    // Equal counts can hide a different set of subscriptions or articles. Keep only a digest.
    private fun fingerprint(
        request: FeedRemovalRequest,
        members: List<FeedViewBean>,
        articleIds: List<String>,
    ): String {
        val sink = HashingSink.sha256(blackholeSink())
        sink.buffer().use { out ->
            out.writeUtf8(Json.encodeToString(request))
            out.writeInt(members.size)
            for (member in members.sortedBy { it.feed.url }) {
                val feed = member.feed
                out.writeUtf8(
                    Json.encodeToString(
                        listOf(feed.url, feed.groupId, feed.nickname, feed.title)
                    )
                )
            }
            for (id in articleIds.sorted()) {
                out.writeInt(id.length)
                out.writeUtf8(id)
            }
        }
        return sink.hash.hex()
    }
}

/** Once a save starts, enqueue its updates after commit even if the caller closes the screen. */
internal suspend fun saveFeedAndDispatchUpdates(save: suspend () -> List<NewArticle>) {
    currentCoroutineContext().ensureActive()
    withContext(NonCancellable) {
        val inserted = save()
        ArticleUpdatedManager.send(inserted)
    }
}

fun tryDeleteFeedIconFile(path: String?) {
    if (path != null && !path.isNetworkUrl()) {
        try {
            val icon = Path(path)
            if (icon.parent == Path(Const.FEED_ICON_DIR) && icon.isFile) {
                SystemFileSystem.delete(icon)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
