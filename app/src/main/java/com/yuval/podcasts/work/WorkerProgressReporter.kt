package com.yuval.podcasts.work

import androidx.annotation.VisibleForTesting
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.workDataOf
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.utils.LogManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Centralizes thread-safe foreground notification throttling and WorkManager progress reporting
 * across all background workers, sharing a process-wide rate limiter so concurrent workers
 * stay safely below Android's per-package notification enqueue limit.
 */
internal class WorkerProgressReporter(
    private val workerTag: String,
    private val logManager: LogManager,
    private val setForegroundFn: suspend (ForegroundInfo) -> Unit,
    private val setProgressFn: suspend (Data) -> Unit,
    private val clockMs: () -> Long = ::monotonicClockMs
) {
    private val mutex = Mutex()
    @Volatile
    private var isForegroundAllowed = true
    private var lastForegroundUpdateMs = UNSET_TIME_MS

    suspend fun setInitialForeground(createInfo: () -> ForegroundInfo) {
        mutex.withLock {
            val now = clockMs()
            if (trySetForegroundLocked(createInfo, "Failed to set initial foreground status")) {
                lastForegroundUpdateMs = now
                recordNotificationPosted(now)
            }
        }
    }

    suspend fun setProgress(data: Data) {
        try {
            setProgressFn(data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logManager.w(workerTag, "Failed to set progress", mapOf("error" to e.message.toString()))
        }
    }

    /**
     * Posts a foreground notification update if foreground execution is permitted and the
     * shared cross-worker notification rate-limit slot is available. Returns true if posted.
     */
    suspend fun setForegroundIfAllowed(createInfo: () -> ForegroundInfo): Boolean {
        if (!isForegroundAllowed) return false
        val prevGlobal = lastGlobalNotificationMs.get()
        if (prevGlobal != UNSET_TIME_MS && clockMs() - prevGlobal < Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS) {
            return false
        }
        return mutex.withLock {
            if (!isForegroundAllowed) return@withLock false
            val now = clockMs()
            if (!tryAcquireNotificationSlot(now)) return@withLock false
            val posted = trySetForegroundLocked(createInfo, "Failed to set foreground status progress")
            if (posted) {
                lastForegroundUpdateMs = now
            }
            posted
        }
    }

    suspend fun reportCountProgress(
        current: Int,
        total: Int,
        throttleMs: Long,
        createForegroundInfo: (Int, Int) -> ForegroundInfo
    ) {
        mutex.withLock {
            setProgress(workDataOf(Constants.WORK_KEY_PROGRESS to current, Constants.WORK_KEY_TOTAL to total))
            val now = clockMs()
            val workerReady = lastForegroundUpdateMs == UNSET_TIME_MS || now - lastForegroundUpdateMs >= throttleMs
            if (isForegroundAllowed &&
                workerReady &&
                tryAcquireNotificationSlot(now)
            ) {
                if (trySetForegroundLocked(
                        { createForegroundInfo(current, total) },
                        "Failed to set foreground status progress"
                    )
                ) {
                    lastForegroundUpdateMs = now
                }
            }
        }
    }

    private suspend fun trySetForegroundLocked(createInfo: () -> ForegroundInfo, errorMessage: String): Boolean {
        return try {
            setForegroundFn(createInfo())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            isForegroundAllowed = false
            logManager.w(workerTag, errorMessage, mapOf("error" to e.message.toString()))
            false
        }
    }

    companion object {
        private const val NANOS_PER_MS = 1_000_000L
        private const val UNSET_TIME_MS = Long.MIN_VALUE
        private val lastGlobalNotificationMs = AtomicLong(UNSET_TIME_MS)

        internal fun monotonicClockMs(): Long = System.nanoTime() / NANOS_PER_MS

        internal fun tryAcquireNotificationSlot(
            nowMs: Long,
            minIntervalMs: Long = Constants.WORKER_NOTIFICATION_GLOBAL_MIN_INTERVAL_MS
        ): Boolean {
            while (true) {
                val prev = lastGlobalNotificationMs.get()
                if (prev != UNSET_TIME_MS && nowMs - prev < minIntervalMs) return false
                if (lastGlobalNotificationMs.compareAndSet(prev, nowMs)) return true
            }
        }

        private fun recordNotificationPosted(nowMs: Long) {
            while (true) {
                val prev = lastGlobalNotificationMs.get()
                if (prev != UNSET_TIME_MS && nowMs <= prev) return
                if (lastGlobalNotificationMs.compareAndSet(prev, nowMs)) return
            }
        }

        @VisibleForTesting
        internal fun resetNotificationRateLimit() {
            lastGlobalNotificationMs.set(UNSET_TIME_MS)
        }
    }
}
