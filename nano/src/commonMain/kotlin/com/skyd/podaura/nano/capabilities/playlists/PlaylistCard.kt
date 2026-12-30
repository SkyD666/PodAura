package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaFilter
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.bean.playlist.PlaylistEntry
import com.skyd.podaura.api.model.bean.playlist.PlaylistMediaSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSort
import com.skyd.podaura.api.model.bean.playlist.PlaylistSortSettings
import com.skyd.podaura.api.model.bean.playlist.QueueIdentity
import com.skyd.podaura.api.model.bean.playlist.SortResolution
import com.skyd.podaura.api.model.bean.playlist.playlistMediaFileName
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.nano.core.AssistantAction
import com.skyd.podaura.nano.core.AssistantContent
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantFailure
import com.skyd.podaura.nano.core.AssistantHistoryCodec
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.core.CapabilityRecord
import com.skyd.podaura.nano.model.bean.SavedToolContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.enums.enumEntries
import kotlin.uuid.Uuid

internal const val PLAYLIST_FACT_NAME_CHARS = 200
private const val PLAYLIST_PREVIEW_BYTES = AssistantLimits.CONTENT_BYTES / 4

@Serializable
internal enum class PlaylistOperation {
    LIST,
    VIEW,
    CREATE,
    RENAME,
    DELETE,
    ADD,
    REMOVE,
    CLEAR,
    MOVE,
    SORT,
    PLAY,
    SORT_LISTS,
    MOVE_LIST,
}

internal object PlaylistFactKey {
    const val OPERATION = "operation"
    const val OUTCOME = "outcome"
    const val TARGET_LOOKUP = "targetLookup"
    const val PLAYBACK = "playback"
    const val COUNT = "count"
}

internal enum class PlaylistOutcome {
    FOUND,
    MULTIPLE_MATCHES,
    PLAYLIST_MISSING,
    EMPTY_QUEUE,
    APPLIED,
    MOVED,
    UNCHANGED,
    CHANGED,
    SOURCE_UPDATED,
    CANCELLED,
    CONFIRMATION_REQUIRED,
    TARGET_CHANGED,
    SORT_CONFLICT,
    UNSUPPORTED_SORT_ORDER,
    DUPLICATE_QUEUE_ENTRIES,
    NOTHING_PLAYABLE,
    ACTION_TOO_LARGE,
    EMPTY_PLAYLIST,
    REQUESTED_START_UNAVAILABLE,
    PLAYBACK_NOT_REQUESTED,
    PLAYBACK_OUTCOME_UNKNOWN,
    EDIT_OUTCOME_UNKNOWN,
}

private inline fun <reified T : Enum<T>> JsonObject.playlistEnum(key: String): T? {
    val value = (this[key] as? JsonPrimitive)?.content ?: return null
    return enumEntries<T>().firstOrNull { it.name == value }
}

internal val JsonObject.playlistOutcome get() = playlistEnum<PlaylistOutcome>(PlaylistFactKey.OUTCOME)
internal val JsonObject.playlistOperation get() = playlistEnum<PlaylistOperation>(PlaylistFactKey.OPERATION)
internal val JsonObject.playlistPlayback get() = playlistEnum<PlaylistPlayResult>(PlaylistFactKey.PLAYBACK)

internal data class PlaylistTarget(
    val id: String? = null,
    val name: String? = null,
    val candidates: List<Playlist> = emptyList(),
    val mediaOwnerId: String? = null,
    val queueTarget: Boolean = false,
    val queue: QueueIdentity? = null,
)

internal sealed interface PlaylistCommand {
    val operation: PlaylistOperation

    sealed interface Targeted : PlaylistCommand {
        val target: PlaylistTarget
        val editOptions: PlaylistEditOptions get() = PlaylistEditOptions()
        val newName: String? get() = null
    }

    data class Create(
        val id: String = Uuid.random().toString(),
        val newName: String,
        val episodes: List<EpisodeMediaSelection> = emptyList(),
        val sourceRows: List<PlaylistEntry> = emptyList(),
        val ifNameAbsent: Boolean = false,
        val play: Boolean = false,
        val startArticle: String? = null,
    ) : PlaylistCommand {
        override val operation get() = PlaylistOperation.CREATE
    }

    data class Add(
        override val target: PlaylistTarget,
        val episodes: List<EpisodeMediaSelection> = emptyList(),
        val sourceRows: List<PlaylistEntry> = emptyList(),
        val position: MediaPosition? = null,
        val play: Boolean = false,
        val startArticle: String? = null,
        override val editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    ) : Targeted {
        override val operation get() = PlaylistOperation.ADD
    }

    data class Remove(
        override val target: PlaylistTarget,
        val urls: List<String> = emptyList(),
        val filter: MediaFilter? = null,
        override val editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    ) : Targeted {
        override val operation get() = PlaylistOperation.REMOVE
    }

    data class Move(
        override val target: PlaylistTarget,
        val urls: List<String>,
        val position: MediaPosition,
        override val editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    ) : Targeted {
        override val operation get() = PlaylistOperation.MOVE
    }

    data class Sort(
        override val target: PlaylistTarget,
        val sort: PlaylistMediaSort? = null,
        override val editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    ) : Targeted {
        override val operation get() = PlaylistOperation.SORT
    }

    data class Play(
        override val target: PlaylistTarget,
        val startArticle: String? = null,
        val startUrl: String? = null,
        val missingStart: Boolean = false,
    ) : Targeted {
        override val operation get() = PlaylistOperation.PLAY
    }

    data class Rename(
        override val target: PlaylistTarget,
        override val newName: String,
    ) : Targeted {
        override val operation get() = PlaylistOperation.RENAME
    }

    data class SortLists(
        val listSort: PlaylistSort,
        val ascending: Boolean? = null,
    ) : PlaylistCommand {
        override val operation get() = PlaylistOperation.SORT_LISTS
    }

    data class MoveList(
        override val target: PlaylistTarget,
        val toList: String,
        val manualFrom: PlaylistSortSettings? = null,
        val sortResolution: SortResolution? = null,
    ) : Targeted {
        override val operation get() = PlaylistOperation.MOVE_LIST
    }

    data class PreviewRemoval(
        override val operation: PlaylistOperation,
        override val target: PlaylistTarget,
        override val editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    ) : Targeted
}

/** Frozen removal scope persisted on a confirmation card until confirmed or cancelled. */
@Serializable
internal data class PlaylistRemovalPlan(
    val operation: PlaylistOperation,
    val id: String? = null,
    val targetName: String? = null,
    val queueTarget: Boolean = false,
    val queue: QueueIdentity? = null,
    val expectedSortOrder: PlaylistMediaSort? = null,
    val expectedShuffleEnabled: Boolean? = null,
    val confirmedMembership: String? = null,
) {
    fun toTarget() = PlaylistTarget(
        id = id,
        name = targetName,
        queueTarget = queueTarget,
        queue = queue,
    )

    fun toEditOptions() = PlaylistEditOptions(
        expectedSortOrder = expectedSortOrder,
        expectedShuffleEnabled = expectedShuffleEnabled,
    )
}

internal enum class PlaylistQueryError : AssistantFailure {
    READ_FAILED,
    TARGET_CHANGED,
    ROW_NOT_IN_REFERENCE,
    SOURCE_PLAYLIST_NOT_FOUND,
    URL_NOT_IN_SOURCE,
    INVALID_EDIT,
    INVALID_NEW_NAME,
    RECOMMENDATION_POSITION_UNAVAILABLE,
}

data class ViewPlaylist(val id: String?, val queue: QueueIdentity? = null) : AssistantAction

internal enum class PlaylistDecision { CONFIRM, CANCEL }

internal data class PlaylistChoice(val turn: Long, val token: String, val option: PlaylistDecision)

@Serializable
internal data class PlaylistConfirmation(
    val plan: PlaylistRemovalPlan,
    val token: String = Uuid.random().toString(),
    val originTurnId: Long? = null,
) {
    fun choice(turn: Long, option: PlaylistDecision) =
        PlaylistChoice(turn = originTurnId ?: turn, token = token, option = option)
}

@Serializable
internal data class PlaylistStart(val url: String, val title: String)

@Serializable
internal enum class PlaylistPhase { FINISHED, APPLYING, SAVED, OPENING }

@Serializable
internal data class PlaylistCard(
    val text: String = "",
    val facts: List<JsonObject> = emptyList(),
    val resultId: String? = null,
    val usesTurnReply: Boolean = false,
    val replyError: AssistantError? = null,
    val phase: PlaylistPhase = PlaylistPhase.FINISHED,
    val pendingCreateId: String? = null,
    val pendingPlay: Boolean = false,
    val confirmation: PlaylistConfirmation? = null,
    val playlist: Playlist? = null,
    val queue: QueueIdentity? = null,
    val currentUrl: String? = null,
    val shuffled: Boolean = false,
    val lists: List<Playlist> = emptyList(),
    val media: List<PlaylistEntry> = emptyList(),
    val pageOffset: Int = 0,
    val openLibrary: Boolean = false,
    val total: Int = 0,
    val playback: PlaylistStart? = null,
) : SavedToolContent {
    override val toolSlot get() = resultId
    override val capabilityId get() = PlaylistHistoryCodec.capabilityId

    fun withConfirmationOrigin(turn: Long): PlaylistCard {
        val pending = confirmation?.takeIf { it.originTurnId == null } ?: return this
        return copy(confirmation = pending.copy(originTurnId = turn))
    }

    override fun savedToolReceipt(turnId: Long, compact: Boolean): JsonObject? {
        if (!usesTurnReply || resultId == null) return null
        val data = toAssistantData().describe(limit = 100, count = 0, includeFacts = true)
        return if (compact) data.compactPlaylistReceipt() else data
    }

    override val keepsPreviousLocalSnapshot: Boolean get() = true
    override val retainedBytes by lazy {
        PlaylistHistoryCodec.json.encodeToString(this).encodeToByteArray().size
    }

    override fun compactForStorage(): AssistantContent =
        if (lists.isEmpty() && media.isEmpty()) this else copy(
            lists = emptyList(),
            media = emptyList()
        )

    fun boundedPreview(offset: Int = pageOffset): PlaylistCard {
        val count = maxOf(total, pageOffset + listingSize)
        val clamped = copy(
            lists = lists.fromOffset(offset - pageOffset).take(AssistantLimits.RESULT_ITEMS),
            media = media.fromOffset(offset - pageOffset).take(AssistantLimits.RESULT_ITEMS),
            pageOffset = offset,
            total = count,
        )
        if (clamped.retainedBytes <= PLAYLIST_PREVIEW_BYTES) return clamped
        return clamped.copy(lists = emptyList(), media = emptyList())
    }

    fun withPrior(prior: List<JsonObject>) =
        if (prior.isEmpty()) this else copy(facts = prior + facts)

    /** If the process stops here, the player may already have opened. Recovery never starts it again. */
    fun playbackCheckpoint(): PlaylistCard {
        if (phase != PlaylistPhase.OPENING || playback == null) return this
        return playbackResult(null).copy(
            phase = PlaylistPhase.OPENING,
            playlist = playlist?.copy(name = playlist.name.take(PLAYLIST_FACT_NAME_CHARS)),
        )
    }

    fun playbackResult(result: PlaylistPlayResult?): PlaylistCard {
        val start = checkNotNull(playback)
        val target = checkNotNull(playlist)
        val fact = buildJsonObject {
            put(PlaylistFactKey.OPERATION, PlaylistOperation.PLAY.name)
            if (result == null) {
                put(PlaylistFactKey.OUTCOME, PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN.name)
            } else {
                put(PlaylistFactKey.PLAYBACK, result.name)
            }
            put("playlist", target.name.take(PLAYLIST_FACT_NAME_CHARS))
            if (target.id.length <= PLAYLIST_FACT_NAME_CHARS) put("targetId", target.id)
            put("track", start.title.take(PLAYLIST_FACT_NAME_CHARS))
            put("file", playlistMediaFileName(start.url).take(PLAYLIST_FACT_NAME_CHARS))
        }
        return copy(
            phase = PlaylistPhase.FINISHED,
            playback = null,
            pendingCreateId = null,
            pendingPlay = false,
            facts = facts + fact,
        )
    }

    fun hasAnswer(turnCompleted: Boolean) = text.isNotBlank() || usesTurnReply && turnCompleted

    override fun historySnapshot() = AssistantHistorySnapshot(
        capabilityId = PlaylistHistoryCodec.capabilityId,
        summary = text.ifBlank { facts.joinToString { it.toString() } }
            .take(AssistantLimits.HISTORY_REPLY_CHARS),
        payload = "",
    )
}

internal data class PlaylistStep(
    val display: PlaylistCard,
    val receipt: PlaylistCard,
    val articles: Map<String, String> = emptyMap(),
    val targetId: String? = receipt.playlist?.id,
)

internal data class RetryPlaylistReply(val turn: Long, val resultId: String) : AssistantAction

/** Only checked domain facts go into a receipt. Model prose is stored separately on the card. */
internal fun playlistResult(
    operation: PlaylistOperation,
    outcome: PlaylistOutcome,
    targetId: String? = null,
    targetName: String? = null,
    newName: String? = null,
    queueTarget: Boolean = false,
    details: JsonObjectBuilder.() -> Unit = {},
) = PlaylistCard(
    facts = listOf(buildJsonObject {
        put(PlaylistFactKey.OPERATION, operation.name)
        put(PlaylistFactKey.OUTCOME, outcome.name)
        if (operation == PlaylistOperation.CREATE) targetId?.let { put("targetId", it) }
        if (queueTarget) put("currentQueue", true)
        targetName?.let { put("playlist", it.take(PLAYLIST_FACT_NAME_CHARS)) }
        newName?.let { put("newName", it.take(PLAYLIST_FACT_NAME_CHARS)) }
        details()
    }),
)

internal fun PlaylistCommand.acceptedArticles(facts: List<JsonObject>): Map<String, String> {
    val [episodes, sourceRows] = when (this) {
        is PlaylistCommand.Create -> episodes to sourceRows
        is PlaylistCommand.Add -> episodes to sourceRows
        else -> return emptyMap()
    }
    val titles = episodes.associate { it.articleId to it.title } +
            sourceRows.mapNotNull { row -> row.articleId?.let { it to row.title } }.toMap()
    val verified = facts.flatMap { fact ->
        listOf("addedArticleIds", "existingArticleIds").flatMap { key ->
            (fact[key] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
        }
    }.toSet()
    return titles.filterKeys { it in verified }
}

internal object PlaylistHistoryCodec : AssistantHistoryCodec {
    override val capabilityId = "playlists"
    val json = Json { ignoreUnknownKeys = true }

    override fun encodeFailure(error: AssistantFailure): String? =
        (error as? PlaylistQueryError)?.let { "$capabilityId:${it.name}" }

    override fun decodeFailure(value: String): AssistantFailure? =
        PlaylistQueryError.entries.find { value == "$capabilityId:${it.name}" }

    override fun encodeContent(content: AssistantContent) = (content as? PlaylistCard)?.let {
        CapabilityRecord(
            capabilityId = capabilityId,
            version = 3,
            payload = json.encodeToString(it),
            fallback = it.text,
        )
    }

    override fun decodeContent(record: CapabilityRecord): AssistantContent {
        require(record.version == 3)
        return json.decodeFromString<PlaylistCard>(record.payload)
    }
}
