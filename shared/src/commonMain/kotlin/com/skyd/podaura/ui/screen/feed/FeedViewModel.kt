package com.skyd.podaura.ui.screen.feed

import androidx.lifecycle.viewModelScope
import androidx.paging.cachedIn
import com.skyd.mvi.AbstractMviViewModel
import com.skyd.podaura.ext.cancellableTask
import com.skyd.podaura.ext.catchMap
import com.skyd.podaura.ext.flatMapFirst
import com.skyd.podaura.ext.startWith
import com.skyd.podaura.model.bean.feed.FeedViewBean
import com.skyd.podaura.model.repository.article.IArticleRepository
import com.skyd.podaura.model.repository.feed.FeedRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapConcat
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class FeedViewModel(
    private val feedRepo: FeedRepository,
    private val articleRepo: IArticleRepository,
) : AbstractMviViewModel<FeedIntent, FeedState, FeedEvent>() {

    private val selectedGroupFilterId = MutableStateFlow<String?>(null)

    override val viewState: StateFlow<FeedState>

    init {
        val initialVS = FeedState.initial()

        viewState = merge(
            // The UI's first Init can arrive before the shared intent flow has subscribers.
            // Start loading from the state pipeline itself, once per ViewModel.
            flowOf(FeedIntent.Init),
            intentFlow.filterNot { it is FeedIntent.Init }
        )
            .toFeedPartialStateChangeFlow()
            .debugLog("FeedPartialStateChange")
            .sendSingleEvent()
            .scan(initialVS) { vs, change -> change.reduce(vs) }
            .combine(feedRepo.refreshing) { state, refreshing ->
                state.copy(refreshAllFeedsInProgress = refreshing)
            }
            .debugLog("ViewState")
            .toState(initialVS.copy(refreshAllFeedsInProgress = feedRepo.refreshing.value))
    }

    private fun Flow<FeedPartialStateChange>.sendSingleEvent(): Flow<FeedPartialStateChange> {
        return onEach { change ->
            val event = when (change) {
                is FeedPartialStateChange.AddFeed.Cancelled ->
                    FeedEvent.AddFeedResultEvent.Cancelled(change.url)

                is FeedPartialStateChange.AddFeed.Success ->
                    FeedEvent.AddFeedResultEvent.Success(change.feed)

                is FeedPartialStateChange.AddFeed.Failed ->
                    FeedEvent.AddFeedResultEvent.Failed(change.msg)

                is FeedPartialStateChange.RefreshFeed.Success ->
                    FeedEvent.RefreshFeedResultEvent.Success(change.feeds)

                is FeedPartialStateChange.RefreshFeed.Failed ->
                    FeedEvent.RefreshFeedResultEvent.Failed(change.msg)

                is FeedPartialStateChange.RefreshAllFeeds.Started ->
                    FeedEvent.RefreshAllFeedsResultEvent.Started

                is FeedPartialStateChange.RefreshAllFeeds.Failed ->
                    FeedEvent.RefreshAllFeedsResultEvent.Failed(change.msg)

                is FeedPartialStateChange.FeedList.Failed ->
                    FeedEvent.InitFeetListResultEvent.Failed(change.msg)

                is FeedPartialStateChange.CreateGroup.Failed ->
                    FeedEvent.CreateGroupResultEvent.Failed(change.msg)

                is FeedPartialStateChange.ClearGroupArticles.Failed ->
                    FeedEvent.ClearGroupArticlesResultEvent.Failed(change.msg)

                is FeedPartialStateChange.ClearGroupArticles.Success ->
                    FeedEvent.ClearGroupArticlesResultEvent.Success(change.result)

                is FeedPartialStateChange.DeleteGroup.Failed ->
                    FeedEvent.DeleteGroupResultEvent.Failed(change.msg)

                is FeedPartialStateChange.MoveFeedsToGroup.Failed ->
                    FeedEvent.MoveFeedsToGroupResultEvent.Failed(change.msg)

                is FeedPartialStateChange.EditGroup.Success ->
                    FeedEvent.EditGroupResultEvent.Success(change.group)

                is FeedPartialStateChange.EditGroup.Failed ->
                    FeedEvent.EditGroupResultEvent.Failed(change.msg)

                is FeedPartialStateChange.ReadAll.Success ->
                    FeedEvent.ReadAllResultEvent.Success(change.feeds)

                is FeedPartialStateChange.ReadAll.Failed ->
                    FeedEvent.ReadAllResultEvent.Failed(change.msg)

                is FeedPartialStateChange.MuteFeedsInGroup.Failed ->
                    FeedEvent.MuteFeedsInGroupResultEvent.Failed(change.msg)

                is FeedPartialStateChange.CollapseAllGroup.Failed ->
                    FeedEvent.CollapseAllGroupResultEvent.Failed(change.msg)

                else -> return@onEach
            }
            sendEvent(event)
        }
    }

    private fun Flow<FeedIntent>.toFeedPartialStateChangeFlow(): Flow<FeedPartialStateChange> {
        return merge(
            filterIsInstance<FeedIntent.Init>().flatMapConcat {
                val groupsFlow = feedRepo.requestGroups().cachedIn(viewModelScope)
                val listFlow = feedRepo.requestGroupAnyPaging(selectedGroupFilterId)
                    .cachedIn(viewModelScope)
                combine(
                    feedRepo.allGroupCollapsed(),
                    feedRepo.observeFilterGroups().onEach { filterGroups ->
                        val current = selectedGroupFilterId.value
                        if (current != null && filterGroups.none { it.group.groupId == current }) {
                            selectedGroupFilterId.value = null
                        }
                    },
                    flowOf(groupsFlow),
                    flowOf(listFlow),
                ) { allGroupCollapsed, filterGroups, groups, list ->
                    FeedPartialStateChange.FeedList.Success(
                        allGroupCollapsed = allGroupCollapsed,
                        groups = groups,
                        filterGroups = filterGroups,
                        dataPagingDataFlow = list,
                    )
                }.startWith(FeedPartialStateChange.FeedList.Loading)
                    .catchMap { FeedPartialStateChange.FeedList.Failed(it.message.orEmpty()) }
            },
            addFeedChanges { intent, onSaving ->
                feedRepo.setFeed(
                    url = intent.url,
                    nickname = intent.nickname,
                    groupId = intent.group.groupId,
                    onSaving = onSaving,
                )
            },
            filterIsInstance<FeedIntent.OnEditFeedDialog>().flatMapConcat { intent ->
                flowOf(FeedPartialStateChange.OnEditFeedDialog(intent.feedUrl))
            },
            filterIsInstance<FeedIntent.OnEditGroupDialog>().flatMapConcat { intent ->
                flowOf(FeedPartialStateChange.OnEditGroupDialog(intent.group))
            },
            filterIsInstance<FeedIntent.ReadAllInGroup>().flatMapConcat { intent ->
                feedRepo.readAllInGroup(intent.groupId).flatMapConcat {
                    feedRepo.getFeedViewsByGroupId(intent.groupId)
                }.map { FeedPartialStateChange.ReadAll.Success(it) }
                    .startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.ReadAll.Failed(it.message.toString()) }
            },
            refreshGroupFeedChanges { intent ->
                articleRepo.refreshGroupArticles(
                    groupId = intent.groupId, full = intent.full,
                ).flatMapConcat {
                    feedRepo.getFeedViewsByGroupId(intent.groupId)
                }
            },
            filterIsInstance<FeedIntent.RefreshAllFeeds>().flatMapFirst {
                flow<FeedPartialStateChange.RefreshAllFeeds> {
                    val refreshed = feedRepo.refreshAll {
                        emit(FeedPartialStateChange.RefreshAllFeeds.Started)
                    }
                    if (refreshed) {
                        emit(FeedPartialStateChange.RefreshAllFeeds.Success)
                    }
                }.catchMap {
                    FeedPartialStateChange.RefreshAllFeeds.Failed(it.message.toString())
                }
            },
            filterIsInstance<FeedIntent.CreateGroup>().flatMapConcat { intent ->
                feedRepo.createGroup(intent.group).map {
                    FeedPartialStateChange.CreateGroup.Success
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.CreateGroup.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.ChangeGroupExpanded>().flatMapConcat { intent ->
                feedRepo.changeGroupExpanded(intent.group.groupId, intent.expanded).map {
                    FeedPartialStateChange.GroupExpandedChanged.Success
                }.catchMap<FeedPartialStateChange.GroupExpandedChanged> {
                    FeedPartialStateChange.GroupExpandedChanged.Failed(it.message.toString())
                }
            },
            filterIsInstance<FeedIntent.ClearGroupArticles>().flatMapConcat { intent ->
                feedRepo.clearGroupArticles(intent.groupId).map {
                    FeedPartialStateChange.ClearGroupArticles.Success(result = it)
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.ClearGroupArticles.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.DeleteGroup>().flatMapConcat { intent ->
                feedRepo.deleteGroup(intent.groupId).map {
                    FeedPartialStateChange.DeleteGroup.Success
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.DeleteGroup.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.RenameGroup>().flatMapConcat { intent ->
                feedRepo.renameGroup(intent.groupId, intent.name).map {
                    FeedPartialStateChange.EditGroup.Success(it)
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.EditGroup.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.MoveFeedsToGroup>().flatMapConcat { intent ->
                feedRepo.moveGroupFeedsTo(intent.fromGroupId, intent.toGroupId).map {
                    FeedPartialStateChange.MoveFeedsToGroup.Success
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.MoveFeedsToGroup.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.MuteFeedsInGroup>().flatMapConcat { intent ->
                feedRepo.muteFeedsInGroup(intent.groupId, intent.mute).map {
                    FeedPartialStateChange.MuteFeedsInGroup.Success
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.MuteFeedsInGroup.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.CollapseAllGroup>().flatMapConcat { intent ->
                feedRepo.collapseAllGroup(intent.collapse).map {
                    FeedPartialStateChange.CollapseAllGroup.Success
                }.startWith(FeedPartialStateChange.LoadingDialog.Show)
                    .catchMap { FeedPartialStateChange.CollapseAllGroup.Failed(it.message.toString()) }
            },
            filterIsInstance<FeedIntent.SelectGroupFilter>().flatMapConcat { intent ->
                selectedGroupFilterId.value = intent.groupId
                flowOf(FeedPartialStateChange.SelectGroupFilter(intent.groupId))
            },
        )
    }
}

internal fun Flow<FeedIntent>.refreshGroupFeedChanges(
    refresh: (FeedIntent.RefreshGroupFeed) -> Flow<List<FeedViewBean>>,
): Flow<FeedPartialStateChange.RefreshFeed> = cancellableTask(
    cancelIntent = FeedIntent.CancelRefreshGroupFeed,
    started = FeedPartialStateChange.RefreshFeed.Loading,
    cancelling = FeedPartialStateChange.RefreshFeed.Cancelling,
    onCancelled = { FeedPartialStateChange.RefreshFeed.Cancelled },
    onFailure = { FeedPartialStateChange.RefreshFeed.Failed(it.message.toString()) },
) { intent: FeedIntent.RefreshGroupFeed ->
    FeedPartialStateChange.RefreshFeed.Success(refresh(intent).first())
}

internal fun Flow<FeedIntent>.addFeedChanges(
    setFeed: (FeedIntent.AddFeed, onSaving: suspend () -> Unit) -> Flow<FeedViewBean>,
): Flow<FeedPartialStateChange.AddFeed> = channelFlow {
    val mutex = Mutex()
    var job: Job? = null
    var request: FeedIntent.AddFeed? = null
    var cancelEnabled = false

    collect { intent ->
        when (intent) {
            is FeedIntent.AddFeed -> mutex.withLock {
                if (job?.isActive == true) return@withLock
                request = intent
                cancelEnabled = true
                job = launch {
                    send(FeedPartialStateChange.AddFeed.Loading)
                    try {
                        setFeed(intent) {
                            // Serialize the saving boundary with cancellation, even when the
                            // repository runs on IO and the UI has not received Saving yet.
                            mutex.withLock {
                                currentCoroutineContext().ensureActive()
                                cancelEnabled = false
                                send(FeedPartialStateChange.AddFeed.Saving)
                            }
                        }.collect { feed ->
                            mutex.withLock {
                                currentCoroutineContext().ensureActive()
                                cancelEnabled = false
                                send(FeedPartialStateChange.AddFeed.Success(feed))
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        mutex.withLock {
                            currentCoroutineContext().ensureActive()
                            cancelEnabled = false
                            send(FeedPartialStateChange.AddFeed.Failed(e.message.toString()))
                        }
                    }
                }
            }

            FeedIntent.CancelAddFeed -> {
                val cancelledJob = mutex.withLock {
                    job?.takeIf { it.isActive && cancelEnabled }?.also {
                        cancelEnabled = false
                        it.cancel()
                    }
                }
                if (cancelledJob != null) {
                    cancelledJob.join()
                    send(FeedPartialStateChange.AddFeed.Cancelled(checkNotNull(request).url))
                }
            }

            else -> Unit
        }
    }
}
