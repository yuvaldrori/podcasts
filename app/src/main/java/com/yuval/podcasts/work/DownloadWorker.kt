package com.yuval.podcasts.work

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkerParameters
import com.yuval.podcasts.R
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.dao.EpisodeDao
import com.yuval.podcasts.data.db.dao.QueueDao
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.network.await
import com.yuval.podcasts.data.repository.DownloadProgressTracker
import com.yuval.podcasts.di.IoDispatcher
import com.yuval.podcasts.utils.LogManager
import com.yuval.podcasts.utils.StorageUtils
import com.yuval.podcasts.utils.WorkerNotificationHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

@HiltWorker
class DownloadWorker @AssistedInject constructor(
    @Assisted private val appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val queueDao: QueueDao,
    private val episodeDao: EpisodeDao,
    private val okHttpClient: OkHttpClient,
    private val logManager: LogManager,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val downloadProgressTracker: DownloadProgressTracker,
    private val downloadCoordinator: DownloadCoordinator
) : CoroutineWorker(appContext, workerParams) {

    @VisibleForTesting
    internal var clockMs: () -> Long = WorkerProgressReporter::monotonicClockMs

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo(appContext.getString(R.string.notification_downloading_title), 0)
    }

    override suspend fun doWork(): Result = withContext(ioDispatcher) {
        val progressReporter = WorkerProgressReporter(
            workerTag = "DownloadWorker",
            logManager = logManager,
            setForegroundFn = { setForeground(it) },
            notifyProgressFn = { notifyProgress(it) },
            clockMs = { clockMs() }
        )

        val downloadSemaphore = Semaphore(Constants.MAX_PARALLEL_DOWNLOADS)
        val startedForeground = AtomicBoolean(false)
        val attemptedIds = Collections.synchronizedSet(mutableSetOf<String>())
        val retryableFailedIds = Collections.synchronizedSet(mutableSetOf<String>())

        downloadCoordinator.enterDrain()
        try {
            supervisorScope {
                val activeJobs = mutableListOf<Job>()
                while (!isStopped) {
                    downloadCoordinator.awaitUnpaused()
                    if (isStopped) break

                    downloadSemaphore.acquire()
                    if (isStopped || downloadCoordinator.isPausedForImport) {
                        downloadSemaphore.release()
                        continue
                    }

                    // Clear stale wake signals before querying so a drain request or job completion
                    // arriving after the snapshot query will immediately wake awaitWake() below.
                    downloadCoordinator.clearPendingWake()
                    val nextEpisode = queueDao.getQueueEpisodesSync()
                        .firstOrNull { it.needsDownload() && it.id !in attemptedIds }

                    if (nextEpisode == null) {
                        downloadSemaphore.release()
                        activeJobs.removeAll { it.isCompleted }
                        if (activeJobs.isNotEmpty()) {
                            downloadCoordinator.awaitWake()
                            continue
                        }
                        if (!downloadCoordinator.tryExitDrain()) {
                            continue
                        }
                        break
                    }

                    attemptedIds.add(nextEpisode.id)
                    if (startedForeground.compareAndSet(false, true)) {
                        progressReporter.setInitialForeground { createForegroundInfo(nextEpisode.title, 0) }
                    }
                    val job = launch(start = CoroutineStart.LAZY) {
                        downloadSingleEpisode(nextEpisode, progressReporter, attemptedIds, retryableFailedIds)
                    }
                    job.invokeOnCompletion { cause ->
                        if (cause is CancellationException && !isStopped) {
                            attemptedIds.remove(nextEpisode.id)
                        }
                        downloadCoordinator.unregisterJob(nextEpisode.id, job)
                        downloadSemaphore.release()
                        downloadCoordinator.signalWake()
                    }
                    downloadCoordinator.registerJob(nextEpisode.id, job)
                    activeJobs.add(job)
                    job.start()
                }
                activeJobs.filter { !it.isCompleted }.joinAll()
            }
        } finally {
            downloadCoordinator.exitDrain()
        }

        when {
            isStopped -> Result.retry()
            retryableFailedIds.isNotEmpty() -> {
                if (runAttemptCount >= MAX_RETRY_COUNT) {
                    logManager.e("DownloadWorker", "Downloads failed after $MAX_RETRY_COUNT attempts", mapOf("count" to retryableFailedIds.size.toString()))
                    Result.success()
                } else {
                    Result.retry()
                }
            }
            else -> Result.success()
        }
    }

    private suspend fun downloadSingleEpisode(
        episode: Episode,
        progressReporter: WorkerProgressReporter,
        attemptedIds: MutableSet<String>,
        retryableFailedIds: MutableSet<String>
    ) {
        val episodeId = episode.id
        if (episodeDao.markDownloadingIfQueued(episodeId) == 0) {
            attemptedIds.remove(episodeId)
            return
        }

        logManager.i("DownloadWorker", "Starting download for $episodeId: ${episode.audioUrl}")

        val outputFile = StorageUtils.getFileForEpisode(appContext, episodeId, episode.audioUrl)
        val partFile = File(outputFile.absolutePath + ".part")
        var renamedToOutput = false

        val request = Request.Builder()
            .url(episode.audioUrl)
            .build()
        val call = okHttpClient.newCall(request)

        try {
            coroutineScope {
                val scopeJob = currentCoroutineContext().job
                val cancelWatcher = launch(Dispatchers.Unconfined) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (scopeJob.isCancelled) {
                            call.cancel()
                        }
                    }
                }
                try {
                    call.await().use { response ->
                        if (!response.isSuccessful) {
                            logManager.e("DownloadWorker", "Failed to download $episodeId: ${response.code}")
                            revertDownloadState(episodeId)
                            if (isRetryableHttpCode(response.code)) {
                                retryableFailedIds.add(episodeId)
                            }
                            return@coroutineScope
                        }

                        val body = response.body
                        val totalBytes = body.contentLength()

                        var lastUiProgressPercent = 0
                        var lastUiUpdateTime = Long.MIN_VALUE
                        var lastNotifiedPercent = 0
                        var lastNotifiedTime = clockMs()

                        FileOutputStream(partFile).use { outputStream ->
                            body.byteStream().use { inputStream ->
                                val buffer = ByteArray(Constants.DOWNLOAD_BUFFER_SIZE_BYTES)
                                var bytesRead: Int
                                var totalRead = 0L

                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    if (isStopped) {
                                        logManager.w("DownloadWorker", "Download stopped for $episodeId")
                                        throw CancellationException("Worker stopped")
                                    }
                                    bytesRead = inputStream.read(buffer)
                                    if (bytesRead == -1) break

                                    outputStream.write(buffer, 0, bytesRead)
                                    totalRead += bytesRead

                                    if (totalBytes > 0) {
                                        val progress = (totalRead * NOTIFICATION_PROGRESS_MAX / totalBytes)
                                            .toInt()
                                            .coerceIn(0, NOTIFICATION_PROGRESS_MAX)
                                        val currentTime = clockMs()

                                        if (progress > lastUiProgressPercent &&
                                            (lastUiUpdateTime == Long.MIN_VALUE || currentTime - lastUiUpdateTime >= Constants.DOWNLOAD_PROGRESS_UI_THROTTLE_MS)
                                        ) {
                                            downloadProgressTracker.updateProgress(episodeId, progress)
                                            lastUiProgressPercent = progress
                                            lastUiUpdateTime = currentTime
                                        }

                                        if (progress >= lastNotifiedPercent + Constants.DOWNLOAD_PROGRESS_NOTIFICATION_INCREMENT_PERCENT &&
                                            currentTime - lastNotifiedTime >= Constants.DOWNLOAD_PROGRESS_NOTIFICATION_THROTTLE_MS
                                        ) {
                                            val posted = progressReporter.updateNotificationIfAllowed {
                                                createForegroundInfo(episode.title, progress)
                                            }
                                            if (posted) {
                                                lastNotifiedPercent = progress
                                                lastNotifiedTime = currentTime
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        currentCoroutineContext().ensureActive()
                        if (isStopped) {
                            throw CancellationException("Worker stopped")
                        }

                        if (!partFile.renameTo(outputFile)) {
                            throw IOException("Failed to rename .part file to final destination")
                        }
                        renamedToOutput = true

                        val updatedRows = episodeDao.updateDownloadStatusAfterSuccess(
                            episodeId,
                            DownloadStatus.DOWNLOADED.value,
                            outputFile.absolutePath
                        )
                        if (updatedRows == 0) {
                            if (outputFile.exists()) {
                                outputFile.delete()
                            }
                            logManager.w("DownloadWorker", "Download completed for $episodeId after leaving DOWNLOADING state; deleted orphan file")
                        } else {
                            logManager.i("DownloadWorker", "Download completed for $episodeId. Saved to ${outputFile.absolutePath}")
                        }
                        downloadProgressTracker.clearProgress(episodeId)
                    }
                } finally {
                    cancelWatcher.cancel()
                }
            }
        } catch (e: CancellationException) {
            cleanupCancelledDownload(episodeId, partFile, outputFile, renamedToOutput)
            throw e
        } catch (e: Exception) {
            if (!currentCoroutineContext().isActive || isStopped) {
                cleanupCancelledDownload(episodeId, partFile, outputFile, renamedToOutput)
                throw CancellationException("Download cancelled", e)
            }
            if (partFile.exists()) {
                partFile.delete()
            }
            logManager.e("DownloadWorker", "Download failed for $episodeId", mapOf("error" to e.message.toString()))
            revertDownloadState(episodeId)
            if (e is IOException) {
                retryableFailedIds.add(episodeId)
            }
        }
    }

    private suspend fun cleanupCancelledDownload(
        episodeId: String,
        partFile: File,
        outputFile: File,
        renamedToOutput: Boolean
    ) {
        if (partFile.exists()) {
            partFile.delete()
        }
        if (renamedToOutput && outputFile.exists()) {
            outputFile.delete()
        }
        withContext(NonCancellable) {
            revertDownloadState(episodeId)
        }
    }

    private suspend fun revertDownloadState(episodeId: String) {
        episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null)
        downloadProgressTracker.clearProgress(episodeId)
    }

    @VisibleForTesting
    internal fun createForegroundInfo(title: String, progress: Int): ForegroundInfo {
        return WorkerNotificationHelper.createForegroundInfo(
            context = appContext,
            notificationId = Constants.NOTIFICATION_ID_DOWNLOAD,
            channelId = Constants.NOTIFICATION_CHANNEL_ID_DOWNLOAD,
            channelName = appContext.getString(R.string.notification_channel_downloads),
            title = appContext.getString(R.string.notification_downloading_title),
            contentText = title,
            progress = progress,
            maxProgress = NOTIFICATION_PROGRESS_MAX
        )
    }

    @VisibleForTesting
    internal fun notifyProgress(foregroundInfo: ForegroundInfo) {
        if (isStopped) return
        WorkerNotificationHelper.notify(appContext, foregroundInfo)
    }

    companion object {
        private const val MAX_RETRY_COUNT = 3
        private const val NOTIFICATION_PROGRESS_MAX = 100
        private const val HTTP_TOO_MANY_REQUESTS = 429

        private fun isRetryableHttpCode(code: Int): Boolean {
            return code == HttpURLConnection.HTTP_CLIENT_TIMEOUT ||
                code == HTTP_TOO_MANY_REQUESTS ||
                code !in 400..499
        }

        fun createWorkRequest(isExpedited: Boolean = false): OneTimeWorkRequest {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val builder = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setConstraints(constraints)

            if (isExpedited) {
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }

            return builder.build()
        }
    }
}
