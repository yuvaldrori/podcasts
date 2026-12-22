package com.yuval.podcasts.data.repository

import com.yuval.podcasts.utils.LogManager
import com.yuval.podcasts.data.Constants
import androidx.work.*
import com.yuval.podcasts.data.db.AppDatabase
import com.yuval.podcasts.data.db.dao.ChapterDao
import com.yuval.podcasts.data.db.dao.EpisodeDao
import com.yuval.podcasts.data.db.dao.PodcastDao
import com.yuval.podcasts.data.db.dao.QueueDao
import com.yuval.podcasts.data.db.entity.Chapter
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.db.entity.QueueState
import com.yuval.podcasts.data.network.PodcastApi
import com.yuval.podcasts.data.network.RssFetchResult
import com.yuval.podcasts.data.network.RssParser
import com.yuval.podcasts.di.IoDispatcher
import com.yuval.podcasts.work.DownloadCoordinator
import com.yuval.podcasts.work.enqueueDownloadQueue
import com.yuval.podcasts.work.needsDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import androidx.room.withTransaction
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

data class RefreshResult(
    val newEpisodes: Int = 0,
    val attemptedFeeds: Int = 0,
    val failedFeeds: Int = 0,
    val unchangedFeeds: Int = 0
)

interface PodcastRepository {
    val allPodcasts: Flow<List<Podcast>>
    val listeningQueue: Flow<List<EpisodeWithPodcast>>
    val unplayedEpisodes: Flow<List<EpisodeWithPodcast>>
    val queueCount: Flow<Int>
    val unplayedEpisodeCount: Flow<Int>
    val downloadProgressMap: StateFlow<Map<String, Int>>

    fun getEpisodes(feedUrl: String): Flow<List<Episode>>
    fun getEpisodeByIdFlow(id: String): Flow<Episode?>
    fun getEpisodeWithPodcastFlow(id: String): Flow<EpisodeWithPodcast?>
    fun getChapters(episodeId: String): Flow<List<Chapter>>
    fun isEpisodeInQueue(episodeId: String): Flow<Boolean>

    fun getPodcastFlow(feedUrl: String): Flow<Podcast?>
    suspend fun getPodcast(feedUrl: String): Podcast?
    suspend fun insertPodcast(podcast: Podcast)
    suspend fun insertEpisodes(episodes: List<Episode>)
    suspend fun fetchAndStorePodcast(feedUrl: String, forceRefresh: Boolean = false): Int
    suspend fun unsubscribePodcast(feedUrl: String)
    suspend fun markAllAsPlayed()
    suspend fun markAsPlayed(id: String)
    suspend fun removeFromQueue(episodeId: String)
    suspend fun reorderQueue(newOrderIds: List<String>)
    suspend fun requeueEpisode(episode: Episode, currentlyPlayingEpisodeId: String? = null)
    suspend fun requeueMissingDownloads()
    suspend fun refreshPodcasts(
        urls: List<String>,
        forceRefresh: Boolean = false,
        onProgress: suspend (current: Int, total: Int) -> Unit = { _, _ -> }
    ): RefreshResult
}
@Singleton
class DefaultPodcastRepository @Inject constructor(
    private val database: AppDatabase,
    private val podcastApi: PodcastApi,
    private val rssParser: RssParser,
    private val podcastDao: PodcastDao,
    private val episodeDao: EpisodeDao,
    private val queueDao: QueueDao,
    private val chapterDao: ChapterDao,
    private val workManager: WorkManager,
    downloadProgressTracker: DownloadProgressTracker,
    private val downloadCoordinator: DownloadCoordinator,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val logManager: LogManager
) : PodcastRepository {

    override val downloadProgressMap: StateFlow<Map<String, Int>> = downloadProgressTracker.progressMap

    override val allPodcasts: Flow<List<Podcast>> = podcastDao.getAllPodcasts().distinctUntilChanged()
    override val listeningQueue: Flow<List<EpisodeWithPodcast>> = queueDao.getQueueEpisodesWithPodcast().distinctUntilChanged()
    override val unplayedEpisodes: Flow<List<EpisodeWithPodcast>> = episodeDao.getUnplayedEpisodesWithPodcast().distinctUntilChanged()
    override val queueCount: Flow<Int> = queueDao.getQueueCount().distinctUntilChanged()
    override val unplayedEpisodeCount: Flow<Int> = episodeDao.getUnplayedEpisodeCount().distinctUntilChanged()

    override fun getEpisodes(feedUrl: String): Flow<List<Episode>> = episodeDao.getEpisodesForPodcast(feedUrl).distinctUntilChanged()

    override fun getEpisodeByIdFlow(id: String): Flow<Episode?> = episodeDao.getEpisodeByIdFlow(id).distinctUntilChanged()

    override fun getEpisodeWithPodcastFlow(id: String): Flow<EpisodeWithPodcast?> = episodeDao.getEpisodeWithPodcastFlow(id).distinctUntilChanged()

    override fun getChapters(episodeId: String): Flow<List<Chapter>> = chapterDao.getChaptersForEpisode(episodeId).distinctUntilChanged()

    override fun isEpisodeInQueue(episodeId: String): Flow<Boolean> = queueDao.isEpisodeInQueue(episodeId).distinctUntilChanged()

    override fun getPodcastFlow(feedUrl: String): Flow<Podcast?> {
        return podcastDao.getPodcastFlow(feedUrl).distinctUntilChanged()
    }

    override suspend fun getPodcast(feedUrl: String): Podcast? {
        return podcastDao.getPodcast(feedUrl)
    }

    override suspend fun insertPodcast(podcast: Podcast) {
        podcastDao.insertPodcast(podcast)
    }

    override suspend fun insertEpisodes(episodes: List<Episode>) {
        episodeDao.insertEpisodes(episodes)
    }

    private sealed class FetchOutcome {
        data object NotModified : FetchOutcome()
        data class Updated(val newEpisodes: Int) : FetchOutcome()
    }

    override suspend fun fetchAndStorePodcast(feedUrl: String, forceRefresh: Boolean): Int {
        return when (val outcome = fetchAndStorePodcastOutcome(feedUrl, forceRefresh)) {
            is FetchOutcome.NotModified -> 0
            is FetchOutcome.Updated -> outcome.newEpisodes
        }
    }

    private suspend fun fetchAndStorePodcastOutcome(feedUrl: String, forceRefresh: Boolean): FetchOutcome {
        if (feedUrl == Constants.LOCAL_PODCAST_FEED_URL) return FetchOutcome.Updated(0)
        val existingPodcast = podcastDao.getPodcast(feedUrl)
        val etag = if (forceRefresh) null else existingPodcast?.etag
        val lastModified = if (forceRefresh) null else existingPodcast?.lastModified
        return podcastApi.withRssStreamConditional(feedUrl, etag, lastModified) { fetchResult ->
            when (fetchResult) {
                is RssFetchResult.NotModified -> {
                    logManager.d("PodcastRepository", "Feed $feedUrl is unchanged (304 Not Modified)")
                    FetchOutcome.NotModified
                }
                is RssFetchResult.Success -> {
                    val parsed = rssParser.parse(fetchResult.stream, feedUrl)
                    val updatedPodcast = parsed.podcast.copy(
                        etag = fetchResult.etag,
                        lastModified = fetchResult.lastModified
                    )

                    val count = database.withTransaction {
                        val currentPodcast = podcastDao.getPodcast(feedUrl)
                        if (existingPodcast != null && currentPodcast == null) {
                            return@withTransaction 0
                        }
                        if (updatedPodcast != currentPodcast) {
                            podcastDao.insertPodcast(updatedPodcast)
                        }

                        val networkEpisodes = parsed.episodes.map { it.episode }
                        val newCount = episodeDao.syncNetworkEpisodes(networkEpisodes)

                        val episodeIds = parsed.episodes.map { it.episode.id }
                        val allChapters = parsed.episodes.flatMap { item ->
                            item.chapters.map { it.copy(episodeId = item.episode.id) }
                        }
                        chapterDao.updateChaptersBulk(episodeIds, allChapters)
                        newCount
                    }
                    FetchOutcome.Updated(count)
                }
            }
        }
    }

    override suspend fun markAllAsPlayed() {
        episodeDao.markAllUnplayedAsPlayed(System.currentTimeMillis())
    }

    override suspend fun markAsPlayed(id: String) {
        // Single atomic update so we never persist "played" without also resetting the
        // resume position (or vice-versa) if interrupted between two separate writes.
        episodeDao.markPlayedAndResetPosition(id, System.currentTimeMillis())
    }

    override suspend fun removeFromQueue(episodeId: String): Unit = withContext(ioDispatcher) {
        var localFilePath: String? = null
        // Read localFilePath, drop from the queue, and reset download status atomically so we
        // never miss a concurrently completed download's file path or leave partial DB state.
        database.withTransaction {
            localFilePath = episodeDao.getEpisodeById(episodeId)?.localFilePath
            queueDao.removeFromQueue(episodeId)
            episodeDao.updateDownloadStatus(episodeId, DownloadStatus.NOT_DOWNLOADED.value, null)
        }

        downloadCoordinator.cancelEpisode(episodeId)

        // Blocking file I/O runs on ioDispatcher (this whole function), not the caller's thread.
        localFilePath?.let { deleteLocalFile(episodeId, it) }
    }

    override suspend fun reorderQueue(newOrderIds: List<String>): Unit = withContext(ioDispatcher) {
        val newQueue = newOrderIds.mapIndexed { index, id ->
            QueueState(id, index)
        }
        queueDao.updateQueue(newQueue)
    }

    override suspend fun requeueEpisode(episode: Episode, currentlyPlayingEpisodeId: String?) {
        database.withTransaction {
            val currentQueue = queueDao.getQueueEpisodesSync().toMutableList()
            if (currentQueue.none { it.id == episode.id }) {
                val insertionIndex = findQueueInsertionIndex(currentQueue, episode, currentlyPlayingEpisodeId)
                currentQueue.add(insertionIndex, episode)
                val newQueue = currentQueue.mapIndexed { index, ep -> QueueState(ep.id, index) }
                queueDao.updateQueue(newQueue)
            }
            episodeDao.updatePlaybackStatus(episode.id, isPlayed = false, completedAt = null)
        }
    }

    override suspend fun unsubscribePodcast(feedUrl: String): Unit = withContext(ioDispatcher) {
        val episodes = episodeDao.getEpisodesForPodcastSync(feedUrl)
        val episodeIds = episodes.map { it.id }

        // 1. Bulk remove from queue before cancelling active downloads so a draining
        // DownloadWorker cannot re-pick an unsubscribed episode in between.
        queueDao.removeFromQueueBulk(episodeIds)
        episodeIds.forEach { downloadCoordinator.cancelEpisode(it) }

        // 2. Delete local files in parallel (only for episodes that actually have a file path)
        val localFiles = episodes.mapNotNull { episode ->
            episode.localFilePath?.let { episode.id to it }
        }
        if (localFiles.isNotEmpty()) {
            coroutineScope {
                localFiles.map { (id, path) ->
                    async { deleteLocalFile(id, path) }
                }.awaitAll()
            }
        }

        // 3. Delete chapters, episodes, and podcast from DB
        database.withTransaction {
            chapterDao.deleteChaptersByPodcast(feedUrl)
            episodeDao.deleteEpisodesByPodcast(feedUrl)
            podcastDao.deletePodcast(feedUrl)
        }
    }

    override suspend fun requeueMissingDownloads(): Unit = withContext(ioDispatcher) {
        val queuedEpisodes = queueDao.getQueueEpisodesSync()
        if (queuedEpisodes.any { it.needsDownload() }) {
            workManager.enqueueDownloadQueue(downloadCoordinator, isExpedited = false)
        }
    }

    override suspend fun refreshPodcasts(
        urls: List<String>,
        forceRefresh: Boolean,
        onProgress: suspend (current: Int, total: Int) -> Unit
    ): RefreshResult = coroutineScope {
        val remoteUrls = urls.filter { it != Constants.LOCAL_PODCAST_FEED_URL }
        if (remoteUrls.isEmpty()) return@coroutineScope RefreshResult()
        val semaphore = Semaphore(Constants.MAX_PARALLEL_REFRESHES)
        val completedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        val unchangedCount = AtomicInteger(0)
        val total = remoteUrls.size

        val deferreds = remoteUrls.map { url ->
            async {
                semaphore.withPermit {
                    try {
                        when (val outcome = fetchAndStorePodcastOutcome(url, forceRefresh)) {
                            is FetchOutcome.NotModified -> {
                                unchangedCount.incrementAndGet()
                                0
                            }
                            is FetchOutcome.Updated -> outcome.newEpisodes
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failedCount.incrementAndGet()
                        logManager.e("PodcastRepository", "Failed to refresh podcast: $url", mapOf("error" to (e.javaClass.simpleName + ": " + e.message)))
                        0
                    } finally {
                        val current = completedCount.incrementAndGet()
                        onProgress(current, total)
                    }
                }
            }
        }
        RefreshResult(
            newEpisodes = deferreds.awaitAll().sum(),
            attemptedFeeds = total,
            failedFeeds = failedCount.get(),
            unchangedFeeds = unchangedCount.get()
        )
    }

    private fun deleteLocalFile(episodeId: String, path: String) {
        val file = File(path)
        if (file.exists() && !file.delete()) {
            logManager.w("PodcastRepository", "Failed to delete file for episode $episodeId: $path")
        }
    }
}

/**
 * Computes the insertion index for [episode] in [currentQueue] without reordering existing items:
 * - Always inserts below [currentlyPlayingEpisodeId] when it is in the queue.
 * - Groups with the same subscription (ordered oldest-first) if one exists at or below the playing item.
 * - Otherwise inserts chronologically at subscription group boundaries so no existing group is split
 *   (which also skips past the remainder of a currently playing multi-episode group).
 */
internal fun findQueueInsertionIndex(
    currentQueue: List<Episode>,
    episode: Episode,
    currentlyPlayingEpisodeId: String? = null
): Int {
    val playingIndex = currentlyPlayingEpisodeId?.let { playingId ->
        currentQueue.indexOfFirst { it.id == playingId }
    } ?: -1
    val minInsertionIndex = if (playingIndex == -1) 0 else playingIndex + 1

    val lastSameSubscriptionIndex = currentQueue.indexOfLast {
        it.podcastFeedUrl == episode.podcastFeedUrl
    }
    val canGroupWithSameSub = lastSameSubscriptionIndex != -1 &&
        lastSameSubscriptionIndex >= playingIndex

    return if (canGroupWithSameSub) {
        val firstNewerSameSubIndex = (minInsertionIndex until currentQueue.size).firstOrNull { index ->
            val item = currentQueue[index]
            item.podcastFeedUrl == episode.podcastFeedUrl && item.pubDate > episode.pubDate
        }
        firstNewerSameSubIndex ?: (lastSameSubscriptionIndex + 1)
    } else {
        val firstNewerGroupIndex = (minInsertionIndex until currentQueue.size).firstOrNull { index ->
            val isGroupStart = index == 0 ||
                currentQueue[index].podcastFeedUrl != currentQueue[index - 1].podcastFeedUrl
            isGroupStart && currentQueue[index].pubDate > episode.pubDate
        }
        firstNewerGroupIndex ?: currentQueue.size
    }
}
