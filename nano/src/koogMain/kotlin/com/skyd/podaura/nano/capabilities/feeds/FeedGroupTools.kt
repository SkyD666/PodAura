package com.skyd.podaura.nano.capabilities.feeds

import com.skyd.podaura.api.model.bean.feed.FeedGroup
import com.skyd.podaura.api.model.bean.feed.FeedGroupResult
import com.skyd.podaura.api.model.repository.IFeedGroupRepository
import com.skyd.podaura.nano.capabilities.plainFeedText
import com.skyd.podaura.nano.capabilities.toModelFeedText
import com.skyd.podaura.nano.core.AssistantLimits
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
private data class SearchGroups(val name: String? = null, val offset: Int = 0)

@Serializable
internal enum class FeedGroupAction {
    CREATE,
    RENAME,
    REORDER,
    MOVE_FEEDS,
    MUTE,
    SET_EXPANDED,
}

@Serializable
private data class ManageFeedGroup(
    val action: FeedGroupAction,
    val groupId: String? = null,
    val name: String? = null,
    val position: Int? = null,
    val toGroupId: String? = null,
    val muted: Boolean? = null,
    val expanded: Boolean? = null,
)

internal fun feedGroupTools(
    repository: () -> IFeedGroupRepository,
    evidence: FeedManagementEvidence,
    reads: FeedReadResults,
) = listOf(
    feedReadTool<SearchGroups>(
        name = "search_feed_groups",
        description = "List subscription groups in display order. Optionally filter by part of a name. Continue with nextOffset.",
    ) { args ->
        if (args.offset < 0) throw FeedArgumentError("INVALID_OFFSET")
        val matches = repository().groups().filter {
            args.name == null || it.name.contains(args.name, ignoreCase = true)
        }
        val page = matches.drop(args.offset).take(AssistantLimits.RESULT_ITEMS)
        buildJsonObject {
            put("offset", args.offset)
            put("groups", buildJsonArray { page.forEach { add(it.details()) } })
            if (args.offset + page.size < matches.size) put("nextOffset", args.offset + page.size)
        }.also { reads.groups = it }
    },
    feedActionTool<ManageFeedGroup>(
        name = "manage_feed_group",
        description = "Create or modify a subscription group. " +
                "CREATE(name), RENAME(groupId, name), REORDER(groupId, position>=1 among custom groups), " +
                "MOVE_FEEDS(groupId, toGroupId; appends feeds and keeps emptied group), " +
                "MUTE(groupId, muted; controls auto-sync), SET_EXPANDED(groupId, expanded).",
    ) { args ->
        when (args.action) {
            FeedGroupAction.CREATE -> {
                val name = args.name?.takeIf(String::isNotBlank)
                    ?: throw FeedArgumentError("INVALID_NAME")
                if (args.groupId != null || args.position != null || args.toGroupId != null ||
                    args.muted != null || args.expanded != null
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                evidence.record("create_feed_group") { repository().createGroup(name).receipt() }
            }

            FeedGroupAction.RENAME -> {
                val groupId = args.requireGroupId()
                val name = args.name?.takeIf(String::isNotBlank)
                    ?: throw FeedArgumentError("INVALID_NAME")
                if (args.position != null || args.toGroupId != null ||
                    args.muted != null || args.expanded != null
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                evidence.record("rename_feed_group") {
                    repository().renameGroup(groupId = groupId, name = name).receipt()
                }
            }

            FeedGroupAction.REORDER -> {
                val groupId = args.requireGroupId()
                val position = args.position?.takeIf { it > 0 }
                    ?: throw FeedArgumentError("INVALID_POSITION")
                if (args.name != null || args.toGroupId != null ||
                    args.muted != null || args.expanded != null
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                evidence.record("reorder_feed_group") {
                    repository().reorderGroup(groupId = groupId, position = position).receipt()
                }
            }

            FeedGroupAction.MOVE_FEEDS -> {
                val groupId = args.requireGroupId()
                val toGroupId = args.toGroupId?.takeIf(String::isNotBlank)
                    ?: throw FeedArgumentError("EXPECTED_TARGET_GROUP")
                if (args.name != null || args.position != null ||
                    args.muted != null || args.expanded != null
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                evidence.record("move_group_feeds") {
                    repository().moveGroupFeeds(fromGroupId = groupId, toGroupId = toGroupId).receipt()
                }
            }

            FeedGroupAction.MUTE -> {
                val groupId = args.requireGroupId()
                val muted = args.muted ?: throw FeedArgumentError("EXPECTED_MUTED")
                if (args.name != null || args.position != null ||
                    args.toGroupId != null || args.expanded != null
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                evidence.record("mute_feed_group") {
                    repository().muteGroup(groupId = groupId, muted = muted).receipt()
                }
            }

            FeedGroupAction.SET_EXPANDED -> {
                val groupId = args.requireGroupId()
                val expanded = args.expanded ?: throw FeedArgumentError("EXPECTED_EXPANDED")
                if (args.name != null || args.position != null ||
                    args.toGroupId != null || args.muted != null
                ) {
                    throw FeedArgumentError("UNEXPECTED_ARGUMENT")
                }
                evidence.record("set_feed_group_expanded") {
                    repository().setGroupExpanded(groupId = groupId, expanded = expanded).receipt()
                }
            }
        }
    },
)

private fun ManageFeedGroup.requireGroupId(): String =
    groupId?.takeIf(String::isNotBlank) ?: throw FeedArgumentError("EXPECTED_GROUP_ID")

private fun FeedGroup.details() = buildJsonObject {
    put("groupId", id)
    put("name", name.plainFeedText().toModelFeedText())
    put("position", position)
    put("expanded", expanded)
    put("feedCount", feedCount)
    put("mutedCount", mutedCount)
}

private fun FeedGroupResult.receipt() = FeedActionResult(
    data = buildJsonObject {
        put("outcome", error?.name ?: "APPLIED")
        put("affectedCount", affectedCount)
        group?.let { put("group", it.details()) }
    },
)
