package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.ArticleProtection
import com.skyd.podaura.api.model.bean.feed.FeedRemovalAction
import com.skyd.podaura.api.model.bean.feed.FeedRemovalRequest
import com.skyd.podaura.api.model.bean.feed.FeedTarget
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.runtime.nanoJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
private data class RefreshFeeds(
    val feedId: String? = null,
    val url: String? = null,
    val groupId: String? = null,
    val all: Boolean = false,
    val full: Boolean = false,
    val includeMuted: Boolean? = null,
)

@Serializable
private data class RefreshFailures(val reference: String, val offset: Int = 0)

@Serializable
private data class ArticleTarget(
    val feedId: String? = null,
    val url: String? = null,
    val groupId: String? = null,
)

@Serializable
private data class PreviewFeedRemoval(
    val action: FeedRemovalAction,
    val feedId: String? = null,
    val url: String? = null,
    val groupId: String? = null,
    val keep: ArticleProtection = ArticleProtection(),
    val deleteFeeds: Boolean? = null,
    val moveToGroupId: String? = null,
)

@Serializable
private data class RemovalDecision(val reference: String, val confirm: Boolean)

@Serializable
private class ProtectionQuery

private suspend fun FeedTargets.target(
    feedId: String?,
    url: String?,
    groupId: String?
): FeedTarget {
    if (groupId == null) return FeedTarget(feedUrl = url(feedId = feedId, url = url))
    if (groupId.isBlank() || feedId != null || url != null) throw FeedArgumentError("EXPECTED_ONE_TARGET")
    return FeedTarget(groupId = groupId)
}

internal fun feedOperationTools(
    repository: () -> IFeedRepository,
    evidence: FeedManagementEvidence,
    targets: FeedTargets,
    reads: FeedReadResults,
) = listOf(
    feedActionTool<RefreshFeeds>(
        name = "refresh_feeds",
        description = "Refresh by feedId, url, groupId or all=true. Incremental unless full=true. " +
                "Includes muted feeds by default except when refreshing all.",
    ) { args ->
        val target = if (args.all) {
            if (args.feedId != null || args.url != null || args.groupId != null) {
                throw FeedArgumentError("EXPECTED_ONE_TARGET")
            }
            null
        } else {
            targets.target(feedId = args.feedId, url = args.url, groupId = args.groupId)
        }
        evidence.record("refresh_feeds") {
            val result = repository().refresh(
                target = target,
                full = args.full,
                includeMuted = args.includeMuted ?: !args.all,
            )
            val details = buildJsonObject {
                if (result == null) {
                    put("outcome", "INVALID_TARGET")
                } else {
                    val failed = result.failedUrls.size
                    val outcome = when (failed) {
                        0 -> "APPLIED"
                        result.feedCount -> "REFRESH_FAILED"
                        else -> "PARTIAL"
                    }
                    put("outcome", outcome)
                    put("succeeded", result.feedCount - failed)
                    put("failed", failed)
                }
            }
            FeedActionResult(data = details, failedUrls = result?.failedUrls.orEmpty())
        }
    },
    feedReadTool<RefreshFailures>(
        name = "list_refresh_failures",
        description = "List failed feed IDs from a refresh receipt by reference, with optional offset for more.",
    ) { args ->
        evidence.refreshFailures(reference = args.reference, offset = args.offset)
            .also { reads.failures = it }
    },
    feedActionTool<ArticleTarget>(
        name = "mark_feed_articles_read",
        description = "Mark all articles read in one subscription (feedId or url) or one group (groupId).",
    ) { args ->
        val target = targets.target(feedId = args.feedId, url = args.url, groupId = args.groupId)
        evidence.record("mark_feed_articles_read") {
            val count = repository().markRead(target)
            FeedActionResult(buildJsonObject {
                put("outcome", if (count == null) "INVALID_TARGET" else "APPLIED")
                count?.let { put("markedRead", it) }
            })
        }
    },
    feedReadTool<ProtectionQuery>(
        name = "get_article_protection",
        description = "Read current article protection preferences for clearing subscription articles.",
    ) {
        nanoJson.encodeToJsonElement(repository().articleProtection()).jsonObject.also {
            reads.protection = it
        }
    },
    feedActionTool<PreviewFeedRemoval>(
        name = "preview_feed_removal",
        description = "Preview a destructive removal before confirmation. " +
                "CLEAR_ARTICLES(feedId/url/groupId, optional keep flags; retains subscriptions), " +
                "DELETE_FEED(feedId/url; deletes feed and all articles), " +
                "DELETE_GROUP(groupId, deleteFeeds=false with moveToGroupId or deleteFeeds=true).",
    ) { args ->
        val request = when (args.action) {
            FeedRemovalAction.CLEAR_ARTICLES -> {
                if (args.deleteFeeds != null || args.moveToGroupId != null) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                FeedRemovalRequest(
                    action = FeedRemovalAction.CLEAR_ARTICLES,
                    target = targets.target(
                        feedId = args.feedId,
                        url = args.url,
                        groupId = args.groupId
                    ),
                    keep = args.keep,
                )
            }

            FeedRemovalAction.DELETE_FEED -> {
                if (args.groupId != null || args.deleteFeeds != null || args.moveToGroupId != null ||
                    args.keep != ArticleProtection()
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                FeedRemovalRequest(
                    action = FeedRemovalAction.DELETE_FEED,
                    target = FeedTarget(
                        feedUrl = targets.url(
                            feedId = args.feedId,
                            url = args.url
                        )
                    ),
                )
            }

            FeedRemovalAction.DELETE_GROUP -> {
                val groupId = args.groupId?.takeIf(String::isNotBlank)
                    ?: throw FeedArgumentError("EXPECTED_GROUP_ID")
                if (args.feedId != null || args.url != null || args.keep != ArticleProtection()) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                val deleteFeeds = args.deleteFeeds
                    ?: throw FeedArgumentError("EXPECTED_DELETE_OR_MOVE")
                if (deleteFeeds == (args.moveToGroupId != null)) {
                    throw FeedArgumentError("EXPECTED_DELETE_OR_MOVE")
                }
                FeedRemovalRequest(
                    action = FeedRemovalAction.DELETE_GROUP,
                    target = FeedTarget(groupId = groupId),
                    moveToGroupId = args.moveToGroupId,
                )
            }
        }
        evidence.previewRemoval(request)
    },
    feedActionTool<RemovalDecision>(
        name = "respond_to_feed_removal",
        description = "Confirm or cancel a previous turn's delete or clear preview by its reference. " +
                "Set confirm=true only with explicit user consent for that scope.",
    ) { args ->
        evidence.choose(reference = args.reference, confirm = args.confirm)
    },
)
