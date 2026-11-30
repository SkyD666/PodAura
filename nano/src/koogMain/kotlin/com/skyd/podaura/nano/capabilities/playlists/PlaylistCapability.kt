package com.skyd.podaura.nano.capabilities.playlists

import ai.koog.agents.core.tools.Tool
import ai.koog.prompt.message.MessagePart
import ai.koog.prompt.structure.json.JsonStructure
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.playlist.EpisodeMediaSelection
import com.skyd.podaura.api.model.bean.playlist.MediaPosition
import com.skyd.podaura.api.model.bean.playlist.Placement
import com.skyd.podaura.api.model.bean.playlist.PlaylistEditOptions
import com.skyd.podaura.api.model.repository.IPlayerController
import com.skyd.podaura.api.model.repository.IPlaylistRepository
import com.skyd.podaura.nano.capabilities.ArticleTargetContext
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantContext
import com.skyd.podaura.nano.core.AssistantException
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
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.koin.core.qualifier.named
import org.koin.dsl.module
import kotlin.uuid.Uuid

@Serializable
private data class PlaylistOutput(val reference: String? = null)

internal class PlaylistCapability(
    private val repository: IPlaylistRepository,
    private val tool: ReadPlaylistsTool,
    private val articles: ArticleTargets,
    private val scope: ArticleSearchScope,
    evidence: PlaylistEvidence?,
) : KoogCapability {
    private val editTool: EditPlaylistTool? = evidence?.execute?.let { execute ->
        EditPlaylistTool(
            read = tool,
            planFor = ::checkedPlan,
            choose = checkNotNull(evidence.choose),
            apply = execute
        )
    }
    override val id = PlaylistHistoryCodec.capabilityId
    override val tools: List<Tool<*, *>> = listOfNotNull(tool, editTool)
    override val selectionSchema = JsonStructure.create<PlaylistOutput>().schema.schema
    private val editRules = """
        Target a saved playlist by name or id, or use queue=true for the current queue. A reference identifies the exact rows from a previous display. LIST and SORT_LISTS concern the home page. MOVE_LIST takes a destination toId.
        ADD and CREATE accept articleIds followed by one-based recommendationPositions, preserving order and removing duplicate episodes. To copy exact files use sourceRows with their read reference and position, including local files. For CREATE, ifNameAbsent=true prevents creating a duplicate name. The default format is ALL. Use articleFormats for per-episode choices. play=true can start the saved playlist after the edit. startArticleId identifies the originally requested episode.
        Numbered positions use their original reference or a per-position reference in pages. A saved card keeps its original numbering; cardRange is the visible range. Use a read reference and nextOffset to page current results. Use turnId to revisit a saved card, or playlistId to read current rows outside a saved page. An explicit ordinal can address the full current list.
        For REMOVE or MOVE, use mediaPositions for displayed rows or urls for exact media URLs already known to you. BEFORE and AFTER accept anchorPosition or an exact anchorUrl. REMOVE also accepts filter for a condition (feed URL or sourceRef for feedUrl, epoch milliseconds for dates).
        Ambiguous names return matching playlists and IDs. sortResolution (KEEP_SORT or USE_MANUAL) controls placement conflicts. expectedSortOrder and, for a queue, expectedShuffleEnabled make a media edit conditional on current settings. For MOVE_LIST, KEEP_SORT preserves the home order and USE_MANUAL permits switching it to manual. Supply manualFrom (sortBy and ascending) when the move is conditional on a particular home-page sort.
        NEXT places items after the current queue item. Media sorting uses addition time or manual order. Omit order to retain the saved addition-time direction. Sorting a queue requires shuffle off. A saved queue also updates its source playlist's sort setting. PLAY starts a saved list.
    """.trimIndent()
    override val instructions = """
        Use read_playlists for local playlist or queue data. Use search_articles for episodes to add, or reuse displayed recommendations in their original order.
        Resolve the target and any ambiguity from the request and available evidence. Ask the user when you need their choice.
    """.trimIndent() + if (editTool != null) {
        """

        Apply requested edits with edit_playlist. Use its receipts and the user's instructions to decide what to do next. If DELETE or CLEAR returns confirmationRequired, use CHOOSE with its reference: option 1 confirms only after the user explicitly agrees in a later message; option 2 cancels.
        PLAY returns startup feedback. STARTED confirms playback. UNAVAILABLE and ENDED_BEFORE_START are failures. playbackOutcomeUnknown means the player may still start. requestedStartUnavailable means the requested track was absent and playback did not start.
        Answer in the user's language using the verified results.
        """.trimIndent() + "\n" + editRules
    } else ""
    override val selectionInstructions =
        """For RESULTS, use an available reference to display a playlist card; a result with displayError cannot be displayed. For NO_MATCH, use {}. Select the edit reference when DELETE or CLEAR needs the user's later confirmation."""

    override fun admit(call: MessagePart.Tool.Call) = null


    override fun history(snapshot: AssistantHistorySnapshot, textLimit: Int) = null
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

    private suspend fun checkedPlan(selection: PlaylistSelection): PlaylistPlan {
        val targetReference = selection.reference ?: selection.pages.firstOrNull()?.reference
        val data = when {
            targetReference != null -> checkNotNull(tool.resolve(targetReference))
            selection.queue -> tool.currentQueueData()
            else -> null
        }
        require(selection.option == null)
        selection.validateTargetReference(data)
        if (selection.queue && data?.queue == null) {
            // An empty queue can answer even a request that refers to a numbered item.
            return PlaylistPlan(operation = selection.operation, queueTarget = true)
        }
        selection.validateArguments()
        return selection.toPlan(data)
    }

    private fun PlaylistSelection.validateTargetReference(data: PlaylistDataForAssistant?) {
        if (queue) {
            require(id == null && name == null && data?.queueLookup == true)
            require(
                operation in setOf(
                    PlaylistOperation.ADD, PlaylistOperation.MOVE,
                    PlaylistOperation.CLEAR, PlaylistOperation.REMOVE, PlaylistOperation.SORT,
                )
            )
        } else {
            require(data?.queueLookup != true)
        }
    }

    private suspend fun PlaylistSelection.toPlan(referenced: PlaylistDataForAssistant?): PlaylistPlan {
        val displayed = referenced?.playlist
        require(displayed == null || id == null || displayed.id == id)
        val needsName = !queue && id == null && displayed == null && operation !in setOf(
            PlaylistOperation.SORT_LISTS, PlaylistOperation.CREATE,
        )
        val matches = if (needsName) {
            val requested = checkNotNull(name)
            repository.playlists().filter { it.name == requested }
        } else emptyList()
        if (needsName && matches.isEmpty()) {
            return PlaylistPlan(operation = operation, targetName = name)
        }
        if (matches.size > 1) return PlaylistPlan(
            operation = operation,
            targetName = name,
            candidates = matches
        )
        val target = displayed ?: matches.singleOrNull()
        require(name == null || target == null || name == target.name)
        val targetId = id ?: target?.id
        val needsRows =
            mediaPositions.isNotEmpty() || startMediaPosition != null || anchorPosition != null
        val data =
            referenced ?: targetId?.takeIf { needsRows }?.let { tool.currentPlaylistData(it) }
        val pageByPosition = pages.associateBy { it.position }
        require(pageByPosition.size == pages.size)
        require(pageByPosition.keys.all { it in mediaPositions || it == startMediaPosition || it == anchorPosition })

        suspend fun mediaUrlAt(position: Int): String? {
            require(position > 0)
            val ref = pageByPosition[position]?.reference ?: reference
            val page =
                checkNotNull(if (ref == null || ref == reference) data else tool.resolve(ref))
            require(page.queueLookup == queue)
            if (queue) {
                require(page.queue == data?.queue)
            } else {
                require(targetId != null && page.playlist?.id == targetId)
            }
            page.row(position)?.let { return it.url }
            val fact = page.facts.lastOrNull()
            if (fact?.get("operation")?.jsonPrimitive?.content == PlaylistOperation.VIEW.name &&
                fact["outcome"]?.jsonPrimitive?.content == "found" && position > page.total
            ) {
                return null
            }
            throw AssistantException(PlaylistQueryError.ROW_NOT_IN_REFERENCE)
        }

        val urls = (mediaPositions.map { checkNotNull(mediaUrlAt(it)) } + this.urls).distinct()
        val startUrl = startMediaPosition?.let { mediaUrlAt(it) }
        val position = placement?.let {
            val anchor = when (it) {
                Placement.NEXT -> checkNotNull(data?.currentUrl)
                Placement.AFTER, Placement.BEFORE ->
                    anchorUrl ?: checkNotNull(mediaUrlAt(checkNotNull(anchorPosition)))

                else -> null
            }
            MediaPosition(placement = it, relativeToMediaUrl = anchor)
        }
        val sourceRef = filter?.feedUrl?.takeIf { it.startsWith("source-") }
        val resolvedFilter = if (sourceRef != null) {
            filter.copy(feedUrl = checkNotNull(data?.source(sourceRef)))
        } else {
            filter
        }
        val usesListedMedia = needsRows || sourceRef != null
        if (usesListedMedia) {
            require(data != null && (queue || data.playlist?.id == targetId))
        }
        return PlaylistPlan(
            operation = operation,
            targetName = name ?: target?.name,
            id = if (operation == PlaylistOperation.CREATE) {
                Uuid.random().toString()
            } else {
                targetId ?: id
            },
            mediaOwnerId = data?.playlist?.id?.takeIf { usesListedMedia && !queue },
            queueTarget = queue,
            queue = data?.queue,
            newName = newName,
            ifNameAbsent = ifNameAbsent,
            episodes = resolveEpisodes(),
            sourceRows = resolveSourceRows(),
            urls = urls,
            position = position,
            filter = resolvedFilter,
            sort = order,
            listSort = listSort,
            ascending = ascending,
            toList = toId,
            play = play,
            startArticle = startArticleId,
            startUrl = startUrl,
            missingStart = startMediaPosition != null && startUrl == null,
            manualFrom = manualFrom,
            editOptions = PlaylistEditOptions(
                expectedName = name ?: target?.name,
                expectedSortOrder = expectedSortOrder,
                expectedShuffleEnabled = expectedShuffleEnabled,
                sortConflictResolution = sortResolution,
            ),
        )
    }

    private suspend fun PlaylistSelection.resolveSourceRows() = sourceRows.map { source ->
        checkNotNull(tool.resolve(source.reference)?.row(source.position))
    }.distinctBy { it.url }

    private suspend fun PlaylistSelection.resolveEpisodes(): List<EpisodeMediaSelection> {
        val restricted = scope as? ArticleSearchScope.Restricted
        val known = articles.candidates(
            restricted?.articleIds.orEmpty().associateWith { it } + tool.verifiedArticles
        )
        val ids =
            (articleIds + recommendationPositions.map { articles.recentArticleIds[it - 1] }).distinct()
        if (operation == PlaylistOperation.ADD) require(ids.isNotEmpty() || sourceRows.isNotEmpty())
        if (!addsEpisodes) require(ids.isEmpty())
        require(articleFormats.keys.all { it in ids })

        val mediaById = ids.groupBy { articleFormats[it] ?: format }.flatMap { (format, group) ->
            repository.resolveEpisodeMedia(articleIds = group, format = format)
        }.associateBy { it.articleId }
        return ids.map { id ->
            val media = mediaById.getValue(id)
            val inScope =
                restricted == null || id in restricted.articleIds || media.feedUrl in restricted.feedUrls
            val title = known[id] ?: if (inScope) media.title else id
            media.copy(title = title, urls = if (inScope) media.urls else emptyList())
        }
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
                    evidence = evidence
                ),
                articles = ArticleTargets(sources.filterIsInstance<ArticleTargetSource>()),
                scope = scope,
                evidence = evidence,
            )
        }
    }
}
