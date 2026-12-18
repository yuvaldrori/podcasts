package com.yuval.podcasts.appfunctions

import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.domain.usecase.RefreshAllPodcastsSyncUseCase
import com.yuval.podcasts.domain.usecase.ReorderSubscriptionInQueueUseCase
import com.yuval.podcasts.media.PlayerManager
import com.yuval.podcasts.utils.LogManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class PodcastAppFunctionsTest {

    private val playerManager = mockk<PlayerManager>(relaxed = true)
    private val refreshUseCase = mockk<RefreshAllPodcastsSyncUseCase>(relaxed = true)
    private val reorderUseCase = mockk<ReorderSubscriptionInQueueUseCase>(relaxed = true)
    private val repository = mockk<PodcastRepository>(relaxed = true)
    private val logManager = mockk<LogManager>(relaxed = true)

    private val appFunctions = PodcastAppFunctions(
        playerManager,
        refreshUseCase,
        reorderUseCase,
        repository,
        logManager
    )

    private val mockPodcasts = listOf(
        Podcast(
            feedUrl = "https://example.com/rss",
            title = "The Example Podcast",
            description = "Description",
            imageUrl = "http://example.com/img",
            website = "http://example.com"
        ),
        Podcast(
            feedUrl = "https://hebrew.com/rss",
            title = "פודקאסט בעברית",
            description = "Description",
            imageUrl = "http://hebrew.com/img",
            website = "http://hebrew.com"
        )
    )

    @Before
    fun setup() {
        every { repository.allPodcasts } returns flowOf(mockPodcasts)
    }

    @Test
    fun `resumeQueue calls playerManager play`() = runTest {
        val result = appFunctions.resumeQueue()
        verify { playerManager.play() }
        assertEquals("Resuming playback", result)
    }

    @Test
    fun `stopPlayback calls playerManager pause`() = runTest {
        val result = appFunctions.stopPlayback()
        verify { playerManager.pause() }
        assertEquals("Playback stopped", result)
    }

    @Test
    fun `refreshNewEpisodes returns correct count message`() = runTest {
        coEvery { refreshUseCase() } returns 5
        val result = appFunctions.refreshNewEpisodes()
        assertEquals("Found 5 new episodes", result)
    }

    @Test
    fun `moveSubscriptionToBottom resolves exact feed URL`() = runTest {
        val feedUrl = "https://example.com/rss"
        val result = appFunctions.moveSubscriptionToBottom(feedUrl)
        coVerify { reorderUseCase(feedUrl) }
        assertEquals("Moved episodes to the bottom of the queue", result)
    }

    @Test
    fun `moveSubscriptionToBottom resolves exact title`() = runTest {
        val title = "The Example Podcast"
        val result = appFunctions.moveSubscriptionToBottom(title)
        coVerify { reorderUseCase("https://example.com/rss") }
        assertEquals("Moved episodes to the bottom of the queue", result)
    }

    @Test
    fun `moveSubscriptionToBottom resolves partial title in Hebrew`() = runTest {
        val query = "בעברית"
        val result = appFunctions.moveSubscriptionToBottom(query)
        coVerify { reorderUseCase("https://hebrew.com/rss") }
        assertEquals("Moved episodes to the bottom of the queue", result)
    }

    @Test
    fun `moveSubscriptionToBottom returns error message when subscription not found`() = runTest {
        val query = "Nonexistent"
        val result = appFunctions.moveSubscriptionToBottom(query)
        coVerify(exactly = 0) { reorderUseCase(any()) }
        assertEquals("Could not find a podcast subscription matching 'Nonexistent'", result)
    }

    @Test
    fun `addDebugLog calls logManager`() = runTest {
        val msg = "Test log"
        val result = appFunctions.addDebugLog(msg)
        verify { logManager.i("AppFunction", "User note: $msg") }
        assertEquals("Log added", result)
    }

    @Test
    fun `skipForward seeks forward with Constants duration`() = runTest {
        val result = appFunctions.skipForward()
        verify { playerManager.seekForward(Constants.SEEK_FORWARD_MS) }
        assertEquals("Skipped forward 30 seconds", result)
    }

    @Test
    fun `skipBackward seeks backward with Constants duration`() = runTest {
        val result = appFunctions.skipBackward()
        verify { playerManager.seekBackward(Constants.SEEK_BACKWARD_MS) }
        assertEquals("Skipped backward 15 seconds", result)
    }

    @Test
    fun `setPlaybackSpeed sets 1x speed via playerManager`() = runTest {
        val result = appFunctions.setPlaybackSpeed(1)
        coVerify(exactly = 1) { playerManager.setPlaybackSpeedSuspending(Constants.PLAYBACK_SPEED_NORMAL) }
        assertEquals("Playback speed set to 1x", result)
    }

    @Test
    fun `setPlaybackSpeed sets 2x speed via playerManager`() = runTest {
        val result = appFunctions.setPlaybackSpeed(2)
        coVerify(exactly = 1) { playerManager.setPlaybackSpeedSuspending(Constants.PLAYBACK_SPEED_FAST) }
        assertEquals("Playback speed set to 2x", result)
    }

    @Test
    fun `setPlaybackSpeed rejects unsupported speeds`() = runTest {
        listOf(0, -1, 3).forEach { invalidSpeed ->
            val result = appFunctions.setPlaybackSpeed(invalidSpeed)
            assertEquals("Playback speed can only be set to 1x or 2x", result)
        }
        coVerify(exactly = 0) { playerManager.setPlaybackSpeedSuspending(any()) }
    }
}
