package com.yuval.podcasts.media

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import com.yuval.podcasts.data.repository.SettingsRepository
import com.yuval.podcasts.di.IoDispatcher
import com.yuval.podcasts.di.MainDispatcher
import com.yuval.podcasts.utils.LogManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

@Singleton
class PlayerManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    @param:MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val logManager: LogManager
) {
    private val scope = CoroutineScope(mainDispatcher + SupervisorJob())

    private var controllerFuture: ListenableFuture<MediaBrowser>? = null
    private var controller: MediaBrowser? = null

    internal var browserFutureFactory: () -> ListenableFuture<MediaBrowser> = {
        val sessionToken = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        MediaBrowser.Builder(context, sessionToken).buildAsync()
    }

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    private val positionTrigger = MutableStateFlow(0L)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val currentPosition: StateFlow<Long> = combine(_isPlaying, positionTrigger) { isPlaying, _ -> isPlaying }
        .flatMapLatest { isPlaying ->
            flow {
                emit(controller?.currentPosition ?: _currentPosition.value)
                while (isPlaying) {
                    delay(POSITION_POLL_INTERVAL)
                    emit(controller?.currentPosition ?: _currentPosition.value)
                }
            }
        }.stateIn(scope, SharingStarted.WhileSubscribed(Constants.FLOW_STOP_TIMEOUT_MS), 0L)

    private val _duration = MutableStateFlow(0L)
    val duration: StateFlow<Long> = _duration.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(Constants.DEFAULT_PLAYBACK_SPEED)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()
    private var hasLoadedSpeedFromSettings = false

    private val _currentMediaId = MutableStateFlow<String?>(null)
    val currentMediaId: StateFlow<String?> = _currentMediaId.asStateFlow()

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    private suspend fun awaitController(): MediaBrowser? {
        return try {
            controller ?: controllerFuture?.await()
        } catch (e: Exception) {
            logManager.e("PlayerManager", "Failed to await MediaBrowser controller", mapOf("error" to e.message.toString()))
            null
        }
    }

    init {
        scope.launch {
            settingsRepository.playbackSpeedFlow.collect { speed ->
                hasLoadedSpeedFromSettings = true
                _playbackSpeed.value = speed
                controller?.setPlaybackParameters(PlaybackParameters(speed))
            }
        }
    }

    fun initialize() {
        if (controllerFuture != null) return
        logManager.i("PlayerManager", "Initializing MediaBrowser")

        val future = browserFutureFactory()
        controllerFuture = future

        scope.launch {
            try {
                controller = future.await()
                setupControllerListener()
                _isInitialized.value = true
                logManager.i("PlayerManager", "MediaBrowser initialized")
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (controllerFuture === future) controllerFuture = null
                throw e
            } catch (e: Exception) {
                if (controllerFuture === future) controllerFuture = null
                logManager.e("PlayerManager", "Failed to initialize MediaBrowser", mapOf("error" to e.message.toString()))
            }
        }
    }

    private fun isEffectivelyPlaying(player: Player): Boolean =
        player.playWhenReady &&
            player.playbackState != Player.STATE_ENDED &&
            player.playbackState != Player.STATE_IDLE

    private fun updatePlayingState(player: Player) {
        _isPlaying.update { isEffectivelyPlaying(player) }
    }

    private fun setupControllerListener() {
        val player = controller ?: return
        var lastLoggedPlayWhenReady = player.playWhenReady

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayingState(player)
                logManager.i("PlayerManager", "isPlaying changed to $isPlaying")
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updatePlayingState(player)
                val message = "playWhenReady changed to $playWhenReady, reason $reason"
                if (lastLoggedPlayWhenReady != playWhenReady) {
                    lastLoggedPlayWhenReady = playWhenReady
                    logManager.i("PlayerManager", message)
                } else {
                    logManager.d("PlayerManager", message)
                }
            }

            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                _playbackSpeed.update { playbackParameters.speed }
                logManager.i("PlayerManager", "Playback speed changed to ${playbackParameters.speed}")
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                logManager.i("PlayerManager", "Playback suppression reason changed to $playbackSuppressionReason")
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                logManager.i("PlayerManager", "Playback state changed to $playbackState")
                updatePlayingState(player)
                if (playbackState == Player.STATE_ENDED) {
                    stopAndClear()
                } else {
                    val d = player.duration
                    if (d != C.TIME_UNSET) {
                        _duration.update { d }
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                _currentMediaId.update { mediaItem?.mediaId }
                _duration.update { player.duration.coerceAtLeast(0L) }
                logManager.i("PlayerManager", "Media item transition to ${mediaItem?.mediaId}, reason $reason")
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                _currentPosition.update { newPosition.positionMs }
                positionTrigger.update { it + 1 }
            }

            override fun onPlayerError(error: PlaybackException) {
                logManager.e(
                    "PlayerManager",
                    "Playback error: ${error.message}",
                    mapOf(
                        "errorCode" to error.errorCodeName,
                        "mediaId" to (player.currentMediaItem?.mediaId ?: "none")
                    )
                )
            }
        })

        updatePlayingState(player)
        if (hasLoadedSpeedFromSettings) {
            player.setPlaybackParameters(PlaybackParameters(_playbackSpeed.value))
        } else {
            _playbackSpeed.update { player.playbackParameters.speed }
        }
        _duration.update { player.duration.coerceAtLeast(0L) }
        _currentMediaId.update { player.currentMediaItem?.mediaId }
        _currentPosition.update { player.currentPosition }
        positionTrigger.update { it + 1 }
    }

    fun play(
        mediaId: String,
        uri: String,
        title: String? = null,
        imageUrl: String? = null,
        startPositionMs: Long = 0L,
        artist: String? = null,
        albumTitle: String? = null
    ) {
        _currentMediaId.update { mediaId }
        _currentPosition.update { startPositionMs }
        scope.launch {
            val browser = awaitController()
            browser?.let {
                val mediaItem = MediaItemMapper.buildMediaItem(
                    mediaId = mediaId,
                    playableUri = uri,
                    title = title,
                    artist = artist,
                    albumTitle = albumTitle,
                    artworkUrl = imageUrl
                )
                it.setMediaItem(mediaItem)
                if (startPositionMs > 0) {
                    it.seekTo(startPositionMs)
                }
                it.prepare()
                logManager.i("PlayerManager", "Starting playback for $mediaId")
                it.play()
            }
        }
    }

    fun playQueue(
        episodes: List<EpisodeWithPodcast>,
        startIndex: Int,
        startPositionMs: Long = 0L
    ) {
        if (episodes.isEmpty() || startIndex !in episodes.indices) return
        val currentEp = episodes[startIndex].episode
        val previousMediaId = _currentMediaId.value
        val previousPosition = _currentPosition.value
        _currentMediaId.update { currentEp.id }
        _currentPosition.update { startPositionMs }

        scope.launch {
            val browser = awaitController() ?: return@launch
            val mapped = withContext(ioDispatcher) {
                episodes.mapNotNull { item ->
                    MediaItemMapper.fromEpisodeWithPodcast(item)?.let { item.episode to it }
                }
            }
            if (mapped.isEmpty()) {
                _currentMediaId.update { previousMediaId }
                _currentPosition.update { previousPosition }
                return@launch
            }
            val matchedIndex = mapped.indexOfFirst { it.first.id == currentEp.id }
            val alignedStartIndex = if (matchedIndex != -1) matchedIndex else 0
            val effectiveStartPositionMs = if (matchedIndex != -1) {
                startPositionMs
            } else {
                mapped[0].first.lastPlayedPosition.coerceAtLeast(0L)
            }
            if (matchedIndex == -1) {
                _currentMediaId.update { mapped[0].first.id }
                _currentPosition.update { effectiveStartPositionMs }
            }
            browser.setMediaItems(mapped.map { it.second }, alignedStartIndex, effectiveStartPositionMs)
            browser.prepare()
            logManager.i("PlayerManager", "Starting queue playback at $alignedStartIndex")
            browser.play()
        }
    }

    fun play() {
        scope.launch {
            val browser = awaitController()
            browser?.let {
                logManager.i("PlayerManager", "Resuming playback")
                if (it.playbackState == Player.STATE_IDLE) {
                    it.prepare()
                }
                it.play()
            }
        }
    }

    fun pause() {
        scope.launch {
            val browser = awaitController()
            browser?.let {
                logManager.i("PlayerManager", "Pausing playback")
                it.pause()
            }
        }
    }

    fun togglePlayPause() {
        scope.launch {
            val browser = awaitController()
            browser?.let {
                if (isEffectivelyPlaying(it)) {
                    logManager.i("PlayerManager", "Pausing playback")
                    it.pause()
                } else {
                    logManager.i("PlayerManager", "Resuming playback")
                    if (it.playbackState == Player.STATE_IDLE) {
                        it.prepare()
                    }
                    it.play()
                }
            }
        }
    }

    fun seekTo(positionMs: Long) {
        _currentPosition.update { positionMs }
        scope.launch {
            val browser = awaitController()
            browser?.seekTo(positionMs)
        }
    }

    fun seekForward(ms: Long = Constants.SEEK_FORWARD_MS) {
        scope.launch {
            val browser = awaitController()
            browser?.let { b ->
                b.seekForwardBounded(ms)
                _currentPosition.update { b.currentPosition }
            }
        }
    }

    fun seekBackward(ms: Long = Constants.SEEK_BACKWARD_MS) {
        scope.launch {
            val browser = awaitController()
            browser?.let { b ->
                b.seekBackwardBounded(ms)
                _currentPosition.update { b.currentPosition }
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.update { speed }
        scope.launch {
            setPlaybackSpeedSuspending(speed)
        }
    }

    suspend fun setPlaybackSpeedSuspending(speed: Float) {
        _playbackSpeed.update { speed }
        settingsRepository.savePlaybackSpeed(speed)
        val browser = awaitController()
        browser?.setPlaybackParameters(PlaybackParameters(speed))
    }

    fun seekToNextMediaItem() {
        scope.launch {
            val browser = awaitController()
            browser?.let {
                if (it.hasNextMediaItem()) {
                    it.seekToNextMediaItem()
                } else {
                    stopAndClear()
                }
            }
        }
    }

    fun stopAndClear() {
        _currentMediaId.update { null }
        _isPlaying.update { false }
        _currentPosition.update { 0L }
        _duration.update { 0L }
        positionTrigger.update { it + 1 }

        scope.launch {
            val browser = awaitController()
            browser?.let {
                it.stop()
                it.clearMediaItems()
                positionTrigger.update { count -> count + 1 }
            }
        }
    }

    fun release() {
        scope.coroutineContext.cancelChildren()
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
        _isInitialized.update { false }
    }

    companion object {
        private val POSITION_POLL_INTERVAL = 1.seconds
    }
}
