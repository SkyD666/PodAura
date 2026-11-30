package com.skyd.podaura.ui.player

import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistEdit
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditResult
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.model.bean.playlist.requestedPosition
import com.skyd.podaura.model.repository.playlist.PlaylistContentsEditor
import com.skyd.podaura.ui.player.coordinator.PlayerCoordinator
import com.skyd.podaura.ui.player.jumper.PlayDataMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicReference
import kotlin.uuid.Uuid

internal class AppPlayerController(private val editor: PlaylistContentsEditor) : IPlayerController {
    override suspend fun currentQueue() =
        active.value?.readQueue()?.let { editor.readQueueContents(it) }

    override suspend fun editQueue(
        queue: QueueIdentity,
        edit: PlaylistEdit,
        editOptions: PlaylistEditOptions
    ): PlaylistEditResult {
        val player = active.value ?: return PlaylistEditResult.EmptyQueue
        val caller = currentCoroutineContext()
        return player.editQueue(
            identity = queue,
            checkCurrentItem = edit.requestedPosition?.placement == Placement.NEXT,
            isActive = { caller.isActive && active.value === player },
            edit = applyEdit@{ live, stillCurrent, apply ->
                val edited = withContext(NonCancellable) {
                    editor.applyMediaEdit(
                        id = live.sourcePlaylistId,
                        edit = edit,
                        editOptions = editOptions,
                        queue = live,
                        queueStillCurrent = stillCurrent,
                    )
                }
                val order = edited.queueRows ?: return@applyEdit edited.result
                val changes = (edited.result as PlaylistEditResult.Applied).changes
                val applied = try {
                    apply(order)
                } catch (_: CancellationException) {
                    caller.ensureActive()
                    false
                } catch (failure: Exception) {
                    if (changes.playlistId == null) throw failure
                    false
                }
                when {
                    applied -> edited.result
                    changes.playlistId != null -> PlaylistEditResult.SourceApplied(
                        edited.sourceChanges ?: changes
                    )

                    else -> PlaylistEditResult.Changed
                }
            },
        )
    }

    override fun play(playlistId: String, url: String) = flow {
        val request = Uuid.random().toString()
        val receipt = CompletableDeferred<PlaylistPlayResult?>()
        try {
            val opened = withContext(Dispatchers.Main.immediate) {
                val launch = currentPlayerLauncher ?: return@withContext false
                PlaybackStartRequests.observeStart(request = request, receipt = receipt)
                launch(
                    PlayDataMode.Playlist(
                        playlistId = playlistId,
                        mediaUrl = url,
                        playbackRequestId = request
                    )
                )
                true
            }
            if (!opened) {
                emit(PlaylistPlayResult.UNAVAILABLE)
                return@flow
            }
            emit(PlaylistPlayResult.REQUESTED)
            receipt.await()?.let { emit(it) }
        } finally {
            PlaybackStartRequests.finishWaiting(request = request, result = null)
            receipt.cancel()
        }
    }

    companion object {
        internal val active = MutableStateFlow<PlayerCoordinator?>(null)
    }
}

internal object PlaybackStartRequests {
    private data class Start(
        val id: String,
        val receipt: CompletableDeferred<PlaylistPlayResult?>,
    )

    private val pending = AtomicReference<Start?>(null)

    fun observeStart(request: String, receipt: CompletableDeferred<PlaylistPlayResult?>) {
        pending.exchange(Start(id = request, receipt = receipt))?.receipt?.complete(null)
    }

    /** Once a load begins the engine owns its receipt. */
    fun takeStart(request: String?): CompletableDeferred<PlaylistPlayResult?>? {
        val awaiting = pending.load() ?: return null
        return awaiting.receipt.takeIf {
            awaiting.id == request && pending.compareAndSet(awaiting, null)
        }
    }

    fun finishWaiting(request: String?, result: PlaylistPlayResult?) {
        takeStart(request)?.complete(result)
    }
}
