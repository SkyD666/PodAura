package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaFormat
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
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
    val sourcePlaylistId: String? = null,
    val sourceQueue: Boolean = false,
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
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val actionId: String? = null,
)

internal val PlaylistSelection.tracksAction: Boolean
    get() = operation == PlaylistOperation.CREATE || operation == PlaylistOperation.PLAY
