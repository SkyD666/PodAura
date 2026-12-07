package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.enums.enumEntries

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
    EDIT_OUTCOME_UNKNOWN;

    val isUnknown: Boolean
        get() = this == EDIT_OUTCOME_UNKNOWN || this == PLAYBACK_OUTCOME_UNKNOWN
}

internal const val PLAYLIST_FACT_NAME_CHARS = 200

private inline fun <reified T : Enum<T>> JsonObject.playlistEnum(key: String): T? {
    val value = (this[key] as? JsonPrimitive)?.content ?: return null
    return enumEntries<T>().firstOrNull { it.name == value }
}

internal val JsonObject.playlistOutcome get() = playlistEnum<PlaylistOutcome>(PlaylistFactKey.OUTCOME)
internal val JsonObject.playlistOperation get() = playlistEnum<PlaylistOperation>(PlaylistFactKey.OPERATION)
internal val JsonObject.playlistPlayback get() = playlistEnum<PlaylistPlayResult>(PlaylistFactKey.PLAYBACK)

/** Only checked domain facts go into a receipt. Model prose is stored separately on the card. */
internal fun PlaylistPlan.result(
    outcome: PlaylistOutcome,
    details: JsonObjectBuilder.() -> Unit = {}
) =
    PlaylistCard(
        facts = listOf(buildJsonObject {
            put(PlaylistFactKey.OPERATION, operation.name)
            put(PlaylistFactKey.OUTCOME, outcome.name)
            if (operation == PlaylistOperation.CREATE) id?.let { put("targetId", it) }
            if (queueTarget) put("currentQueue", true)
            targetName?.let { put("playlist", it.take(200)) }
            newName?.let { put("newName", it.take(PLAYLIST_FACT_NAME_CHARS)) }
            details()
        }),
    )
