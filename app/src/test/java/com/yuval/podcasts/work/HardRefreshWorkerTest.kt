package com.yuval.podcasts.work

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.ProgressUpdater
import androidx.work.testing.TestListenableWorkerBuilder
import com.google.common.util.concurrent.Futures
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.data.repository.RefreshResult
import com.yuval.podcasts.utils.LogManager
import io.mockk.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class HardRefreshWorkerTest {
    private lateinit var context: Context
    private lateinit var repository: PodcastRepository
    private lateinit var logManager: LogManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        repository = mockk(relaxed = true)
        logManager = mockk(relaxed = true)
    }

    @Test
    fun `doWork calls refreshPodcasts with forceRefresh true for all podcasts`() = runBlocking {
        val podcasts = listOf(
            Podcast("url1", "T1", "D1", "I1", "W1"),
            Podcast("url2", "T2", "D2", "I2", "W2")
        )
        every { repository.allPodcasts } returns flowOf(podcasts)
        
        val worker = TestListenableWorkerBuilder<HardRefreshWorker>(context)
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: androidx.work.WorkerParameters
                ): ListenableWorker? {
                    return HardRefreshWorker(appContext, workerParameters, repository, logManager)
                }
            })
            .build()

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { repository.refreshPodcasts(listOf("url1", "url2"), forceRefresh = true, any()) }
        coVerify(exactly = 1) { repository.requeueMissingDownloads() }
    }

    @Test
    fun `doWork does not request foreground service or log foreground warning`() = runBlocking {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)
        shadowNotificationManager.allNotifications.clear()

        val podcasts = listOf(
            Podcast("url1", "T1", "D1", "I1", "W1"),
            Podcast("url2", "T2", "D2", "I2", "W2")
        )
        every { repository.allPodcasts } returns flowOf(podcasts)
        coEvery { repository.refreshPodcasts(listOf("url1", "url2"), forceRefresh = true, any()) } coAnswers {
            val onProgress = arg<suspend (Int, Int) -> Unit>(2)
            onProgress(1, 2)
            onProgress(2, 2)
            RefreshResult(newEpisodes = 0, attemptedFeeds = 2, unchangedFeeds = 2)
        }

        val reportedProgress = mutableListOf<Pair<Int, Int>>()
        val progressUpdater = ProgressUpdater { _, _, data: Data ->
            reportedProgress.add(
                data.getInt(Constants.WORK_KEY_PROGRESS, -1) to data.getInt(Constants.WORK_KEY_TOTAL, -1)
            )
            Futures.immediateFuture(null)
        }

        var foregroundCalled = false
        val worker = TestListenableWorkerBuilder<HardRefreshWorker>(context)
            .setProgressUpdater(progressUpdater)
            .setForegroundUpdater { _, _, _ ->
                foregroundCalled = true
                Futures.immediateFailedFuture(IllegalStateException("startForegroundService() not allowed"))
            }
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: androidx.work.WorkerParameters
                ): ListenableWorker {
                    return HardRefreshWorker(appContext, workerParameters, repository, logManager)
                }
            })
            .build()

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertFalse("HardRefreshWorker must not request foreground service promotion", foregroundCalled)
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), reportedProgress)
        assertEquals(0, shadowNotificationManager.allNotifications.size)
        verify(exactly = 0) { logManager.w("HardRefreshWorker", any(), any()) }
    }

    @Test
    fun `createPeriodicWorkRequest configures daily unmetered charging schedule with initial delay`() {
        val request = HardRefreshWorker.createPeriodicWorkRequest()
        val oneDayMs = TimeUnit.DAYS.toMillis(1)

        assertEquals(oneDayMs, request.workSpec.intervalDuration)
        assertEquals(oneDayMs, request.workSpec.initialDelay)
        assertEquals(NetworkType.UNMETERED, request.workSpec.constraints.requiredNetworkType)
        assertTrue(request.workSpec.constraints.requiresCharging())
    }

    @Test
    fun `doWork skips refresh when no remote subscriptions exist`() = runBlocking {
        listOf(
            emptyList(),
            listOf(Podcast(Constants.LOCAL_PODCAST_FEED_URL, "Local", "Desc", "", ""))
        ).forEach { podcasts ->
            every { repository.allPodcasts } returns flowOf(podcasts)
            val worker = TestListenableWorkerBuilder<HardRefreshWorker>(context)
                .setWorkerFactory(object : androidx.work.WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: androidx.work.WorkerParameters
                    ): ListenableWorker {
                        return HardRefreshWorker(appContext, workerParameters, repository, logManager)
                    }
                })
                .build()

            val result = worker.doWork()
            assertEquals(ListenableWorker.Result.success(), result)
        }

        coVerify(exactly = 0) { repository.refreshPodcasts(any(), any(), any()) }
        coVerify(exactly = 0) { repository.requeueMissingDownloads() }
    }
}
