package com.skyd.podaura.nano.capabilities.downloads

import com.skyd.podaura.api.model.bean.article.ArticleQuery
import com.skyd.podaura.api.model.bean.article.ArticleRecord
import com.skyd.podaura.api.model.bean.article.ArticleSearchScope
import com.skyd.podaura.api.model.bean.download.AttachmentMediaKind
import com.skyd.podaura.api.model.bean.download.DownloadArticle
import com.skyd.podaura.api.model.bean.download.DownloadArticleScope
import com.skyd.podaura.api.model.bean.download.DownloadAttachment
import com.skyd.podaura.api.model.bean.download.DownloadTarget
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.repository.IArticleRepository
import com.skyd.podaura.api.model.repository.IDownloadQueueRepository
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.ArticleTargetSource
import com.skyd.podaura.nano.capabilities.ArticleTargets
import com.skyd.podaura.nano.capabilities.articles.articleSearchModule
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContent
import com.skyd.podaura.nano.capabilities.articles.model.bean.ArticleSearchContext
import com.skyd.podaura.nano.capabilities.articles.model.bean.AssistantArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.RecommendedArticle
import com.skyd.podaura.nano.capabilities.articles.model.bean.ValidatedAssistantAnswer
import com.skyd.podaura.nano.capabilities.feeds.StubFeedRepository
import com.skyd.podaura.nano.capabilities.feeds.feedSearchModule
import com.skyd.podaura.nano.core.AssistantAnswerKind
import com.skyd.podaura.nano.core.AssistantHistoryTurn
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.di.nanoModule
import com.skyd.podaura.nano.runtime.HttpReply
import com.skyd.podaura.nano.runtime.HttpScript
import com.skyd.podaura.nano.runtime.KoogAssistantRuntime
import com.skyd.podaura.nano.runtime.KoogTurnCapabilities
import com.skyd.podaura.nano.runtime.chatCompletion
import com.skyd.podaura.nano.runtime.chatToolCalls
import com.skyd.podaura.nano.runtime.nanoJson
import com.skyd.podaura.nano.runtime.testConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadCapabilityTest {
    private class RunResult(
        private val events: List<AssistantRunEvent>,
        val plans: List<DownloadPlan>,
    ) : List<AssistantRunEvent> by events {
        fun plan() = plans.single()
    }

    @Test
    fun aFollowupGetsTheDownloadCountsAlongsideTheActualReply() = runTest {
        val result = DownloadOutcome(
            added = 2,
            existing = 1,
            failed = 0,
            matchedCount = 3,
            remainingCount = 10,
            limitExceeded = false,
        )
        val submission = DownloadSubmission(
            id = "commit",
            messageId = 2,
            requestedCount = 3,
            receipt = result,
            state = DownloadSubmissionState.FINISHED,
        )
        val earlier = AssistantHistoryTurn(
            question = "Download them",
            reply = "I've handled it.",
            content = DownloadContent(submissions = listOf(submission)).historySnapshot(),
        )
        val script = HttpScript(chatCompletion("Two were added."))
        scriptedRun(
            script = script,
            repository = Downloads(emptyList()),
            request = AssistantTurnRequest("How many?", history = listOf(earlier)),
        )
        val prompt = script.requests.single().toString()
        assertTrue("I've handled it." in prompt && "Added: 2." in prompt && "Already queued: 1." in prompt)
    }

    @Test
    fun delegatedRequestUsesRealSearchEvidenceAndQueuesSelectedEpisodes() = runTest {
        val question = "帮我挑 3 集适合入门的并下载"
        val repository = Downloads((1..4).map { episode(it.toString(), audio(it.toString())) })
        val script = HttpScript(
            chatToolCalls("search_articles", "search" to """{"keywords":["入门"]}"""),
            chatToolCalls("load_capabilities", "load" to """{"ids":["downloads"]}"""),
            submitCall(SubmitDownloadArgs(articleIds = listOf("1", "3", "4"))),
            chatCompletion("Done"),
        )
        val events = scriptedRun(script, repository, AssistantTurnRequest(question))
        assertEquals(
            listOf("1", "3", "4"),
            events.plan().targets.map { (it as DownloadTarget.Attachment).articleId },
        )
        assertEquals(4, script.requests.size)
        assertFalse("submit_download" in script.requests[1].toString())
        val loaded = script.requests[2]
        assertTrue("submit_download" in loaded.toString())
        assertTrue("list_feed_episodes" in loaded.toString())
        assertTrue("list_download_attachments" in loaded.toString())
        assertFalse("read_download_history" in loaded.toString())
        assertTrue(events.filterIsInstance<AssistantRunEvent.ContentReady>().single().content is DownloadContent)
        assertEquals(AssistantRunEvent.Completed, events.last())
    }

    @Test
    fun recommendationPositionsQueueEpisodeAndRejectOutOfRangePositions() = runTest {
        val ids = listOf("local-a", "local-b")
        val repository = Downloads(ids.map { episode(it, audio(it)) })
        val recommendations = ArticleSearchContent.recommendations(
            ValidatedAssistantAnswer(
                kind = AssistantAnswerKind.RESULTS,
                text = "",
                articles = ids.map { id ->
                    RecommendedArticle(
                        article = AssistantArticle(articleId = id, title = id, sourceName = "", snippet = ""),
                        reason = "",
                    )
                },
            )
        )
        val script = HttpScript(
            submitCall(SubmitDownloadArgs(recommendationPositions = listOf(9)), id = "submit-bad"),
            submitCall(SubmitDownloadArgs(recommendationPositions = listOf(2)), id = "submit-ok"),
            chatCompletion("Done"),
        )
        val result = scriptedRun(
            request = AssistantTurnRequest(
                question = "下载刚才推荐的第二期",
                latestLocalSnapshot = recommendations.historySnapshot(),
            ),
            repository = repository,
            script = script,
        )
        assertTrue("INVALID_RECOMMENDATION_POSITION" in script.requests[1].toString())
        assertEquals(listOf(audioTarget("local-b")), result.plan().targets)
    }

    @Test
    fun conflictingDisplaysCannotAuthorizeAnOrdinalInEitherPluginOrder() {
        fun source(vararg ids: String) = object : ArticleTargetSource {
            override val recentArticleIds = ids.toList()
            override val rememberedArticles = ids.associateWith { it }
            override fun currentArticles() = mapOf("A" to ids.first())
        }
        val sources = listOf(source("A", "B"), source("C"))
        for (order in listOf(sources, sources.reversed())) {
            val targets = ArticleTargets(order)
            assertTrue(targets.recentArticleIds.isEmpty())
            assertEquals(setOf("A", "B", "C"), targets.rememberedArticles.keys)
            val candidates = targets.candidates(context = mapOf("A" to "context"))
            assertFalse("A" in candidates)
        }
    }

    @Test
    fun listFeedEpisodesHidesSubscriptionUrlSupportsFilteringAndLetsModelExcludeEpisodes() = runTest {
        val feedTitle = "Morning <live> HTTPS://other.test/private"
        val feed = DownloadFeedReference(title = feedTitle, feedUrl = feedUrl)
        val jan1 = LocalDate(2026, 1, 1).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val jan5 = LocalDate(2026, 1, 5).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val jan10 = LocalDate(2026, 1, 10).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val repository = Downloads(
            rows = listOf(
                episode("ep-new", audio("ep-new"), attachment("ep-new.pdf", "application/pdf")),
                episode("ep-bonus", audio("ep-bonus")),
                episode("ep-old", audio("ep-old")),
            ),
            dates = mapOf("ep-new" to jan10, "ep-bonus" to jan5, "ep-old" to jan1),
        )
        val chosenId = audioTarget("ep-new").key
        val script = HttpScript(
            chatToolCalls(
                "list_feed_episodes",
                "list" to """{"feedId":"remembered-feed-1","publishedFrom":"2026-01-02","publishedBefore":"2026-01-11"}""",
            ),
            submitCall(SubmitDownloadArgs(attachmentIds = listOf(chosenId))),
            chatCompletion("Queued ep-new audio only."),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Download audio from Jan 2-10 except bonus",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(feed))),
            ),
        )
        val listResponse = toolResult(script.requests[1], "list")
        assertFalse(feedUrl in script.requests[0].toString())
        assertFalse("https://other.test" in listResponse.lowercase())
        assertTrue("Morning <live> [link]" in listResponse)
        val episodes = Json.parseToJsonElement(listResponse).jsonObject
            .getValue("episodes").jsonArray
        assertEquals(listOf("ep-new", "ep-bonus"), episodes.map {
            it.jsonObject.getValue("articleId").jsonPrimitive.content
        })
        assertEquals(listOf(audioTarget("ep-new")), result.plan().targets)
    }

    @Test
    fun listDownloadAttachmentsPaginatesAndValidatesPickedAttachments() = runTest {
        val attachments = (1..25).map { audio("file-$it") }
        val repository = Downloads(listOf(episode("ep-1", *attachments.toTypedArray())))
        val secondPageTarget = DownloadTarget.Attachment("ep-1", attachments[21].url)
        val script = HttpScript(
            chatToolCalls("list_download_attachments", "p1" to """{"articleId":"ep-1"}"""),
            chatToolCalls("list_download_attachments", "p2" to """{"articleId":"ep-1","offset":20}"""),
            submitCall(SubmitDownloadArgs(attachmentIds = listOf("non-existent-id")), id = "submit-bad"),
            submitCall(SubmitDownloadArgs(attachmentIds = listOf(secondPageTarget.key)), id = "submit-ok"),
            chatCompletion("Done"),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest("Download file 22"),
        )
        val p1 = Json.parseToJsonElement(toolResult(script.requests[1], "p1")).jsonObject
        assertEquals("20", p1.getValue("nextOffset").jsonPrimitive.content)
        val p2 = Json.parseToJsonElement(toolResult(script.requests[2], "p2")).jsonObject
        assertFalse("nextOffset" in p2)
        assertTrue("UNKNOWN_ATTACHMENT_ID" in script.requests[3].toString())
        assertEquals(listOf(secondPageTarget), result.plan().targets)
    }

    @Test
    fun multiAttachmentArticleReturnsAmbiguousAttachmentsWithoutSubmittingThenQueuesChosenOrAll() = runTest {
        val multi = episode("multi", audio("a"), attachment("video.mp4", "video/mp4"))
        val single = episode("single", audio("s"))
        val repository = Downloads(listOf(single, multi))

        // Only multi-attachment article -> returns ambiguousAttachments without calling submit.
        val clarifyScript = HttpScript(
            submitCall(SubmitDownloadArgs(articleIds = listOf("multi"))),
            chatCompletion("Which file would you like: a.mp3 or video.mp4?"),
        )
        val clarifyRun = scriptedRun(
            script = clarifyScript,
            repository = repository,
            request = AssistantTurnRequest("Download multi"),
        )
        assertTrue(clarifyRun.plans.isEmpty())
        val ambiguousJson = Json.parseToJsonElement(
            toolResult(clarifyScript.requests[1], "submit")
        ).jsonObject
        val ambiguousFiles = ambiguousJson.getValue("ambiguousAttachments").jsonArray
            .single().jsonObject.getValue("files").jsonArray
        assertEquals(2, ambiguousFiles.size)

        // Mixed single + multi -> submits single AND reports multi in ambiguousAttachments;
        // follow-up calls with mediaKind and allAttachments=true queue filtered or all files.
        val mixedScript = HttpScript(
            submitCall(SubmitDownloadArgs(articleIds = listOf("single", "multi")), id = "submit-1"),
            submitCall(
                SubmitDownloadArgs(
                    articleIds = listOf("multi"),
                    mediaKind = DownloadMediaKind.AUDIO,
                ),
                id = "submit-audio",
            ),
            submitCall(
                SubmitDownloadArgs(articleIds = listOf("multi"), allAttachments = true),
                id = "submit-all",
            ),
            chatCompletion("Queued all files."),
        )
        val mixedRun = scriptedRun(
            script = mixedScript,
            repository = repository,
            request = AssistantTurnRequest("Download single and all files of multi"),
        )
        assertEquals(3, mixedRun.plans.size)
        assertEquals(listOf(audioTarget("s").copy(articleId = "single")), mixedRun.plans[0].targets)
        assertTrue("ambiguousAttachments" in toolResult(mixedScript.requests[1], "submit-1"))
        assertEquals(listOf(audioTarget("a").copy(articleId = "multi")), mixedRun.plans[1].targets)
        assertEquals(2, mixedRun.plans[2].targets.size)
    }

    @Test
    fun feedRangeSupportsLargeQuantityAndRequiresExplicitRangeOrValidDates() = runTest {
        val feed = DownloadFeedReference(title = "Daily Show", feedUrl = feedUrl)
        val rows = (1..30).map { episode("ep-$it", audio("ep-$it")) }
        val repository = Downloads(rows)
        val script = HttpScript(
            submitCall(
                SubmitDownloadArgs(feeds = listOf(DownloadFeedRange(feedId = "remembered-feed-1"))),
                id = "submit-missing-range",
            ),
            submitCall(
                SubmitDownloadArgs(
                    feeds = listOf(
                        DownloadFeedRange(
                            feedId = "remembered-feed-1",
                            publishedFrom = "2026-05-10",
                            publishedBefore = "2026-05-01",
                        )
                    )
                ),
                id = "submit-bad-dates",
            ),
            submitCall(
                SubmitDownloadArgs(
                    feeds = listOf(DownloadFeedRange(feedId = "remembered-feed-1", latest = 25))
                ),
                id = "submit-ok",
            ),
            chatCompletion("Queued 25 episodes."),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Download latest 25 episodes",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(feed))),
            ),
        )
        assertTrue("RANGE_REQUIRED" in script.requests[1].toString())
        assertTrue("INVALID_DATE_RANGE" in script.requests[2].toString())
        assertEquals(25, result.plan().targets.size)
    }

    @Test
    fun restrictedScopeBlocksUnauthorizedArticlesFeedsAndAttachmentListing() = runTest {
        val allowedFeed = "https://allowed.test/rss"
        val secretFeed = "https://secret.test/rss"
        val repository = Downloads(
            listOf(
                DownloadArticle("ok", "Public Ep", allowedFeed, listOf(audio("ok"))),
                DownloadArticle("secret", "Secret Title", secretFeed, listOf(audio("secret"))),
            )
        )
        val script = HttpScript(
            chatToolCalls("list_download_attachments", "list" to """{"articleId":"secret"}"""),
            chatToolCalls("list_feed_episodes", "feed" to """{"feedId":"remembered-feed-2"}"""),
            submitCall(SubmitDownloadArgs(articleIds = listOf("ok", "secret"))),
            chatCompletion("Done"),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Download ok and secret",
                context = ArticleSearchContext(
                    scope = ArticleSearchScope.Restricted(
                        feedUrls = setOf(allowedFeed),
                        articleIds = setOf("ok"),
                    )
                ),
                evidence = listOf(
                    DownloadRequestEvidence(
                        localFeeds = listOf(
                            DownloadFeedReference("Allowed", allowedFeed),
                            DownloadFeedReference("Secret Feed", secretFeed),
                        )
                    )
                ),
            ),
        )
        assertTrue("ARTICLE_UNAVAILABLE" in toolResult(script.requests[1], "list"))
        assertTrue("UNKNOWN_FEED_ID" in toolResult(script.requests[2], "feed"))
        assertFalse("Secret Title" in script.requests.joinToString())
        assertFalse("Secret Feed" in script.requests.joinToString())
        assertEquals(listOf(DownloadTarget.Attachment("ok", audio("ok").url)), result.plan().targets)
        assertEquals(
            listOf(DownloadIssue(title = "secret", kind = DownloadIssueKind.ARTICLE_UNAVAILABLE)),
            result.plan().issues,
        )
    }

    @Test
    fun directLinksValidateSchemeAndReportFileAndNetworkFailures() = runTest {
        val repository = Downloads(
            rows = emptyList(),
            throwingLinks = setOf("https://broken.test/file.mp3"),
        )
        val script = HttpScript(
            submitCall(
                SubmitDownloadArgs(directLinks = listOf("ftp://media.test/a.mp3")),
                id = "submit-bad-scheme",
            ),
            submitCall(
                SubmitDownloadArgs(directLinks = listOf("https:///a.mp3")),
                id = "submit-missing-host",
            ),
            submitCall(
                SubmitDownloadArgs(directLinks = listOf("https://user:pass@media.test/a.mp3")),
                id = "submit-userinfo",
            ),
            submitCall(
                SubmitDownloadArgs(
                    directLinks = listOf(
                        "https://media.test/audio.mp3",
                        "https://media.test/page.html",
                        "https://broken.test/file.mp3",
                    )
                ),
                id = "submit-links",
            ),
            chatCompletion("Done"),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest("Download these links"),
        )
        assertTrue("INVALID_DIRECT_LINK" in script.requests[1].toString())
        assertTrue("INVALID_DIRECT_LINK" in script.requests[2].toString())
        assertTrue("INVALID_DIRECT_LINK" in script.requests[3].toString())
        assertEquals(
            listOf(DownloadTarget.DirectLink("https://media.test/audio.mp3")),
            result.plan().targets,
        )
        assertEquals(
            listOf(
                DownloadIssue("page.html", DownloadIssueKind.FILE_LINK_REQUIRED),
                DownloadIssue("file.mp3", DownloadIssueKind.LINK_CHECK_FAILED),
            ),
            result.plan().issues,
        )
        assertEquals(
            setOf(
                "https://media.test/audio.mp3",
                "https://media.test/page.html",
                "https://broken.test/file.mp3",
            ),
            repository.probed.toSet(),
        )
    }

    @Test
    fun feedRangeWithMediaKindFiltersBeforeApplyingLatestAndReportsNoMatch() = runTest {
        val feed = DownloadFeedReference("Mixed Feed", feedUrl)
        val repository = Downloads(
            listOf(
                episode("v1", attachment("v1.mp4", "video/mp4")),
                episode("v2", attachment("v2.mp4", "video/mp4")),
                episode("text-only"),
                episode("a1", audio("a1")),
                episode("a2", audio("a2")),
                episode("a3", audio("a3")),
            )
        )
        val script = HttpScript(
            submitCall(
                SubmitDownloadArgs(
                    feeds = listOf(DownloadFeedRange(feedId = "remembered-feed-1", latest = 2)),
                    mediaKind = DownloadMediaKind.AUDIO,
                ),
                id = "submit-audio",
            ),
            submitCall(
                SubmitDownloadArgs(
                    feeds = listOf(DownloadFeedRange(feedId = "remembered-feed-1", allEpisodes = true)),
                    mediaKind = DownloadMediaKind.PLAYLIST,
                ),
                id = "submit-playlist",
            ),
            chatCompletion("Done"),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Download latest 2 audio episodes",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(feed))),
            ),
        )
        assertEquals(2, result.plans.size)
        assertEquals(listOf(audioTarget("a1"), audioTarget("a2")), result.plans[0].targets)
        assertEquals(emptyList(), result.plans[0].issues)
        assertEquals(emptyList(), result.plans[1].targets)
        assertEquals(
            listOf(DownloadIssue("Mixed Feed", DownloadIssueKind.NO_MATCH)),
            result.plans[1].issues,
        )
    }

    @Test
    fun ambiguousAttachmentsWithMediaKindReportTotalAndMatchingFilesConsistently() = runTest {
        val videos = (1..4).map { attachment("v$it.mp4", "video/mp4") }
        val audios = (1..6).map { audio("a$it") }
        val repository = Downloads(
            listOf(episode("mixed", *(videos + audios).toTypedArray()))
        )
        val script = HttpScript(
            submitCall(
                SubmitDownloadArgs(
                    articleIds = listOf("mixed"),
                    mediaKind = DownloadMediaKind.AUDIO,
                ),
                id = "submit-mixed",
            ),
            chatCompletion("Which audio file would you like?"),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest("Download audio from mixed"),
        )
        assertTrue(result.plans.isEmpty())
        val item = Json.parseToJsonElement(toolResult(script.requests[1], "submit-mixed"))
            .jsonObject.getValue("ambiguousAttachments").jsonArray.single().jsonObject
        assertEquals("10", item.getValue("totalFiles").jsonPrimitive.content)
        assertEquals("6", item.getValue("matchingFiles").jsonPrimitive.content)
        assertEquals("true", item.getValue("moreFiles").jsonPrimitive.content)
        val positions = item.getValue("files").jsonArray.map {
            it.jsonObject.getValue("position").jsonPrimitive.content.toInt()
        }
        assertEquals(listOf(5, 6, 7, 8, 9), positions)
    }

    @Test
    fun attachmentUnavailableAndConflictingSelectionsReturnControlledErrors() = runTest {
        val firstAudio = audio("first")
        val secondAudio = audio("second")
        val repository = Downloads(listOf(episode("ep", firstAudio, secondAudio)))
        val staleKey = DownloadTarget.Attachment("ep", firstAudio.url).key
        val script = HttpScript(
            chatToolCalls("list_download_attachments", "list" to """{"articleId":"ep"}"""),
            submitCall(
                SubmitDownloadArgs(attachmentIds = listOf(staleKey), allAttachments = true),
                id = "submit-conflict-all",
            ),
            submitCall(
                SubmitDownloadArgs(
                    attachmentIds = listOf(staleKey),
                    mediaKind = DownloadMediaKind.AUDIO,
                ),
                id = "submit-conflict-kind",
            ),
            submitCall(
                SubmitDownloadArgs(attachmentIds = listOf(staleKey)),
                id = "submit-stale",
            ),
            chatCompletion("That file is no longer available."),
        )
        repository.onAfterArticlesByIds = {
            repository.articles["ep"] = episode("ep", secondAudio)
        }
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest("Download first audio"),
        )
        assertTrue(result.plans.isEmpty())
        assertTrue("CONFLICTING_ATTACHMENT_SELECTION" in script.requests[2].toString())
        assertTrue("CONFLICTING_ATTACHMENT_SELECTION" in script.requests[3].toString())
        assertTrue("ATTACHMENT_UNAVAILABLE" in script.requests[4].toString())
    }

    @Test
    fun repositoryFailuresReturnControlledErrorsWithoutLeakingHostMessage() = runTest {
        val feed = DownloadFeedReference("Broken Feed", feedUrl)
        val secretError = "sqlite failure at /data/private/secret.db"
        val repository = Downloads(emptyList(), failReadMessage = secretError)
        val script = HttpScript(
            chatToolCalls("list_download_attachments", "list-a" to """{"articleId":"ep-1"}"""),
            chatToolCalls("list_feed_episodes", "list-f" to """{"feedId":"remembered-feed-1"}"""),
            submitCall(SubmitDownloadArgs(articleIds = listOf("ep-1")), id = "submit-fail"),
            chatCompletion("Could not read local episodes."),
        )
        val events = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Download ep-1",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(feed))),
            ),
        )
        assertEquals(AssistantRunEvent.Completed, events.last())
        assertTrue("READ_FAILED" in toolResult(script.requests[1], "list-a"))
        assertTrue("READ_FAILED" in toolResult(script.requests[2], "list-f"))
        assertTrue("READ_FAILED" in toolResult(script.requests[3], "submit-fail"))
        assertFalse(secretError in script.requests.joinToString())
    }

    @Test
    fun compactReceiptBoundsLargeIssuesAndPromptRebuildRetainsLatestFeedPage() = runTest {
        val manyIssues = (1..200).map { index ->
            DownloadIssue(
                title = "Episode $index " + "x".repeat(200),
                kind = DownloadIssueKind.MISSING_ATTACHMENT,
            )
        }
        val heavy = DownloadContent(issues = manyIssues)
        val normal = heavy.receipt(compact = false)
        assertEquals(20, normal.getValue("issues").jsonArray.size)
        assertEquals("180", normal.getValue("omittedIssues").jsonPrimitive.content)
        val compact = heavy.receipt(compact = true)
        assertEquals(5, compact.getValue("issues").jsonArray.size)
        assertEquals("195", compact.getValue("omittedIssues").jsonPrimitive.content)
        assertTrue(compact.toString().length < 1_000)

        val emptyRows = (1..200).map { index ->
            DownloadArticle("empty-$index", "No file $index " + "x".repeat(140), feedUrl, emptyList())
        }
        val emptyFeed = DownloadFeedReference("Text Only Feed", feedUrl)
        val heavyEvents = scriptedRun(
            script = HttpScript(
                submitCall(
                    SubmitDownloadArgs(
                        feeds = listOf(DownloadFeedRange(feedId = "remembered-feed-1", allEpisodes = true))
                    ),
                    id = "submit-200",
                ),
                chatCompletion("None of the episodes have attachments."),
            ),
            repository = Downloads(emptyRows),
            request = AssistantTurnRequest(
                question = "Download all episodes",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(emptyFeed))),
            ),
        )
        assertEquals(AssistantRunEvent.Completed, heavyEvents.last())
        assertEquals(200, heavyEvents.plan().issues.size)

        val feed = DownloadFeedReference("Large Feed", feedUrl)
        val rows = (1..40).map { index ->
            val title = "Ep-$index-" + "t".repeat(120)
            if (index == 25) {
                DownloadArticle("ep-$index", title, feedUrl, emptyList())
            } else {
                DownloadArticle(
                    articleId = "ep-$index",
                    title = title,
                    feedUrl = feedUrl,
                    attachments = (1..5).map { file -> audio("ep-$index-file-$file-${"a".repeat(120)}") },
                )
            }
        }
        val repository = Downloads(rows)
        val script = HttpScript(
            chatToolCalls("list_feed_episodes", "page-1" to """{"feedId":"remembered-feed-1","offset":0}"""),
            chatToolCalls("list_feed_episodes", "page-2" to """{"feedId":"remembered-feed-1","offset":20}"""),
            chatCompletion("Checked page 2."),
        )
        val events = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Browse page 2 of Large Feed",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(feed))),
            ),
        )
        assertEquals(AssistantRunEvent.Completed, events.last())
        val finalMessages = script.requests.last().getValue("messages").jsonArray
        assertTrue(finalMessages.none { it.jsonObject["role"]?.jsonPrimitive?.content == "tool" })
        val rebuiltSnapshot = finalMessages.joinToString("\n") {
            it.jsonObject["content"]?.jsonPrimitive?.content.orEmpty()
        }
        assertTrue("lastFeedPage" in rebuiltSnapshot)
        assertTrue("\"offset\":20" in rebuiltSnapshot)
        assertTrue("ep-25" in rebuiltSnapshot)
        assertTrue("listedAttachments" in rebuiltSnapshot)
        assertTrue("ep-40" in rebuiltSnapshot)
    }

    @Test
    fun missingAttachmentsAndFeedNoMatchProduceIssuesAndDeduplicateOverlappingArticles() = runTest {
        val feed = DownloadFeedReference("Tech", feedUrl)
        val emptyFeed = DownloadFeedReference("Empty https://hidden.test/rss", "https://empty.test/rss")
        val repository = Downloads(
            listOf(
                episode("with-audio", audio("with-audio")),
                episode("no-audio"),
            )
        )
        val script = HttpScript(
            submitCall(
                SubmitDownloadArgs(
                    articleIds = listOf("with-audio", "no-audio"),
                    feeds = listOf(
                        DownloadFeedRange(feedId = "remembered-feed-1", allEpisodes = true),
                        DownloadFeedRange(feedId = "remembered-feed-2", allEpisodes = true),
                    ),
                )
            ),
            chatCompletion("Done"),
        )
        val result = scriptedRun(
            script = script,
            repository = repository,
            request = AssistantTurnRequest(
                question = "Download all",
                evidence = listOf(DownloadRequestEvidence(localFeeds = listOf(feed, emptyFeed))),
            ),
        )
        assertEquals(listOf(audioTarget("with-audio")), result.plan().targets)
        assertEquals(
            listOf(
                DownloadIssue("no-audio", DownloadIssueKind.MISSING_ATTACHMENT),
                DownloadIssue("Empty [link]", DownloadIssueKind.NO_MATCH),
            ),
            result.plan().issues,
        )
    }

    private fun toolResult(request: JsonObject, callId: String): String =
        request.getValue("messages").jsonArray
            .map { it.jsonObject }
            .first {
                it["role"]?.jsonPrimitive?.content == "tool" &&
                        it["tool_call_id"]?.jsonPrimitive?.content == callId
            }
            .getValue("content").jsonPrimitive.content

    private suspend fun scriptedRun(
        script: HttpScript,
        repository: Downloads,
        request: AssistantTurnRequest,
        feedSource: IFeedRepository = object : StubFeedRepository() {
            override suspend fun query(query: FeedQuery) = emptyList<FeedRecord>()
        },
    ) = withContext(Dispatchers.Default) {
        val plans = mutableListOf<DownloadPlan>()
        val evidence = request.downloadEvidence.copy(
            submit = { plan ->
                plans += plan
                DownloadContent(issues = plan.issues)
            },
        )
        val prepared = request.copy(
            evidence = request.evidence.filterNot { it is DownloadRequestEvidence } + evidence
        )
        val articleSource = object : IArticleRepository {
            override suspend fun query(scope: ArticleSearchScope, query: ArticleQuery) =
                repository.articles.values.take(query.limit).map { article ->
                    ArticleRecord(
                        articleId = article.articleId,
                        title = article.title,
                        description = "适合入门",
                    )
                }
        }
        val app = koinApplication {
            modules(
                nanoModule,
                downloadModule,
                feedSearchModule,
                articleSearchModule,
                module {
                    single<IArticleRepository> { articleSource }
                    single<IFeedRepository> { feedSource }
                    single<IDownloadQueueRepository> { repository }
                },
            )
        }
        try {
            val runtime = KoogAssistantRuntime(
                capabilities = app.koin.get<KoogTurnCapabilities>()::create,
                httpClient = script::client,
            )
            RunResult(runtime.run(prepared, testConnection()).toList(), plans)
        } finally {
            app.close()
        }
    }

    private class Downloads(
        rows: List<DownloadArticle>,
        private val dates: Map<String, Long> = emptyMap(),
        private val throwingLinks: Set<String> = emptySet(),
        private val failReadMessage: String? = null,
    ) : IDownloadQueueRepository {
        val articles = rows.associateBy { it.articleId }.toMutableMap()
        var onAfterArticlesByIds: (() -> Unit)? = null
        private val probeLock = Mutex()
        val probed = mutableListOf<String>()

        override suspend fun articlesByIds(articleIds: List<String>): List<DownloadArticle> {
            failReadMessage?.let { error(it) }
            val result = articleIds.mapNotNull(articles::get)
            onAfterArticlesByIds?.invoke()
            return result
        }

        override suspend fun articlesInFeed(scope: DownloadArticleScope): List<DownloadArticle> {
            failReadMessage?.let { error(it) }
            val matching = articles.values.filter { article ->
                val published = dates[article.articleId]
                article.feedUrl == scope.feedUrl && (published == null ||
                        (scope.publishedFromMillis?.let { published >= it } ?: true) &&
                        (scope.publishedBeforeMillis?.let { published < it } ?: true))
            }
            return matching.take(scope.limit ?: matching.size)
        }

        override suspend fun checkDirectLink(url: String): Boolean {
            probeLock.withLock { probed += url }
            if (url in throwingLinks) error("Network timeout")
            return url.endsWith(".mp3")
        }

        override suspend fun submit(
            batchId: String,
            submissionId: String,
            targets: List<DownloadTarget>,
        ) = error("Validation must never submit downloads")

        override suspend fun receipt(batchId: String, submissionId: String) =
            error("Validation must never access receipts")
    }

    private companion object {
        const val feedUrl = "https://subscriptions.test/feed?token=private"

        fun episode(id: String, vararg attachments: DownloadAttachment) =
            DownloadArticle(
                articleId = id,
                title = id,
                feedUrl = feedUrl,
                attachments = attachments.toList(),
            )

        fun attachment(name: String, type: String) = DownloadAttachment(
            url = "https://media.test/$name",
            type = type,
            length = 123L,
            mediaKind = when (type.substringBefore('/')) {
                "audio" -> AttachmentMediaKind.Audio
                "video" -> AttachmentMediaKind.Video
                else -> AttachmentMediaKind.Other
            },
        )

        fun audio(id: String) = attachment("$id.mp3", "audio/mpeg")

        fun audioTarget(id: String) = DownloadTarget.Attachment(articleId = id, url = audio(id).url)

        fun submitCall(args: SubmitDownloadArgs, id: String = "submit"): HttpReply =
            chatToolCalls("submit_download", id to nanoJson.encodeToString(args))
    }
}
