package com.yuval.podcasts.ui.viewmodel

import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.work.ExistingWorkPolicy
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.domain.usecase.*
import com.yuval.podcasts.utils.MainDispatcherRule
import io.mockk.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class FeedsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var repository: PodcastRepository
    private lateinit var enqueueEpisodeUseCase: EnqueueEpisodeUseCase
    private lateinit var workManager: WorkManager
    private lateinit var workInfosFlow: MutableStateFlow<List<WorkInfo>>
    private lateinit var viewModel: FeedsViewModel

    @Before
    fun setup() {
        repository = mockk(relaxed = true)
        enqueueEpisodeUseCase = mockk(relaxed = true)
        workManager = mockk(relaxed = true)
        
        every { repository.allPodcasts } returns flowOf(emptyList())
        every { repository.unplayedEpisodes } returns flowOf(emptyList())
        
        workInfosFlow = MutableStateFlow(emptyList())
        every { workManager.getWorkInfosForUniqueWorkFlow(any()) } returns workInfosFlow

        viewModel = FeedsViewModel(
            repository,
            enqueueEpisodeUseCase,
            workManager
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun refreshAll_success_updatesIsRefreshing() = runTest {
        val job = backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        
        viewModel.refreshAll()
        
        coVerify(exactly = 1) { 
            workManager.enqueueUniqueWork(Constants.WORK_NAME_SYNC_ALL, ExistingWorkPolicy.KEEP, any<androidx.work.OneTimeWorkRequest>()) 
        }
        
        // Simulate WorkManager starting
        val runningWorkInfo = mockk<WorkInfo>()
        every { runningWorkInfo.state } returns WorkInfo.State.RUNNING
        every { runningWorkInfo.progress } returns androidx.work.Data.EMPTY
        workInfosFlow.value = listOf(runningWorkInfo)
        
        advanceUntilIdle()
        
        var state = viewModel.uiState.value as FeedsUiState.Success
        assertTrue("isRefreshing should be true while work is running", state.isRefreshing)
        assertNull("refreshProgress should be null if not reported", state.refreshProgress)

        // Simulate Progress (new WorkInfo instance so distinctUntilChanged sees the update)
        val runningWithProgress = mockk<WorkInfo>()
        every { runningWithProgress.state } returns WorkInfo.State.RUNNING
        every { runningWithProgress.progress } returns androidx.work.workDataOf(Constants.WORK_KEY_PROGRESS to 5, Constants.WORK_KEY_TOTAL to 10)
        workInfosFlow.value = listOf(runningWithProgress)
        
        advanceUntilIdle()
        state = viewModel.uiState.value as FeedsUiState.Success
        assertEquals(5 to 10, state.refreshProgress)

        // Simulate WorkManager finishing
        val successWorkInfo = mockk<WorkInfo>()
        every { successWorkInfo.state } returns WorkInfo.State.SUCCEEDED
        workInfosFlow.value = listOf(successWorkInfo)

        advanceUntilIdle()

        state = viewModel.uiState.value as FeedsUiState.Success
        assertFalse("isRefreshing should be false after work completes", state.isRefreshing)
        
        job.cancel()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun refreshState_doesNotReEmitWhenPodcastsOrUnplayedEpisodesChange() = runTest {
        val podcastsFlow = MutableStateFlow<List<com.yuval.podcasts.data.db.entity.Podcast>>(emptyList())
        val unplayedFlow = MutableStateFlow<List<com.yuval.podcasts.data.db.entity.EpisodeWithPodcast>>(emptyList())
        every { repository.allPodcasts } returns podcastsFlow
        every { repository.unplayedEpisodes } returns unplayedFlow

        val localViewModel = FeedsViewModel(repository, enqueueEpisodeUseCase, workManager)
        val refreshEmissions = mutableListOf<RefreshUiState>()
        val job = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            localViewModel.refreshState.collect { refreshEmissions.add(it) }
        }
        advanceUntilIdle()

        assertEquals(listOf(RefreshUiState(isRefreshing = false, refreshProgress = null)), refreshEmissions)

        val podcast = com.yuval.podcasts.data.db.entity.Podcast("feed1", "Title", "Desc", "Img", "Web")
        val episode = Episode("ep1", "feed1", "Ep1", "Desc", "http://example.com/a.mp3", null, null, 1000L, 0L, 0, null, false, 0L)
        podcastsFlow.value = listOf(podcast)
        unplayedFlow.value = listOf(com.yuval.podcasts.data.db.entity.EpisodeWithPodcast(episode, podcast))
        advanceUntilIdle()

        assertEquals("refreshState must not re-emit on podcast/episode updates: $refreshEmissions", 1, refreshEmissions.size)

        val runningWorkInfo = mockk<WorkInfo>()
        every { runningWorkInfo.state } returns WorkInfo.State.RUNNING
        every { runningWorkInfo.progress } returns androidx.work.workDataOf(Constants.WORK_KEY_PROGRESS to 1, Constants.WORK_KEY_TOTAL to 4)
        workInfosFlow.value = listOf(runningWorkInfo)
        advanceUntilIdle()

        assertEquals(
            "Expected refreshState update; current=${localViewModel.refreshState.value}, emissions=$refreshEmissions",
            2,
            refreshEmissions.size
        )
        assertEquals(RefreshUiState(isRefreshing = true, refreshProgress = 1 to 4), refreshEmissions.last())

        job.cancel()
    }

    @Test
    fun downloadProgressMap_exposesProgressFromRepository() = runTest {
        val progressMap = mapOf("ep1" to 75)
        every { repository.downloadProgressMap } returns MutableStateFlow(progressMap)

        val localViewModel = FeedsViewModel(
            repository,
            enqueueEpisodeUseCase,
            workManager
        )

        assertEquals(progressMap, localViewModel.downloadProgressMap.value)
    }

    @Test
    fun addToQueue_invokesEnqueueEpisodeUseCase() = runTest {
        val episode = Episode("ep1", "feed1", "Title", "Desc", "http://example.com/a.mp3", null, null, 1000L, 0L, 0, null, false, 0L)

        viewModel.addToQueue(episode)
        advanceUntilIdle()

        coVerify(exactly = 1) { enqueueEpisodeUseCase(episode) }
    }
}
