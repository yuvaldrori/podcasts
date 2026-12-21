package com.yuval.podcasts.work

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.utils.LogManager
import com.yuval.podcasts.utils.WorkerNotificationHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

abstract class BaseSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters,
    protected val repository: PodcastRepository,
    protected val logManager: LogManager,
    protected val forceRefresh: Boolean,
    private val notificationId: Int,
    private val workerTag: String,
    private val useForegroundService: Boolean = true
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo(0, 0)
    }

    override suspend fun doWork(): Result {
        logManager.i(workerTag, "Sync starting (forceRefresh=$forceRefresh)")
        return try {
            val podcasts = repository.allPodcasts.first().filter { it.feedUrl != Constants.LOCAL_PODCAST_FEED_URL }
            val total = podcasts.size
            if (total == 0) return Result.success()

            val progressReporter = WorkerProgressReporter(
                workerTag = workerTag,
                logManager = logManager,
                setForegroundFn = { setForeground(it) },
                notifyProgressFn = ::notifyProgress,
                setProgressFn = { setProgress(it) }
            )
            if (useForegroundService) {
                progressReporter.setInitialForeground { createForegroundInfo(0, total) }
            }
            progressReporter.setProgress(workDataOf(Constants.WORK_KEY_PROGRESS to 0, Constants.WORK_KEY_TOTAL to total))

            val refreshResult = repository.refreshPodcasts(podcasts.map { it.feedUrl }, forceRefresh = forceRefresh) { current, totalCount ->
                if (useForegroundService) {
                    progressReporter.reportCountProgress(
                        current = current,
                        total = totalCount,
                        throttleMs = Constants.SYNC_PROGRESS_NOTIFICATION_THROTTLE_MS,
                        createForegroundInfo = ::createForegroundInfo
                    )
                } else {
                    progressReporter.setProgress(workDataOf(Constants.WORK_KEY_PROGRESS to current, Constants.WORK_KEY_TOTAL to totalCount))
                }
            }

            if (refreshResult.attemptedFeeds > 0 && refreshResult.failedFeeds == refreshResult.attemptedFeeds) {
                logManager.w(workerTag, "Sync failed for all ${refreshResult.attemptedFeeds} feeds")
                return if (runAttemptCount < Constants.SYNC_RETRY_COUNT) {
                    Result.retry()
                } else {
                    Result.failure()
                }
            }

            repository.requeueMissingDownloads()

            if (refreshResult.failedFeeds > 0) {
                logManager.i(
                    workerTag,
                    "Sync completed with ${refreshResult.failedFeeds}/${refreshResult.attemptedFeeds} failed feeds (${refreshResult.unchangedFeeds} unchanged, ${refreshResult.newEpisodes} new episodes)"
                )
            } else {
                logManager.i(
                    workerTag,
                    "Sync completed successfully (${refreshResult.attemptedFeeds} feeds, ${refreshResult.unchangedFeeds} unchanged, ${refreshResult.newEpisodes} new episodes)"
                )
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logManager.e(workerTag, "Sync failed", mapOf("error" to (e.javaClass.simpleName + ": " + e.message)))
            if (runAttemptCount < Constants.SYNC_RETRY_COUNT) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    @VisibleForTesting
    internal fun notifyProgress(foregroundInfo: ForegroundInfo) {
        if (isStopped) return
        WorkerNotificationHelper.notify(applicationContext, foregroundInfo)
    }

    private fun createForegroundInfo(progress: Int, total: Int): ForegroundInfo {
        return WorkerNotificationHelper.createForegroundInfo(
            context = applicationContext,
            notificationId = notificationId,
            channelId = Constants.NOTIFICATION_CHANNEL_ID_SYNC,
            channelName = applicationContext.getString(R.string.notification_channel_sync),
            title = applicationContext.getString(R.string.notification_syncing_title),
            contentText = if (total > 0) applicationContext.getString(R.string.notification_syncing_progress, progress, total) else "",
            progress = progress,
            maxProgress = total
        )
    }
}
