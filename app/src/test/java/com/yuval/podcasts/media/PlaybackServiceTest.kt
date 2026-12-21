package com.yuval.podcasts.media

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.repository.SettingsRepository
import com.yuval.podcasts.domain.usecase.RemoveEpisodeUseCase
import com.yuval.podcasts.utils.LogManager
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackServiceTest {

    @Test
    fun playerListener_onStateEnded_removesLastEpisode() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            initialCurrentlyPlayingId = "episode_123"
        )

        listener.onPlaybackStateChanged(Player.STATE_ENDED)

        coVerify(exactly = 1) { removeEpisodeUseCase("episode_123", true) }
    }

    @Test
    fun playerListener_onMediaItemTransition_repeatReason_removesEpisode() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            initialCurrentlyPlayingId = "episode_123"
        )

        val mediaItem = MediaItem.Builder().setMediaId("episode_123").build()
        listener.onMediaItemTransition(mediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)

        coVerify(exactly = 1) { removeEpisodeUseCase("episode_123", true) }
    }

    @Test
    fun playerListener_onMediaItemTransition_whenCached_seeksSynchronouslyBeforeCoroutineExecution() = runTest {
        val lastPosition = 15000L
        val episodeId = "cached_episode"
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)

        val standardDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)

        val dummyEpisode = Episode(
            id = episodeId,
            podcastFeedUrl = "feed",
            title = "Ep Cached",
            description = "Desc",
            audioUrl = "url",
            imageUrl = null,
            episodeWebLink = null,
            pubDate = 0L,
            duration = 1000,
            downloadStatus = 0,
            localFilePath = null,
            isPlayed = false,
            lastPlayedPosition = lastPosition,
            completedAt = null
        )

        every { player.currentPosition } returns 0L

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = standardDispatcher,
            getCurrentPlayer = { player }
        )

        listener.updateCachedPositions(listOf(dummyEpisode))

        val mediaItem = MediaItem.Builder().setMediaId(episodeId).build()

        // Transition to media item with standardDispatcher where coroutines haven't executed yet
        listener.onMediaItemTransition(mediaItem, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)

        // With caching, seek occurs synchronously without needing testScheduler.advanceUntilIdle()
        verify(exactly = 1) { player.seekTo(lastPosition) }
    }

    @Test
    fun playerListener_onIsPlayingChanged_whenBufferingWithPlayWhenReady_doesNotSavePosition() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        val onSavePosition = mockk<(String?, Long?) -> Unit>(relaxed = true)

        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_BUFFERING
        every { player.currentMediaItem } returns MediaItem.Builder().setMediaId("ep1").build()
        every { player.currentPosition } returns 5000L

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            onSavePosition = onSavePosition
        )

        listener.onIsPlayingChanged(false)

        verify(exactly = 0) { onSavePosition(any(), any()) }
    }

    @Test
    fun playerListener_onIsPlayingChanged_whenPausedWithPlayWhenReadyFalse_savesPosition() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        val onSavePosition = mockk<(String?, Long?) -> Unit>(relaxed = true)

        every { player.playWhenReady } returns false
        every { player.playbackState } returns Player.STATE_READY
        every { player.currentMediaItem } returns MediaItem.Builder().setMediaId("ep1").build()
        every { player.currentPosition } returns 5000L

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            onSavePosition = onSavePosition
        )

        listener.onIsPlayingChanged(false)

        verify(exactly = 1) { onSavePosition(null, null) }
    }

    @Test
    fun initializeCastPlayer_movesListenerFromExoPlayerToCastPlayerAndSwitchesCurrentPlayer() {
        val service = PlaybackService()
        val castPlayer = mockk<androidx.media3.cast.CastPlayer>(relaxed = true)
        val exoPlayer = mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true)
        val listener = mockk<PlaybackServicePlayerListener>(relaxed = true)
        val onPlayerSwitched = mockk<(Player) -> Unit>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)

        @Suppress("DEPRECATION")
        every { castPlayer.isCastSessionAvailable } returns false

        service.initializeCastPlayer(
            castPlayerInstance = castPlayer,
            exoPlayer = exoPlayer,
            listener = listener,
            onPlayerSwitched = onPlayerSwitched,
            logManager = logManager
        )

        verify(exactly = 1) { castPlayer.repeatMode = Player.REPEAT_MODE_OFF }
        verify(exactly = 1) { exoPlayer.removeListener(listener) }
        verify(exactly = 1) { castPlayer.addListener(listener) }
        verify(exactly = 1) { onPlayerSwitched(castPlayer) }
    }

    @Test
    fun releasePlayers_whenCastInitialized_onlyReleasesCastPlayer() {
        val service = PlaybackService()
        val castPlayer = mockk<androidx.media3.cast.CastPlayer>(relaxed = true)
        val exoPlayer = mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true)
        val castPlayerLazy = dagger.Lazy { castPlayer }

        service.releasePlayers(
            exoPlayer = exoPlayer,
            castPlayerProvider = castPlayerLazy,
            isCastInitialized = true
        )

        verify(exactly = 1) { castPlayer.release() }
        verify(exactly = 0) { exoPlayer.release() }
    }

    @Test
    fun releasePlayers_whenCastNotInitialized_onlyReleasesExoPlayer() {
        val service = PlaybackService()
        val castPlayer = mockk<androidx.media3.cast.CastPlayer>(relaxed = true)
        val exoPlayer = mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true)
        val castPlayerLazy = dagger.Lazy { castPlayer }

        service.releasePlayers(
            exoPlayer = exoPlayer,
            castPlayerProvider = castPlayerLazy,
            isCastInitialized = false
        )

        verify(exactly = 1) { exoPlayer.release() }
        verify(exactly = 0) { castPlayer.release() }
    }

    @Test
    fun observePlaybackSpeed_updatesCurrentPlayer_whenFlowEmitsAndSkipsMatchingSpeed() = runTest {
        val speedFlow = kotlinx.coroutines.flow.MutableStateFlow(2.0f)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        every { settingsRepository.playbackSpeedFlow } returns speedFlow

        var currentParams = PlaybackParameters(1.0f)
        val player = mockk<Player>(relaxed = true)
        every { player.playbackParameters } answers { currentParams }
        every { player.setPlaybackParameters(any()) } answers {
            currentParams = firstArg()
        }

        val service = PlaybackService()
        val job = service.observePlaybackSpeed(
            this,
            UnconfinedTestDispatcher(testScheduler),
            settingsRepository
        ) { player }

        verify(exactly = 1) { player.setPlaybackParameters(PlaybackParameters(2.0f)) }

        // Emitting the same speed already applied on the player should not trigger a duplicate call
        speedFlow.value = 1.0f
        verify(exactly = 1) { player.setPlaybackParameters(PlaybackParameters(1.0f)) }

        // Setting params directly before emitting matching speed skips redundant update
        currentParams = PlaybackParameters(2.0f)
        speedFlow.value = 2.0f
        verify(exactly = 1) { player.setPlaybackParameters(PlaybackParameters(2.0f)) }

        job.cancel()
    }

    @Test
    fun playerListener_onIsPlayingChanged_whenIdleWithPlayWhenReadyTrue_savesPosition() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        val onSavePosition = mockk<(String?, Long?) -> Unit>(relaxed = true)

        every { player.playWhenReady } returns true
        every { player.playbackState } returns Player.STATE_IDLE
        every { player.currentMediaItem } returns MediaItem.Builder().setMediaId("ep1").build()
        every { player.currentPosition } returns 12_000L

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            onSavePosition = onSavePosition
        )

        listener.onIsPlayingChanged(false)

        verify(exactly = 1) { onSavePosition(null, null) }
    }

    @Test
    fun playerListener_onStateEnded_whenCurrentlyPlayingIdNull_fallsBackToCurrentMediaItem() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        every { player.currentMediaItem } returns MediaItem.Builder().setMediaId("ep_fallback").build()

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            initialCurrentlyPlayingId = null
        )

        listener.onPlaybackStateChanged(Player.STATE_ENDED)

        coVerify(exactly = 1) { removeEpisodeUseCase("ep_fallback", true) }
    }

    @Test
    fun playerListener_onStateEnded_whenCurrentlyPlayingIdNullAndMediaIdEmpty_doesNotRemoveEpisode() = runTest {
        val removeEpisodeUseCase = mockk<RemoveEpisodeUseCase>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val logManager = mockk<LogManager>(relaxed = true)
        val player = mockk<Player>(relaxed = true)
        every { player.currentMediaItem } returns MediaItem.EMPTY

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)

        val listener = PlaybackServicePlayerListener(
            removeEpisodeUseCase = removeEpisodeUseCase,
            settingsRepository = settingsRepository,
            logManager = logManager,
            serviceScope = this,
            ioDispatcher = testDispatcher,
            getCurrentPlayer = { player },
            initialCurrentlyPlayingId = null
        )

        listener.onPlaybackStateChanged(Player.STATE_ENDED)

        coVerify(exactly = 0) { removeEpisodeUseCase(any(), any()) }
    }
}



