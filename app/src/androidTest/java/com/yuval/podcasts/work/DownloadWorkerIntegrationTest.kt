package com.yuval.podcasts.work

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.impl.utils.taskexecutor.TaskExecutor
import androidx.work.workDataOf
import com.google.common.util.concurrent.Futures
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.AppDatabase
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.db.entity.QueueState
import com.yuval.podcasts.data.repository.DownloadProgressTracker
import com.yuval.podcasts.utils.LogManager
import com.yuval.podcasts.utils.StorageUtils
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class DownloadWorkerIntegrationTest {
    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private val trackedEpisodeIds = mutableListOf<String>()

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        WorkerProgressReporter.resetNotificationRateLimit()
    }

    @After
    fun teardown() {
        WorkerProgressReporter.resetNotificationRateLimit()
        trackedEpisodeIds.forEach { episodeId ->
            val file = StorageUtils.getFileForEpisode(context, episodeId)
            file.delete()
            File(file.absolutePath + ".part").delete()
        }
        trackedEpisodeIds.clear()
        database.close()
    }

    private fun createWorker(
        okHttpClient: OkHttpClient,
        progressTracker: DownloadProgressTracker,
        foregroundInfos: MutableList<ForegroundInfo>,
        progressUpdateCount: AtomicInteger
    ): DownloadWorker {
        val foregroundUpdater = ForegroundUpdater { _, _, foregroundInfo ->
            foregroundInfos.add(foregroundInfo)
            Futures.immediateFuture(null)
        }
        val progressUpdater = ProgressUpdater { _, _, _ ->
            progressUpdateCount.incrementAndGet()
            Futures.immediateFuture(null)
        }
        val workerFactory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker? = null
        }
        val workerParams = WorkerParameters(
            UUID.randomUUID(),
            workDataOf(),
            emptyList(),
            WorkerParameters.RuntimeExtras(),
            0,
            0,
            Executor { it.run() },
            Dispatchers.IO,
            mockk<TaskExecutor>(relaxed = true),
            workerFactory,
            progressUpdater,
            foregroundUpdater
        )
        return DownloadWorker(
            appContext = context,
            workerParams = workerParams,
            queueDao = database.queueDao(),
            episodeDao = database.episodeDao(),
            okHttpClient = okHttpClient,
            logManager = mockk<LogManager>(relaxed = true),
            ioDispatcher = Dispatchers.IO,
            downloadProgressTracker = progressTracker,
            downloadCoordinator = DownloadCoordinator()
        )
    }

    private suspend fun seedPodcast(feedUrl: String) {
        database.podcastDao().insertPodcast(
            Podcast(
                feedUrl = feedUrl,
                title = "Integration Test Podcast",
                description = "Podcast description",
                imageUrl = "https://example.test/cover.jpg",
                website = "https://example.test"
            )
        )
    }

    private fun sampleEpisode(
        id: String,
        feedUrl: String,
        audioUrl: String,
        localFilePath: String? = null
    ) = Episode(
        id = id,
        podcastFeedUrl = feedUrl,
        title = "Episode $id",
        description = "Episode description",
        audioUrl = audioUrl,
        imageUrl = null,
        episodeWebLink = null,
        pubDate = 1000L,
        duration = 60L,
        downloadStatus = DownloadStatus.NOT_DOWNLOADED.value,
        localFilePath = localFilePath,
        isPlayed = false,
        lastPlayedPosition = 0L
    )

    @Test
    fun downloadWorker_success_persistsFileAndUpdatesRealRoomDatabase() = runBlocking {
        val feedUrl = "https://example.test/feed.xml"
        val queuedId = "integration_queued_${UUID.randomUUID()}"
        val unqueuedId = "integration_unqueued_${UUID.randomUUID()}"
        trackedEpisodeIds.addAll(listOf(queuedId, unqueuedId))

        seedPodcast(feedUrl)
        val queuedEpisode = sampleEpisode(queuedId, feedUrl, "https://example.test/queued.mp3")
        val unqueuedEpisode = sampleEpisode(unqueuedId, feedUrl, "https://example.test/unqueued.mp3")
        database.episodeDao().insertEpisodes(listOf(queuedEpisode, unqueuedEpisode))
        database.queueDao().updateQueue(listOf(QueueState(queuedId, 0)))

        val payload = "real-android-download-payload".toByteArray()
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val request = chain.request()
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("audio/mpeg".toMediaType()))
                    .build()
            })
            .build()

        val foregroundInfos = Collections.synchronizedList(mutableListOf<ForegroundInfo>())
        val progressUpdateCount = AtomicInteger(0)
        val progressTracker = DownloadProgressTracker()
        val worker = createWorker(okHttpClient, progressTracker, foregroundInfos, progressUpdateCount)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)

        val expectedFile = StorageUtils.getFileForEpisode(context, queuedId)
        val partFile = File(expectedFile.absolutePath + ".part")
        val updatedQueued = database.episodeDao().getEpisodeById(queuedId)!!
        assertEquals(DownloadStatus.DOWNLOADED.value, updatedQueued.downloadStatus)
        assertEquals(expectedFile.absolutePath, updatedQueued.localFilePath)
        assertTrue(expectedFile.exists())
        assertTrue(expectedFile.readBytes().contentEquals(payload))
        assertFalse(partFile.exists())

        val updatedUnqueued = database.episodeDao().getEpisodeById(unqueuedId)!!
        assertEquals(DownloadStatus.NOT_DOWNLOADED.value, updatedUnqueued.downloadStatus)
        assertNull(updatedUnqueued.localFilePath)

        assertEquals(1, foregroundInfos.size)
        assertEquals(Constants.NOTIFICATION_ID_DOWNLOAD, foregroundInfos[0].notificationId)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, foregroundInfos[0].foregroundServiceType)
        assertEquals(0, progressUpdateCount.get())
        assertNull(progressTracker.progressMap.value[queuedId])
    }

    @Test
    fun downloadWorker_midStreamFailure_revertsRoomStatusDeletesPartFileAndReturnsRetry() = runBlocking {
        val feedUrl = "https://example.test/feed.xml"
        val episodeId = "integration_fail_${UUID.randomUUID()}"
        trackedEpisodeIds.add(episodeId)

        seedPodcast(feedUrl)
        val episode = sampleEpisode(
            id = episodeId,
            feedUrl = feedUrl,
            audioUrl = "https://example.test/failing.mp3",
            localFilePath = "/stale/missing.mp3"
        )
        database.episodeDao().insertEpisodes(listOf(episode))
        database.queueDao().updateQueue(listOf(QueueState(episodeId, 0)))

        val firstChunk = "partial-audio-chunk".toByteArray()
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val request = chain.request()
                val failingBody = object : ResponseBody() {
                    override fun contentType(): MediaType = "audio/mpeg".toMediaType()
                    override fun contentLength(): Long = 1024L
                    override fun source(): BufferedSource {
                        val stream = object : InputStream() {
                            private var firstReadSent = false

                            override fun read(): Int {
                                val single = ByteArray(1)
                                val count = read(single, 0, 1)
                                return if (count == -1) -1 else single[0].toInt() and 0xFF
                            }

                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (!firstReadSent) {
                                    firstReadSent = true
                                    val bytesToCopy = minOf(len, firstChunk.size)
                                    System.arraycopy(firstChunk, 0, b, off, bytesToCopy)
                                    return bytesToCopy
                                }
                                throw IOException("Simulated mid-stream failure")
                            }
                        }
                        return stream.source().buffer()
                    }
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(failingBody)
                    .build()
            })
            .build()

        val foregroundInfos = Collections.synchronizedList(mutableListOf<ForegroundInfo>())
        val progressUpdateCount = AtomicInteger(0)
        val progressTracker = DownloadProgressTracker()
        val worker = createWorker(okHttpClient, progressTracker, foregroundInfos, progressUpdateCount)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.retry(), result)

        val expectedFile = StorageUtils.getFileForEpisode(context, episodeId)
        val partFile = File(expectedFile.absolutePath + ".part")
        val revertedEpisode = database.episodeDao().getEpisodeById(episodeId)!!
        assertEquals(DownloadStatus.NOT_DOWNLOADED.value, revertedEpisode.downloadStatus)
        assertNull(revertedEpisode.localFilePath)
        assertFalse(expectedFile.exists())
        assertFalse(partFile.exists())
        assertNull(progressTracker.progressMap.value[episodeId])
        assertEquals(0, progressUpdateCount.get())
    }
}
