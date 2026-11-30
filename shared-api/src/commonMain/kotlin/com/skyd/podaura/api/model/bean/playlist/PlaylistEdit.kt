package com.skyd.podaura.api.model.bean.playlist

import kotlinx.serialization.Serializable

@Serializable
enum class Placement { FIRST, LAST, BEFORE, AFTER, NEXT }

@Serializable
data class MediaPosition(
    val placement: Placement,
    val relativeToMediaUrl: String? = null,
)

@Serializable
enum class SortResolution { KEEP_SORT, USE_MANUAL }

@Serializable
data class PlaylistEditOptions(
    val expectedName: String? = null,
    val expectedSortOrder: PlaylistMediaSort? = null,
    val expectedShuffleEnabled: Boolean? = null,
    val sortConflictResolution: SortResolution? = null,
)

@Serializable
sealed interface PlaylistEdit {
    /** Source [entries] contribute URLs and article IDs; their other metadata is not copied. */
    @Serializable
    data class Add(
        val episodes: List<EpisodeMediaSelection>,
        val position: MediaPosition? = null,
        val entries: List<PlaylistEntry> = emptyList(),
    ) : PlaylistEdit

    @Serializable
    data class Move(val urls: List<String>, val position: MediaPosition) : PlaylistEdit

    /** For a conditional removal, [urls] must still be exactly the matching set at commit. */
    @Serializable
    data class Remove(val urls: List<String>, val filter: MediaFilter? = null) : PlaylistEdit

    /** A null order selects addition time with the saved direction. */
    @Serializable
    data class Sort(val order: PlaylistMediaSort? = null) : PlaylistEdit
}

@Serializable
data class PlaylistChanges(
    val playlistId: String? = null,
    val added: List<String> = emptyList(),
    val existing: List<String> = emptyList(),
    val removed: List<String> = emptyList(),
    val episodes: List<EpisodeMediaSelection> = emptyList(),
    val skipped: List<String> = emptyList(),
    /** Episodes that gained their first entry in the target during this edit. */
    val addedArticleIds: List<String> = emptyList(),
    val existingArticleIds: List<String> = emptyList(),
    val skippedArticleIds: List<String> = emptyList(),
    val placementApplied: Boolean = true,
)

sealed interface PlaylistEditResult {
    data class Applied(val changes: PlaylistChanges) : PlaylistEditResult
    data class SortConflict(val order: PlaylistMediaSort) : PlaylistEditResult
    data object Changed : PlaylistEditResult
    data class SourceApplied(val changes: PlaylistChanges) : PlaylistEditResult
    data object AmbiguousQueue : PlaylistEditResult
    data object UnsupportedOrder : PlaylistEditResult
    data object EmptyQueue : PlaylistEditResult
    data object NothingPlayable : PlaylistEditResult
}
