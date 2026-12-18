package com.yuval.podcasts.work

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.utils.LogManager
import io.mockk.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class SyncWorkerTest {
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
    fun `doWork calls refreshPodcasts for all podcasts`() = runBlocking {
        val podcasts = listOf(
            Podcast("url1", "T1", "D1", "I1", "W1"),
            Podcast("url2", "T2", "D2", "I2", "W2")
        )
        every { repository.allPodcasts } returns flowOf(podcasts)
        
        val worker = TestListenableWorkerBuilder<SyncWorker>(context)
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: androidx.work.WorkerParameters
                ): ListenableWorker? {
                    return SyncWorker(appContext, workerParameters, repository, logManager)
                }
            })
            .build()

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { repository.refreshPodcasts(listOf("url1", "url2"), forceRefresh = false, any()) }
        coVerify(exactly = 1) { repository.requeueMissingDownloads() }
    }

    @Test(expected = kotlinx.coroutines.CancellationException::class)
    fun `doWork rethrows CancellationException without swallowing`() = runBlocking {
        val podcasts = listOf(Podcast("url1", "T1", "D1", "I1", "W1"))
        every { repository.allPodcasts } returns flowOf(podcasts)
        coEvery { repository.refreshPodcasts(any(), any(), any()) } throws kotlinx.coroutines.CancellationException("Job cancelled")

        val worker = TestListenableWorkerBuilder<SyncWorker>(context)
            .setWorkerFactory(object : androidx.work.WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: androidx.work.WorkerParameters
                ): ListenableWorker? {
                    return SyncWorker(appContext, workerParameters, repository, logManager)
                }
            })
            .build()

        worker.doWork()
        Unit
    }

    @Test
    fun `notifyProgress is suppressed when worker is stopped`() {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)
        shadowNotificationManager.allNotifications.clear()

        val worker = spyk(
            TestListenableWorkerBuilder<SyncWorker>(context)
                .setWorkerFactory(object : androidx.work.WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: androidx.work.WorkerParameters
                    ): ListenableWorker = SyncWorker(appContext, workerParameters, repository, logManager)
                })
                .build()
        )
        val foregroundInfo = ForegroundInfo(
            Constants.NOTIFICATION_ID_SYNC,
            mockk<Notification>(relaxed = true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        every { worker.isStopped } returns true
        worker.notifyProgress(foregroundInfo)
        assertEquals(0, shadowNotificationManager.allNotifications.size)

        every { worker.isStopped } returns false
        worker.notifyProgress(foregroundInfo)
        assertEquals(1, shadowNotificationManager.allNotifications.size)
    }
}
