package com.yuval.podcasts.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.yuval.podcasts.data.db.dao.EpisodeDao
import com.yuval.podcasts.data.db.dao.QueueDao
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.utils.LogManager
import com.yuval.podcasts.utils.StorageUtils
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CleanupWorkerTest {

    private lateinit var context: Context
    private lateinit var queueDao: QueueDao
    private lateinit var episodeDao: EpisodeDao
    private lateinit var logManager: LogManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        queueDao = mockk(relaxed = true)
        episodeDao = mockk(relaxed = true)
        logManager = mockk(relaxed = true)
    }

    @Test
    fun doWork_deletesOrphanedFilesAndKeepsQueuedDownloadedAndActivePartFiles() = runBlocking {
        val queuedEpisodeId = "queued_ep_1"
        val downloadedEpisodeId = "downloaded_only_ep_2"
        val downloadingEpisodeId = "downloading_ep_3"

        val downloadsDir = StorageUtils.getDownloadsDir(context)
        downloadsDir.mkdirs()

        val queuedFile = File(downloadsDir, StorageUtils.getFileName(queuedEpisodeId)).apply { createNewFile() }
        val downloadedFile = File(downloadsDir, StorageUtils.getFileName(downloadedEpisodeId)).apply { createNewFile() }
        val activePartFile = File(downloadsDir, "${StorageUtils.getFileName(downloadingEpisodeId)}.part").apply { createNewFile() }
        val orphanFile = File(downloadsDir, "orphan_ep.mp3").apply { createNewFile() }
        val orphanPartFile = File(downloadsDir, "orphan_ep_2.mp3.part").apply { createNewFile() }

        val queuedEpisode = Episode(
            id = queuedEpisodeId, podcastFeedUrl = "feed", title = "Queued Ep", description = "desc",
            audioUrl = "http://valid.com/1", imageUrl = null, episodeWebLink = null, pubDate = 0L,
            duration = 1000L, downloadStatus = DownloadStatus.DOWNLOADED.value,
            localFilePath = queuedFile.absolutePath, isPlayed = false, lastPlayedPosition = 0L, completedAt = null
        )
        val downloadedEpisode = Episode(
            id = downloadedEpisodeId, podcastFeedUrl = "feed", title = "Downloaded Ep", description = "desc",
            audioUrl = "http://valid.com/2", imageUrl = null, episodeWebLink = null, pubDate = 0L,
            duration = 1000L, downloadStatus = DownloadStatus.DOWNLOADED.value,
            localFilePath = downloadedFile.absolutePath, isPlayed = false, lastPlayedPosition = 0L, completedAt = null
        )
        val downloadingEpisode = Episode(
            id = downloadingEpisodeId, podcastFeedUrl = "feed", title = "Downloading Ep", description = "desc",
            audioUrl = "http://valid.com/3", imageUrl = null, episodeWebLink = null, pubDate = 0L,
            duration = 1000L, downloadStatus = DownloadStatus.DOWNLOADING.value,
            localFilePath = null, isPlayed = false, lastPlayedPosition = 0L, completedAt = null
        )

        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(queuedEpisode)
        coEvery { episodeDao.getDownloadedOrDownloadingEpisodes() } returns listOf(downloadedEpisode, downloadingEpisode)

        val worker = TestListenableWorkerBuilder<CleanupWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker {
                    return CleanupWorker(
                        appContext,
                        workerParameters,
                        queueDao,
                        episodeDao,
                        logManager,
                        Dispatchers.Unconfined
                    )
                }
            })
            .build()

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Queued episode file should remain on disk", queuedFile.exists())
        assertTrue("Non-queued downloaded episode file should remain on disk", downloadedFile.exists())
        assertTrue("Active downloading .part file should remain on disk", activePartFile.exists())
        assertFalse("Orphan .mp3 file should be deleted", orphanFile.exists())
        assertFalse("Orphan .part file should be deleted", orphanPartFile.exists())
    }

    @Test
    fun doWork_preservesM4aPartAndLegacyLocalFilePathAndDeletesOrphanM4a() = runBlocking {
        val downloadingM4aId = "downloading_m4a_1"
        val downloadingM4aUrl = "https://example.com/ep1.m4a?token=1"
        val legacyM4aId = "legacy_m4a_2"
        val legacyM4aUrl = "https://example.com/ep2.m4a"
        val currentM4aId = "current_m4a_3"
        val currentM4aUrl = "https://example.com/ep3.m4a"

        val downloadsDir = StorageUtils.getDownloadsDir(context)
        downloadsDir.mkdirs()

        val activeM4aPartFile = File(downloadsDir, "${StorageUtils.getFileName(downloadingM4aId, downloadingM4aUrl)}.part")
            .apply { createNewFile() }
        val legacyMp3File = File(downloadsDir, StorageUtils.getFileName(legacyM4aId))
            .apply { createNewFile() }
        val currentM4aFile = File(downloadsDir, StorageUtils.getFileName(currentM4aId, currentM4aUrl))
            .apply { createNewFile() }
        val staleLegacyMp3ForCurrentM4a = File(downloadsDir, StorageUtils.getFileName(currentM4aId))
            .apply { createNewFile() }
        val orphanM4aFile = File(downloadsDir, "orphan_ep.m4a").apply { createNewFile() }
        val orphanM4aPartFile = File(downloadsDir, "orphan_ep_2.m4a.part").apply { createNewFile() }

        val downloadingM4aEpisode = Episode(
            id = downloadingM4aId, podcastFeedUrl = "feed", title = "Downloading M4A", description = "desc",
            audioUrl = downloadingM4aUrl, imageUrl = null, episodeWebLink = null, pubDate = 0L,
            duration = 1000L, downloadStatus = DownloadStatus.DOWNLOADING.value,
            localFilePath = null, isPlayed = false, lastPlayedPosition = 0L, completedAt = null
        )
        val legacyM4aEpisode = Episode(
            id = legacyM4aId, podcastFeedUrl = "feed", title = "Legacy M4A", description = "desc",
            audioUrl = legacyM4aUrl, imageUrl = null, episodeWebLink = null, pubDate = 0L,
            duration = 1000L, downloadStatus = DownloadStatus.DOWNLOADED.value,
            localFilePath = legacyMp3File.absolutePath, isPlayed = false, lastPlayedPosition = 0L, completedAt = null
        )
        val currentM4aEpisode = Episode(
            id = currentM4aId, podcastFeedUrl = "feed", title = "Current M4A", description = "desc",
            audioUrl = currentM4aUrl, imageUrl = null, episodeWebLink = null, pubDate = 0L,
            duration = 1000L, downloadStatus = DownloadStatus.DOWNLOADED.value,
            localFilePath = currentM4aFile.absolutePath, isPlayed = false, lastPlayedPosition = 0L, completedAt = null
        )

        coEvery { queueDao.getQueueEpisodesSync() } returns emptyList()
        coEvery { episodeDao.getDownloadedOrDownloadingEpisodes() } returns listOf(
            downloadingM4aEpisode,
            legacyM4aEpisode,
            currentM4aEpisode
        )

        val worker = TestListenableWorkerBuilder<CleanupWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker {
                    return CleanupWorker(
                        appContext,
                        workerParameters,
                        queueDao,
                        episodeDao,
                        logManager,
                        Dispatchers.Unconfined
                    )
                }
            })
            .build()

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Active downloading .m4a.part file should remain on disk", activeM4aPartFile.exists())
        assertTrue("Legacy .mp3 download for .m4a episode referenced by localFilePath should remain on disk", legacyMp3File.exists())
        assertTrue("Current .m4a download should remain on disk", currentM4aFile.exists())
        assertFalse("Stale legacy .mp3 for an episode already saved as .m4a should be deleted", staleLegacyMp3ForCurrentM4a.exists())
        assertFalse("Orphan .m4a file should be deleted", orphanM4aFile.exists())
        assertFalse("Orphan .m4a.part file should be deleted", orphanM4aPartFile.exists())
    }
}
