package com.skyd.podaura.nano.capabilities.playlists

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.AppActionTool
import com.skyd.podaura.nano.runtime.AppToolCall
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okio.ByteString.Companion.encodeUtf8

internal class EditPlaylistTool(
    private val read: ReadPlaylistsTool,
    private val trackedEdit: suspend (PlaylistToolCall, suspend () -> PlaylistPlan) -> PlaylistStep,
    private val planFor: suspend (PlaylistSelection) -> PlaylistPlan,
    private val choose: suspend (PlaylistChoice) -> PlaylistStep,
    private val apply: suspend (PlaylistPlan) -> PlaylistStep,
) : Tool<PlaylistSelection, String>(
    argsType = typeToken<PlaylistSelection>(),
    resultType = typeToken<String>(),
    name = "edit_playlist",
    description = """
        Create playlists, edit or PLAY one by name or id, or edit the queue (queue=true).
        CREATE and RENAME need nonblank newName (max ${AssistantLimits.INPUT_CHARS} characters). ifNameAbsent avoids duplicates on CREATE.
        CREATE and ADD take articleIds then one-based recommendationPositions, deduplicated in order. play=true starts a saved list at optional startArticleId.
        MOVE or REMOVE by mediaPositions or urls. For copying files, placement, filters or sorting, load playlists with details=true.
    """.trimIndent(),
), AppActionTool {
    override fun handlesReplay(arguments: String): Boolean = try {
        nanoJson.decodeFromString<PlaylistSelection>(arguments).tracksAction
    } catch (_: SerializationException) {
        false
    }

    override suspend fun execute(args: PlaylistSelection): String {
        if (args.actionId != null && (!args.tracksAction || args.actionId.isBlank() || args.actionId.length > 128)) {
            fail(PlaylistQueryError.INVALID_EDIT.name)
        }
        if (args.tracksAction) {
            val sortedFormats = args.articleFormats.entries
                .sortedBy { it.key }
                .associate { it.toPair() }
            val context = currentCoroutineContext()[AppToolCall]
            val call = PlaylistToolCall(
                operation = args.operation,
                inputHash = nanoJson.encodeToString(
                    args.copy(
                        articleFormats = sortedFormats,
                        actionId = null
                    )
                )
                    .encodeUtf8().sha256().hex(),
                providerId = context?.id?.encodeUtf8()?.sha256()?.hex(),
                actionId = args.actionId?.let { "action:" + it.encodeUtf8().sha256().hex() },
                repairGeneration = context?.repairGeneration ?: 0,
                newName = args.newName,
                usesReferences = args.reference != null || args.sourceRows.isNotEmpty() || args.pages.isNotEmpty() ||
                        args.recommendationPositions.isNotEmpty(),
            )
            val result = try {
                trackedEdit(call) { checkedPlan(args) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AssistantException) {
                fail(failure.error.toString())
            } catch (_: Exception) {
                fail(AssistantError.UNAVAILABLE.toString())
            }
            return report(result)
        }
        val plan = if (args.operation == PlaylistOperation.CHOOSE) {
            null
        } else {
            try {
                checkedPlan(args)
            } catch (failure: AssistantException) {
                fail(failure.error.toString())
            }
        }
        val offered = if (plan == null) {
            try {
                args.reference?.let { read.resolve(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AssistantException) {
                fail(e.error.toString())
            } catch (_: Exception) {
                fail(PlaylistQueryError.READ_FAILED.name)
            }
        } else null
        val choice = if (plan == null) {
            val data = offered
            val position = args.option ?: fail("MISSING_OPTION")
            if (data?.turn == null || data.confirmation == null || position !in 1..2) fail("CHOICE_UNAVAILABLE")
            data.choice(position)
        } else null
        val result = try {
            if (plan != null) apply(plan) else choose(checkNotNull(choice))
        } catch (e: CancellationException) {
            throw e
        } catch (e: AssistantException) {
            fail(
                if (plan == null && e.error == AssistantError.STALE_INPUT) {
                    "CHOICE_UNAVAILABLE"
                } else {
                    e.error.toString()
                }
            )
        } catch (_: Exception) {
            fail(AssistantError.UNAVAILABLE.toString())
        }
        return report(result)
    }

    private suspend fun checkedPlan(args: PlaylistSelection): PlaylistPlan = try {
        require(args.operation != PlaylistOperation.LIST && args.operation != PlaylistOperation.VIEW)
        planFor(args)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: AssistantException) {
        throw failure
    } catch (failure: Exception) {
        when (failure) {
            is IllegalArgumentException, is IllegalStateException, is IndexOutOfBoundsException,
            is NoSuchElementException -> throw AssistantException(PlaylistQueryError.INVALID_EDIT)

            else -> throw AssistantException(PlaylistQueryError.READ_FAILED)
        }
    }

    private fun report(step: PlaylistStep): String {
        val data = step.receipt.toAssistantData().copy(facts = step.receipt.facts.map { fact ->
            if (step.targetId == null || "targetId" in fact) {
                fact
            } else {
                JsonObject(fact + ("targetId" to JsonPrimitive(step.targetId)))
            }
        })
        val ref = read.recordEdit(
            data = data,
            card = step.display,
            articles = step.articles,
        )
        val result = data.describe(ref = ref, limit = 100, includeFacts = true)
        return if (step.replayed) {
            JsonObject(result + ("replayed" to JsonPrimitive(true))).toString()
        } else {
            result.toString()
        }
    }
}
