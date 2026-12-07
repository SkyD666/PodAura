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
    override val selectionSchema = JsonStructure.create<PlaylistOutput>().schema.schema
    private val editRules = """
        Target a saved playlist by name or id, or use queue=true for the current queue. A reference identifies the exact rows from a previous display. LIST and SORT_LISTS concern the home page. MOVE_LIST takes a destination toId.
        ADD and CREATE accept articleIds followed by one-based recommendationPositions, preserving order and removing duplicate episodes. To copy exact files, including local files, use sourceRows (reference and position) or pass urls directly with sourcePlaylistId or sourceQueue=true. For CREATE, ifNameAbsent=true prevents creating a duplicate name. The default format is ALL. Use articleFormats for per-episode choices. play=true can start the saved playlist after the edit. startArticleId identifies the originally requested episode.
        An explicit position can address the full current list. A reference or per-position pages reference preserves a displayed card's numbering. media contains this tool page. initialCardRange is the first page if displayed. lastShown identifies the page visible before the message (inclusive positions, shownAt in epoch milliseconds), when known.
        read_playlists accepts playlistId for current rows, a read reference and nextOffset for more rows, or turnId and cardId for a saved card. history=true pages through earlier cards.
        ${PlaylistOutcome.EDIT_OUTCOME_UNKNOWN.name} means creation may already have taken effect and the result cannot be verified. A new creation needs a new user request.
        CREATE and PLAY accept an optional actionId. Distinct actionIds identify separately intended copies or playbacks in the same request. Reusing an actionId refers to its original operation.
        For REMOVE or MOVE, use mediaPositions for displayed rows or urls for exact media URLs already known to you. BEFORE and AFTER accept anchorPosition or an exact anchorUrl. REMOVE also accepts filter for a condition (feed URL or sourceRef for feedUrl, epoch milliseconds for dates).
        Ambiguous names return matching playlists and IDs. sortResolution (KEEP_SORT or USE_MANUAL) controls placement conflicts. expectedSortOrder and, for a queue, expectedShuffleEnabled make a media edit conditional on current settings. For MOVE_LIST, KEEP_SORT preserves the home order and USE_MANUAL permits switching it to manual. Supply manualFrom (sortBy and ascending) when the move is conditional on a particular home-page sort.
        NEXT places items after the current queue item. Media sorting uses addition time or manual order. Omit order to retain the saved addition-time direction. Sorting a queue requires shuffle off. A saved queue also updates its source playlist's sort setting. PLAY starts a saved list.
    """.trimIndent()
    override val instructions = """
        read_playlists provides playlist and queue data. Saved playlists accept IDs or names. Episodes can be addressed by article ID or recommendation position.
    """.trimIndent() + if (editTool != null) {
        """

        edit_playlist applies edits and returns receipts. DELETE and CLEAR require user confirmation. A confirmation reference accepts CHOOSE, option 1 after explicit agreement in a later message, or option 2 to cancel.
        PLAY returns startup feedback. ${PlaylistPlayResult.STARTED.name} confirms playback. ${PlaylistPlayResult.UNAVAILABLE.name} and ${PlaylistPlayResult.ENDED_BEFORE_START.name} are failures.
        ${PlaylistOutcome.PLAYBACK_OUTCOME_UNKNOWN.name} means the player may still start. ${PlaylistOutcome.REQUESTED_START_UNAVAILABLE.name} means the requested track was absent and playback did not start.
        """.trimIndent() + "\n" + editRules
    } else ""
    override val selectionInstructions =
        """An optional playlist card takes {"reference":"…"} from a read or edit, including an edit awaiting confirmation. A result with displayError has no displayable card. An empty NO_MATCH selection is {}."""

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
