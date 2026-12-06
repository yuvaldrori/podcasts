package com.yuval.podcasts.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import com.yuval.podcasts.ui.components.EpisodeItem
import com.yuval.podcasts.ui.components.LoadingBox
import com.yuval.podcasts.ui.components.RefreshableContent
import com.yuval.podcasts.ui.components.emptyStateItem
import com.yuval.podcasts.ui.utils.Formatter
import com.yuval.podcasts.ui.viewmodel.QueueUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    uiState: QueueUiState,
    queueTimeRemaining: Long,
    isPlaying: Boolean,
    currentMediaId: String?,
    downloadProgressMap: Map<String, Int> = emptyMap(),
    isRefreshing: Boolean = false,
    refreshProgress: Pair<Int, Int>? = null,
    onRefreshAll: () -> Unit = {},
    onEpisodeClick: (String) -> Unit,
    onRemoveFromQueue: (String) -> Unit,
    onMoveToTop: (String) -> Unit = {},
    onMoveItem: (Int, Int) -> Unit,
    onCommitReorder: () -> Unit,
    onPlayQueue: (List<EpisodeWithPodcast>, Int, Long) -> Unit,
    onPause: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    if (uiState is QueueUiState.Loading) {
        LoadingBox()
        return
    }

    val successState = uiState as? QueueUiState.Success ?: return
    val lazyListState = rememberLazyListState()
    val queue = successState.queue
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val layoutDirection = LocalLayoutDirection.current

    val dragDropState = rememberDragDropState(
        lazyListState = lazyListState,
        onMove = onMoveItem,
        onDragEnd = onCommitReorder
    )

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.queue_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (queue.isNotEmpty()) {
                            Text(
                                text = stringResource(
                                    R.string.queue_listening_time,
                                    Formatter.formatRemainingTime(queueTimeRemaining)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        RefreshableContent(
            isRefreshing = isRefreshing,
            refreshProgress = refreshProgress,
            onRefresh = onRefreshAll,
            modifier = Modifier.padding(
                top = padding.calculateTopPadding(),
                start = padding.calculateStartPadding(layoutDirection),
                end = padding.calculateEndPadding(layoutDirection)
            )
        ) {
            LazyColumn(
                state = lazyListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("queue_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(
                    top = 8.dp,
                    bottom = maxOf(padding.calculateBottomPadding(), contentPadding.calculateBottomPadding()) + 16.dp,
                    start = 16.dp,
                    end = 16.dp
                )
            ) {
                if (queue.isEmpty()) {
                    emptyStateItem(
                        messageRes = R.string.empty_queue_message,
                        icon = Icons.AutoMirrored.Outlined.QueueMusic
                    )
                } else {
                    itemsIndexed(queue, key = { _, item -> item.episode.id }) { index, episodeWithPodcast ->
                        val episode = episodeWithPodcast.episode
                        val isDragging = dragDropState.draggedItemIndex == index
                        val elevation by animateDpAsState(if (isDragging) 8.dp else 0.dp, label = "elevation")
                        val cardShape = MaterialTheme.shapes.large

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    if (isDragging) {
                                        translationY = dragDropState.draggingItemOffset
                                    }
                                    shape = cardShape
                                    shadowElevation = elevation.toPx()
                                }
                                .let {
                                    if (isDragging) it else it.animateItem()
                                }
                        ) {
                            val isCurrent = episode.id == currentMediaId
                            val containerColor = if (isCurrent) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            }

                            val clickHandler = remember(episode.id, onEpisodeClick) { { onEpisodeClick(episode.id) } }
                            EpisodeItem(
                                episode = episode,
                                onClick = clickHandler,
                                imageUrl = episodeWithPodcast.podcast.imageUrl,
                                showDescription = false,
                                downloadProgress = downloadProgressMap[episode.id] ?: 0,
                                containerColor = containerColor,
                                bottomContent = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        val buttonSize = Constants.QUEUE_ACTION_BUTTON_SIZE_DP.dp
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            val isThisEpisodePlaying = isPlaying && currentMediaId == episode.id
                                            val playIcon = if (isThisEpisodePlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow
                                            val playDescription = stringResource(if (isThisEpisodePlaying) R.string.pause else R.string.play)
                                            val onPlayToggle = {
                                                if (isThisEpisodePlaying) {
                                                    onPause()
                                                } else {
                                                    onPlayQueue(queue, index, episode.lastPlayedPosition)
                                                }
                                            }
                                            if (isCurrent) {
                                                FilledIconButton(
                                                    onClick = onPlayToggle,
                                                    modifier = Modifier.size(buttonSize)
                                                ) {
                                                    Icon(playIcon, contentDescription = playDescription)
                                                }
                                            } else {
                                                FilledTonalIconButton(
                                                    onClick = onPlayToggle,
                                                    modifier = Modifier.size(buttonSize)
                                                ) {
                                                    Icon(playIcon, contentDescription = playDescription)
                                                }
                                            }
                                            IconButton(
                                                onClick = { onMoveToTop(episode.id) },
                                                enabled = !isCurrent,
                                                modifier = Modifier
                                                    .size(buttonSize)
                                                    .testTag("move_to_top_${episode.id}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.VerticalAlignTop,
                                                    contentDescription = stringResource(R.string.move_to_top)
                                                )
                                            }
                                            IconButton(
                                                onClick = { onRemoveFromQueue(episode.id) },
                                                modifier = Modifier.size(buttonSize)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Delete,
                                                    contentDescription = stringResource(R.string.remove_from_queue_action)
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(buttonSize)
                                                .testTag("reorder_handle_${episode.id}")
                                                .dragContainer(episode.id, dragDropState),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.DragHandle,
                                                contentDescription = stringResource(R.string.reorder),
                                                tint = if (isCurrent) {
                                                    LocalContentColor.current.copy(alpha = 0.78f)
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
