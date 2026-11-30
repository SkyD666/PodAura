package com.skyd.podaura.api.model.bean.playlist

import kotlinx.serialization.Serializable

@Serializable
enum class PlaylistSort { MANUAL, NAME, MEDIA_COUNT, CREATED }

@Serializable
data class PlaylistSortSettings(val sortBy: PlaylistSort, val ascending: Boolean)

@Serializable
enum class PlaylistMediaSort { MANUAL, OLDEST_ADDED, NEWEST_ADDED }

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    val count: Int,
    val createdAt: Long,
    val mediaSort: PlaylistMediaSort,
    val mediaSortAscending: Boolean = mediaSort != PlaylistMediaSort.NEWEST_ADDED,
)

/**
 * One media URL in a saved playlist or the current playback queue.
 * Adding both the audio and video versions of an episode gives each version its own entry.
 */
@Serializable
data class PlaylistEntry(
    val url: String,
    val title: String,
    val articleId: String?,
    val addedAt: Long,
    val finished: Boolean?,
    val feedTitle: String? = null,
    val format: MediaFormat = MediaFormat.ALL,
    val feedUrl: String? = null,
)

@Serializable
enum class MediaFormat { ALL, AUDIO, VIDEO }

/**
 * Groups the attachments chosen from one episode in display order.
 * A single selection can hold both the audio and video URLs. Before adding a [PlaylistEntry],
 * the repository checks that its URL still belongs to [articleId].
 */
@Serializable
data class EpisodeMediaSelection(
    val articleId: String,
    val title: String,
    val urls: List<String>,
    val format: MediaFormat = MediaFormat.ALL,
    val feedUrl: String? = null,
)

/**
 * [id] identifies this queue load and [sessionId] identifies the player instance.
 * A pending edit checks both before changing the queue.
 */
@Serializable
data class QueueIdentity(val id: String, val sessionId: String? = null)

data class PlaylistContents(
    val playlist: Playlist?,
    val media: List<PlaylistEntry>,
    val queue: QueueIdentity? = null,
    val currentUrl: String? = null,
    val shuffled: Boolean = false,
)

@Serializable
data class MediaFilter(
    val finished: Boolean? = null,
    val titleContains: String? = null,
    val format: MediaFormat = MediaFormat.ALL,
    val feedUrl: String? = null,
    val addedBefore: Long? = null,
    val addedFrom: Long? = null,
) {
    fun matches(item: PlaylistEntry): Boolean =
        (finished == null || item.finished == finished) &&
                (titleContains == null || item.title.contains(titleContains, ignoreCase = true)) &&
                (format == MediaFormat.ALL || item.format == format) &&
                (feedUrl == null || item.feedUrl == feedUrl) &&
                (addedBefore == null || item.addedAt < addedBefore) &&
                (addedFrom == null || item.addedAt >= addedFrom)
}

/** A filename for display, without a URI authority, signed query, or fragment. */
fun playlistMediaFileName(url: String): String {
    val source = url.substringBefore('?').substringBefore('#')
    val path = if ("://" in source) source.substringAfter("://").substringAfter('/', "") else source
    return path.substringAfterLast('/').substringAfterLast('\\')
}
