package com.skyd.podaura.nano.capabilities.playlists

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.serialization.typeToken
import com.skyd.podaura.nano.core.AssistantError
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.runtime.AppActionTool
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class EditPlaylistTool(
    private val read: ReadPlaylistsTool,
    private val planFor: suspend (PlaylistSelection) -> PlaylistPlan,
    private val choose: suspend (PlaylistChoice) -> PlaylistCard,
    private val apply: suspend (PlaylistPlan) -> PlaylistCard,
) : Tool<PlaylistSelection, String>(
    argsType = typeToken<PlaylistSelection>(),
    resultType = typeToken<String>(),
    name = "edit_playlist",
    description = """Edit a saved playlist or the current queue, or start playback of a saved playlist. addedArticleIds lists episodes new to the target, existingArticleIds lists episodes already present, and skippedArticleIds lists skipped episodes.""",
), AppActionTool {
    private var lastCard: PlaylistCard? = null

    override suspend fun execute(args: PlaylistSelection): String {
        val plan = if (args.operation == PlaylistOperation.CHOOSE) null else try {
            require(args.operation != PlaylistOperation.LIST && args.operation != PlaylistOperation.VIEW)
            planFor(args)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            fail(
                when (e) {
                    is AssistantException -> e.error.toString()
                    is IllegalArgumentException, is IllegalStateException,
                    is IndexOutOfBoundsException, is NoSuchElementException -> "INVALID_EDIT"

                    else -> PlaylistQueryError.READ_FAILED.name
                }
            )
        }
        val offered = if (plan == null) try {
            args.reference?.let { read.resolve(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AssistantException) {
            fail(e.error.toString())
        } catch (_: Exception) {
            fail(PlaylistQueryError.READ_FAILED.name)
        } else null
        val choice = if (plan == null) {
            val data = offered
            val position = args.option ?: fail("MISSING_OPTION")
            if (data?.turn == null || data.confirmation == null || position !in 1..2) fail("CHOICE_UNAVAILABLE")
            data.choice(position)
        } else null
        val card = try {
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
        val prior = lastCard?.takeIf { it.resultId == card.resultId }?.facts.orEmpty()
        val stepFacts = card.facts.drop(if (card.facts.take(prior.size) == prior) prior.size else 0)
        val targetId = card.playlist?.id ?: plan?.id
        val data = card.toAssistantData().copy(facts = stepFacts.map { fact ->
            if (targetId == null) {
                fact
            } else {
                JsonObject(fact + ("targetId" to JsonPrimitive(targetId)))
            }
        })
        val executed = plan ?: offered?.confirmation?.plan
        val ref = read.recordEdit(
            data = data,
            card = card,
            articles = executed?.acceptedArticles(stepFacts).orEmpty()
        )
        lastCard = card
        return data.describe(ref = ref, limit = 100, includeFacts = true).toString()
    }
}
