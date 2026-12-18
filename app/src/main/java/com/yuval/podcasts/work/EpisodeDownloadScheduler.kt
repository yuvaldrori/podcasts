package com.yuval.podcasts.work

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import java.io.File

/**
 * Returns `true` when [this] remote episode still needs to be downloaded (i.e. not local and
 * either not marked [DownloadStatus.DOWNLOADED] or missing its file on disk). Performs file
 * existence I/O; call on an IO dispatcher.
 */
internal fun Episode.needsDownload(): Boolean {
    if (isLocal) return false
    val fileExists = localFilePath?.let { File(it).exists() } == true
    return !(downloadStatus == DownloadStatus.DOWNLOADED.value && fileExists)
}

/**
 * Enqueues the single queue-draining [DownloadWorker] unless downloads are currently paused for
 * an OPML import. Uses [ExistingWorkPolicy.KEEP] while a worker owns the active drain loop, and
 * [ExistingWorkPolicy.APPEND_OR_REPLACE] once when a request arrives after the worker begins
 * shutting down so newly queued items are never dropped in WorkManager's transition window.
 */
internal fun WorkManager.enqueueDownloadQueue(
    downloadCoordinator: DownloadCoordinator,
    isExpedited: Boolean
) {
    if (downloadCoordinator.isPausedForImport) return
    val policy = if (downloadCoordinator.requestDrain()) {
        ExistingWorkPolicy.APPEND_OR_REPLACE
    } else {
        ExistingWorkPolicy.KEEP
    }
    enqueueUniqueWork(
        Constants.WORK_NAME_DOWNLOAD_QUEUE,
        policy,
        DownloadWorker.createWorkRequest(isExpedited = isExpedited)
    )
}

/**
 * Enqueues the queue-draining [DownloadWorker] if [episode] needs downloading and downloads are
 * not paused for an OPML import. Performs file existence I/O; call on an IO dispatcher.
 */
internal fun WorkManager.enqueueEpisodeDownloadIfNeeded(
    episode: Episode,
    downloadCoordinator: DownloadCoordinator,
    isExpedited: Boolean
) {
    if (!episode.needsDownload()) return
    enqueueDownloadQueue(downloadCoordinator, isExpedited = isExpedited)
}
