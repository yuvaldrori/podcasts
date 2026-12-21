package com.yuval.podcasts.work

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.google.common.util.concurrent.Futures
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.opml.OpmlManager
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.data.repository.RefreshResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows

@RunWith(RobolectricTestRunner::class)
class OpmlImportWorkerTest {
    private lateinit var context: Context
    private lateinit var repository: PodcastRepository
    private lateinit var opmlManager: OpmlManager
    private lateinit var downloadCoordinator: DownloadCoordinator

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        repository = mockk(relaxed = true)
        opmlManager = mockk()
        downloadCoordinator = DownloadCoordinator()
        WorkerProgressReporter.resetNotificationRateLimit()
    }

    @After
    fun teardown() {
        WorkerProgressReporter.resetNotificationRateLimit()
    }

    private fun buildWorker(
        uriString: String,
        progressUpdater: ProgressUpdater? = null
    ): OpmlImportWorker {
        val builder = TestListenableWorkerBuilder<OpmlImportWorker>(context)
            .setInputData(workDataOf(OpmlImportWorker.KEY_URI to uriString))
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker {
                    val spyContext = spyk(appContext)
                    every { spyContext.getString(any()) } returns "test"
                    every { spyContext.getString(any(), any(), any()) } returns "test"

                    return OpmlImportWorker(
                        spyContext,
                        workerParameters,
                        opmlManager,
                        repository,
                        downloadCoordinator,
                        mockk(relaxed = true),
                        Dispatchers.Unconfined
                    )
                }
            })
        if (progressUpdater != null) {
            builder.setProgressUpdater(progressUpdater)
        }
        return builder.build()
    }

    @Test
    fun `doWork imports all urls from OPML, pauses downloads during refresh, and unpauses before requeueing`() = runBlocking {
        val urls = listOf("url1", "url2")
        val uri = "content://test/podcasts.opml".toUri()
        var pausedDuringRefresh = false
        var pausedAtRequeue: Boolean? = null

        val shadowContentResolver = Shadows.shadowOf(context.contentResolver)
        shadowContentResolver.registerInputStream(uri, "test data".byteInputStream())

        every { opmlManager.parse(any()) } returns urls
        coEvery { repository.refreshPodcasts(urls, forceRefresh = false, any()) } coAnswers {
            pausedDuringRefresh = downloadCoordinator.isPausedForImport
            val onProgress = arg<suspend (Int, Int) -> Unit>(2)
            onProgress(1, 2)
            onProgress(2, 2)
            RefreshResult(newEpisodes = 2, attemptedFeeds = 2)
        }
        coEvery { repository.requeueMissingDownloads() } answers {
            pausedAtRequeue = downloadCoordinator.isPausedForImport
        }

        val reportedProgress = mutableListOf<Pair<Int, Int>>()
        val progressUpdater = ProgressUpdater { _, _, data: Data ->
            reportedProgress.add(
                data.getInt(Constants.WORK_KEY_PROGRESS, -1) to data.getInt(Constants.WORK_KEY_TOTAL, -1)
            )
            Futures.immediateFuture(null)
        }

        val worker = buildWorker(uri.toString(), progressUpdater)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Downloads must be paused while OPML import refreshes feeds", pausedDuringRefresh)
        assertEquals(false, pausedAtRequeue)
        assertFalse("Downloads must be unpaused after OPML import completes", downloadCoordinator.isPausedForImport)
        coVerify(exactly = 1) { repository.refreshPodcasts(urls, forceRefresh = false, any()) }
        coVerify(exactly = 1) { repository.requeueMissingDownloads() }
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), reportedProgress)
    }

    @Test
    fun `doWork unpauses downloads before calling requeueMissingDownloads even if refresh throws`() = runBlocking {
        val urls = listOf("url1")
        val uri = "content://test/podcasts_fail.opml".toUri()
        var pausedAtRequeue: Boolean? = null

        val shadowContentResolver = Shadows.shadowOf(context.contentResolver)
        shadowContentResolver.registerInputStream(uri, "test data".byteInputStream())

        every { opmlManager.parse(any()) } returns urls
        coEvery { repository.refreshPodcasts(urls, forceRefresh = false, any()) } throws RuntimeException("boom")
        coEvery { repository.requeueMissingDownloads() } answers {
            pausedAtRequeue = downloadCoordinator.isPausedForImport
        }

        val worker = buildWorker(uri.toString())

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        assertEquals(false, pausedAtRequeue)
        assertFalse(downloadCoordinator.isPausedForImport)
        coVerify(exactly = 1) { repository.requeueMissingDownloads() }
    }

    @Test
    fun `doWork unpauses downloads before calling requeueMissingDownloads when cancelled during refresh`() = runBlocking {
        val urls = listOf("url1")
        val uri = "content://test/podcasts_cancel.opml".toUri()
        var pausedAtRequeue: Boolean? = null

        val shadowContentResolver = Shadows.shadowOf(context.contentResolver)
        shadowContentResolver.registerInputStream(uri, "test data".byteInputStream())

        every { opmlManager.parse(any()) } returns urls
        coEvery { repository.refreshPodcasts(urls, forceRefresh = false, any()) } throws CancellationException("cancelled")
        coEvery { repository.requeueMissingDownloads() } answers {
            pausedAtRequeue = downloadCoordinator.isPausedForImport
        }

        val worker = buildWorker(uri.toString())

        try {
            worker.doWork()
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        assertEquals(false, pausedAtRequeue)
        assertFalse(downloadCoordinator.isPausedForImport)
        coVerify(exactly = 1) { repository.requeueMissingDownloads() }
    }

    @Test
    fun `doWork calls requeueMissingDownloads when openInputStream returns null`() = runBlocking {
        val uri = "content://test/missing_stream.opml".toUri()
        val worker = buildWorker(uri.toString())

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.failure(), result)
        assertFalse(downloadCoordinator.isPausedForImport)
        coVerify(exactly = 1) { repository.requeueMissingDownloads() }
    }

    @Test
    fun `notifyProgress is suppressed when worker is stopped`() {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)
        shadowNotificationManager.allNotifications.clear()

        val worker = spyk(buildWorker("content://test/notify.opml"))
        val foregroundInfo = ForegroundInfo(
            Constants.NOTIFICATION_ID_IMPORT,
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
