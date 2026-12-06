package com.yuval.podcasts.work

import android.app.Notification
import android.content.pm.ServiceInfo
import androidx.work.Data
import androidx.work.ForegroundInfo
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.utils.LogManager
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class WorkerProgressReporterTest {

    private lateinit var logManager: LogManager
    private val dummyForegroundInfo = ForegroundInfo(
        Constants.NOTIFICATION_ID_SYNC,
        mockk<Notification>(relaxed = true),
        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    )

    @Before
    fun setup() {
        logManager = mockk(relaxed = true)
        WorkerProgressReporter.resetNotificationRateLimit()
    }

    @Test
    fun tryAcquireNotificationSlot_enforcesGlobalMinInterval() {
        val interval = Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS

        assertTrue(WorkerProgressReporter.tryAcquireNotificationSlot(1_000L, interval))
        assertFalse(WorkerProgressReporter.tryAcquireNotificationSlot(1_000L + interval - 1, interval))
        assertTrue(WorkerProgressReporter.tryAcquireNotificationSlot(1_000L + interval, interval))
    }

    @Test
    fun setInitialForeground_stampsGlobalLimiterForOtherWorkers() = runTest {
        var nowMs = 1_000L
        var syncForegroundCalls = 0
        var downloadForegroundCalls = 0

        val syncReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = { syncForegroundCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val downloadReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { downloadForegroundCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        syncReporter.setInitialForeground { dummyForegroundInfo }
        assertEquals(1, syncForegroundCalls)

        // Immediately after initial foreground, another worker's progress update is throttled
        nowMs += Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS - 1
        assertFalse(downloadReporter.setForegroundIfAllowed { dummyForegroundInfo })
        assertEquals(0, downloadForegroundCalls)

        // Once the global minimum interval elapses, the other worker can post
        nowMs += 1
        assertTrue(downloadReporter.setForegroundIfAllowed { dummyForegroundInfo })
        assertEquals(1, downloadForegroundCalls)
    }

    @Test
    fun reportCountProgress_sharesGlobalThrottleAcrossWorkersWhileAlwaysReportingWorkProgress() = runTest {
        var nowMs = 5_000L
        var syncForegroundCalls = 0
        var downloadForegroundCalls = 0
        val syncProgressData = mutableListOf<Data>()

        val syncReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = { syncForegroundCalls++ },
            setProgressFn = { syncProgressData.add(it) },
            clockMs = { nowMs }
        )
        val downloadReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { downloadForegroundCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        // Download posts a notification at t=5000
        assertTrue(downloadReporter.setForegroundIfAllowed { dummyForegroundInfo })
        assertEquals(1, downloadForegroundCalls)

        // Sync reports count progress 100ms later (including current == total):
        // WorkManager Data progress is emitted, but foreground notification is throttled.
        nowMs += 100L
        syncReporter.reportCountProgress(
            current = 5,
            total = 5,
            throttleMs = 1_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )
        assertEquals(1, syncProgressData.size)
        assertEquals(0, syncForegroundCalls)

        // After global interval elapses (and per-worker throttle allows), sync can post
        nowMs += Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS
        syncReporter.reportCountProgress(
            current = 5,
            total = 5,
            throttleMs = 1_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )
        assertEquals(2, syncProgressData.size)
        assertEquals(1, syncForegroundCalls)
    }

    @Test
    fun setForegroundFailure_disablesSubsequentForegroundUpdates() = runTest {
        var nowMs = 1_000L
        var calls = 0
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {
                calls++
                throw IllegalStateException("Foreground service not allowed")
            },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        reporter.setInitialForeground { dummyForegroundInfo }
        assertEquals(1, calls)

        nowMs += 5_000L
        assertFalse(reporter.setForegroundIfAllowed { dummyForegroundInfo })
        assertEquals(1, calls)
    }

    @Test
    fun setForegroundCancellation_isRethrown() = runTest {
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { throw CancellationException("cancelled") },
            setProgressFn = {},
            clockMs = { 1_000L }
        )

        try {
            reporter.setInitialForeground { dummyForegroundInfo }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun setInitialForegroundFailure_doesNotConsumeGlobalSlotForOtherWorkers() = runTest {
        val nowMs = -5_000L // negative monotonic clock value
        var secondWorkerCalls = 0

        val failingReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = { throw IllegalStateException("blocked") },
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val healthyReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { secondWorkerCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        failingReporter.setInitialForeground { dummyForegroundInfo }

        assertTrue(healthyReporter.setForegroundIfAllowed { dummyForegroundInfo })
        assertEquals(1, secondWorkerCalls)
    }

    @Test
    fun setForegroundIfAllowed_returnsFalseWhenSetForegroundThrows() = runTest {
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { throw IllegalStateException("Foreground disallowed") },
            setProgressFn = {},
            clockMs = { -10_000L }
        )

        assertFalse(reporter.setForegroundIfAllowed { dummyForegroundInfo })
    }
}
