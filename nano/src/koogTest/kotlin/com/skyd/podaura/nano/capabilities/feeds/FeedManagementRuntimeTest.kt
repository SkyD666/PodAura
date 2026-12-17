package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedField
import com.skyd.podaura.api.model.bean.feed.FeedGroup
import com.skyd.podaura.api.model.bean.feed.FeedGroupResult
import com.skyd.podaura.api.model.bean.feed.FeedOverride
import com.skyd.podaura.api.model.bean.feed.FeedQuery
import com.skyd.podaura.api.model.bean.feed.FeedRecord
import com.skyd.podaura.api.model.bean.feed.FeedRefreshResult
import com.skyd.podaura.api.model.bean.feed.FeedRemovalPreview
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.api.model.bean.feed.FeedWriteError
import com.skyd.podaura.api.model.bean.feed.FeedWriteResult
import com.skyd.podaura.api.model.repository.IFeedGroupRepository
import com.skyd.podaura.nano.capabilities.feeds.model.repository.LocalFeedSearchRepository
import com.skyd.podaura.nano.core.AssistantRunEvent
import com.skyd.podaura.nano.core.AssistantTurnRequest
import com.skyd.podaura.nano.model.bean.conversation.AssistantSessionTurn
import com.skyd.podaura.nano.model.bean.conversation.ConversationCardView
import com.skyd.podaura.nano.model.repository.conversation.ConversationHistory
import com.skyd.podaura.nano.model.repository.conversation.ConversationToolTurn
import com.skyd.podaura.nano.runtime.AppActionTool
import com.skyd.podaura.nano.runtime.HttpScript
import com.skyd.podaura.nano.runtime.KoogAssistantRuntime
import com.skyd.podaura.nano.runtime.chatCompletion
import com.skyd.podaura.nano.runtime.chatToolCalls
import com.skyd.podaura.nano.runtime.testConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class FeedManagementRuntimeTest {
    @Test
    fun modelCanAddThenEditByReceiptWithoutSearchingOrOpeningACard() = runTest {
        val library = Library()
        val pasted = "https://show.test/rss?token=user-supplied&lang=zh"
        val script = HttpScript(
            chatToolCalls(
                "add_feed",
                "a" to """{"url":"$pasted","changes":{"nickname":{"value":"Morning"},"notificationsEnabled":false}}""",
            ),
            chatToolCalls("edit_feed", "b" to """{"feedId":"managed-1-1","changes":{"groupId":"missing","muted":true}}"""),
            chatCompletion("Muted. Which group should I use?"),
        )
        run(script = script, library = library, question = "订阅 $pasted")
        assertTrue("订阅 $pasted" in script.requests.first().getValue("messages").toString())
        assertEquals(listOf("add", "edit"), library.writes)
        assertEquals(0, library.queries.size)
        assertEquals(FeedOverride("Morning"), library.added?.nickname)
        assertEquals(false, library.added?.notificationsEnabled)
        assertEquals(true, library.edited?.muted)
        assertEquals(pasted, library.editedUrl)
        val result = script.requests.last().toString()
        assertTrue("PARTIAL" in result && "GROUP_NOT_FOUND" in result)
        assertFalse("private-token" in result)
    }

    @Test
    fun searchAndEditKeepLocalAddressesOutOfTheModelAndRejectAmbiguousTargets() = runTest {
        val library = Library()
        val script = HttpScript(
            chatToolCalls("load_capabilities", "load" to """{"ids":["feed_management"]}"""),
            chatToolCalls("search_feeds", "s" to """{"groupId":"music","offset":2}"""),
            chatToolCalls("edit_feed", "bad" to """{"url":"https://other.test","feedId":"feed-1","changes":{"muted":true}}"""),
            chatToolCalls("edit_feed", "edit" to """{"feedId":"feed-1","changes":{"nickname":{"value":null}}}"""),
            chatCompletion("Reset the nickname."),
        )
        run(script, library)
        assertEquals("music", library.queries.single().groupId)
        assertEquals(2, library.queries.single().offset)
        assertEquals(listOf("edit"), library.writes)
        assertEquals(FeedChanges(nickname = FeedOverride(null)), library.edited)
        assertEquals(library.privateUrl, library.editedUrl)
        val requests = script.requests.toString()
        assertTrue("EXPECTED_FEED_ID_OR_URL" in requests)
        assertTrue("manage_feed_group" in requests && "preview_feed_removal" in requests && "respond_to_feed_removal" in requests)
        assertFalse("private-token" in requests)
    }

    @Test
    fun consolidatedGroupAndRemovalToolsPreValidateAndSeparatelyMarkReadTools() = runTest {
        val library = Library()
        val evidence = emptyEvidence(library)
        val capability = checkNotNull(
            feedManagementFactory(feeds = { library }, groups = { library }).create(
                AssistantTurnRequest("Manage", evidence = listOf(evidence)),
                emptyList(),
            )
        )
        val readNames = setOf("search_feed_groups", "list_refresh_failures", "get_article_protection")
        for (tool in capability.tools) {
            if (tool.name in readNames) {
                assertFalse(tool is AppActionTool, "${tool.name} should not be an AppActionTool")
            } else {
                assertTrue(tool is AppActionTool, "${tool.name} should be an AppActionTool")
            }
        }
        val script = HttpScript(
            chatToolCalls(
                "manage_feed_group",
                "bad" to """{"action":"CREATE","name":" "}""",
            ),
            chatToolCalls(
                "manage_feed_group",
                "create" to """{"action":"CREATE","name":"Podcasts"}""",
            ),
            chatToolCalls(
                "preview_feed_removal",
                "preview" to """{"action":"DELETE_GROUP","groupId":"g1","deleteFeeds":false,"moveToGroupId":"default"}""",
            ),
            chatCompletion("Preview ready."),
        )
        run(script, library)
        assertEquals(listOf("createGroup:Podcasts", "preview:DELETE_GROUP"), library.writes)
        assertTrue("INVALID_NAME" in script.requests[1].toString())
        assertTrue("CONFIRMATION_REQUIRED" in script.requests.last().toString())
    }

    @Test
    fun missingOverrideValueDoesNotResetTheNickname() = runTest {
        val library = Library()
        val script = HttpScript(
            chatToolCalls("edit_feed", "edit" to """{"url":"https://show.test","changes":{"nickname":{}}}"""),
            chatCompletion("The nickname was left unchanged."),
        )
        run(script, library)
        assertTrue(library.writes.isEmpty())
    }

    @Test
    fun aDuplicateDoesNotBecomeAnEditOrForceAConversationBranch() = runTest {
        val library = Library()
        val script = HttpScript(
            chatToolCalls("add_feed", "a" to """{"url":"https://existing.test"}"""),
            chatToolCalls("search_feeds", "b" to "{}"),
            chatCompletion("Already subscribed. Would you like to update it?"),
        )
        run(script, library)
        assertEquals(listOf("add"), library.writes)
        assertEquals(1, library.queries.size)
        assertTrue("ALREADY_SUBSCRIBED" in script.requests[1].toString())
    }

    @Test
    fun largeSearchRebuildKeepsEditableFieldsGroupPageAndProtectionWithoutPrivateLinks() = runTest {
        val library = Library(large = true)
        val script = HttpScript(
            chatToolCalls("search_feed_groups", "g" to "{}"),
            chatToolCalls("get_article_protection", "p" to "{}"),
            chatToolCalls("search_feeds", "s" to """{"includeSettings":true}"""),
            chatCompletion("Found subscriptions and their settings."),
        )
        run(script, library)
        val messages = script.requests.last().getValue("messages").jsonArray
        val snapshot = messages.last().toString()
        assertTrue("App capability snapshots" in snapshot)
        assertTrue("articleProtection" in snapshot && "keepFavorite" in snapshot)
        assertTrue("groupPage" in snapshot && "nextOffset" in snapshot && "Private group" in snapshot)
        assertTrue("feed-20" in snapshot && "notificationsEnabled" in snapshot)
        assertTrue("sortXmlArticlesOnUpdate" in snapshot && "hasCustomIcon" in snapshot)
        assertFalse("private-token" in script.requests.toString())
    }

    @Test
    fun partialRefreshCanBeRetriedUsingOnlyTheFailedFeedReference() = runTest {
        val library = Library()
        val script = HttpScript(
            chatToolCalls("refresh_feeds", "first" to """{"all":true}"""),
            chatToolCalls("list_refresh_failures", "page" to """{"reference":"feed-action-1-1"}"""),
            chatToolCalls("refresh_feeds", "retry" to """{"feedId":"failed-feed-action-1-1-1"}"""),
            chatCompletion("Retried the failed subscription."),
        )
        run(script, library)
        assertEquals(listOf(null, library.privateUrl), library.refreshes)
        assertTrue("failedFeeds" in script.requests.last().getValue("messages").toString())
        assertFalse("private-token" in script.requests.toString())
    }

    private fun emptyEvidence(library: Library) = FeedManagementEvidence(
        feeds = { library },
        conversation = EmptyHistory,
        history = emptyList(),
        currentTurnId = 1,
        tools = ConversationToolTurn(conversationId = Uuid.random()) { _, _, _, _ -> },
    )

    private suspend fun run(
        script: HttpScript,
        library: Library,
        question: String = "Manage subscriptions",
    ) = withContext(Dispatchers.Default) {
        val evidence = emptyEvidence(library)
        val factory = feedManagementFactory(feeds = { library }, groups = { library })
        val runtime = KoogAssistantRuntime(
            capabilities = { request ->
                val search = listOfNotNull(FeedSearchCapability.create(LocalFeedSearchRepository(library), request))
                search + listOfNotNull(factory.create(request, search))
            },
            httpClient = script::client,
        )
        val events = runtime.run(
            request = AssistantTurnRequest(question = question, evidence = listOf(evidence)),
            connection = testConnection(),
        ).toList()
        assertEquals(AssistantRunEvent.Completed, events.last())
    }

    private object EmptyHistory : ConversationHistory {
        override suspend fun attachment(attachmentId: String): String? = null
        override suspend fun turn(turnId: Long, allowCached: Boolean): AssistantSessionTurn? = null
        override suspend fun recentTurns(limit: Int, throughTurnId: Long): List<AssistantSessionTurn> = emptyList()
        override suspend fun cardViewsByTurn(
            throughTurnId: Long,
            limit: Int,
            afterTurnId: Long,
        ): Map<Long, List<ConversationCardView>> = emptyMap()

        override suspend fun recentCapabilityTurns(
            capabilityId: String,
            beforeTurnId: Long,
            limit: Int,
        ): List<AssistantSessionTurn> = emptyList()
    }

    private class Library(private val large: Boolean = false) : StubFeedRepository(), IFeedGroupRepository {
        val writes = mutableListOf<String>()
        val queries = mutableListOf<FeedQuery>()
        val privateUrl = "https://show.test/?token=private-token&lang=zh"
        private val imported = "https://other.test/?token=private-token&amp;lang=zh"
        var added: FeedChanges? = null
        var edited: FeedChanges? = null
        var editedUrl: String? = null

        private fun feed(url: String) = FeedRecord(
            url = url,
            title = "My show $imported",
            nickname = null,
            description = "Source $url",
            customDescription = null,
            muted = false,
            customIcon = "/private-token",
        )

        override suspend fun query(query: FeedQuery): List<FeedRecord> {
            queries += query
            if (!large) return listOf(feed(privateUrl))
            val label = "订阅".repeat(100)
            return List(20) { index ->
                feed("$privateUrl&index=$index").copy(
                    title = label,
                    nickname = label,
                    description = label.repeat(2),
                    groupName = label,
                    position = index + 1,
                )
            }
        }

        override suspend fun groups() = List(21) { index ->
            FeedGroup(
                id = "group-$index",
                name = "Private group $imported",
                position = index + 1,
                expanded = true,
                feedCount = 1,
                mutedCount = 0,
            )
        }

        override suspend fun articleProtection() = ArticleProtection(keepFavorite = true)
        val refreshes = mutableListOf<String?>()
        override suspend fun refresh(
            target: FeedTarget?,
            full: Boolean,
            includeMuted: Boolean,
        ): FeedRefreshResult {
            refreshes += target?.feedUrl
            return if (target == null) {
                FeedRefreshResult(feedCount = 2, failedUrls = listOf(privateUrl))
            } else {
                FeedRefreshResult(feedCount = 1, failedUrls = emptyList())
            }
        }

        override suspend fun createGroup(name: String): FeedGroupResult {
            writes += "createGroup:$name"
            return FeedGroupResult(
                group = FeedGroup(
                    id = "g1",
                    name = name,
                    position = 1,
                    expanded = true,
                    feedCount = 0,
                    mutedCount = 0,
                ),
                affectedCount = 1,
            )
        }

        override suspend fun renameGroup(groupId: String, name: String) = error("Unused")
        override suspend fun reorderGroup(groupId: String, position: Int) = error("Unused")
        override suspend fun moveGroupFeeds(fromGroupId: String, toGroupId: String) = error("Unused")
        override suspend fun muteGroup(groupId: String, muted: Boolean) = error("Unused")
        override suspend fun setGroupExpanded(groupId: String, expanded: Boolean) = error("Unused")

        override suspend fun previewRemoval(request: FeedRemovalRequest): FeedRemovalPreview {
            writes += "preview:${request.action.name}"
            return FeedRemovalPreview(
                request = request,
                targetName = "Podcasts",
                feedCount = 0,
                articleCount = 0,
                protectedCount = 0,
                moveToGroupName = "Default",
                fingerprint = "fp",
            )
        }

        override suspend fun add(url: String, changes: FeedChanges, allowPartial: Boolean): FeedWriteResult {
            writes += "add"
            added = changes
            return FeedWriteResult(
                feed = feed(url),
                error = if (url == "https://existing.test") FeedWriteError.ALREADY_SUBSCRIBED else null,
            )
        }

        override suspend fun edit(url: String, changes: FeedChanges, allowPartial: Boolean): FeedWriteResult {
            writes += "edit"
            editedUrl = url
            edited = changes
            return FeedWriteResult(
                feed = feed(url),
                fieldErrors = if (changes.groupId == null) {
                    emptyMap()
                } else {
                    mapOf(FeedField.GROUP to FeedWriteError.GROUP_NOT_FOUND)
                },
            )
        }
    }
}
