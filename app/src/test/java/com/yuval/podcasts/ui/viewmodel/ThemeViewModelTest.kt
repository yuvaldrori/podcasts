package com.yuval.podcasts.ui.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Dimension
import coil.size.Size
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.media.PlayerManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ThemeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var playerManager: PlayerManager
    private lateinit var repository: PodcastRepository
    private lateinit var imageLoader: ImageLoader
    private val currentMediaIdFlow = MutableStateFlow<String?>(null)

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        playerManager = mockk(relaxed = true)
        repository = mockk(relaxed = true)
        imageLoader = mockk(relaxed = true)

        every { playerManager.currentMediaId } returns currentMediaIdFlow
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun dynamicTheme_isSeededFromPodcastImageUrlNotEpisodeImageUrl() = runTest(testDispatcher) {
        val episode = Episode(
            id = "ep1",
            podcastFeedUrl = "https://feed.url",
            title = "Episode 1",
            description = "Desc",
            audioUrl = "https://audio.url",
            imageUrl = "https://episode-art.url/img.png",
            pubDate = 1000L,
            duration = 1800L,
            downloadStatus = 0,
            localFilePath = null
        )
        val podcast = Podcast(
            feedUrl = "https://feed.url",
            title = "Podcast Title",
            description = "Desc",
            imageUrl = "https://podcast-sub-art.url/sub.png",
            website = "https://podcast.url"
        )
        val episodeWithPodcast = EpisodeWithPodcast(episode, podcast)

        every { repository.getEpisodeWithPodcastFlow("ep1") } returns flowOf(episodeWithPodcast)

        val requestSlot = slot<ImageRequest>()
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.BLUE)
        }
        val resultDrawable = BitmapDrawable(context.resources, bitmap)
        val fakeSuccessResult = mockk<SuccessResult> {
            every { drawable } returns resultDrawable
        }

        coEvery { imageLoader.execute(capture(requestSlot)) } returns fakeSuccessResult

        val viewModel = ThemeViewModel(context, playerManager, repository, imageLoader, testDispatcher)

        currentMediaIdFlow.value = "ep1"
        advanceTimeBy(350L) // debounce
        advanceUntilIdle()

        // Verify that the image requested for the theme palette is the PODCAST's subscription art,
        // NOT the episode's artwork.
        assertEquals("https://podcast-sub-art.url/sub.png", requestSlot.captured.data)
        assertNotNull(viewModel.dynamicColorScheme.value)
    }

    @Test
    fun dynamicTheme_generatesSchemeForMutedArtworkWithoutVibrantSwatch() = runTest(testDispatcher) {
        val episode = Episode(
            id = "ep2",
            podcastFeedUrl = "https://feed-muted.url",
            title = "Muted Episode",
            description = "Desc",
            audioUrl = "https://audio.url",
            imageUrl = null,
            pubDate = 1000L,
            duration = 1800L,
            downloadStatus = 0,
            localFilePath = null
        )
        val podcast = Podcast(
            feedUrl = "https://feed-muted.url",
            title = "Muted Podcast",
            description = "Desc",
            imageUrl = "https://muted-art.url/cover.png",
            website = "https://podcast.url"
        )
        every { repository.getEpisodeWithPodcastFlow("ep2") } returns flowOf(EpisodeWithPodcast(episode, podcast))

        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.rgb(110, 112, 115))
        }
        val resultDrawable = BitmapDrawable(context.resources, bitmap)
        val fakeSuccessResult = mockk<SuccessResult> {
            every { drawable } returns resultDrawable
        }
        coEvery { imageLoader.execute(any()) } returns fakeSuccessResult

        val viewModel = ThemeViewModel(context, playerManager, repository, imageLoader, testDispatcher)
        currentMediaIdFlow.value = "ep2"
        advanceTimeBy(350L)
        advanceUntilIdle()

        assertNotNull(
            "5-bit RGB histogram + Score should derive a valid ColorScheme even for muted artwork",
            viewModel.dynamicColorScheme.value
        )
    }

    @Test
    fun dynamicTheme_ignoresEpisodePositionUpdatesAndRequestsDownsampledSize() = runTest(testDispatcher) {
        val podcast = Podcast(
            feedUrl = "https://feed.url",
            title = "Podcast",
            description = "Desc",
            imageUrl = "https://art.url/cover.png",
            website = "https://podcast.url"
        )
        val epInitial = Episode("ep1", "https://feed.url", "Ep 1", "Desc", "url", null, null, 1000L, 1800L, 0, null, false, 0L, null)
        val epUpdatedPosition = epInitial.copy(lastPlayedPosition = 45_000L)
        val episodeFlow = MutableStateFlow<EpisodeWithPodcast?>(EpisodeWithPodcast(epInitial, podcast))

        every { repository.getEpisodeWithPodcastFlow("ep1") } returns episodeFlow

        val requestSlot = slot<ImageRequest>()
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.GREEN)
        }
        val fakeSuccessResult = mockk<SuccessResult> {
            every { drawable } returns BitmapDrawable(context.resources, bitmap)
        }
        coEvery { imageLoader.execute(capture(requestSlot)) } returns fakeSuccessResult

        val viewModel = ThemeViewModel(context, playerManager, repository, imageLoader, testDispatcher)
        currentMediaIdFlow.value = "ep1"
        advanceTimeBy(350L)
        advanceUntilIdle()

        // Re-emit same episode with updated playback position (same podcast imageUrl)
        episodeFlow.value = EpisodeWithPodcast(epUpdatedPosition, podcast)
        advanceTimeBy(350L)
        advanceUntilIdle()

        // Must only fetch artwork once, and must request 24x24 downsampled decoding
        coVerify(exactly = 1) { imageLoader.execute(any()) }
        assertEquals(Size(Dimension(24), Dimension(24)), requestSlot.captured.defined.sizeResolver?.size())
        assertNotNull(viewModel.dynamicColorScheme.value)
    }

    @Test
    fun dynamicTheme_reusesCachedColorSchemeWhenSwitchingBackToPodcast() = runTest(testDispatcher) {
        val podcastA = Podcast("feedA", "A", "Desc", "https://art.url/a.png", "web")
        val podcastB = Podcast("feedB", "B", "Desc", "https://art.url/b.png", "web")
        val epA = Episode("epA", "feedA", "Ep A", "Desc", "url", null, null, 1000L, 1800L, 0, null, false, 0L, null)
        val epB = Episode("epB", "feedB", "Ep B", "Desc", "url", null, null, 1000L, 1800L, 0, null, false, 0L, null)

        every { repository.getEpisodeWithPodcastFlow("epA") } returns flowOf(EpisodeWithPodcast(epA, podcastA))
        every { repository.getEpisodeWithPodcastFlow("epB") } returns flowOf(EpisodeWithPodcast(epB, podcastB))

        val bitmapA = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        val bitmapB = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLUE) }
        coEvery { imageLoader.execute(match { it.data == "https://art.url/a.png" }) } returns mockk<SuccessResult> {
            every { drawable } returns BitmapDrawable(context.resources, bitmapA)
        }
        coEvery { imageLoader.execute(match { it.data == "https://art.url/b.png" }) } returns mockk<SuccessResult> {
            every { drawable } returns BitmapDrawable(context.resources, bitmapB)
        }

        val viewModel = ThemeViewModel(context, playerManager, repository, imageLoader, testDispatcher)
        currentMediaIdFlow.value = "epA"
        advanceTimeBy(350L)
        advanceUntilIdle()
        val schemeA = viewModel.dynamicColorScheme.value
        assertNotNull(schemeA)

        currentMediaIdFlow.value = "epB"
        advanceTimeBy(350L)
        advanceUntilIdle()

        currentMediaIdFlow.value = "epA"
        advanceTimeBy(350L)
        advanceUntilIdle()

        assertEquals(schemeA, viewModel.dynamicColorScheme.value)
        coVerify(exactly = 1) { imageLoader.execute(match { it.data == "https://art.url/a.png" }) }
    }

    @Test
    fun updateThemeMode_immediatelyClearsStaleOppositeModeSchemeAndRegeneratesWithoutDebounce() = runTest(testDispatcher) {
        val podcast = Podcast("feedA", "A", "Desc", "https://art.url/a.png", "web")
        val ep = Episode("epA", "feedA", "Ep A", "Desc", "url", null, null, 1000L, 1800L, 0, null, false, 0L, null)
        every { repository.getEpisodeWithPodcastFlow("epA") } returns flowOf(EpisodeWithPodcast(ep, podcast))

        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        coEvery { imageLoader.execute(any()) } returns mockk<SuccessResult> {
            every { drawable } returns BitmapDrawable(context.resources, bitmap)
        }

        val viewModel = ThemeViewModel(context, playerManager, repository, imageLoader, testDispatcher)
        currentMediaIdFlow.value = "epA"
        advanceTimeBy(350L)
        advanceUntilIdle()
        val lightScheme = viewModel.dynamicColorScheme.value
        assertNotNull(lightScheme)

        // Switching to dark mode must immediately drop the stale light ColorScheme so the UI
        // never flashes light surfaces on a dark window.
        viewModel.updateThemeMode(true)
        assertNull(viewModel.dynamicColorScheme.value)

        // Regenerating for dark mode should happen immediately without waiting for the debounce.
        advanceUntilIdle()
        val darkScheme = viewModel.dynamicColorScheme.value
        assertNotNull(darkScheme)
        assertNotEquals(lightScheme, darkScheme)

        // Switching back to light mode should immediately restore the cached light scheme.
        viewModel.updateThemeMode(false)
        assertEquals(lightScheme, viewModel.dynamicColorScheme.value)
    }

    @Test
    fun dynamicTheme_scalesOversizedBitmapAndClearsSchemeOnTransparentOrFailedArtwork() = runTest(testDispatcher) {
        val podcastA = Podcast("feedA", "A", "Desc", "https://art.url/large.png", "web")
        val podcastB = Podcast("feedB", "B", "Desc", "https://art.url/transparent.png", "web")
        val epA = Episode("epA", "feedA", "Ep A", "Desc", "url", null, null, 1000L, 1800L, 0, null, false, 0L, null)
        val epB = Episode("epB", "feedB", "Ep B", "Desc", "url", null, null, 1000L, 1800L, 0, null, false, 0L, null)

        every { repository.getEpisodeWithPodcastFlow("epA") } returns flowOf(EpisodeWithPodcast(epA, podcastA))
        every { repository.getEpisodeWithPodcastFlow("epB") } returns flowOf(EpisodeWithPodcast(epB, podcastB))

        val oversizedBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.MAGENTA)
        }
        val transparentBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.TRANSPARENT)
        }
        coEvery { imageLoader.execute(match { it.data == "https://art.url/large.png" }) } returns mockk<SuccessResult> {
            every { drawable } returns BitmapDrawable(context.resources, oversizedBitmap)
        }
        coEvery { imageLoader.execute(match { it.data == "https://art.url/transparent.png" }) } returns mockk<SuccessResult> {
            every { drawable } returns BitmapDrawable(context.resources, transparentBitmap)
        }

        val viewModel = ThemeViewModel(context, playerManager, repository, imageLoader, testDispatcher)
        currentMediaIdFlow.value = "epA"
        advanceTimeBy(350L)
        advanceUntilIdle()
        assertNotNull(viewModel.dynamicColorScheme.value)

        // Switching to artwork with no opaque pixels must clear the prior podcast's colors
        // so the UI falls back to the system dynamic theme instead of staying stale.
        currentMediaIdFlow.value = "epB"
        advanceTimeBy(350L)
        advanceUntilIdle()
        assertNull(viewModel.dynamicColorScheme.value)
    }
}
