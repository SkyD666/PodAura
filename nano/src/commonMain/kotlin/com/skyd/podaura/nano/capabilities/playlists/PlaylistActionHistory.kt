package com.skyd.podaura.nano.capabilities.playlists

import com.skyd.podaura.api.model.bean.playlist.Playlist
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.model.bean.allParts
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlin.uuid.Uuid

internal data class PlaylistToolCall(
    val operation: PlaylistOperation,
    val inputHash: String,
    val providerId: String?,
    val usesReferences: Boolean,
    val newName: String?,
    val actionId: String? = null,
    val repairGeneration: Int = 0,
) {
    val identities = listOfNotNull(providerId, actionId)
}

@Serializable
internal enum class PlaylistRecovery { CONFIRMED, UNKNOWN }

@Serializable
internal data class PlaylistRecordedAction(
    val key: String,
    val operation: PlaylistOperation,
    val targetId: String?,
    val inputHash: String,
    val planHash: String,
    val providerInputs: Map<String, Set<String>> = emptyMap(),
    val newName: String? = null,
    val play: Boolean = false,
    val firstFact: Int = 0,
    val facts: List<JsonObject> = emptyList(),
    val target: Playlist? = null,
    val candidates: List<Playlist> = emptyList(),
    val articles: Map<String, String> = emptyMap(),
    val recovery: PlaylistRecovery? = null,
)

internal data class PlaylistStep(
    val display: PlaylistCard,
    val receipt: PlaylistCard,
    val articles: Map<String, String> = emptyMap(),
    val targetId: String? = receipt.playlist?.id,
    val replayed: Boolean = false,
)

/** Matches a call only within this conversation turn. Each saved action owns its target and facts. */
internal class PlaylistActionHistory(
    private val tools: ConversationToolTurn,
    private val recover: suspend (PlaylistCard) -> PlaylistCard,
) {
    private val cards = tools.resumed.allParts().filterIsInstance<PlaylistCard>()
        .mapNotNull { card -> card.resultId?.let { it to card } }.toMap().toMutableMap()
    private val available = cards.values.flatMap { it.actions }.mapTo(mutableSetOf()) { it.key }
    private var repairGeneration = 0

    fun current(card: PlaylistCard) = cards[card.resultId] ?: card

    fun remember(card: PlaylistCard) {
        card.resultId?.let { cards[it] = card }
    }

    suspend fun save(card: PlaylistCard) {
        tools.checkpoint(slot = checkNotNull(card.resultId), content = card)
        remember(card)
    }

    suspend fun execute(
        call: PlaylistToolCall,
        resolve: suspend () -> PlaylistPlan,
        apply: suspend (PlaylistPlan) -> PlaylistStep,
    ): PlaylistStep {
        val saved = cards.values.flatMap { card -> card.actions.map { it to card } }
        if (call.repairGeneration != repairGeneration) {
            repairGeneration = call.repairGeneration
            available += saved.map { it.first.key }
        }
        val matches =
            saved.filter { (action, _) -> call.identities.any(action.providerInputs::containsKey) }
        if (matches.size > 1) throw AssistantException(PlaylistQueryError.CONFLICTING_CALL_ID)
        val exact = matches.singleOrNull()
        if (exact != null && (exact.first.operation != call.operation || exact.first.conflictsWith(
                call.actionId
            ))
        ) {
            throw AssistantException(PlaylistQueryError.CONFLICTING_CALL_ID)
        }
        val candidates = saved.filter { (action, card) ->
            action.operation == call.operation && (action.key in available || action.recovery == PlaylistRecovery.UNKNOWN ||
                    action.facts.isEmpty() || card.pendingActionKey == action.key)
        }
        val replayable = if (call.actionId == null) candidates else emptyList()
        val raw = replayable.firstOrNull { it.first.inputHash == call.inputHash }
        val unresolved = candidates.firstOrNull { (action, card) ->
            call.operation == PlaylistOperation.CREATE && action.newName == call.newName &&
                    (action.recovery == PlaylistRecovery.UNKNOWN || card.pendingActionKey == action.key) &&
                    action.facts.none { fact ->
                        fact.playlistOperation == PlaylistOperation.CREATE &&
                                fact.playlistOutcome == PlaylistOutcome.APPLIED
                    }
        }
        var plan: PlaylistPlan? = null
        val previous = when {
            exact != null && call.identities.any { call.inputHash in exact.first.providerInputs[it].orEmpty() } -> exact
            exact == null && unresolved != null -> unresolved
            !call.usesReferences && exact == null && raw != null -> raw
            else -> {
                plan = try {
                    resolve()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // A reference from the interrupted run may no longer be registered.
                    if (exact != null || raw == null) {
                        throw failure
                    }
                    null
                }
                val hash = plan?.identityHash()
                if (exact != null && exact.first.planHash != hash &&
                    !exact.first.matchesRecoveredCreate(plan)
                ) {
                    throw AssistantException(PlaylistQueryError.CONFLICTING_CALL_ID)
                }
                exact ?: if (hash == null) raw else {
                    replayable.firstOrNull { it.first.planHash == hash }
                        ?: replayable.firstOrNull { it.first.matchesRecoveredCreate(plan) }
                }
            }
        }
        if (previous != null) {
            val (prior, stored) = previous
            val restored = if (stored.phase != PlaylistPhase.FINISHED) recover(stored) else stored
            val action = restored.actions.single { it.key == prior.key }
            // An unknown same-name create can block another write without claiming its identifiers.
            val updated =
                if (exact == null && unresolved != null) action else action.withInput(call)
            if (updated != prior || restored != stored) {
                save(restored.copy(actions = restored.actions.map { if (it.key == prior.key) updated else it }))
            }
            available.remove(prior.key)
            val receipt = updated.receipt(stored.resultId)
            return PlaylistStep(
                display = receipt,
                receipt = receipt,
                articles = updated.articles,
                targetId = updated.targetId,
                replayed = true,
            )
        }
        val checked = plan ?: resolve()
        val key = Uuid.random().toString()
        val id = if (call.operation == PlaylistOperation.CREATE) key else checked.id
        val action = PlaylistRecordedAction(
            key = key,
            operation = call.operation,
            targetId = id,
            inputHash = call.inputHash,
            planHash = checked.identityHash(),
            newName = checked.newName,
            play = checked.play,
        ).withInput(call)
        return apply(checked.copy(id = id, action = action))
    }

    private fun PlaylistRecordedAction.conflictsWith(actionId: String?): Boolean =
        actionId != null && actionId !in providerInputs && providerInputs.keys.any { it.startsWith("action:") }

    private fun PlaylistRecordedAction.withInput(call: PlaylistToolCall): PlaylistRecordedAction {
        val newInputs = call.identities.filter { call.inputHash !in providerInputs[it].orEmpty() }
        if (newInputs.isEmpty()) return this
        return copy(providerInputs = providerInputs + newInputs.associateWith { providerInputs[it].orEmpty() + call.inputHash })
    }

    private fun PlaylistRecordedAction.matchesRecoveredCreate(plan: PlaylistPlan?): Boolean {
        if (recovery == null || plan?.operation != PlaylistOperation.CREATE) return false
        // A retry may add or remove the name guard after the original create already ran.
        return plan.copy(ifNameAbsent = !plan.ifNameAbsent).identityHash() == planHash
    }

    private fun PlaylistRecordedAction.receipt(slot: String?) = PlaylistCard(
        resultId = slot,
        usesTurnReply = true,
        playlist = target,
        lists = candidates,
        facts = facts,
        openLibrary = operation == PlaylistOperation.CREATE && target != null,
    )

    private fun PlaylistPlan.identityHash(): String {
        // View references and display text may change when the same rows are read again.
        val identity = copy(
            targetName = if (operation == PlaylistOperation.CREATE || id != null) null else targetName,
            editOptions = PlaylistEditOptions(),
            episodes = episodes.map { it.copy(title = "", urls = emptyList(), feedUrl = null) },
            sourceRows = sourceRows.map {
                it.copy(
                    title = "",
                    addedAt = 0,
                    finished = null,
                    feedTitle = null,
                    feedUrl = null
                )
            },
        )
        return PlaylistHistoryCodec.json.encodeToString(identity).encodeUtf8().sha256().hex()
    }
}
