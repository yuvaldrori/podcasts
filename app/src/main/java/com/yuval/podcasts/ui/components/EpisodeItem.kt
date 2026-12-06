package com.yuval.podcasts.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Done
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.ui.utils.Formatter
import com.yuval.podcasts.ui.utils.HtmlUtils

@Composable
fun EpisodeItem(
    episode: Episode,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    imageUrl: String? = null,
    showProgress: Boolean = false,
    showPlayedMarker: Boolean = false,
    showDescription: Boolean = true,
    downloadProgress: Int = 0,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    trailingContent: (@Composable () -> Unit)? = null,
    bottomContent: (@Composable () -> Unit)? = null
) {
    val defaultContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
    val cardColors = CardDefaults.cardColors(
        containerColor = containerColor,
        contentColor = contentColorFor(containerColor)
    )
    val content: @Composable ColumnScope.() -> Unit = {
        val secondaryContentColor = if (containerColor == defaultContainerColor) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            LocalContentColor.current.copy(alpha = 0.78f)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 12.dp,
                    end = 12.dp,
                    top = 10.dp,
                    bottom = if (bottomContent != null) 4.dp else 10.dp
                )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (imageUrl != null) {
                    PodcastCover(model = imageUrl)
                    Spacer(modifier = Modifier.width(12.dp))
                }

                Column(modifier = Modifier.weight(1f)) {
                    val isPlayedDimmed = showPlayedMarker && episode.isPlayed
                    Text(
                        text = episode.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isPlayedDimmed) {
                            secondaryContentColor
                        } else {
                            LocalContentColor.current
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val status = DownloadStatus.fromInt(episode.downloadStatus)
                        val downloadColor = when (status) {
                            DownloadStatus.DOWNLOADING -> MaterialTheme.colorScheme.tertiary
                            DownloadStatus.DOWNLOADED -> MaterialTheme.colorScheme.primary
                            DownloadStatus.NOT_DOWNLOADED -> secondaryContentColor
                        }
                        val downloadDesc = when (status) {
                            DownloadStatus.DOWNLOADING -> stringResource(R.string.downloading)
                            DownloadStatus.DOWNLOADED -> stringResource(R.string.downloaded)
                            DownloadStatus.NOT_DOWNLOADED -> stringResource(R.string.not_downloaded)
                        }

                        if (status == DownloadStatus.DOWNLOADING) {
                            val progressFloat = (downloadProgress.coerceIn(0, 100)) / 100f
                            if (progressFloat > 0f) {
                                CircularProgressIndicator(
                                    progress = { progressFloat },
                                    modifier = Modifier
                                        .size(Constants.DOWNLOAD_STATUS_ICON_SIZE_DP.dp)
                                        .semantics { contentDescription = downloadDesc },
                                    strokeWidth = 2.dp,
                                    color = downloadColor
                                )
                            } else {
                                CircularProgressIndicator(
                                    modifier = Modifier
                                        .size(Constants.DOWNLOAD_STATUS_ICON_SIZE_DP.dp)
                                        .semantics { contentDescription = downloadDesc },
                                    strokeWidth = 2.dp,
                                    color = downloadColor
                                )
                            }
                        } else {
                            val downloadIcon = if (status == DownloadStatus.DOWNLOADED) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.CloudDownload
                            }
                            Icon(
                                imageVector = downloadIcon,
                                contentDescription = downloadDesc,
                                modifier = Modifier.size(Constants.DOWNLOAD_STATUS_ICON_SIZE_DP.dp),
                                tint = downloadColor
                            )
                        }

                        val metadataText = remember(episode.pubDate, episode.duration) {
                            buildString {
                                append(Formatter.formatDate(episode.pubDate))
                                if (episode.duration > 0) {
                                    append(" • ")
                                    append(Formatter.formatDurationShort(episode.duration))
                                }
                            }
                        }
                        Text(
                            text = metadataText,
                            style = MaterialTheme.typography.labelSmall,
                            color = secondaryContentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )

                        if (isPlayedDimmed) {
                            Icon(
                                imageVector = Icons.Rounded.Done,
                                contentDescription = stringResource(R.string.played_status),
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }

                    if (showDescription) {
                        val cleanDescription = remember(episode.description) {
                            HtmlUtils.stripHtml(episode.description)
                        }
                        if (cleanDescription.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = cleanDescription,
                                maxLines = 1,
                                style = MaterialTheme.typography.bodySmall,
                                color = secondaryContentColor,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (showProgress && episode.lastPlayedPosition > 0 && episode.duration > 0) {
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { episode.progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                if (trailingContent != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    trailingContent()
                }
            }

            if (bottomContent != null) {
                Spacer(modifier = Modifier.height(6.dp))
                bottomContent()
            }
        }
    }

    if (onClick != null) {
        Card(
            onClick = onClick,
            shape = MaterialTheme.shapes.large,
            colors = cardColors,
            modifier = modifier.fillMaxWidth(),
            content = content
        )
    } else {
        Card(
            shape = MaterialTheme.shapes.large,
            colors = cardColors,
            modifier = modifier.fillMaxWidth(),
            content = content
        )
    }
}
