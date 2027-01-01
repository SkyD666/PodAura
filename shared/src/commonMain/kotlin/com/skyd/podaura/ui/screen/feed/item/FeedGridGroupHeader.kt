package com.skyd.podaura.ui.screen.feed.item

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skyd.compone.ext.thenIfNotNull
import com.skyd.podaura.ext.onRightClickIfSupported
import com.skyd.podaura.model.bean.group.GroupVo
import com.skyd.podaura.model.bean.group.GroupVo.Companion.isDefaultGroup
import com.skyd.podaura.model.bean.group.GroupWithFeedCount
import com.skyd.podaura.model.preference.appearance.feed.FeedDefaultGroupExpandPreference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.article_screen_filter_all
import podaura.shared.generated.resources.collapse
import podaura.shared.generated.resources.expend
import podaura.shared.generated.resources.feed_group_all_muted
import podaura.shared.generated.resources.feed_group_muted_count
import podaura.shared.generated.resources.feed_screen_all_articles
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun FeedGroupChipRow(
    groups: List<GroupWithFeedCount>,
    selectedGroupId: String?,
    onSelectGroup: (String?) -> Unit,
    onEditGroup: (GroupVo) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (groups.isEmpty()) return

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("FeedGroupChipRow"),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "all_groups_chip") {
            val isSelected = selectedGroupId == null
            FilterChip(
                selected = isSelected,
                onClick = { onSelectGroup(null) },
                label = {
                    Text(
                        text = stringResource(Res.string.article_screen_filter_all),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shapes = FilterChipDefaults.shapes(),
                colors = FilterChipDefaults.tonalFilterChipColors(),
                leadingIcon = if (isSelected) {
                    {
                        Icon(
                            imageVector = Icons.Outlined.Done,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        }
        items(
            items = groups,
            key = { "chip_${it.group.groupId}" },
        ) { item ->
            val group = item.group
            val isSelected = selectedGroupId == group.groupId
            val allMuted = item.feedCount > 0 && item.mutedFeedCount == item.feedCount
            val interactionSource = remember { MutableInteractionSource() }
            val viewConfiguration = LocalViewConfiguration.current
            val hapticFeedback = LocalHapticFeedback.current
            val currentGroup by rememberUpdatedState(group)
            val currentOnEditGroup by rememberUpdatedState(onEditGroup)
            var suppressNextClick by remember { mutableStateOf(false) }

            LaunchedEffect(interactionSource) {
                interactionSource.interactions.collectLatest { interaction ->
                    when (interaction) {
                        is PressInteraction.Press -> {
                            suppressNextClick = false
                            delay(viewConfiguration.longPressTimeoutMillis.milliseconds)
                            suppressNextClick = true
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentOnEditGroup(currentGroup)
                        }

                        is PressInteraction.Cancel -> {
                            suppressNextClick = false
                        }
                    }
                }
            }

            FilterChip(
                selected = isSelected,
                onClick = {
                    if (suppressNextClick) {
                        suppressNextClick = false
                    } else {
                        onSelectGroup(if (isSelected) null else group.groupId)
                    }
                },
                modifier = Modifier
                    .onRightClickIfSupported(onClick = { onEditGroup(group) })
                    .semantics {
                        onLongClick {
                            onEditGroup(group)
                            true
                        }
                    },
                label = {
                    Text(
                        text = group.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                shapes = FilterChipDefaults.shapes(),
                colors = FilterChipDefaults.tonalFilterChipColors(),
                leadingIcon = if (isSelected) {
                    {
                        Icon(
                            imageVector = Icons.Outlined.Done,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
                trailingIcon = if (allMuted) {
                    {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.VolumeOff,
                            contentDescription = null,
                            modifier = Modifier.size(FilterChipDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
                interactionSource = interactionSource,
            )
        }
    }
}

@Composable
fun FeedGridGroupHeader(
    data: GroupWithFeedCount,
    onExpandChange: (GroupVo, Boolean) -> Unit,
    onShowAllArticles: (GroupVo) -> Unit,
    onEdit: ((GroupVo) -> Unit)? = null,
    isFirst: Boolean = false,
) {
    val group = data.group
    val isExpanded =
        if (group.isDefaultGroup()) FeedDefaultGroupExpandPreference.current else group.isExpanded
    val onEditBlock = if (onEdit != null) {
        { onEdit(group) }
    } else {
        null
    }
    val titleColor = if (isExpanded) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (isFirst) 0.dp else 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onLongClick = onEditBlock,
                onClick = { onShowAllArticles(group) },
            )
            .thenIfNotNull(onEditBlock) { onRightClickIfSupported(onClick = it) }
            .padding(start = 2.dp, end = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                modifier = Modifier.weight(1f, fill = false),
                text = group.name,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                ),
                fontWeight = FontWeight.SemiBold,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = data.feedCount.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                maxLines = 1,
            )
        }
        if (data.mutedFeedCount > 0) {
            val allMuted = data.mutedFeedCount == data.feedCount
            val description = if (allMuted) {
                stringResource(Res.string.feed_group_all_muted)
            } else {
                pluralStringResource(
                    Res.plurals.feed_group_muted_count,
                    data.mutedFeedCount,
                    data.mutedFeedCount,
                )
            }
            Row(
                modifier = Modifier
                    .semantics { contentDescription = description }
                    .padding(start = 8.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!allMuted) {
                    Text(
                        text = data.mutedFeedCount.toString(),
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        maxLines = 1,
                    )
                    Spacer(modifier = Modifier.width(3.dp))
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.VolumeOff,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                )
            }
        }
        val expandIconRotate by animateFloatAsState(
            targetValue = if (isExpanded) 0f else 180f,
            label = "grid group expand icon rotate",
        )
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(
                    role = Role.Button,
                    onClick = { onExpandChange(group, !isExpanded) },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowUp,
                contentDescription = stringResource(
                    if (isExpanded) Res.string.collapse else Res.string.expend
                ),
                modifier = Modifier
                    .size(18.dp)
                    .rotate(expandIconRotate),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
            )
        }
    }
}

@Composable
fun FeedFilteredGroupBar(
    data: GroupWithFeedCount,
    onShowAllArticles: (GroupVo) -> Unit,
    onEdit: (GroupVo) -> Unit,
) {
    val group = data.group
    val onEditBlock = { onEdit(group) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(
                onLongClick = onEditBlock,
                onClick = { onShowAllArticles(group) },
            )
            .onRightClickIfSupported(onClick = onEditBlock)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = data.feedCount.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f),
            maxLines = 1,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(Res.string.feed_screen_all_articles),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
