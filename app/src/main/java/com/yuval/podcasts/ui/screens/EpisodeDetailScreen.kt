package com.yuval.podcasts.ui.screens

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.Chapter
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.ui.components.LoadingBox
import com.yuval.podcasts.ui.components.PodcastCover
import com.yuval.podcasts.ui.utils.Formatter
import com.yuval.podcasts.ui.utils.withLinkColor
import com.yuval.podcasts.ui.viewmodel.EpisodeDetailUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeDetailScreen(
    uiState: EpisodeDetailUiState,
    onBack: () -> Unit,
    onAddToQueue: (Episode) -> Unit,
    onChapterClick: (Chapter) -> Unit,
    onPlay: ((Episode) -> Unit)? = null,
    isCurrentlyPlaying: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.episode_details_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        when (uiState) {
            is EpisodeDetailUiState.Loading -> LoadingBox(
                Modifier.padding(
                    top = padding.calculateTopPadding(),
                    bottom = maxOf(padding.calculateBottomPadding(), contentPadding.calculateBottomPadding())
                )
            )
            is EpisodeDetailUiState.Error -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            top = padding.calculateTopPadding(),
                            bottom = maxOf(padding.calculateBottomPadding(), contentPadding.calculateBottomPadding())
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.episode_not_found),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is EpisodeDetailUiState.Success -> {
                val data = uiState.episodeWithPodcast
                val linkColor = MaterialTheme.colorScheme.primary
                val styledDescription = remember(uiState.annotatedDescription, linkColor) {
                    uiState.annotatedDescription.withLinkColor(linkColor)
                }
                val platformUriHandler = LocalUriHandler.current
                val safeUriHandler = remember(platformUriHandler) {
                    object : UriHandler {
                        override fun openUri(uri: String) {
                            try {
                                platformUriHandler.openUri(uri)
                            } catch (_: Exception) {
                                // Ignore malformed or unhandled URIs from RSS descriptions
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding() + 16.dp,
                        bottom = maxOf(padding.calculateBottomPadding(), contentPadding.calculateBottomPadding()) + 24.dp,
                        start = padding.calculateStartPadding(layoutDirection) + 16.dp,
                        end = padding.calculateEndPadding(layoutDirection) + 16.dp
                    )
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top
                        ) {
                            val imageUrl = data.episode.imageUrl ?: data.podcast.imageUrl
                            PodcastCover(
                                model = imageUrl,
                                size = Constants.COVER_SIZE_DETAIL_DP.dp
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = data.episode.title,
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = data.podcast.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = buildString {
                                        append(Formatter.formatDate(data.episode.pubDate))
                                        if (data.episode.duration > 0) {
                                            append(" • ")
                                            append(Formatter.formatDurationShort(data.episode.duration))
                                        }
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        if (onPlay != null) {
                            Button(
                                onClick = { onPlay(data.episode) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = if (isCurrentlyPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = null
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(if (isCurrentlyPlaying) R.string.pause else R.string.play))
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        val shareEpisodeFormat = stringResource(
                            R.string.share_episode_format,
                            data.episode.title,
                            data.episode.episodeWebLink ?: ""
                        )
                        val listeningToString = stringResource(R.string.listening_to, data.episode.title)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val queueLabel = if (uiState.isInQueue) {
                                stringResource(R.string.in_queue)
                            } else {
                                stringResource(R.string.add_to_queue)
                            }
                            val queueIcon = if (uiState.isInQueue) Icons.Rounded.Check else Icons.Rounded.Add

                            if (onPlay != null) {
                                FilledTonalButton(
                                    onClick = { onAddToQueue(data.episode) },
                                    modifier = Modifier.weight(1.3f),
                                    enabled = !uiState.isInQueue
                                ) {
                                    Icon(queueIcon, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(queueLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            } else {
                                Button(
                                    onClick = { onAddToQueue(data.episode) },
                                    modifier = Modifier.weight(1.3f),
                                    enabled = !uiState.isInQueue
                                ) {
                                    Icon(queueIcon, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(queueLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }

                            OutlinedButton(
                                onClick = {
                                    val sendIntent: Intent = Intent().apply {
                                        action = Intent.ACTION_SEND
                                        val shareText = if (!data.episode.isLocal && data.episode.episodeWebLink != null) {
                                            shareEpisodeFormat
                                        } else {
                                            listeningToString
                                        }
                                        putExtra(Intent.EXTRA_TEXT, shareText)
                                        type = Constants.MIME_TYPE_TEXT_PLAIN
                                    }
                                    val shareIntent = Intent.createChooser(sendIntent, null)
                                    context.startActivity(shareIntent)
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.share),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(24.dp))

                        Text(
                            text = stringResource(R.string.description_label),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(8.dp))

                        CompositionLocalProvider(LocalUriHandler provides safeUriHandler) {
                            Text(
                                text = styledDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (uiState.chapters.isNotEmpty()) {
                        item {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 16.dp))
                            Text(
                                text = stringResource(R.string.chapters_label),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        items(uiState.chapters, key = { it.id }) { chapter ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onChapterClick(chapter) }
                                    .padding(horizontal = 8.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = chapter.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 12.dp)
                                )
                                Text(
                                    text = Formatter.formatTime(chapter.startTimeMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
