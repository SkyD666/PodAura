package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.serialization.Serializable

@Serializable
internal data class DisplayedPosition(val position: Int, val reference: String)

@Serializable
internal data class PlaylistSelection(
    val operation: PlaylistOperation,
    val name: String? = null,
    val id: String? = null,
    val queue: Boolean = false,
    val reference: String? = null,
    val option: Int? = null,
    val newName: String? = null,
    val ifNameAbsent: Boolean = false,
    val articleIds: List<String> = emptyList(),
    val recommendationPositions: List<Int> = emptyList(),
    val format: MediaFormat = MediaFormat.ALL,
    val articleFormats: Map<String, MediaFormat> = emptyMap(),
    val pages: List<DisplayedPosition> = emptyList(),
    val sourceRows: List<DisplayedPosition> = emptyList(),
    val mediaPositions: List<Int> = emptyList(),
    val urls: List<String> = emptyList(),
    val filter: MediaFilter? = null,
    val placement: Placement? = null,
    val anchorPosition: Int? = null,
    val anchorUrl: String? = null,
    val order: PlaylistMediaSort? = null,
    val listSort: PlaylistSort? = null,
    val ascending: Boolean? = null,
    val toId: String? = null,
    val sortResolution: SortResolution? = null,
    val expectedSortOrder: PlaylistMediaSort? = null,
    val expectedShuffleEnabled: Boolean? = null,
    val manualFrom: PlaylistSortSettings? = null,
    val play: Boolean = false,
    val startArticleId: String? = null,
    val startMediaPosition: Int? = null,
)

internal val PlaylistSelection.addsEpisodes: Boolean
    get() = operation == PlaylistOperation.CREATE || operation == PlaylistOperation.ADD

internal fun PlaylistSelection.validateArguments() {
    require(manualFrom == null || operation == PlaylistOperation.MOVE_LIST && sortResolution != SortResolution.KEEP_SORT)
    require(sortResolution == null || placement != null || operation == PlaylistOperation.MOVE_LIST)
    if (expectedSortOrder != null || expectedShuffleEnabled != null) {
        require(
            operation in setOf(
                PlaylistOperation.ADD, PlaylistOperation.MOVE, PlaylistOperation.SORT,
                PlaylistOperation.CLEAR, PlaylistOperation.REMOVE,
            )
        )
        require(expectedShuffleEnabled == null || queue)
    }
    require(!ifNameAbsent || operation == PlaylistOperation.CREATE)
    require(sourceRows.isEmpty() || addsEpisodes)
    val needsNewName =
        operation == PlaylistOperation.CREATE || operation == PlaylistOperation.RENAME
    require((newName != null) == needsNewName)
    newName?.let { require(it.isNotBlank() && it.length <= AssistantLimits.INPUT_CHARS) }
    require(order == null || operation == PlaylistOperation.SORT)
    require((listSort != null) == (operation == PlaylistOperation.SORT_LISTS))
    require((toId != null) == (operation == PlaylistOperation.MOVE_LIST))
    require(urls.all { it.isNotBlank() })

    when (operation) {
        PlaylistOperation.REMOVE -> if (filter == null) {
            require(mediaPositions.isNotEmpty() || urls.isNotEmpty())
        } else {
            require(mediaPositions.isEmpty() && urls.isEmpty() && filter != MediaFilter())
            filter.titleContains?.let { require(it.isNotBlank()) }
        }

        PlaylistOperation.MOVE -> require((mediaPositions.isNotEmpty() || urls.isNotEmpty()) && placement != null && filter == null)
        else -> require(mediaPositions.isEmpty() && urls.isEmpty() && filter == null)
    }
    if (placement != null) {
        require(operation == PlaylistOperation.ADD || operation == PlaylistOperation.MOVE)
        require(placement != Placement.NEXT || queue)
    }
    val needsAnchor = placement == Placement.BEFORE || placement == Placement.AFTER
    require((anchorPosition != null || anchorUrl != null) == needsAnchor)
    require(anchorPosition == null || anchorUrl == null)
    require(anchorUrl == null || anchorUrl.isNotBlank())

    if (play) require(addsEpisodes && !queue)
    if (startArticleId != null || startMediaPosition != null) {
        require(play || operation == PlaylistOperation.PLAY)
        require(startArticleId == null || startMediaPosition == null)
    }
}
