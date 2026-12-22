package com.yuval.podcasts.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.Chapter
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.di.IoDispatcher
import com.yuval.podcasts.di.MainDispatcher
import com.yuval.podcasts.domain.usecase.EnqueueEpisodeUseCase
import com.yuval.podcasts.media.PlayerManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

data class PlayerUiState(
    val isPlaying: Boolean = false,
    val isConnected: Boolean = false,
    val currentPosition: Long = 0L,
    val duration: Long = 0L,
    val playbackSpeed: Float = Constants.DEFAULT_PLAYBACK_SPEED,
    val currentEpisode: Episode? = null
)

private data class PlaybackStatus(
    val isPlaying: Boolean,
    val isConnected: Boolean,
    val currentPosition: Long,
    val duration: Long,
    val playbackSpeed: Float
)

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val repository: PodcastRepository,
    private val playerManager: PlayerManager,
    private val enqueueEpisodeUseCase: EnqueueEpisodeUseCase,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    @param:MainDispatcher private val mainDispatcher: CoroutineDispatcher
) : ViewModel() {

    val isPlaying: StateFlow<Boolean> = playerManager.isPlaying
    val currentMediaId: StateFlow<String?> = playerManager.currentMediaId

    private val playbackStatusFlow = combine(
        playerManager.isPlaying,
        playerManager.isInitialized,
        playerManager.currentPosition,
        playerManager.duration,
        playerManager.playbackSpeed
    ) { isPlaying, isInitialized, currentPosition, duration, playbackSpeed ->
        PlaybackStatus(isPlaying, isInitialized, currentPosition, duration, playbackSpeed)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val currentEpisodeFlow = playerManager.currentMediaId.flatMapLatest { id ->
        if (id == null) flowOf(null) else repository.getEpisodeByIdFlow(id)
    }

    val uiState: StateFlow<PlayerUiState> = combine(
        playbackStatusFlow,
        currentEpisodeFlow
    ) { status, currentEpisode ->
        val finalDuration = if (status.duration > 0) status.duration else (currentEpisode?.duration?.seconds?.inWholeMilliseconds ?: 0L)

        PlayerUiState(
            isPlaying = status.isPlaying,
            isConnected = status.isConnected,
            currentPosition = status.currentPosition,
            duration = finalDuration,
            playbackSpeed = status.playbackSpeed,
            currentEpisode = currentEpisode
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(Constants.FLOW_STOP_TIMEOUT_MS),
        initialValue = PlayerUiState()
    )

    init {
        playerManager.initialize()
    }

    fun playPause() {
        playerManager.togglePlayPause()
    }

    fun playOrToggleEpisode(episode: Episode) {
        if (playerManager.currentMediaId.value == episode.id) {
            playerManager.togglePlayPause()
            return
        }
        viewModelScope.launch(ioDispatcher) {
            val queue = repository.listeningQueue.first()
            val queueIndex = queue.indexOfFirst { it.episode.id == episode.id }
            if (queueIndex >= 0) {
                playQueueInternal(queue, queueIndex, queue[queueIndex].episode.lastPlayedPosition)
            } else {
                playSingleEpisode(episode, episode.lastPlayedPosition)
            }
        }
    }

    fun play(episode: Episode, startPositionMs: Long = episode.lastPlayedPosition) {
        viewModelScope.launch(ioDispatcher) {
            playSingleEpisode(episode, startPositionMs)
        }
    }

    fun playQueue(episodes: List<EpisodeWithPodcast>, startIndex: Int, startPositionMs: Long = 0L) {
        viewModelScope.launch(ioDispatcher) {
            playQueueInternal(episodes, startIndex, startPositionMs)
        }
    }

    private suspend fun playSingleEpisode(episode: Episode, startPositionMs: Long) {
        val uri = episode.resolvePlayableUri()
        if (episode.localFilePath != null) {
            verifyAndEnqueueLocalFile(episode)
        }
        val podcast = repository.getPodcast(episode.podcastFeedUrl)
        val finalImageUrl = episode.imageUrl ?: podcast?.imageUrl
        withContext(mainDispatcher) {
            playerManager.play(
                mediaId = episode.id,
                uri = uri,
                title = episode.title,
                imageUrl = finalImageUrl,
                startPositionMs = startPositionMs,
                artist = podcast?.title ?: episode.podcastFeedUrl,
                albumTitle = podcast?.title
            )
        }
    }

    private suspend fun playQueueInternal(
        episodes: List<EpisodeWithPodcast>,
        startIndex: Int,
        startPositionMs: Long
    ) {
        withContext(mainDispatcher) {
            playerManager.playQueue(episodes, startIndex, startPositionMs)
        }
        if (episodes.any { it.episode.localFilePath != null }) {
            viewModelScope.launch(ioDispatcher) {
                repository.requeueMissingDownloads()
            }
        }
    }

    fun seekTo(position: Long) {
        playerManager.seekTo(position)
    }

    fun setSpeed(speed: Float) {
        playerManager.setPlaybackSpeed(speed)
    }

    fun toggleSpeed() {
        val currentSpeed = playerManager.playbackSpeed.value
        val newSpeed = if (currentSpeed >= Constants.PLAYBACK_SPEED_FAST) {
            Constants.PLAYBACK_SPEED_NORMAL
        } else {
            Constants.PLAYBACK_SPEED_FAST
        }
        setSpeed(newSpeed)
    }

    fun seekForward() {
        playerManager.seekForward()
    }

    fun seekBackward() {
        playerManager.seekBackward()
    }

    fun seekToChapter(episode: Episode, chapter: Chapter) {
        if (playerManager.currentMediaId.value == episode.id) {
            playerManager.seekTo(chapter.startTimeMs)
            return
        }
        viewModelScope.launch(ioDispatcher) {
            val queue = repository.listeningQueue.first()
            val queueIndex = queue.indexOfFirst { it.episode.id == episode.id }
            if (queueIndex >= 0) {
                playQueueInternal(queue, queueIndex, chapter.startTimeMs)
            } else {
                playSingleEpisode(episode, chapter.startTimeMs)
            }
        }
    }

    private suspend fun verifyAndEnqueueLocalFile(episode: Episode) {
        if (episode.localFilePath != null && !File(episode.localFilePath).exists()) {
            enqueueEpisodeUseCase(episode)
        }
    }
}
