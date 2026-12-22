package com.yuval.podcasts.work

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.ProgressUpdater
import androidx.work.WorkerParameters
import com.google.common.util.concurrent.Futures
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.db.dao.EpisodeDao
import com.yuval.podcasts.data.db.dao.QueueDao
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.repository.DownloadProgressTracker
import com.yuval.podcasts.utils.StorageUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import okio.buffer
import okio.source
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
class DownloadWorkerStreamTest {

    private lateinit var context: Context
    private lateinit var queueDao: QueueDao
    private lateinit var episodeDao: EpisodeDao
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var workerParams: WorkerParameters
    private lateinit var progressUpdater: ProgressUpdater
    private lateinit var foregroundUpdater: ForegroundUpdater
    private lateinit var downloadProgressTracker: DownloadProgressTracker
    private lateinit var downloadCoordinator: DownloadCoordinator

    private val episodeId = "test_ep"

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        queueDao = mockk(relaxed = true)
        episodeDao = mockk(relaxed = true)
        coEvery { episodeDao.markDownloadingIfQueued(any(), any()) } returns 1
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } returns 1
        okHttpClient = mockk(relaxed = true)
        downloadProgressTracker = DownloadProgressTracker()
        downloadCoordinator = DownloadCoordinator()

        progressUpdater = mockk()
        every { progressUpdater.updateProgress(any(), any(), any()) } returns Futures.immediateFuture(null)

        foregroundUpdater = mockk()
        every { foregroundUpdater.setForegroundAsync(any(), any(), any()) } returns Futures.immediateFuture(null)

        workerParams = mockk(relaxed = true)
        every { workerParams.id } returns UUID.randomUUID()
        every { workerParams.foregroundUpdater } returns foregroundUpdater
        every { workerParams.progressUpdater } returns progressUpdater

        StorageUtils.getDownloadsDir(context).deleteRecursively()
        WorkerProgressReporter.resetNotificationRateLimit()
    }

    @After
    fun teardown() {
        StorageUtils.getDownloadsDir(context).deleteRecursively()
        WorkerProgressReporter.resetNotificationRateLimit()
    }

    private fun testEpisode(
        id: String = episodeId,
        audioUrl: String = "https://example.com/$id.mp3",
        title: String = "Episode $id",
        downloadStatus: Int = DownloadStatus.NOT_DOWNLOADED.value,
        localFilePath: String? = null
    ): Episode = Episode(
        id = id,
        podcastFeedUrl = "https://example.com/feed.xml",
        title = title,
        description = "Desc",
        audioUrl = audioUrl,
        imageUrl = null,
        episodeWebLink = null,
        pubDate = 1000L,
        duration = 0L,
        downloadStatus = downloadStatus,
        localFilePath = localFilePath,
        isPlayed = false,
        lastPlayedPosition = 0L
    )

    private fun stubSuccessfulResponse(bodyBytes: ByteArray) {
        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            every { call.enqueue(any()) } answers {
                val response = Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyBytes.toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                    .build()
                firstArg<Callback>().onResponse(call, response)
            }
            call
        }
    }

    private fun createWorker(
        coordinator: DownloadCoordinator = downloadCoordinator,
        clockMs: () -> Long = WorkerProgressReporter::monotonicClockMs,
        stubNotifyProgress: Boolean = true
    ): DownloadWorker {
        val worker = spyk(
            DownloadWorker(
                context,
                workerParams,
                queueDao,
                episodeDao,
                okHttpClient,
                mockk(relaxed = true),
                Dispatchers.IO,
                downloadProgressTracker,
                coordinator
            )
        )
        worker.clockMs = clockMs
        val foregroundInfo = ForegroundInfo(
            Constants.NOTIFICATION_ID_DOWNLOAD,
            mockk<Notification>(relaxed = true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        every { worker.createForegroundInfo(any(), any()) } returns foregroundInfo
        if (stubNotifyProgress) {
            every { worker.notifyProgress(any()) } just runs
        }
        return worker
    }

    @Test
    fun downloadWorker_doesNotWriteWorkManagerProgress_andThrottlesNotifyUpdates(): Unit = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen listOf(
            ep.copy(downloadStatus = DownloadStatus.DOWNLOADED.value, localFilePath = StorageUtils.getFileForEpisode(context, episodeId).absolutePath)
        )
        val fakeClock = AtomicLong(1_000L)
        val chunkCount = 20
        val chunkSize = 1024
        val bodySize = chunkSize * chunkCount // each chunk = 5% of total
        val call = mockk<Call>(relaxed = true)
        val callbackSlot = io.mockk.slot<Callback>()
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(capture(callbackSlot)) } answers {
            val advancingStream = object : InputStream() {
                private var remaining = bodySize
                override fun read(): Int = if (remaining-- > 0) 1 else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (remaining <= 0) return -1
                    val toRead = minOf(len, chunkSize, remaining)
                    remaining -= toRead
                    // 300ms per 5% chunk -> ~6s total, so 1000ms throttle must cap notifyProgress well below 20
                    fakeClock.addAndGet(300L)
                    return toRead
                }
            }
            val body = object : ResponseBody() {
                override fun contentType() = "audio/mpeg".toMediaTypeOrNull()
                override fun contentLength(): Long = bodySize.toLong()
                override fun source(): BufferedSource = advancingStream.source().buffer()
            }
            val response = Response.Builder()
                .request(Request.Builder().url("https://example.com/audio.mp3").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
            callbackSlot.captured.onResponse(call, response)
        }

        val worker = createWorker(clockMs = { fakeClock.get() })
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val outputFile = StorageUtils.getFileForEpisode(context, episodeId)
        assertTrue(outputFile.exists())
        assertEquals(bodySize.toLong(), outputFile.length())

        coVerify(exactly = 1) {
            episodeDao.updateDownloadStatusAfterSuccess(
                episodeId,
                DownloadStatus.DOWNLOADED.value,
                outputFile.absolutePath
            )
        }
        coVerify(exactly = 0) { progressUpdater.updateProgress(any(), any(), any()) }
        coVerify(exactly = 1) { foregroundUpdater.setForegroundAsync(any(), any(), any()) }
        verify(atLeast = 3, atMost = 8) { worker.notifyProgress(any()) }
        assertEquals(emptyMap<String, Int>(), downloadProgressTracker.progressMap.value)
    }

    @Test
    fun downloadWorker_whenStoppedMidStream_revertsDownloadStatusAndDeletesPartFileAndReturnsRetry() = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep)
        val fakeClock = AtomicLong(1_000L)
        val stopped = AtomicBoolean(false)
        val call = mockk<Call>(relaxed = true)
        val callbackSlot = io.mockk.slot<Callback>()
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(capture(callbackSlot)) } answers {
            // Stream writes 1 chunk (10%), records progress in tracker, then flips stopped before chunk 2
            val stream = object : InputStream() {
                private var chunks = 0
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    chunks++
                    if (chunks == 1) {
                        fakeClock.addAndGet(Constants.DOWNLOAD_PROGRESS_UI_THROTTLE_MS + 10L)
                        return 100
                    }
                    stopped.set(true)
                    return 100
                }
            }
            val body = object : ResponseBody() {
                override fun contentType() = "audio/mpeg".toMediaTypeOrNull()
                override fun contentLength(): Long = 1000L
                override fun source(): BufferedSource = stream.source().buffer()
            }
            val response = Response.Builder()
                .request(Request.Builder().url("https://example.com/audio.mp3").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
            callbackSlot.captured.onResponse(call, response)
        }

        val worker = createWorker(clockMs = { fakeClock.get() })
        every { worker.isStopped } answers { stopped.get() }

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        coVerify(exactly = 1) { episodeDao.markDownloadingIfQueued(episodeId, DownloadStatus.DOWNLOADING.value) }
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null) }
        assertEquals(emptyMap<String, Int>(), downloadProgressTracker.progressMap.value)
        val outputFile = StorageUtils.getFileForEpisode(context, episodeId)
        val partFile = File("${outputFile.absolutePath}.part")
        assertFalse(outputFile.exists())
        assertFalse(partFile.exists())
    }

    @Test
    fun downloadWorker_whenCancelledDuringRequest_revertsStatusAndClearsProgress() = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep)
        downloadProgressTracker.updateProgress(episodeId, 35)

        val requestStarted = CountDownLatch(1)
        val call = mockk<Call>(relaxed = true)
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(any()) } answers {
            requestStarted.countDown()
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val job = launch(Dispatchers.IO) {
            worker.doWork()
        }
        assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
        job.cancel()
        job.join()

        coVerify(exactly = 1) {
            episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null)
        }
        assertEquals(emptyMap<String, Int>(), downloadProgressTracker.progressMap.value)
    }

    @Test
    fun downloadWorker_whenCancelledMidStream_cancelsOkHttpCallAndLeavesNoOrphanFile(): Unit = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen emptyList()

        val readEntered = CountDownLatch(1)
        val callCancelled = CountDownLatch(1)
        val call = mockk<Call>(relaxed = true)
        every { call.cancel() } answers {
            callCancelled.countDown()
        }
        val callbackSlot = io.mockk.slot<Callback>()
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(capture(callbackSlot)) } answers {
            val blockingStream = object : InputStream() {
                private var chunks = 0
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (chunks++ == 0) {
                        b[off] = 1
                        readEntered.countDown()
                        return 1
                    }
                    if (!callCancelled.await(5, TimeUnit.SECONDS)) {
                        throw AssertionError("call.cancel() was not called")
                    }
                    throw IOException("Canceled")
                }
            }
            val body = object : ResponseBody() {
                override fun contentType() = "audio/mpeg".toMediaTypeOrNull()
                override fun contentLength(): Long = 1024L
                override fun source(): BufferedSource = blockingStream.source().buffer()
            }
            val response = Response.Builder()
                .request(Request.Builder().url("https://example.com/audio.mp3").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
            callbackSlot.captured.onResponse(call, response)
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val resultDeferred = async(Dispatchers.IO) { worker.doWork() }
        assertTrue(readEntered.await(5, TimeUnit.SECONDS))
        downloadCoordinator.cancelEpisode(episodeId)

        val result = resultDeferred.await()
        assertEquals(ListenableWorker.Result.success(), result)
        verify(atLeast = 1) { call.cancel() }
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null) }

        val outputFile = StorageUtils.getFileForEpisode(context, episodeId)
        val partFile = File("${outputFile.absolutePath}.part")
        assertFalse(outputFile.exists())
        assertFalse(partFile.exists())
    }

    @Test
    fun downloadWorker_whenCancelledAfterRename_deletesOutputFileAndRevertsStatus(): Unit = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen emptyList()
        stubSuccessfulResponse(ByteArray(128))
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(episodeId, any(), any(), any()) } coAnswers {
            downloadCoordinator.cancelEpisode(episodeId)
            throw CancellationException("cancelled right after rename")
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val outputFile = StorageUtils.getFileForEpisode(context, episodeId)
        val partFile = File("${outputFile.absolutePath}.part")
        assertFalse("Renamed output file must be deleted on post-rename cancellation", outputFile.exists())
        assertFalse(partFile.exists())
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null) }
    }

    @Test
    fun downloadWorker_whenEpisodeRemovedBeforeStart_skipsHttpCall() = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen emptyList()
        coEvery { episodeDao.markDownloadingIfQueued(episodeId, any()) } returns 0

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        verify(exactly = 0) { okHttpClient.newCall(any()) }
    }

    @Test
    fun downloadWorker_cancelEpisode_cancelsOnlyTargetEpisodeWhileSiblingCompletes(): Unit = runBlocking {
        val ep1 = testEpisode("ep_cancel_1", audioUrl = "https://example.com/ep1.mp3")
        val ep2 = testEpisode("ep_keep_2", audioUrl = "https://example.com/ep2.mp3")

        val queueState = java.util.concurrent.CopyOnWriteArrayList(listOf(ep1, ep2))
        val completedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        coEvery { queueDao.getQueueEpisodesSync() } answers {
            queueState.map { ep ->
                if (ep.id in completedIds) {
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, ep.id).absolutePath
                    )
                } else {
                    ep
                }
            }
        }
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } answers {
            completedIds.add(firstArg())
            1
        }

        val ep1Started = CountDownLatch(1)
        val ep2Started = CountDownLatch(1)
        val releaseEp2 = CountDownLatch(1)
        val ep1Cancelled = CountDownLatch(1)

        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            if (req.url.toString().endsWith("ep1.mp3")) {
                every { call.cancel() } answers { ep1Cancelled.countDown() }
                every { call.enqueue(any()) } answers { ep1Started.countDown() }
            } else {
                every { call.enqueue(any()) } answers {
                    val cb = firstArg<Callback>()
                    ep2Started.countDown()
                    Thread {
                        releaseEp2.await(5, TimeUnit.SECONDS)
                        val response = Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(128).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                            .build()
                        cb.onResponse(call, response)
                    }.start()
                }
            }
            call
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = try {
            val resultDeferred = async(Dispatchers.IO) { worker.doWork() }
            assertTrue(ep1Started.await(5, TimeUnit.SECONDS))
            assertTrue(ep2Started.await(5, TimeUnit.SECONDS))

            queueState.remove(ep1)
            downloadCoordinator.cancelEpisode(ep1.id)
            assertTrue("ep1 OkHttp call must be cancelled", ep1Cancelled.await(5, TimeUnit.SECONDS))

            releaseEp2.countDown()
            resultDeferred.await()
        } finally {
            releaseEp2.countDown()
        }

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(ep1.id, DownloadStatus.NOT_DOWNLOADED.value, null) }
        val ep2File = StorageUtils.getFileForEpisode(context, ep2.id)
        assertFalse(StorageUtils.getFileForEpisode(context, ep1.id).exists())
        assertTrue(ep2File.exists())
        coVerify(exactly = 1) {
            episodeDao.updateDownloadStatusAfterSuccess(ep2.id, DownloadStatus.DOWNLOADED.value, ep2File.absolutePath)
        }
    }

    @Test
    fun downloadWorker_drainsQueueWithBoundedParallelism_andCallsSetForegroundOnce() = runBlocking {
        val episodes = (1..4).map { idx ->
            testEpisode("concurrent_ep_$idx", audioUrl = "https://example.com/audio_$idx.mp3")
        }
        val completedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        coEvery { queueDao.getQueueEpisodesSync() } answers {
            episodes.map { ep ->
                if (ep.id in completedIds) {
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, ep.id).absolutePath
                    )
                } else {
                    ep
                }
            }
        }
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } answers {
            completedIds.add(firstArg())
            1
        }

        val activeCount = AtomicInteger(0)
        val peakActive = AtomicInteger(0)
        val firstBatchStarted = CountDownLatch(Constants.MAX_PARALLEL_DOWNLOADS)
        val releaseBatch = CountDownLatch(1)

        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            every { call.enqueue(any()) } answers {
                val callback = firstArg<Callback>()
                val current = activeCount.incrementAndGet()
                peakActive.accumulateAndGet(current, Math::max)
                firstBatchStarted.countDown()
                Thread {
                    releaseBatch.await(5, TimeUnit.SECONDS)
                    activeCount.decrementAndGet()
                    val response = Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                        .build()
                    callback.onResponse(call, response)
                }.start()
            }
            call
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = try {
            val resultDeferred = async(Dispatchers.IO) { worker.doWork() }
            assertTrue(firstBatchStarted.await(5, TimeUnit.SECONDS))
            // Allow drain loop a brief window while batch 1 is held so an unbounded semaphore would admit ep3/ep4
            Thread.sleep(100)
            assertEquals(Constants.MAX_PARALLEL_DOWNLOADS, peakActive.get())
            releaseBatch.countDown()
            resultDeferred.await()
        } finally {
            releaseBatch.countDown()
        }

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(Constants.MAX_PARALLEL_DOWNLOADS, peakActive.get())
        coVerify(exactly = 1) { foregroundUpdater.setForegroundAsync(any(), any(), any()) }
        episodes.forEach { ep ->
            val file = StorageUtils.getFileForEpisode(context, ep.id)
            assertTrue(file.exists())
            coVerify(exactly = 1) {
                episodeDao.updateDownloadStatusAfterSuccess(ep.id, DownloadStatus.DOWNLOADED.value, file.absolutePath)
            }
        }
    }

    @Test
    fun downloadWorker_incrementalEnqueueWhileDownloading_startsImmediatelyInFreeSlot(): Unit = runBlocking {
        val ep1 = testEpisode("inc_ep1", audioUrl = "https://example.com/inc1.mp3")
        val ep2 = testEpisode("inc_ep2", audioUrl = "https://example.com/inc2.mp3")

        val queueState = java.util.concurrent.CopyOnWriteArrayList(listOf(ep1))
        val completedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val secondPollReached = CountDownLatch(2)
        coEvery { queueDao.getQueueEpisodesSync() } answers {
            secondPollReached.countDown()
            queueState.map { ep ->
                if (ep.id in completedIds) {
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, ep.id).absolutePath
                    )
                } else {
                    ep
                }
            }
        }
        val ep1Started = CountDownLatch(1)
        val ep2Completed = CountDownLatch(1)
        val releaseEp1 = CountDownLatch(1)
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } answers {
            val id = firstArg<String>()
            completedIds.add(id)
            if (id == ep2.id) {
                ep2Completed.countDown()
            }
            1
        }

        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            every { call.enqueue(any()) } answers {
                val cb = firstArg<Callback>()
                if (req.url.toString().endsWith("inc1.mp3")) {
                    ep1Started.countDown()
                    Thread {
                        releaseEp1.await(5, TimeUnit.SECONDS)
                        val response = Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                            .build()
                        cb.onResponse(call, response)
                    }.start()
                } else {
                    val response = Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                        .build()
                    cb.onResponse(call, response)
                }
            }
            call
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = try {
            val resultDeferred = async(Dispatchers.IO) { worker.doWork() }
            assertTrue(ep1Started.await(5, TimeUnit.SECONDS))
            // Wait for drain loop's 2nd poll so it deterministically enters awaitWake()
            assertTrue(secondPollReached.await(5, TimeUnit.SECONDS))

            queueState.add(ep2)
            downloadCoordinator.requestDrain()
            assertTrue("ep2 should start and finish in free slot while ep1 is still running", ep2Completed.await(5, TimeUnit.SECONDS))

            releaseEp1.countDown()
            resultDeferred.await()
        } finally {
            releaseEp1.countDown()
        }

        assertEquals(ListenableWorker.Result.success(), result)
        val ep1File = StorageUtils.getFileForEpisode(context, ep1.id)
        val ep2File = StorageUtils.getFileForEpisode(context, ep2.id)
        assertTrue(ep1File.exists())
        assertTrue(ep2File.exists())
        coVerify(exactly = 1) { episodeDao.updateDownloadStatusAfterSuccess(ep1.id, DownloadStatus.DOWNLOADED.value, ep1File.absolutePath) }
        coVerify(exactly = 1) { episodeDao.updateDownloadStatusAfterSuccess(ep2.id, DownloadStatus.DOWNLOADED.value, ep2File.absolutePath) }
    }

    @Test
    fun downloadWorker_readdingCancelledEpisodeDuringActiveRun_downloadsIt(): Unit = runBlocking {
        val ep1 = testEpisode("readd_ep1", audioUrl = "https://example.com/readd1.mp3")
        val ep2 = testEpisode("readd_ep2", audioUrl = "https://example.com/readd2.mp3")

        val queueState = java.util.concurrent.CopyOnWriteArrayList(listOf(ep1, ep2))
        val completedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        coEvery { queueDao.getQueueEpisodesSync() } answers {
            queueState.map { ep ->
                if (ep.id in completedIds) {
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, ep.id).absolutePath
                    )
                } else {
                    ep
                }
            }
        }
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } answers {
            completedIds.add(firstArg())
            1
        }

        val ep1FirstAttempt = CountDownLatch(1)
        val ep2Started = CountDownLatch(1)
        val ep1SecondAttemptDone = CountDownLatch(1)
        val releaseEp2 = CountDownLatch(1)
        val ep1Calls = AtomicInteger(0)

        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            every { call.enqueue(any()) } answers {
                val cb = firstArg<Callback>()
                if (req.url.toString().endsWith("readd1.mp3")) {
                    if (ep1Calls.incrementAndGet() == 1) {
                        ep1FirstAttempt.countDown()
                    } else {
                        val response = Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                            .build()
                        cb.onResponse(call, response)
                        ep1SecondAttemptDone.countDown()
                    }
                } else {
                    ep2Started.countDown()
                    Thread {
                        releaseEp2.await(5, TimeUnit.SECONDS)
                        val response = Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                            .build()
                        cb.onResponse(call, response)
                    }.start()
                }
            }
            call
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = try {
            val resultDeferred = async(Dispatchers.IO) { worker.doWork() }
            assertTrue(ep1FirstAttempt.await(5, TimeUnit.SECONDS))
            assertTrue(ep2Started.await(5, TimeUnit.SECONDS))

            queueState.remove(ep1)
            downloadCoordinator.cancelEpisode(ep1.id)
            queueState.add(ep1)
            downloadCoordinator.requestDrain()

            assertTrue("Re-added ep1 should download in the same active worker run", ep1SecondAttemptDone.await(5, TimeUnit.SECONDS))
            releaseEp2.countDown()
            resultDeferred.await()
        } finally {
            releaseEp2.countDown()
        }

        assertEquals(ListenableWorker.Result.success(), result)
        val ep1File = StorageUtils.getFileForEpisode(context, ep1.id)
        val ep2File = StorageUtils.getFileForEpisode(context, ep2.id)
        assertTrue(ep1File.exists())
        assertTrue(ep2File.exists())
        coVerify(exactly = 1) { episodeDao.updateDownloadStatusAfterSuccess(ep1.id, DownloadStatus.DOWNLOADED.value, ep1File.absolutePath) }
        coVerify(exactly = 1) { episodeDao.updateDownloadStatusAfterSuccess(ep2.id, DownloadStatus.DOWNLOADED.value, ep2File.absolutePath) }
    }

    @Test
    fun downloadWorker_readdingCancelledEpisodeWithFreePermit_waitsForCleanupBeforeRestarting(): Unit = runBlocking {
        val ep1 = testEpisode("serial_ep1", audioUrl = "https://example.com/serial1.mp3")
        val queueState = java.util.concurrent.CopyOnWriteArrayList(listOf(ep1))
        val completedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        coEvery { queueDao.getQueueEpisodesSync() } answers {
            queueState.map { ep ->
                if (ep.id in completedIds) {
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, ep.id).absolutePath
                    )
                } else {
                    ep
                }
            }
        }

        val cleanupFinished = AtomicBoolean(false)
        val startedBeforeCleanupFinished = AtomicBoolean(false)
        val markAttempts = AtomicInteger(0)
        val cleanupEntered = CountDownLatch(1)
        val releaseCleanup = CountDownLatch(1)

        coEvery { episodeDao.markDownloadingIfQueued(ep1.id, any()) } coAnswers {
            val attempt = markAttempts.incrementAndGet()
            if (attempt >= 2 && !cleanupFinished.get()) {
                startedBeforeCleanupFinished.set(true)
            }
            1
        }
        coEvery { episodeDao.updateDownloadStatus(ep1.id, DownloadStatus.NOT_DOWNLOADED.value, null) } coAnswers {
            cleanupEntered.countDown()
            releaseCleanup.await(5, TimeUnit.SECONDS)
            cleanupFinished.set(true)
        }
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } answers {
            completedIds.add(firstArg())
            1
        }

        val attempt1Streaming = CountDownLatch(1)
        val releaseStream = CountDownLatch(1)
        val callCount = AtomicInteger(0)

        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            val attempt = callCount.incrementAndGet()
            every { call.enqueue(any()) } answers {
                val cb = firstArg<Callback>()
                if (attempt == 1) {
                    val blockingStream = object : InputStream() {
                        private var chunkSent = false
                        override fun read(): Int = -1
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            if (!chunkSent) {
                                chunkSent = true
                                val data = "chunk".toByteArray()
                                System.arraycopy(data, 0, b, off, data.size)
                                attempt1Streaming.countDown()
                                return data.size
                            }
                            releaseStream.await(5, TimeUnit.SECONDS)
                            return -1
                        }
                    }
                    val body = object : ResponseBody() {
                        override fun contentType() = "audio/mpeg".toMediaTypeOrNull()
                        override fun contentLength() = 100L
                        override fun source(): BufferedSource = blockingStream.source().buffer()
                    }
                    val response = Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body)
                        .build()
                    cb.onResponse(call, response)
                } else {
                    val response = Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                        .build()
                    cb.onResponse(call, response)
                }
            }
            call
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = try {
            val resultDeferred = async(Dispatchers.IO) { worker.doWork() }
            assertTrue(attempt1Streaming.await(5, TimeUnit.SECONDS))

            queueState.remove(ep1)
            downloadCoordinator.cancelEpisode(ep1.id)
            releaseStream.countDown()
            assertTrue("Cleanup must enter updateDownloadStatus", cleanupEntered.await(5, TimeUnit.SECONDS))

            queueState.add(ep1)
            downloadCoordinator.requestDrain()
            kotlinx.coroutines.delay(50)
            assertEquals("Attempt 2 must wait until attempt 1 cleanup completes", 1, markAttempts.get())

            releaseCleanup.countDown()
            resultDeferred.await()
        } finally {
            releaseStream.countDown()
            releaseCleanup.countDown()
        }

        assertEquals(ListenableWorker.Result.success(), result)
        assertFalse("Attempt 2 started before attempt 1 cleanup finished", startedBeforeCleanupFinished.get())
        val outputFile = StorageUtils.getFileForEpisode(context, ep1.id)
        assertTrue(outputFile.exists())
        coVerify(exactly = 1) {
            episodeDao.updateDownloadStatusAfterSuccess(ep1.id, DownloadStatus.DOWNLOADED.value, outputFile.absolutePath)
        }
    }

    @Test
    fun downloadWorker_whenQueueEmpty_returnsSuccessWithoutStartingForeground() = runBlocking {
        coEvery { queueDao.getQueueEpisodesSync() } returns emptyList()

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 0) { foregroundUpdater.setForegroundAsync(any(), any(), any()) }
    }

    @Test
    fun downloadWorker_onTransientIoException_returnsRetryAndRevertsStatusWhileSiblingSucceeds(): Unit = runBlocking {
        val epFail = testEpisode("ep_io_fail", audioUrl = "https://example.com/fail.mp3")
        val epOk = testEpisode("ep_io_ok", audioUrl = "https://example.com/ok.mp3")

        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(epFail, epOk) andThen listOf(
            epFail,
            epOk.copy(
                downloadStatus = DownloadStatus.DOWNLOADED.value,
                localFilePath = StorageUtils.getFileForEpisode(context, epOk.id).absolutePath
            )
        )

        every { okHttpClient.newCall(any()) } answers {
            val req = firstArg<Request>()
            val call = mockk<Call>(relaxed = true)
            every { call.enqueue(any()) } answers {
                val cb = firstArg<Callback>()
                if (req.url.toString().endsWith("fail.mp3")) {
                    cb.onFailure(call, IOException("Transient error"))
                } else {
                    val response = Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(ByteArray(64).toResponseBody("audio/mpeg".toMediaTypeOrNull()))
                        .build()
                    cb.onResponse(call, response)
                }
            }
            call
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.retry(), result)
        coVerify(exactly = 1) { episodeDao.markDownloadingIfQueued(epFail.id, DownloadStatus.DOWNLOADING.value) }
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(epFail.id, DownloadStatus.NOT_DOWNLOADED.value, null) }
        val okFile = StorageUtils.getFileForEpisode(context, epOk.id)
        assertTrue(okFile.exists())
        coVerify(exactly = 1) {
            episodeDao.updateDownloadStatusAfterSuccess(epOk.id, DownloadStatus.DOWNLOADED.value, okFile.absolutePath)
        }
    }

    @Test
    fun downloadWorker_onExhaustedRetries_returnsSuccessWithoutFailingChain() = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep)
        every { workerParams.runAttemptCount } returns 3

        val call = mockk<Call>(relaxed = true)
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(any()) } answers {
            firstArg<Callback>().onFailure(call, IOException("Persistent error"))
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null) }
    }

    @Test
    fun downloadWorker_onHttp404_revertsStatusAndSkipsRetry() = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep)

        val call = mockk<Call>(relaxed = true)
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(any()) } answers {
            val response = Response.Builder()
                .request(Request.Builder().url("https://example.com/missing.mp3").build())
                .protocol(Protocol.HTTP_1_1)
                .code(404)
                .message("Not Found")
                .body(ByteArray(0).toResponseBody("text/plain".toMediaTypeOrNull()))
                .build()
            firstArg<Callback>().onResponse(call, response)
        }

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        coVerify(exactly = 1) { episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null) }
    }

    @Test
    fun downloadWorker_onHttp408_429_and500_returnsRetry() = runBlocking {
        for (statusCode in listOf(408, 429, 500)) {
            val ep = testEpisode("ep_$statusCode")
            coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep)

            val call = mockk<Call>(relaxed = true)
            every { okHttpClient.newCall(any()) } returns call
            every { call.enqueue(any()) } answers {
                val response = Response.Builder()
                    .request(Request.Builder().url("https://example.com/$statusCode.mp3").build())
                    .protocol(Protocol.HTTP_1_1)
                    .code(statusCode)
                    .message("Retryable")
                    .body(ByteArray(0).toResponseBody("text/plain".toMediaTypeOrNull()))
                    .build()
                firstArg<Callback>().onResponse(call, response)
            }

            val worker = createWorker()
            every { worker.isStopped } returns false

            assertEquals("Expected Result.retry() for HTTP $statusCode", ListenableWorker.Result.retry(), worker.doWork())
            coVerify(exactly = 1) { episodeDao.updateDownloadStatus(ep.id, DownloadStatus.NOT_DOWNLOADED.value, null) }
        }
    }

    @Test
    fun downloadWorker_clampsNotificationProgressTo100(): Unit = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen listOf(
            ep.copy(downloadStatus = DownloadStatus.DOWNLOADED.value, localFilePath = StorageUtils.getFileForEpisode(context, episodeId).absolutePath)
        )
        val fakeClock = AtomicLong(1_000L)
        // Server claims 100 bytes in Content-Length, but streams 250 bytes
        val payload = ByteArray(250) { 1 }
        val call = mockk<Call>(relaxed = true)
        val callbackSlot = io.mockk.slot<Callback>()
        every { okHttpClient.newCall(any()) } returns call
        every { call.enqueue(capture(callbackSlot)) } answers {
            val stream = object : InputStream() {
                private var pos = 0
                override fun read(): Int = if (pos < payload.size) payload[pos++].toInt() else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= payload.size) return -1
                    val count = minOf(len, payload.size - pos)
                    System.arraycopy(payload, pos, b, off, count)
                    pos += count
                    fakeClock.addAndGet(Constants.DOWNLOAD_PROGRESS_NOTIFICATION_THROTTLE_MS + 100L)
                    return count
                }
            }
            val body = object : ResponseBody() {
                override fun contentType() = "audio/mpeg".toMediaTypeOrNull()
                override fun contentLength(): Long = 100L
                override fun source(): BufferedSource = stream.source().buffer()
            }
            val response = Response.Builder()
                .request(Request.Builder().url("https://example.com/audio.mp3").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
            callbackSlot.captured.onResponse(call, response)
        }

        val reportedPercentages = mutableListOf<Int>()
        val worker = createWorker(clockMs = { fakeClock.get() })
        every { worker.createForegroundInfo(any(), capture(reportedPercentages)) } answers {
            ForegroundInfo(
                Constants.NOTIFICATION_ID_DOWNLOAD,
                mockk<Notification>(relaxed = true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        }
        every { worker.isStopped } returns false

        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Expected clamped 100% progress, got $reportedPercentages", 100 in reportedPercentages)
        assertTrue(reportedPercentages.all { it in 0..100 })
    }

    @Test
    fun downloadWorker_waitsWhilePausedForOpmlImport_thenDownloadsOnResume(): Unit = runBlocking {
        val ep = testEpisode(episodeId)
        val queriedWhilePaused = AtomicBoolean(false)
        val queryCount = AtomicInteger(0)
        coEvery { queueDao.getQueueEpisodesSync() } coAnswers {
            if (downloadCoordinator.isPausedForImport) {
                queriedWhilePaused.set(true)
            }
            if (queryCount.getAndIncrement() == 0) {
                listOf(ep)
            } else {
                listOf(
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, episodeId).absolutePath
                    )
                )
            }
        }
        stubSuccessfulResponse(ByteArray(128))

        val loopEntered = CountDownLatch(1)
        val worker = createWorker()
        every { worker.isStopped } answers {
            loopEntered.countDown()
            false
        }

        lateinit var workerDeferred: kotlinx.coroutines.Deferred<ListenableWorker.Result>
        downloadCoordinator.withDownloadsPaused {
            workerDeferred = async(Dispatchers.IO) { worker.doWork() }
            assertTrue("Worker must enter loop while paused", loopEntered.await(5, TimeUnit.SECONDS))
            kotlinx.coroutines.delay(50)
            coVerify(exactly = 0) { queueDao.getQueueEpisodesSync() }
            verify(exactly = 0) { okHttpClient.newCall(any()) }
        }

        val result = workerDeferred.await()
        assertEquals(ListenableWorker.Result.success(), result)
        assertFalse("Worker must never query queue while downloads are paused", queriedWhilePaused.get())
        verify(exactly = 1) { okHttpClient.newCall(any()) }
        val outputFile = StorageUtils.getFileForEpisode(context, episodeId)
        coVerify(exactly = 1) {
            episodeDao.updateDownloadStatusAfterSuccess(episodeId, DownloadStatus.DOWNLOADED.value, outputFile.absolutePath)
        }
    }

    @Test
    fun downloadWorker_notifyProgress_suppressedWhenStopped() {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNotificationManager = Shadows.shadowOf(notificationManager)
        shadowNotificationManager.allNotifications.clear()

        val worker = createWorker(stubNotifyProgress = false)
        val foregroundInfo = ForegroundInfo(
            Constants.NOTIFICATION_ID_DOWNLOAD,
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

    @Test
    fun downloadWorker_whenCancelledBeforeJobStart_releasesSemaphorePermitAndAllowsRedownload(): Unit = runBlocking {
        val ep1 = testEpisode("lazy_ep1", audioUrl = "https://example.com/lazy1.mp3")
        val ep2 = testEpisode("lazy_ep2", audioUrl = "https://example.com/lazy2.mp3")
        val ep3 = testEpisode("lazy_ep3", audioUrl = "https://example.com/lazy3.mp3")

        val queueState = java.util.concurrent.CopyOnWriteArrayList(listOf(ep1, ep2, ep3))
        val completedIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        coEvery { queueDao.getQueueEpisodesSync() } answers {
            queueState.map { ep ->
                if (ep.id in completedIds) {
                    ep.copy(
                        downloadStatus = DownloadStatus.DOWNLOADED.value,
                        localFilePath = StorageUtils.getFileForEpisode(context, ep.id).absolutePath
                    )
                } else {
                    ep
                }
            }
        }
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } answers {
            completedIds.add(firstArg())
            1
        }

        val cancelledOnFirstRegistration = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val coordinator = object : DownloadCoordinator() {
            override fun registerJob(episodeId: String, job: Job) {
                super.registerJob(episodeId, job)
                if ((episodeId == ep1.id || episodeId == ep2.id) && cancelledOnFirstRegistration.add(episodeId)) {
                    // Cancel before job.start() runs on the LAZY coroutine
                    cancelEpisode(episodeId)
                }
            }
        }

        stubSuccessfulResponse(ByteArray(64))
        val worker = createWorker(coordinator = coordinator)
        every { worker.isStopped } returns false

        val result = withTimeout(5_000) {
            worker.doWork()
        }

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(setOf(ep1.id, ep2.id, ep3.id), completedIds)
        listOf(ep1, ep2, ep3).forEach { ep ->
            assertTrue("${ep.id} should be downloaded after pre-start cancellation recovery", StorageUtils.getFileForEpisode(context, ep.id).exists())
        }
    }

    @Test
    fun downloadWorker_whenUpdateDownloadStatusAfterSuccessMatchesZeroRows_deletesOrphanOutputFile(): Unit = runBlocking {
        val ep = testEpisode(episodeId)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen emptyList()
        coEvery { episodeDao.updateDownloadStatusAfterSuccess(any(), any(), any(), any()) } returns 0
        stubSuccessfulResponse(ByteArray(128))

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val outputFile = StorageUtils.getFileForEpisode(context, episodeId)
        assertFalse("Orphan output file must be deleted when updateDownloadStatusAfterSuccess affects 0 rows", outputFile.exists())
        assertEquals(null, downloadProgressTracker.progressMap.value[episodeId])
    }

    @Test
    fun downloadWorker_preservesM4aExtensionFromAudioUrl(): Unit = runBlocking {
        val m4aUrl = "https://example.com/episode.m4a?token=1"
        val ep = testEpisode(episodeId, audioUrl = m4aUrl)
        coEvery { queueDao.getQueueEpisodesSync() } returns listOf(ep) andThen emptyList()
        stubSuccessfulResponse(ByteArray(128))

        val worker = createWorker()
        every { worker.isStopped } returns false

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        val expectedFile = StorageUtils.getFileForEpisode(context, episodeId, m4aUrl)
        assertTrue("Saved file should end with .m4a", expectedFile.name.endsWith(".m4a"))
        assertTrue("Downloaded .m4a file should exist on disk", expectedFile.exists())
        coVerify {
            episodeDao.updateDownloadStatusAfterSuccess(
                episodeId,
                DownloadStatus.DOWNLOADED.value,
                expectedFile.absolutePath,
                DownloadStatus.DOWNLOADING.value
            )
        }
    }
}
