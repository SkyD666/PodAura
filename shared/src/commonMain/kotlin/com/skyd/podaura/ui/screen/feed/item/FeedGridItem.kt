package com.skyd.podaura.ui.screen.feed.item

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skyd.compone.component.navigation.LocalNavBackStack
import com.skyd.compone.ext.thenIfNotNull
import com.skyd.podaura.ext.onRightClickIfSupported
import com.skyd.podaura.ext.readable
import com.skyd.podaura.model.bean.feed.FeedBean
import com.skyd.podaura.model.bean.feed.FeedViewBean
import com.skyd.podaura.model.preference.appearance.feed.FeedNumberBadgePreference
import com.skyd.podaura.ui.screen.article.ArticleRoute
import com.skyd.podaura.ui.screen.feed.FeedCover
import org.jetbrains.compose.resources.stringResource
import podaura.shared.generated.resources.Res
import podaura.shared.generated.resources.feed_screen_feed_muted

private val GRID_COVER_SHAPE = RoundedCornerShape(16.dp)
private val GRID_TILE_RIPPLE_SHAPE = RoundedCornerShape(
    topStart = 16.dp,
    topEnd = 16.dp,
    bottomStart = 8.dp,
    bottomEnd = 8.dp,
)

@Composable
fun FeedGridItem(
    data: FeedViewBean,
    selected: Boolean = false,
    onClick: ((FeedBean) -> Unit)? = null,
    onEdit: ((FeedViewBean) -> Unit)? = null,
) {
    val navBackStack = LocalNavBackStack.current
    val feed = data.feed
    val onEditBlock = if (onEdit != null) {
        { onEdit(data) }
    } else {
        null
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(GRID_TILE_RIPPLE_SHAPE)
            .combinedClickable(
                onLongClick = onEditBlock,
                onClick = {
                    if (onClick == null) {
                        navBackStack.add(ArticleRoute(feedUrls = arrayListOf(feed.url)))
                    } else {
                        onClick(feed)
                    }
                },
            )
            .thenIfNotNull(onEditBlock) { onRightClickIfSupported(onClick = it) }
            .padding(bottom = 4.dp)
            .testTag("FeedItem"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(GRID_COVER_SHAPE),
        ) {
            FeedCover(
                data = feed,
                modifier = Modifier.fillMaxSize(),
                shape = GRID_COVER_SHAPE,
            )
            if (selected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(
                            width = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                            shape = GRID_COVER_SHAPE,
                        ),
                )
            }
            if (feed.mute) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
                        .border(
                            width = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            shape = CircleShape,
                        )
                        .padding(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.VolumeOff,
                        contentDescription = stringResource(Res.string.feed_screen_feed_muted),
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FeedGridBadge(
                feedView = data,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        val title = rememberSaveable(feed.title, feed.nickname) {
            feed.nickname.orEmpty().ifBlank { feed.title?.readable().orEmpty() }
        }
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            text = title,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                letterSpacing = (-0.1).sp,
            ),
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FeedGridBadge(
    feedView: FeedViewBean,
    modifier: Modifier = Modifier,
) {
    if (feedView.articleCount <= 0) return

    val feedNumberBadge = FeedNumberBadgePreference.current
    val showUnread = feedNumberBadge and FeedNumberBadgePreference.UNREAD != 0 &&
            feedView.unreadArticleCount > 0
    val showAll = feedNumberBadge and FeedNumberBadgePreference.ALL != 0
    if (!showUnread && !showAll) return

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.88f))
            .border(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                shape = CircleShape,
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showUnread) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = feedView.unreadArticleCount.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                ),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
        if (showAll) {
            Text(
                text = if (showUnread) "/${feedView.articleCount}" else feedView.articleCount.toString(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                ),
                fontWeight = if (showUnread) FontWeight.Normal else FontWeight.Medium,
                color = if (showUnread) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
            )
        }
    }
}

@Composable
fun FeedGridItemPlaceholder(
    visible: Boolean = true,
) {
    val color = MaterialTheme.colorScheme.outline.copy(alpha = 0.16f)

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(GRID_COVER_SHAPE)
                    .background(color),
            )
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.75f)
                    .height(14.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(color),
            )
        }
    }
}
