package com.yuval.podcasts.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward30
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay30
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.ui.utils.Formatter
import com.yuval.podcasts.ui.viewmodel.PlayerUiState

data class PlayerActions(
    val onToggleSpeed: () -> Unit,
    val onSeekBackward: () -> Unit,
    val onPlayPause: () -> Unit,
    val onSeekForward: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onEpisodeClick: (String) -> Unit = {}
)

@Composable
fun UnifiedPlayer(
    uiState: PlayerUiState,
    actions: PlayerActions,
    modifier: Modifier = Modifier,
    applyNavigationBarsPadding: Boolean = false
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        val contentModifier = if (applyNavigationBarsPadding) {
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        } else {
            Modifier.fillMaxWidth()
        }
        Column(modifier = contentModifier) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                // Top Row: Title and Controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val currentEpisode = uiState.currentEpisode
                    val titleContainerModifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = Constants.PLAYER_BUTTON_MIN_SIZE_DP.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .then(
                            if (currentEpisode != null) {
                                Modifier.clickable { actions.onEpisodeClick(currentEpisode.id) }
                            } else {
                                Modifier
                            }
                        )
                        .padding(horizontal = 4.dp)

                    Box(
                        modifier = titleContainerModifier,
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = currentEpisode?.title ?: stringResource(R.string.not_playing),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (currentEpisode != null) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Controls (all 48dp minimum touch target)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        CastButton(tint = MaterialTheme.colorScheme.onSurfaceVariant)

                        val speedLabel = stringResource(R.string.playback_speed)
                        TextButton(
                            onClick = actions.onToggleSpeed,
                            enabled = uiState.isConnected,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .defaultMinSize(
                                    minWidth = Constants.PLAYER_BUTTON_MIN_SIZE_DP.dp,
                                    minHeight = Constants.PLAYER_BUTTON_MIN_SIZE_DP.dp
                                )
                                .semantics { contentDescription = speedLabel },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.primary
                            )
                        ) {
                            val speedText = if (uiState.playbackSpeed % 1f == 0f) {
                                uiState.playbackSpeed.toInt().toString()
                            } else {
                                uiState.playbackSpeed.toString()
                            }
                            Text(
                                text = stringResource(R.string.playback_speed_format, speedText),
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        IconButton(
                            onClick = actions.onSeekBackward,
                            enabled = uiState.isConnected,
                            modifier = Modifier.size(Constants.PLAYER_CONTROL_BUTTON_SIZE_DP.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Replay30,
                                contentDescription = stringResource(R.string.fast_rewind),
                                modifier = Modifier.size(Constants.PLAYER_CONTROL_ICON_SIZE_DP.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        // Expressive play/pause morphing shape (circle when paused -> squircle when playing)
                        val playCornerRadius by animateDpAsState(
                            targetValue = if (uiState.isPlaying) 14.dp else 24.dp,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMedium
                            ),
                            label = "play_button_corner"
                        )
                        FilledIconButton(
                            onClick = actions.onPlayPause,
                            enabled = uiState.isConnected,
                            shape = RoundedCornerShape(playCornerRadius),
                            modifier = Modifier.size(Constants.PLAYER_PLAY_BUTTON_SIZE_DP.dp)
                        ) {
                            Icon(
                                imageVector = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (uiState.isPlaying) stringResource(R.string.pause) else stringResource(R.string.play),
                                modifier = Modifier.size(Constants.PLAYER_PLAY_ICON_SIZE_DP.dp)
                            )
                        }

                        IconButton(
                            onClick = actions.onSeekForward,
                            enabled = uiState.isConnected,
                            modifier = Modifier.size(Constants.PLAYER_CONTROL_BUTTON_SIZE_DP.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Forward30,
                                contentDescription = stringResource(R.string.fast_forward),
                                modifier = Modifier.size(Constants.PLAYER_CONTROL_ICON_SIZE_DP.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Bottom Row: Progress Slider and Times
                Column(modifier = Modifier.fillMaxWidth()) {
                    @OptIn(ExperimentalMaterial3Api::class)
                    val sliderState = rememberSliderState()
                    val isSliderEnabled = uiState.currentEpisode != null && uiState.duration > 0L
                    var isDragging by remember { mutableStateOf(false) }

                    LaunchedEffect(uiState.currentEpisode?.id, isSliderEnabled) {
                        isDragging = false
                    }

                    val currentProgress = if (uiState.duration > 0) {
                        (uiState.currentPosition.toFloat() / uiState.duration.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }

                    LaunchedEffect(currentProgress, isDragging) {
                        if (!isDragging) {
                            sliderState.value = currentProgress
                        }
                    }

                    @OptIn(ExperimentalMaterial3Api::class)
                    Slider(
                        state = sliderState,
                        enabled = isSliderEnabled,
                        onValueChange = {
                            isDragging = true
                            sliderState.value = it
                        },
                        onValueChangeFinished = {
                            isDragging = false
                            actions.onSeekTo((sliderState.value * uiState.duration).toLong())
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val displayPosition = if (isDragging) {
                            (sliderState.value * uiState.duration).toLong()
                        } else {
                            uiState.currentPosition
                        }
                        Text(
                            text = Formatter.formatTime(displayPosition),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = Formatter.formatTime(uiState.duration),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
