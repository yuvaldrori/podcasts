package com.yuval.podcasts.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yuval.podcasts.R
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.ui.components.PodcastItem
import com.yuval.podcasts.ui.components.RefreshableContent
import com.yuval.podcasts.ui.components.emptyStateItem
import kotlinx.collections.immutable.ImmutableList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionsScreen(
    podcasts: ImmutableList<Podcast>,
    onPodcastClick: (String) -> Unit,
    onUnsubscribe: (String) -> Unit,
    isRefreshing: Boolean = false,
    refreshProgress: Pair<Int, Int>? = null,
    onRefreshAll: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val layoutDirection = LocalLayoutDirection.current
    var podcastPendingUnsubscribe by remember { mutableStateOf<Podcast?>(null) }

    podcastPendingUnsubscribe?.let { pendingPodcast ->
        AlertDialog(
            onDismissRequest = { podcastPendingUnsubscribe = null },
            title = { Text(stringResource(R.string.unsubscribe_confirm_title, pendingPodcast.title)) },
            text = { Text(stringResource(R.string.unsubscribe_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        podcastPendingUnsubscribe = null
                        onUnsubscribe(pendingPodcast.feedUrl)
                    }
                ) {
                    Text(
                        text = stringResource(R.string.unsubscribe),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { podcastPendingUnsubscribe = null }) {
                    Text(stringResource(R.string.cancel_btn))
                }
            }
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.episodes_title)) },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(
                    top = 8.dp,
                    bottom = maxOf(padding.calculateBottomPadding(), contentPadding.calculateBottomPadding()) + 16.dp,
                    start = 16.dp,
                    end = 16.dp
                )
            ) {
                if (podcasts.isEmpty()) {
                    emptyStateItem(
                        messageRes = R.string.empty_subscriptions_message,
                        icon = Icons.Outlined.Subscriptions
                    )
                } else {
                    items(
                        items = podcasts,
                        key = { it.feedUrl }
                    ) { podcast ->
                        val handlePodcastClick = remember(podcast.feedUrl, onPodcastClick) { { onPodcastClick(podcast.feedUrl) } }

                        PodcastItem(
                            podcast = podcast,
                            onClick = handlePodcastClick,
                            trailingContent = {
                                IconButton(onClick = { podcastPendingUnsubscribe = podcast }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = stringResource(R.string.unsubscribe),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}
