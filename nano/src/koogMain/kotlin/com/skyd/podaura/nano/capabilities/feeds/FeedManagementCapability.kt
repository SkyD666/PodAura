package com.skyd.podaura.nano.capabilities.feeds

import ai.koog.agents.core.tools.Tool
import ai.koog.agents.core.tools.fail
import ai.koog.prompt.message.MessagePart
import ai.koog.serialization.typeToken
import com.skyd.podaura.api.model.repository.IFeedGroupRepository
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.SubscriptionTargetSource
import com.skyd.podaura.nano.capabilities.agreedTargets
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantException
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.runtime.AppActionTool
import com.skyd.podaura.nano.runtime.CapabilityGuide
import com.skyd.podaura.nano.runtime.CapabilityResult
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogPlanFactory
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal actual val feedManagementRuntimeModule = module {
    single<KoogPlanFactory>(named(FeedManagementHistoryCodec.capabilityId)) {
        feedManagementFactory(feeds = { get() }, groups = { get() })
    }
}

internal fun feedManagementFactory(
    feeds: () -> IFeedRepository,
    groups: () -> IFeedGroupRepository,
) = KoogPlanFactory { request, sources ->
    val evidence = request.evidence.filterIsInstance<FeedManagementEvidence>().singleOrNull()
    if (request.context != AssistantContext.Empty || evidence == null) return@KoogPlanFactory null

    val subscriptions = sources.filterIsInstance<SubscriptionTargetSource>() + evidence
    val targets = FeedTargets(sources = subscriptions, evidence = evidence)
    val reads = FeedReadResults()
    FeedManagementCapability(
        evidence = evidence,
        reads = reads,
        tools = feedEditTools(repository = feeds, evidence = evidence, targets = targets) +
                feedGroupTools(repository = groups, evidence = evidence, reads = reads) +
                feedOperationTools(
                    repository = feeds,
                    evidence = evidence,
                    targets = targets,
                    reads = reads,
                ),
    )
}

/** Keep the latest page of each read in this turn only, even if the runtime rebuilds the prompt. */
internal class FeedReadResults {
    var groups: JsonObject? = null
    var protection: JsonObject? = null
    var failures: JsonObject? = null
}

private class FeedManagementCapability(
    private val evidence: FeedManagementEvidence,
    private val reads: FeedReadResults,
    override val tools: List<Tool<*, *>>,
) : KoogCapability {
    override val id = FeedManagementHistoryCodec.capabilityId
    override val guide = CapabilityGuide(
        summary = "Subscribe by RSS/Atom URL, manage subscriptions and groups, refresh, mark read, clear or confirm removals.",
        details = """
            Positions start at 1. Group default is fixed before custom groups. Group operations include hidden subscriptions.
            Muting skips automatic sync. notificationsEnabled controls the subscription's own rule. Other rules may match.
            A full refresh processes all entries returned by the source, including older items.
        """.trimIndent(),
    )
    override val instructions = """
        Address a feed with feedId from search_feeds or the current snapshot/receipt, or an exact user-supplied url. Pass includeSettings=true to search_feeds when checking editable settings. Group IDs include "default".
        For nickname, customDescription and customIcon (HTTP(S) URL), use {"value":"..."} to set an override or {"value":null} to restore the publisher's value.
        On ALREADY_SUBSCRIBED ask how to handle the existing subscription. Only set notificationsEnabled=true for an explicit request to enable notifications.
        Use outcome and fieldErrors. For clearing, omitted options inherit current preferences. Overrides apply once.
        Use preview_feed_removal to preview CLEAR_ARTICLES, DELETE_FEED or DELETE_GROUP. CONFIRMATION_REQUIRED is a preview; explain its target, effects and counts. Deleting feeds bypasses article protections.
        Use respond_to_feed_removal with the preview reference only for the user's later confirmation or cancellation.
    """.trimIndent()
    override val selectionInstructions = "Report these operations in plain text. Omit $id from outputs."
    override val selectionSchema = buildJsonObject {
        put("type", "object")
        put("additionalProperties", false)
    }

    override fun admit(call: MessagePart.Tool.Call) = null
    override fun snapshot(textLimit: Int) = buildJsonObject {
        evidence.snapshot(textLimit).forEach { (key, value) -> put(key, value) }
        reads.groups?.let { put("groupPage", it) }
        reads.protection?.let { put("articleProtection", it) }
        reads.failures?.let { put("refreshFailures", it) }
    }
    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) = null

    override fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult {
        require(output.isEmpty())
        return CapabilityResult(itemCount = 0)
    }
}

/** Resolve explicit identifiers only. The model selects targets from tool results and conversation history. */
internal class FeedTargets(
    private val sources: List<SubscriptionTargetSource>,
    private val evidence: FeedManagementEvidence? = null,
) {
    suspend fun url(feedId: String?, url: String?): String {
        if (feedId == null && !url.isNullOrBlank()) return url
        if (feedId.isNullOrBlank() || url != null) throw FeedArgumentError("EXPECTED_FEED_ID_OR_URL")
        return agreedTargets(sources.map { it.currentSubscriptions() })[feedId]?.feedUrl
            ?: evidence?.resolveSubscription(feedId)?.feedUrl
            ?: throw FeedArgumentError("UNKNOWN_FEED_ID")
    }
}

internal class FeedArgumentError(val code: String) : IllegalArgumentException(code)

internal inline fun <reified A : Any> feedReadTool(
    name: String,
    description: String,
    crossinline run: suspend (A) -> JsonObject,
): Tool<A, String> = object : Tool<A, String>(
    argsType = typeToken<A>(),
    resultType = typeToken<String>(),
    name = name,
    description = description,
) {
    override suspend fun execute(args: A): String = runFeedTool { run(args) }
}

/** The runtime reuses a receipt for a replayed provider call. Never expose host exception text. */
internal inline fun <reified A : Any> feedActionTool(
    name: String,
    description: String,
    crossinline run: suspend (A) -> JsonObject,
): Tool<A, String> = object : Tool<A, String>(
    argsType = typeToken<A>(),
    resultType = typeToken<String>(),
    name = name,
    description = description,
), AppActionTool {
    override suspend fun execute(args: A): String = runFeedTool { run(args) }
}

internal suspend inline fun runFeedTool(block: suspend () -> JsonObject): String = try {
    block().toString()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: FeedArgumentError) {
    fail(e.code)
} catch (e: AssistantException) {
    fail(e.error.toString())
} catch (_: Exception) {
    fail("FEED_OPERATION_UNAVAILABLE")
}
