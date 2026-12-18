package com.yuval.podcasts.work

import android.app.Notification
import android.content.pm.ServiceInfo
import androidx.work.Data
import androidx.work.ForegroundInfo
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.utils.LogManager
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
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

    @After
    fun teardown() {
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
    fun setInitialForeground_callsSetForegroundOnceAndDoesNotNotify() = runTest {
        var nowMs = 1_000L
        var syncForegroundCalls = 0
        var syncNotifyCalls = 0
        var downloadNotifyCalls = 0

        val syncReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = { syncForegroundCalls++ },
            notifyProgressFn = { syncNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val downloadReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { fail("Unexpected setForeground call on progress update") },
            notifyProgressFn = { downloadNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        syncReporter.setInitialForeground { dummyForegroundInfo }
        assertEquals(1, syncForegroundCalls)
        assertEquals(0, syncNotifyCalls)

        // Immediately after initial foreground, another worker's progress update is throttled
        nowMs += Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS - 1
        assertFalse(downloadReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(0, downloadNotifyCalls)

        // Once the global minimum interval elapses, the other worker posts via notifyProgressFn
        nowMs += 1
        assertTrue(downloadReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, downloadNotifyCalls)
        assertEquals(1, syncForegroundCalls)
    }

    @Test
    fun reportCountProgress_sharesGlobalThrottleViaNotifyWhileAlwaysReportingWorkProgress() = runTest {
        var nowMs = 5_000L
        var syncForegroundCalls = 0
        var syncNotifyCalls = 0
        var downloadNotifyCalls = 0
        val syncProgressData = mutableListOf<Data>()

        val syncReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = { syncForegroundCalls++ },
            notifyProgressFn = { syncNotifyCalls++ },
            setProgressFn = { syncProgressData.add(it) },
            clockMs = { nowMs }
        )
        val downloadReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { downloadNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        // Download posts a notification at t=5000
        assertTrue(downloadReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, downloadNotifyCalls)

        // Sync reports count progress 100ms later (including current == total):
        // WorkManager Data progress is emitted, but notification is throttled.
        nowMs += 100L
        syncReporter.reportCountProgress(
            current = 5,
            total = 5,
            throttleMs = 1_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )
        assertEquals(1, syncProgressData.size)
        assertEquals(0, syncNotifyCalls)
        assertEquals(0, syncForegroundCalls)

        // After global interval elapses (and per-worker throttle allows), sync notifies without setForeground
        nowMs += Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS
        syncReporter.reportCountProgress(
            current = 5,
            total = 5,
            throttleMs = 1_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )
        assertEquals(2, syncProgressData.size)
        assertEquals(1, syncNotifyCalls)
        assertEquals(0, syncForegroundCalls)
    }

    @Test
    fun setForegroundFailure_disablesSubsequentNotificationUpdates() = runTest {
        var nowMs = 1_000L
        var foregroundCalls = 0
        var notifyCalls = 0
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {
                foregroundCalls++
                throw IllegalStateException("Foreground service not allowed")
            },
            notifyProgressFn = { notifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        reporter.setInitialForeground { dummyForegroundInfo }
        assertEquals(1, foregroundCalls)

        nowMs += 5_000L
        assertFalse(reporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(0, notifyCalls)
    }

    @Test
    fun setForegroundCancellation_isRethrown() = runTest {
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { throw CancellationException("cancelled") },
            notifyProgressFn = {},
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
        var secondWorkerNotifyCalls = 0

        val failingReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = { throw IllegalStateException("blocked") },
            notifyProgressFn = {},
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val healthyReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { secondWorkerNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        failingReporter.setInitialForeground { dummyForegroundInfo }

        assertTrue(healthyReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, secondWorkerNotifyCalls)
    }

    @Test
    fun updateNotificationIfAllowed_returnsFalseAndDisablesFutureUpdatesWhenNotifyThrows() = runTest {
        var nowMs = -10_000L
        var notifyCalls = 0
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = {
                notifyCalls++
                throw IllegalStateException("Notifications disallowed")
            },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        assertFalse(reporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, notifyCalls)

        nowMs += 5_000L
        assertFalse(reporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, notifyCalls)
    }

    @Test
    fun notifyCancellation_isRethrownAndRollsBackGlobalSlot() = runTest {
        val nowMs = 1_000L
        var healthyNotifyCalls = 0
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { throw CancellationException("cancelled") },
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val healthyReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { healthyNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        try {
            reporter.updateNotificationIfAllowed { dummyForegroundInfo }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }

        assertTrue(healthyReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, healthyNotifyCalls)
    }

    @Test
    fun updateNotificationIfAllowed_whenNotifyFails_doesNotConsumeGlobalSlotForOtherWorkers() = runTest {
        val nowMs = 2_000L
        var secondWorkerNotifyCalls = 0

        val failingReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { throw IllegalStateException("blocked") },
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val healthyReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { secondWorkerNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        assertFalse(failingReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertTrue(healthyReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, secondWorkerNotifyCalls)
    }

    @Test
    fun updateNotificationIfAllowed_andReportCountProgress_doNotNotifyOrSetProgressWhenCoroutineCancelled() = runTest {
        var notifyCalls = 0
        var setProgressCalls = 0
        val reporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { notifyCalls++ },
            setProgressFn = { setProgressCalls++ },
            clockMs = { 5_000L }
        )

        val cancelledJob = launch {
            cancel("cancelled before notify")
            try {
                reporter.updateNotificationIfAllowed { dummyForegroundInfo }
                fail("Expected CancellationException from updateNotificationIfAllowed")
            } catch (_: CancellationException) {
                // expected
            }
            try {
                reporter.reportCountProgress(
                    current = 1,
                    total = 2,
                    throttleMs = 1_000L,
                    createForegroundInfo = { _, _ -> dummyForegroundInfo }
                )
                fail("Expected CancellationException from reportCountProgress")
            } catch (_: CancellationException) {
                // expected
            }
        }
        cancelledJob.join()
        assertEquals(0, notifyCalls)
        assertEquals(0, setProgressCalls)
    }

    @Test
    fun reportCountProgress_enforcesPerWorkerThrottleAboveGlobalInterval() = runTest {
        var nowMs = 1_000L
        var notifyCalls = 0
        val progressData = mutableListOf<Data>()
        val reporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { notifyCalls++ },
            setProgressFn = { progressData.add(it) },
            clockMs = { nowMs }
        )

        reporter.setInitialForeground { dummyForegroundInfo }
        assertEquals(0, notifyCalls)

        // Past global interval (1000ms) but below per-worker throttleMs (3000ms): emits Data only
        nowMs = 2_500L
        reporter.reportCountProgress(
            current = 1,
            total = 3,
            throttleMs = 3_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )
        assertEquals(1, progressData.size)
        assertEquals(0, notifyCalls)

        // Past per-worker throttleMs (1000 + 3000 = 4000): notifies
        nowMs = 4_000L
        reporter.reportCountProgress(
            current = 2,
            total = 3,
            throttleMs = 3_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )
        assertEquals(2, progressData.size)
        assertEquals(1, notifyCalls)
    }

    @Test
    fun reportCountProgress_whenNotifyFails_rollsBackGlobalSlotForOtherWorkers() = runTest {
        val nowMs = 2_000L
        var secondWorkerNotifyCalls = 0

        val failingReporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { throw IllegalStateException("blocked") },
            setProgressFn = {},
            clockMs = { nowMs }
        )
        val healthyReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { secondWorkerNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        failingReporter.reportCountProgress(
            current = 1,
            total = 2,
            throttleMs = 1_000L,
            createForegroundInfo = { _, _ -> dummyForegroundInfo }
        )

        assertTrue(healthyReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, secondWorkerNotifyCalls)
    }

    @Test
    fun reportCountProgress_whenCancelledDuringSetProgress_doesNotNotifyOrConsumeGlobalSlot() = runTest {
        val nowMs = 3_000L
        var notifyCalls = 0
        var healthyNotifyCalls = 0
        var cancelledExceptionCaught = false

        val reporter = WorkerProgressReporter(
            workerTag = "SyncWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { notifyCalls++ },
            setProgressFn = {
                currentCoroutineContext().job.cancel()
            },
            clockMs = { nowMs }
        )
        val healthyReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = {},
            notifyProgressFn = { healthyNotifyCalls++ },
            setProgressFn = {},
            clockMs = { nowMs }
        )

        val job = launch {
            try {
                reporter.reportCountProgress(
                    current = 1,
                    total = 2,
                    throttleMs = 1_000L,
                    createForegroundInfo = { _, _ -> dummyForegroundInfo }
                )
            } catch (_: CancellationException) {
                cancelledExceptionCaught = true
            }
        }
        job.join()

        assertTrue("Expected CancellationException after cancellation during setProgress", cancelledExceptionCaught)
        assertEquals(0, notifyCalls)
        assertTrue(healthyReporter.updateNotificationIfAllowed { dummyForegroundInfo })
        assertEquals(1, healthyNotifyCalls)
    }
}
