package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.FeedChanges
import com.skyd.podaura.api.model.bean.feed.FeedWriteResult
import com.skyd.podaura.api.model.repository.IFeedRepository
import com.skyd.podaura.nano.capabilities.SubscriptionReference
import com.skyd.podaura.nano.capabilities.displayTitle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
private data class AddFeed(
    val url: String,
    val changes: FeedChanges = FeedChanges(),
    val allowPartial: Boolean = false,
)

@Serializable
private data class EditFeed(
    val changes: FeedChanges,
    val feedId: String? = null,
    val url: String? = null,
    val allowPartial: Boolean = true,
)

@Serializable
private data class ReorderFeed(
    val position: Int,
    val feedId: String? = null,
    val url: String? = null,
)

internal fun feedEditTools(
    repository: () -> IFeedRepository,
    evidence: FeedManagementEvidence,
    targets: FeedTargets,
) = listOf(
    feedActionTool<AddFeed>(
        name = "add_feed",
        description = "Subscribe to an RSS/Atom URL with optional changes. Existing subscriptions are untouched. " +
                "allowPartial=true applies valid settings even if others fail, using defaults for skipped settings.",
    ) { args ->
        if (args.url.isBlank()) throw FeedArgumentError("INVALID_URL")
        evidence.record("add_feed") {
            repository().add(
                url = args.url,
                changes = args.changes,
                allowPartial = args.allowPartial,
            ).receipt()
        }
    },
    feedActionTool<EditFeed>(
        name = "edit_feed",
        description = "Update one subscription by feedId or url. Omitted fields stay unchanged. " +
                "Valid changes apply independently by default.",
    ) { args ->
        val url = targets.url(feedId = args.feedId, url = args.url)
        evidence.record("edit_feed") {
            repository().edit(
                url = url,
                changes = args.changes,
                allowPartial = args.allowPartial,
            ).receipt()
        }
    },
    feedActionTool<ReorderFeed>(
        name = "reorder_feed",
        description = "Move one subscription by feedId or url to a one-based position inside its group.",
    ) { args ->
        if (args.position <= 0) throw FeedArgumentError("INVALID_POSITION")
        val url = targets.url(feedId = args.feedId, url = args.url)
        evidence.record("reorder_feed") {
            repository().reorderFeed(url = url, position = args.position).receipt()
        }
    },
)

private fun FeedWriteResult.receipt(): FeedActionResult {
    val details = feed?.toolDetails(includeSettings = true)
    val outcome = when {
        error != null -> error?.name
        fieldErrors.isNotEmpty() -> "PARTIAL"
        else -> "APPLIED"
    }
    return FeedActionResult(
        data = buildJsonObject {
            put("outcome", outcome)
            if (fieldErrors.isNotEmpty()) {
                put("fieldErrors", buildJsonObject {
                    fieldErrors.forEach { (field, reason) -> put(field.name, reason.name) }
                })
            }
            if (details != null) {
                feedToolJson.encodeToJsonElement(details).jsonObject.forEach { (key, value) ->
                    if (key != "feedId") put(key, value)
                }
            }
        },
        subscription = feed?.let {
            SubscriptionReference(title = it.displayTitle(), feedUrl = it.url)
        },
    )
}
