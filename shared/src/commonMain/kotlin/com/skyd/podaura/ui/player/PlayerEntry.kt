package com.skyd.podaura.ui.player

import com.skyd.podaura.ext.getOrDefault
import com.skyd.podaura.model.preference.AcceptTermsPreference
import com.skyd.podaura.model.preference.dataStore
import com.skyd.podaura.ui.player.jumper.PlayDataMode
import io.github.vinceglb.filekit.PlatformFile
import kotlin.uuid.Uuid

sealed interface PlayerOpenRequest {
    val showPlayer: Boolean get() = true

    data class Media(
        val mode: PlayDataMode,
        val requestId: String = Uuid.random().toString(),
        override val showPlayer: Boolean = true,
    ) : PlayerOpenRequest

    data class Files(
        val files: List<PlatformFile>,
        val requestId: String = Uuid.random().toString(),
        override val showPlayer: Boolean = true,
    ) : PlayerOpenRequest

    data object Resume : PlayerOpenRequest
}

/** All entry requests pass consent once, before a platform creates its player or service. */
abstract class PlayerEntry(
    private val hasAcceptedTerms: (() -> Boolean)? = null,
) {
    fun open(request: PlayerOpenRequest) {
        if (hasAcceptedTerms?.invoke() ?: dataStore.getOrDefault(AcceptTermsPreference)) {
            openAccepted(request)
        } else {
            val playlist = (request as? PlayerOpenRequest.Media)?.mode as? PlayDataMode.Playlist
            PlaybackStartRequests.finishWaiting(
                request = playlist?.playbackRequestId,
                result = null
            )
            showTerms()
        }
    }

    protected abstract fun openAccepted(request: PlayerOpenRequest)
    protected abstract fun showTerms()
}

expect open class PlatformPlayerEntry : PlayerEntry {
    override fun openAccepted(request: PlayerOpenRequest)
    override fun showTerms()
}
