package com.yuval.podcasts.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yuval.podcasts.R
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.ui.components.EpisodeItem
import com.yuval.podcasts.ui.components.LoadingBox
import com.yuval.podcasts.ui.components.RefreshableContent
import com.yuval.podcasts.ui.components.emptyStateItem
import com.yuval.podcasts.ui.viewmodel.FeedsUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewEpisodesScreen(
    uiState: FeedsUiState,
    downloadProgressMap: Map<String, Int> = emptyMap(),
    onEpisodeClick: (String) -> Unit,
    onRefreshAll: () -> Unit,
    onDismissAll: () -> Unit,
    onDismissEpisode: (Episode) -> Unit,
    onAddToQueue: (Episode) -> Unit,
    onClearError: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    if (uiState is FeedsUiState.Loading) {
        LoadingBox()
        return
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var showDismissAllDialog by remember { mutableStateOf(false) }

    val successState = uiState as? FeedsUiState.Success
    val episodesData = successState?.unplayedEpisodes ?: emptyList()
    val errorMessage = successState?.errorMessage
    val isRefreshing = successState?.isRefreshing ?: false
    val refreshProgress = successState?.refreshProgress

    LaunchedEffect(errorMessage) {
        errorMessage?.let { error ->
            snackbarHostState.showSnackbar(error.asString(context))
            onClearError()
        }
    }

    if (showDismissAllDialog) {
        AlertDialog(
            onDismissRequest = { showDismissAllDialog = false },
            title = { Text(stringResource(R.string.dismiss_all_confirm_title)) },
            text = { Text(stringResource(R.string.dismiss_all_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDismissAllDialog = false
                        onDismissAll()
                    }
                ) {
                    Text(stringResource(R.string.dismiss_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDismissAllDialog = false }) {
                    Text(stringResource(R.string.cancel_btn))
                }
            }
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        ),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = contentPadding.calculateBottomPadding())
            )
        },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.new_episodes_title)) },
                actions = {
                    IconButton(
                        onClick = { showDismissAllDialog = true },
                        enabled = episodesData.isNotEmpty()
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = stringResource(R.string.dismiss_all))
                    }
                    IconButton(onClick = onRefreshAll) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.refresh))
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
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .testTag("episode_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(
                    top = 8.dp,
                    bottom = maxOf(padding.calculateBottomPadding(), contentPadding.calculateBottomPadding()) + 16.dp,
                    start = 16.dp,
                    end = 16.dp
                )
            ) {
                if (episodesData.isEmpty()) {
                    emptyStateItem(
                        messageRes = R.string.empty_new_episodes_message,
                        icon = Icons.Outlined.Notifications
                    )
                } else {
                    items(
                        items = episodesData,
                        key = { it.episode.id }
                    ) { episodeWithPodcast ->
                        val episode = episodeWithPodcast.episode
                        val podcast = episodeWithPodcast.podcast

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .animateItem()
                        ) {
                            val clickHandler = remember(episode.id, onEpisodeClick) { { onEpisodeClick(episode.id) } }
                            EpisodeItem(
                                episode = episode,
                                onClick = clickHandler,
                                imageUrl = podcast.imageUrl,
                                downloadProgress = downloadProgressMap[episode.id] ?: 0,
                                trailingContent = {
                                    Row {
                                        IconButton(onClick = { onDismissEpisode(episode) }) {
                                            Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.dismiss))
                                        }
                                        IconButton(onClick = { onAddToQueue(episode) }) {
                                            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.add_to_queue))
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
