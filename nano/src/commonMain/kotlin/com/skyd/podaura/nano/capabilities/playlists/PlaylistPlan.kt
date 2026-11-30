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
import com.skyd.podaura.nano.core.CompactHistoryContent
import com.skyd.podaura.nano.model.bean.SavedToolContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid

@Serializable
internal enum class PlaylistOperation {
    LIST, VIEW, CREATE, RENAME, DELETE, ADD, REMOVE, CLEAR, MOVE, SORT, PLAY, SORT_LISTS, MOVE_LIST, CHOOSE
}

/** Carries stable IDs and already-resolved library enclosures across clarification and confirmation. */
@Serializable
internal data class PlaylistPlan(
    val operation: PlaylistOperation,
    val targetName: String? = null,
    val id: String? = null,
    val candidates: List<Playlist> = emptyList(),
    val mediaOwnerId: String? = null,
    val queueTarget: Boolean = false,
    val queue: QueueIdentity? = null,
    val newName: String? = null,
    val episodes: List<EpisodeMediaSelection> = emptyList(),
    val sourceRows: List<PlaylistEntry> = emptyList(),
    val urls: List<String> = emptyList(),
    val filter: MediaFilter? = null,
    val position: MediaPosition? = null,
    val sort: PlaylistMediaSort? = null,
    val listSort: PlaylistSort? = null,
    val manualFrom: PlaylistSortSettings? = null,
    val ascending: Boolean? = null,
    val toList: String? = null,
    val play: Boolean = false,
    val startArticle: String? = null,
    val startUrl: String? = null,
    val missingStart: Boolean = false,
    val confirmedMembership: String? = null,
    val editOptions: PlaylistEditOptions = PlaylistEditOptions(),
    val ifNameAbsent: Boolean = false,
)

internal data class PlaylistChoice(val turn: Long, val token: String, val option: PlaylistDecision)

internal enum class PlaylistQueryError :
    AssistantFailure { READ_FAILED, TARGET_CHANGED, ROW_NOT_IN_REFERENCE }

data class ViewPlaylist(val id: String?, val queue: QueueIdentity? = null) : AssistantAction

internal enum class PlaylistDecision { CONFIRM, CANCEL }

@Serializable
internal data class PlaylistConfirmation(
    val plan: PlaylistPlan,
    val token: String = Uuid.random().toString(),
) {
    fun choice(turn: Long, option: PlaylistDecision) =
        PlaylistChoice(turn = turn, token = token, option = option)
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
    val isConversationPreview: Boolean = false,
) : CompactHistoryContent, SavedToolContent {
    override val toolSlot get() = resultId

    override fun savedToolReceipt(turnId: Long, compact: Boolean): JsonObject? {
        if (!usesTurnReply || resultId == null) return null
        val data = toAssistantData().describe(limit = 100, count = 0, includeFacts = true)
        return if (compact) data.compactPlaylistReceipt() else data
    }

    override val keepsPreviousLocalSnapshot: Boolean get() = true
    override val retainedBytes
        get() = PlaylistHistoryCodec.json.encodeToString(this).encodeToByteArray().size
    override val modelHistoryPreview: PlaylistCard? by lazy {
        val count = maxOf(total, lists.size, media.size)
        if (isConversationPreview || phase != PlaylistPhase.FINISHED || count == 0 ||
            (count <= AssistantLimits.RESULT_ITEMS && retainedBytes <= AssistantLimits.PROMPT_BYTES)
        ) {
            null
        } else {
            PlaylistCard(
                text = text,
                facts = facts,
                resultId = resultId,
                usesTurnReply = usesTurnReply,
                replyError = replyError,
                playlist = playlist,
                queue = queue,
                shuffled = shuffled,
                pageOffset = pageOffset,
                confirmation = confirmation?.copy(plan = PlaylistPlan(operation = confirmation.plan.operation)),
                total = maxOf(total, count),
                isConversationPreview = true,
            )
        }
    }

    fun withPrior(prior: List<JsonObject>) =
        if (prior.isEmpty()) this else copy(facts = prior + facts)

    /** If the process stops here, the player may already have opened. Recovery never starts it again. */
    fun playbackCheckpoint(): PlaylistCard {
        if (phase != PlaylistPhase.OPENING || playback == null) return this
        return playbackResult(null).copy(
            phase = PlaylistPhase.OPENING,
            playlist = playlist?.copy(name = playlist.name.take(200)),
        )
    }

    fun playbackResult(result: PlaylistPlayResult?): PlaylistCard {
        val start = checkNotNull(playback)
        val target = checkNotNull(playlist)
        val fact = buildJsonObject {
            put("operation", PlaylistOperation.PLAY.name)
            if (result == null) {
                put("outcome", "playbackOutcomeUnknown")
            } else {
                put("playback", result.name)
            }
            put("playlist", target.name.take(200))
            if (target.id.length <= 200) put("targetId", target.id)
            put("track", start.title.take(200))
            put("file", playlistMediaFileName(start.url).take(200))
        }
        return copy(phase = PlaylistPhase.FINISHED, playback = null, facts = facts + fact)
    }

    fun hasAnswer(turnCompleted: Boolean) = text.isNotBlank() || usesTurnReply && turnCompleted

    override fun historySnapshot() = AssistantHistorySnapshot(
        capabilityId = PlaylistHistoryCodec.capabilityId,
        summary = text.ifBlank { facts.joinToString { it.toString() } }
            .take(AssistantLimits.HISTORY_REPLY_CHARS),
        payload = "",
    )
}

internal data class RetryPlaylistReply(val turn: Long, val resultId: String) : AssistantAction

/** Only checked domain facts go into this record. Model prose is stored separately in text. */
internal fun PlaylistPlan.result(outcome: String, details: JsonObjectBuilder.() -> Unit = {}) =
    PlaylistCard(
        facts = listOf(buildJsonObject {
            put("operation", operation.name)
            put("outcome", outcome)
            if (queueTarget) put("currentQueue", true)
            targetName?.let { put("playlist", it.take(200)) }
            newName?.let { put("newName", it.take(200)) }
            details()
        }),
    )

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
            fallback = it.text
        )
    }

    override fun decodeContent(record: CapabilityRecord): AssistantContent {
        require(record.version == 3)
        return json.decodeFromString<PlaylistCard>(record.payload)
    }
}
