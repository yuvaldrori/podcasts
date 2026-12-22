package com.yuval.podcasts.media

import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuval.podcasts.data.db.dao.QueueDao
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.repository.SettingsRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PlaybackResumptionTest {

    private lateinit var queueDao: QueueDao
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var service: PlaybackService

    @Before
    fun setup() {
        queueDao = mockk(relaxed = true)
        settingsRepository = mockk(relaxed = true)
        service = PlaybackService()

        service.exoPlayer = mockk(relaxed = true)
        service.castPlayer = mockk(relaxed = true)
        service.episodeDao = mockk(relaxed = true)
        service.queueDao = queueDao
        service.removeEpisodeUseCase = mockk(relaxed = true)
        service.settingsRepository = settingsRepository
        service.logManager = mockk(relaxed = true)

        val playerField = PlaybackService::class.java.getDeclaredField("currentPlayer")
        playerField.isAccessible = true
        playerField.set(service, service.exoPlayer)
    }

    private fun bindDispatchers(dispatcher: kotlinx.coroutines.CoroutineDispatcher, scope: kotlinx.coroutines.CoroutineScope) {
        service.ioDispatcher = dispatcher
        service.mainDispatcher = dispatcher
        val scopeField = PlaybackService::class.java.getDeclaredField("serviceScope")
        scopeField.isAccessible = true
        scopeField.set(service, scope)
    }

    private fun getCallback(): MediaLibrarySession.Callback {
        val field = PlaybackService::class.java.getDeclaredField("mediaSessionCallback")
        field.isAccessible = true
        return field.get(service) as MediaLibrarySession.Callback
    }

    @Test
    fun onPlaybackResumption_resumesLastPlayedEpisodeAtSavedPosition() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        bindDispatchers(dispatcher, this)

        val podcast = Podcast("feed-url", "Show Name", "Desc", "https://art.test/show.png", "https://web.test")
        val ep1 = Episode("ep1", "feed-url", "Ep 1", "D1", "https://cdn.test/1.mp3", null, null, 1000L, 600L, 0, null, false, 5000L, null)
        val ep2 = Episode("ep2", "feed-url", "Ep 2", "D2", "https://cdn.test/2.mp3", null, null, 2000L, 900L, 0, null, false, 42000L, null)

        every { queueDao.getQueueEpisodesWithPodcast() } returns flowOf(
            listOf(EpisodeWithPodcast(ep1, podcast), EpisodeWithPodcast(ep2, podcast))
        )
        coEvery { settingsRepository.getLastPlayedEpisodeId() } returns "ep2"

        val session = mockk<MediaSession>(relaxed = true)
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        val result = getCallback().onPlaybackResumption(session, controller, true).await()

        assertEquals(2, result.mediaItems.size)
        assertEquals("ep1", result.mediaItems[0].mediaId)
        assertEquals("ep2", result.mediaItems[1].mediaId)
        assertEquals("Show Name", result.mediaItems[1].mediaMetadata.artist)
        assertEquals(1, result.startIndex)
        assertEquals(42000L, result.startPositionMs)
    }

    @Test
    fun onPlaybackResumption_fallsBackToFirstEpisodeWhenLastPlayedNotInQueue() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        bindDispatchers(dispatcher, this)

        val podcast = Podcast("feed-url", "Show Name", "Desc", "https://art.test/show.png", "https://web.test")
        val ep1 = Episode("ep1", "feed-url", "Ep 1", "D1", "https://cdn.test/1.mp3", null, null, 1000L, 600L, 0, null, false, 15000L, null)

        every { queueDao.getQueueEpisodesWithPodcast() } returns flowOf(listOf(EpisodeWithPodcast(ep1, podcast)))
        coEvery { settingsRepository.getLastPlayedEpisodeId() } returns "missing-ep"

        val session = mockk<MediaSession>(relaxed = true)
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        val result = getCallback().onPlaybackResumption(session, controller, false).await()

        assertEquals(1, result.mediaItems.size)
        assertEquals(0, result.startIndex)
        assertEquals(15000L, result.startPositionMs)
    }

    @Test
    fun onPlaybackResumption_returnsEmptyResultWhenQueueIsEmpty() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        bindDispatchers(dispatcher, this)

        every { queueDao.getQueueEpisodesWithPodcast() } returns flowOf(emptyList())
        coEvery { settingsRepository.getLastPlayedEpisodeId() } returns null

        val session = mockk<MediaSession>(relaxed = true)
        val controller = mockk<MediaSession.ControllerInfo>(relaxed = true)

        val result = getCallback().onPlaybackResumption(session, controller, true).await()

        assertTrue(result.mediaItems.isEmpty())
        assertEquals(0, result.startIndex)
        assertEquals(0L, result.startPositionMs)
    }

    @Test
    fun observeQueue_initialEmission_setsMediaItemsWithStartIndexAndPositionAtomically() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        bindDispatchers(dispatcher, this)

        val podcast = Podcast("feed-url", "Show Name", "Desc", "https://art.test/show.png", "https://web.test")
        val ep1 = Episode("ep1", "feed-url", "Ep 1", "D1", "https://cdn.test/1.mp3", null, null, 1000L, 600L, 0, null, false, 5000L, null)
        val ep2 = Episode("ep2", "feed-url", "Ep 2", "D2", "https://cdn.test/2.mp3", null, null, 2000L, 900L, 0, null, false, 42000L, null)

        every { queueDao.getQueueEpisodesWithPodcast() } returns flowOf(
            listOf(EpisodeWithPodcast(ep1, podcast), EpisodeWithPodcast(ep2, podcast))
        )
        coEvery { settingsRepository.getLastPlayedEpisodeId() } returns "ep2"
        every { service.exoPlayer.mediaItemCount } returns 0

        service.observeQueue()
        testScheduler.advanceUntilIdle()

        verify(exactly = 1) {
            service.exoPlayer.setMediaItems(
                match { it.size == 2 && it[0].mediaId == "ep1" && it[1].mediaId == "ep2" },
                1,
                42000L
            )
        }
        verify(exactly = 1) { service.exoPlayer.prepare() }
        verify(exactly = 0) { service.exoPlayer.setMediaItems(any()) }
        verify(exactly = 0) { service.exoPlayer.seekTo(any<Int>(), any<Long>()) }
    }

    @Test
    fun observeQueue_positionOnlyUpdate_updatesCachedPositionWithoutRebuildingOrSyncingPlayer() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = kotlinx.coroutines.CoroutineScope(dispatcher + kotlinx.coroutines.SupervisorJob())
        bindDispatchers(dispatcher, scope)

        val podcast = Podcast("feed-url", "Show Name", "Desc", "https://art.test/show.png", "https://web.test")
        val ep1 = Episode("ep1", "feed-url", "Ep 1", "D1", "https://cdn.test/1.mp3", null, null, 1000L, 600L, 0, null, false, 5000L, null)
        val queueFlow = kotlinx.coroutines.flow.MutableStateFlow(listOf(EpisodeWithPodcast(ep1, podcast)))
        every { queueDao.getQueueEpisodesWithPodcast() } returns queueFlow
        coEvery { settingsRepository.getLastPlayedEpisodeId() } returns "ep1"
        every { service.exoPlayer.mediaItemCount } returns 0

        val listener = mockk<PlaybackServicePlayerListener>(relaxed = true)
        val listenerField = PlaybackService::class.java.getDeclaredField("playerListener")
        listenerField.isAccessible = true
        listenerField.set(service, listener)

        try {
            service.observeQueue()
            testScheduler.advanceUntilIdle()

            verify(exactly = 1) { service.exoPlayer.setMediaItems(any(), 0, 5000L) }
            io.mockk.clearMocks(service.exoPlayer, answers = false)
            io.mockk.clearMocks(listener, answers = false)

            val ep1Moved = ep1.copy(lastPlayedPosition = 25000L)
            val existingMediaItem = androidx.media3.common.MediaItem.Builder().setMediaId("ep1").build()
            every { service.exoPlayer.mediaItemCount } returns 1
            every { service.exoPlayer.currentMediaItem } returns existingMediaItem
            every { service.exoPlayer.getMediaItemAt(0) } returns existingMediaItem
            queueFlow.value = listOf(EpisodeWithPodcast(ep1Moved, podcast))
            testScheduler.advanceUntilIdle()

            verify(exactly = 1) { listener.updateCachedPositions(listOf(ep1Moved)) }
            verify(exactly = 1) { service.exoPlayer.currentMediaItem }
            verify(exactly = 0) { service.exoPlayer.getMediaItemAt(any()) }
            verify(exactly = 0) { service.exoPlayer.setMediaItems(any()) }
            verify(exactly = 0) { service.exoPlayer.replaceMediaItem(any(), any()) }

            // A real metadata change must still trigger player sync
            val ep1Renamed = ep1Moved.copy(title = "Updated Title")
            queueFlow.value = listOf(EpisodeWithPodcast(ep1Renamed, podcast))
            testScheduler.advanceUntilIdle()
            verify(atLeast = 3) { service.exoPlayer.currentMediaItem }
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test
    fun observeQueue_afterActiveTrackChanges_resyncsPreviouslyActiveItemWhenMetadataHadChanged() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = kotlinx.coroutines.CoroutineScope(dispatcher + kotlinx.coroutines.SupervisorJob())
        bindDispatchers(dispatcher, scope)

        val podcast = Podcast("feed-url", "Show Name", "Desc", "https://art.test/show.png", "https://web.test")
        val ep1 = Episode("ep1", "feed-url", "Ep 1", "D1", "https://cdn.test/1.mp3", null, null, 1000L, 600L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "feed-url", "Ep 2", "D2", "https://cdn.test/2.mp3", null, null, 2000L, 600L, 0, null, false, 0L, null)
        val item1 = androidx.media3.common.MediaItem.Builder().setMediaId("ep1").setUri("https://cdn.test/1.mp3").build()
        val item2 = androidx.media3.common.MediaItem.Builder().setMediaId("ep2").setUri("https://cdn.test/2.mp3").build()
        val queueFlow = kotlinx.coroutines.flow.MutableStateFlow(
            listOf(EpisodeWithPodcast(ep1, podcast), EpisodeWithPodcast(ep2, podcast))
        )
        every { queueDao.getQueueEpisodesWithPodcast() } returns queueFlow
        coEvery { settingsRepository.getLastPlayedEpisodeId() } returns "ep1"
        every { service.exoPlayer.mediaItemCount } returns 0

        try {
            service.observeQueue()
            testScheduler.advanceUntilIdle()

            io.mockk.clearMocks(service.exoPlayer, answers = false)
            every { service.exoPlayer.mediaItemCount } returns 2
            every { service.exoPlayer.getMediaItemAt(0) } returns item1
            every { service.exoPlayer.getMediaItemAt(1) } returns item2
            every { service.exoPlayer.currentMediaItem } returns item1
            every { service.exoPlayer.currentMediaItemIndex } returns 0

            val tempFile = java.io.File.createTempFile("ep1_dl", ".mp3").apply { deleteOnExit() }
            try {
                // ep1 finishes downloading while active — QueuePlaylistSynchronizer skips replacing index 0
                val ep1Downloaded = ep1.copy(downloadStatus = 2, localFilePath = tempFile.absolutePath)
                queueFlow.value = listOf(EpisodeWithPodcast(ep1Downloaded, podcast), EpisodeWithPodcast(ep2, podcast))
                testScheduler.advanceUntilIdle()
                verify(exactly = 0) { service.exoPlayer.replaceMediaItem(0, any()) }

                // Now playback moves to ep2; next position-only emission must re-sync ep1
                io.mockk.clearMocks(service.exoPlayer, answers = false)
                every { service.exoPlayer.mediaItemCount } returns 2
                every { service.exoPlayer.getMediaItemAt(0) } returns item1
                every { service.exoPlayer.getMediaItemAt(1) } returns item2
                every { service.exoPlayer.currentMediaItem } returns item2
                every { service.exoPlayer.currentMediaItemIndex } returns 1

                queueFlow.value = listOf(
                    EpisodeWithPodcast(ep1Downloaded, podcast),
                    EpisodeWithPodcast(ep2.copy(lastPlayedPosition = 15_000L), podcast)
                )
                testScheduler.advanceUntilIdle()

                verify(exactly = 1) {
                    service.exoPlayer.replaceMediaItem(
                        0,
                        match { it.localConfiguration?.uri?.toString() == tempFile.absolutePath }
                    )
                }
            } finally {
                tempFile.delete()
            }
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
