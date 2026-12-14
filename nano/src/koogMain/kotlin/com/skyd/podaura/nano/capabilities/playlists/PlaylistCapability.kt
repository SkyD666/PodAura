package com.skyd.podaura.nano.capabilities.playlists

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.structure.json.JsonStructure
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.api.model.repository.PlaylistPlayResult
import com.skyd.podaura.nano.capabilities.ArticleTargetContext
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantHistorySnapshot
import com.skyd.podaura.nano.core.AssistantLimits
import com.skyd.podaura.nano.runtime.CapabilityGuide
import com.skyd.podaura.nano.runtime.CapabilityResult
import com.skyd.podaura.nano.runtime.KoogCapability
import com.skyd.podaura.nano.runtime.KoogPlanFactory
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module

@Serializable
private data class PlaylistOutput(val reference: String? = null)

internal class PlaylistCapability(
    repository: IPlaylistRepository,
    private val tool: ReadPlaylistsTool,
    private val articles: ArticleTargets,
    scope: ArticleSearchScope,
    evidence: PlaylistEvidence?,
) : KoogCapability {
    private val editTool: EditPlaylistTool? = evidence?.execute?.let { execute ->
        val plans = PlaylistPlanBuilder(
            repository = repository,
            tool = tool,
            articles = articles,
            scope = scope,
        )
        EditPlaylistTool(
            read = tool,
            trackedEdit = checkNotNull(evidence.trackedEdit),
            planFor = plans::build,
            choose = checkNotNull(evidence.choose),
            apply = execute
        )
    }
    override val id = PlaylistHistoryCodec.capabilityId
    override val tools: List<Tool<*, *>> = listOfNotNull(tool, editTool)
    override val guide = CapabilityGuide(
        summary = if (editTool == null) {
            "Read saved playlists, the queue and earlier cards."
        } else {
            "Create a playlist from recommendations, read, edit or play saved lists, and manage the queue."
        },
        details = if (editTool == null) {
            "Use history=true for earlier cards, then turnId and cardId for the original rows. lastShown records the range visible before this message."
        } else {
            """
            For exact files use sourceRows (reference, position) or urls with sourcePlaylistId or sourceQueue. articleFormats overrides format (default ALL) per episode.
            Use reference or per-position pages for card numbering. Without a reference, positions address the full current list.
            MOVE and ADD accept placement. BEFORE/AFTER need anchorPosition or anchorUrl. NEXT follows the current queue item. REMOVE filter accepts a feed URL or sourceRef in feedUrl and epoch milliseconds for dates.
            SORT_LISTS takes listSort. MOVE_LIST takes toId and optional manualFrom (sortBy, ascending). sortResolution handles conflicts (KEEP_SORT or USE_MANUAL).
            Guard media edits with expectedSortOrder or queue expectedShuffleEnabled. Omit order to retain direction. Queue sorting needs shuffle off and updates its saved source.
            """.trimIndent()
        },
        initiallyLoaded = evidence != null && evidence.currentTurnId in evidence.recent,
    )
    override val selectionSchema = JsonStructure.create<PlaylistOutput>().schema.schema
    override val instructions = if (editTool != null) {
        """
        Use edit_playlist to create and fill a playlist in one call. If unnamed, you may infer a short title in the user's language. This example saves the first two recommendations.
        {"operation":"CREATE","newName":"Weekend listening","recommendationPositions":[1,2]}
        Include all requested episodes. Match recommendationPositions to playlists.recommendations. For titles alone, use search_articles if available to recover articleIds. Clarify uncertain matches.
        DELETE and CLEAR require confirmation. Use CHOOSE with the reference and option 1 only after explicit consent in a later message, or 2 to cancel.
        CREATE and PLAY accept an optional actionId. Reuse it for retries, change it for distinct actions. ${PlaylistOutcome.EDIT_OUTCOME_UNKNOWN.name} means creation may have succeeded. Retry only on a new user request.
        """.trimIndent()
    } else {
        "Use read_playlists to inspect saved lists, the queue or earlier cards."
    }
    override val selectionInstructions = """
        Distinguish added, existing and skipped episodes. A replayed receipt reports an earlier action.
        Only ${PlaylistPlayResult.STARTED.name} confirms playback. ${PlaylistPlayResult.UNAVAILABLE.name} and ${PlaylistPlayResult.ENDED_BEFORE_START.name} indicate failure. Playback may still start after ${PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN.name}. ${PlaylistOutcome.REQUESTED_START_UNAVAILABLE.name} means the track was missing.
        After creation, use the receipt's reference for an openable card. Reads and confirmations also use reference. Omit cards with displayError. For NO_MATCH use {}.
        {"kind":"RESULTS","text":"","outputs":{"$id":{"reference":"<reference>"}}}
    """.trimIndent()

    override fun admit(call: MessagePart.Tool.Call) = null

    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) =
        JsonPrimitive(snapshot.summary.take(AssistantLimits.HISTORY_REPLY_CHARS))

    override fun snapshot(textLimit: Int) = buildJsonObject {
        val limit = textLimit.coerceIn(24, 120)
        val latestReadRef = tool.dataByRef.keys.lastOrNull { !tool.isEditReference(it) }
        val count = when {
            textLimit == 0 -> 0
            textLimit <= 160 -> 8
            else -> AssistantLimits.RESULT_ITEMS
        }
        put("displays", buildJsonArray {
            tool.dataByRef.forEach { (ref, playlistData) ->
                val isEdit = tool.isEditReference(ref)
                val data = when {
                    !isEdit && ref != latestReadRef -> playlistData.copy(
                        lists = emptyList(),
                        media = emptyList(),
                        text = "",
                    )

                    !isEdit || textLimit > 160 -> playlistData
                    else -> playlistData.copy(
                        facts = playlistData.facts.map { fact ->
                            if (textLimit == 0) {
                                JsonObject(fact.filterValues { it is JsonPrimitive } - "originalQuestion")
                            } else {
                                JsonObject(fact - "skippedTitles")
                            }
                        }
                    )
                }
                val description = data.describe(
                    ref = ref,
                    limit = limit,
                    count = if (isEdit || ref == latestReadRef) count else 0,
                    includeFacts = isEdit,
                )
                add(
                    if (tool.display(ref) == null) {
                        JsonObject(description + ("displayError" to JsonPrimitive("UNAVAILABLE")))
                    } else {
                        description
                    }
                )
            }
        })
        put("recommendations", buildJsonArray {
            articles.recentArticleIds.forEachIndexed { i, id ->
                add(buildJsonObject {
                    put("position", i + 1)
                    put("articleId", id)
                    put("title", articles.rememberedArticles[id].orEmpty().take(limit))
                })
            }
        })
    }

    override fun validate(kind: AssistantAnswerKind, output: JsonObject): CapabilityResult {
        val reference = nanoJson.decodeFromJsonElement<PlaylistOutput>(output).reference
        if (kind == AssistantAnswerKind.NO_MATCH) {
            require(reference == null)
            return CapabilityResult(itemCount = 0)
        }
        val card = checkNotNull(tool.display(checkNotNull(reference)))
        return CapabilityResult(
            content = card,
            itemCount = 1,
        )
    }
}

internal actual val playlistRuntimeModule = module {
    single<KoogPlanFactory>(named(PlaylistHistoryCodec.capabilityId)) {
        val repository by lazy { get<IPlaylistRepository>() }
        val player by lazy { get<IPlayerController>() }
        KoogPlanFactory { request, sources ->
            val scope = when (val context = request.context) {
                AssistantContext.Empty -> ArticleSearchScope.All
                is ArticleTargetContext -> context.scope
                else -> return@KoogPlanFactory null
            }
            val evidence = request.evidence.filterIsInstance<PlaylistEvidence>().singleOrNull()
            PlaylistCapability(
                repository = repository,
                tool = ReadPlaylistsTool(
                    repository = repository,
                    player = player,
                    evidence = evidence,
                ),
                articles = ArticleTargets(sources.filterIsInstance<ArticleTargetSource>()),
                scope = scope,
                evidence = evidence,
            )
        }
    }
}
