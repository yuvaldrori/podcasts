package com.yuval.podcasts.data.db.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.yuval.podcasts.data.db.AppDatabase
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.Podcast
import com.yuval.podcasts.data.db.entity.QueueState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class EpisodeDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var episodeDao: EpisodeDao
    private lateinit var podcastDao: PodcastDao
    private lateinit var queueDao: QueueDao

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        episodeDao = database.episodeDao()
        podcastDao = database.podcastDao()
        queueDao = database.queueDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun insertAndGetEpisodes() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val episode1 = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, 0, null, false, 0L, null)
        val episode2 = Episode("ep2", "url1", "E2", "D", "A", null, null, 2000L, 0L, 0, null, false, 0L, null)
        
        episodeDao.insertEpisodes(listOf(episode1, episode2))

        val episodes = episodeDao.getEpisodesForPodcast("url1").first()

        assertEquals(2, episodes.size)
        // Ensure sorted by pubDate DESC
        assertEquals("ep2", episodes[0].id)
        assertEquals("ep1", episodes[1].id)
    }

    @Test
    fun updatePlaybackStatus_marksAsPlayed() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val episode = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, 0, null, false, 0L, null)
        episodeDao.syncNetworkEpisodes(listOf(com.yuval.podcasts.data.db.entity.NetworkEpisode(episode.id, episode.podcastFeedUrl, episode.title, episode.description, episode.audioUrl, episode.imageUrl, episode.episodeWebLink, episode.pubDate, episode.duration)))

        episodeDao.updatePlaybackStatus("ep1", true, 12345L)

        val fetchedEpisode = episodeDao.getEpisodeById("ep1")
        assertNotNull(fetchedEpisode)
        assertEquals(true, fetchedEpisode?.isPlayed)
        assertEquals(12345L, fetchedEpisode?.completedAt)
    }

    @Test
    fun syncNetworkEpisodes_preservesLocalState() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        // 1. Initial sync
        val networkEp = com.yuval.podcasts.data.db.entity.NetworkEpisode("ep1", "url1", "Title", "Desc", "audio", null, null, 1000L, 100L)
        episodeDao.syncNetworkEpisodes(listOf(networkEp))

        // 2. User marks as played and downloads
        episodeDao.updatePlaybackStatus("ep1", true, 555L)
        episodeDao.updateDownloadStatus("ep1", 2, "/path/to/file")

        // 3. Network sync again (e.g. title changed)
        val updatedNetworkEp = networkEp.copy(title = "Updated Title")
        episodeDao.syncNetworkEpisodes(listOf(updatedNetworkEp))

        // 4. Verify local state is preserved
        val fetched = episodeDao.getEpisodeById("ep1")
        assertNotNull(fetched)
        assertEquals("Updated Title", fetched?.title)
        assertEquals(true, fetched?.isPlayed)
        assertEquals(555L, fetched?.completedAt)
        assertEquals(2, fetched?.downloadStatus)
        assertEquals("/path/to/file", fetched?.localFilePath)
    }

    @Test
    fun getUnplayedEpisodesWithPodcast_returnsOnlyUnplayed() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val unplayedEpisode = Episode("ep1", "url1", "E1", "D", "A", null, null, 2000L, 0L, 0, null, false, 0L, null)
        val playedEpisode = Episode("ep2", "url1", "E2", "D", "A", null, null, 1000L, 0L, 0, null, true, 0L)
        
        episodeDao.insertEpisodes(listOf(unplayedEpisode, playedEpisode))

        val unplayedWithPodcast = episodeDao.getUnplayedEpisodesWithPodcast().first()

        assertEquals(1, unplayedWithPodcast.size)
        assertEquals("ep1", unplayedWithPodcast[0].episode.id)
        assertEquals("P1", unplayedWithPodcast[0].podcast.title)
    }

    @Test
    fun getUnplayedEpisodesWithPodcast_excludesQueuedEpisodes() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val episode1 = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, 0, null, false, 0L, null)
        val episode2 = Episode("ep2", "url1", "E2", "D", "A", null, null, 2000L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(episode1, episode2))

        // Queue episode1
        val queueDao = database.queueDao()
        queueDao.updateQueue(listOf(com.yuval.podcasts.data.db.entity.QueueState("ep1", 0)))

        val unplayed = episodeDao.getUnplayedEpisodesWithPodcast().first()

        assertEquals(1, unplayed.size)
        assertEquals("ep2", unplayed[0].episode.id)
        assertEquals(1, episodeDao.getUnplayedEpisodeCount().first())
    }


    @Test
    fun markAllUnplayedAsPlayed_updatesAll() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val unplayedEpisode1 = Episode("ep1", "url1", "E1", "D", "A", null, null, 2000L, 0L, 0, null, false, 123L, null)
        val unplayedEpisode2 = Episode("ep2", "url1", "E2", "D", "A", null, null, 1000L, 0L, 0, null, false, 456L, null)
        
        episodeDao.insertEpisodes(listOf(unplayedEpisode1, unplayedEpisode2))

        val timestampBefore = System.currentTimeMillis()
        episodeDao.markAllUnplayedAsPlayed(timestampBefore)

        val unplayed = episodeDao.getUnplayedEpisodesWithPodcast().first()
        assertEquals(0, unplayed.size)

        val ep1 = episodeDao.getEpisodeById("ep1")
        assertEquals(true, ep1?.isPlayed)
        assertEquals(0L, ep1?.lastPlayedPosition)
        assertEquals(timestampBefore, ep1?.completedAt)

        // Must also verify ep2 was updated — a LIMIT 1 bug in the query would not update ep2
        val ep2 = episodeDao.getEpisodeById("ep2")
        assertEquals(true, ep2?.isPlayed)
        assertEquals(timestampBefore, ep2?.completedAt)
    }


    @Test
    fun getEpisodesForPodcastSync_returnsCorrectList() = runBlocking {
        val podcast = Podcast("url2", "P2", "D2", "I2", "W2")
        podcastDao.insertPodcast(podcast)

        val episode1 = Episode("ep3", "url2", "E3", "D", "A", null, null, 1000L, 0L, 0, null, false, 0L, null)
        val episode2 = Episode("ep4", "url2", "E4", "D", "A", null, null, 2000L, 0L, 0, null, false, 0L, null)
        
        episodeDao.insertEpisodes(listOf(episode1, episode2))

        val episodes = episodeDao.getEpisodesForPodcastSync("url2")
        assertEquals(2, episodes.size)
        // Verify the correct episodes were returned (sorted by pubDate DESC)
        assertEquals("ep4", episodes[0].id)
        assertEquals("E4", episodes[0].title)
        assertEquals("ep3", episodes[1].id)
        assertEquals("E3", episodes[1].title)
    }

    @Test
    fun deleteEpisodesByPodcast_removesOnlyMatchingEpisodes() = runBlocking {
        val podcast1 = Podcast("url1", "P1", "D1", "I1", "W1")
        val podcast2 = Podcast("url2", "P2", "D2", "I2", "W2")
        podcastDao.insertPodcast(podcast1)
        podcastDao.insertPodcast(podcast2)

        val ep1 = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "url2", "E2", "D", "A", null, null, 2000L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1, ep2))

        episodeDao.deleteEpisodesByPodcast("url1")

        val remainingEp1 = episodeDao.getEpisodeById("ep1")
        val remainingEp2 = episodeDao.getEpisodeById("ep2")
        
        org.junit.Assert.assertNull(remainingEp1)
        assertNotNull(remainingEp2)
    }

    @Test
    fun updateDownloadStatusAfterSuccess_updatesOnlyIfMatch() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        // 1. Set up an episode in DOWNLOADING status (1)
        val episodeDownloading = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, DownloadStatus.DOWNLOADING.value, null, false, 0L, null)
        
        // 2. Set up an episode in NOT_DOWNLOADED status (0)
        val episodeNotDownloaded = Episode("ep2", "url1", "E2", "D", "A", null, null, 2000L, 0L, DownloadStatus.NOT_DOWNLOADED.value, null, false, 0L, null)
        
        episodeDao.insertEpisodes(listOf(episodeDownloading, episodeNotDownloaded))

        // 3. Call updateDownloadStatusAfterSuccess for ep1 (which is DOWNLOADING). Should update 1 row.
        val updated1 = episodeDao.updateDownloadStatusAfterSuccess("ep1", DownloadStatus.DOWNLOADED.value, "/path/to/ep1")

        // 4. Call updateDownloadStatusAfterSuccess for ep2 (which is NOT_DOWNLOADED). Should update 0 rows.
        val updated2 = episodeDao.updateDownloadStatusAfterSuccess("ep2", DownloadStatus.DOWNLOADED.value, "/path/to/ep2")

        assertEquals(1, updated1)
        assertEquals(0, updated2)

        val fetchedEp1 = episodeDao.getEpisodeById("ep1")
        val fetchedEp2 = episodeDao.getEpisodeById("ep2")

        assertEquals(DownloadStatus.DOWNLOADED.value, fetchedEp1?.downloadStatus)
        assertEquals("/path/to/ep1", fetchedEp1?.localFilePath)

        assertEquals(DownloadStatus.NOT_DOWNLOADED.value, fetchedEp2?.downloadStatus)
        assertEquals(null, fetchedEp2?.localFilePath)
    }

    @Test
    fun syncNetworkEpisodes_withCollidingGUIDs_savesBoth() = runBlocking {
        val podcast1 = Podcast("url1", "P1", "D1", "I1", "W1")
        val podcast2 = Podcast("url2", "P2", "D2", "I2", "W2")
        podcastDao.insertPodcast(podcast1)
        podcastDao.insertPodcast(podcast2)

        val netEp1 = com.yuval.podcasts.data.db.entity.NetworkEpisode("colliding_id", "url1", "Title1", "Desc", "audio1", null, null, 1000L, 100L)
        val netEp2 = com.yuval.podcasts.data.db.entity.NetworkEpisode("colliding_id", "url2", "Title2", "Desc", "audio2", null, null, 2000L, 100L)

        episodeDao.syncNetworkEpisodes(listOf(netEp1))
        episodeDao.syncNetworkEpisodes(listOf(netEp2))

        val episodes1 = episodeDao.getEpisodesForPodcastSync("url1")
        val episodes2 = episodeDao.getEpisodesForPodcastSync("url2")

        assertEquals(1, episodes1.size)
        assertEquals(1, episodes2.size)
        assertEquals("Title1", episodes1[0].title)
        assertEquals("Title2", episodes2[0].title)
    }

    @Test
    fun getEpisodeWithPodcast_returnsEpisodeAndPodcast() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "https://podcast.art/img.jpg", "W1")
        podcastDao.insertPodcast(podcast)

        val episode = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(episode))

        val result = episodeDao.getEpisodeWithPodcast("ep1")
        assertNotNull(result)
        assertEquals("ep1", result?.episode?.id)
        assertEquals("https://podcast.art/img.jpg", result?.podcast?.imageUrl)
    }

    @Test
    fun syncNetworkEpisodes_multipleFeedsInBatch_preservesLocalStateForEachFeed() = runBlocking {
        val podcast1 = Podcast("url1", "P1", "D1", "I1", "W1")
        val podcast2 = Podcast("url2", "P2", "D2", "I2", "W2")
        podcastDao.insertPodcast(podcast1)
        podcastDao.insertPodcast(podcast2)

        val netEp1 = com.yuval.podcasts.data.db.entity.NetworkEpisode("ep1", "url1", "Title1", "Desc", "audio1", null, null, 1000L, 100L)
        val netEp2 = com.yuval.podcasts.data.db.entity.NetworkEpisode("ep2", "url2", "Title2", "Desc", "audio2", null, null, 2000L, 100L)
        episodeDao.syncNetworkEpisodes(listOf(netEp1, netEp2))

        episodeDao.updatePlaybackStatus("ep1", true, 111L)
        episodeDao.updatePlaybackStatus("ep2", true, 222L)

        // Resync both feeds in a single batch with updated titles
        val updatedNetEp1 = netEp1.copy(title = "Updated Title 1")
        val updatedNetEp2 = netEp2.copy(title = "Updated Title 2")
        val newCount = episodeDao.syncNetworkEpisodes(listOf(updatedNetEp1, updatedNetEp2))

        assertEquals(0, newCount)
        val fetched1 = episodeDao.getEpisodeById("ep1")
        val fetched2 = episodeDao.getEpisodeById("ep2")

        assertEquals("Updated Title 1", fetched1?.title)
        assertEquals(true, fetched1?.isPlayed)
        assertEquals(111L, fetched1?.completedAt)

        assertEquals("Updated Title 2", fetched2?.title)
        assertEquals(true, fetched2?.isPlayed)
        assertEquals(222L, fetched2?.completedAt)
    }

    @Test
    fun markDownloadingIfQueued_updatesOnlyQueuedEpisodes() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val queuedEp = Episode("ep1", "url1", "E1", "D", "A", null, null, 1000L, 0L, DownloadStatus.NOT_DOWNLOADED.value, "/stale/path.mp3", false, 0L, null)
        val unqueuedEp = Episode("ep2", "url1", "E2", "D", "A", null, null, 2000L, 0L, DownloadStatus.NOT_DOWNLOADED.value, "/keep/path.mp3", false, 0L, null)
        episodeDao.insertEpisodes(listOf(queuedEp, unqueuedEp))
        queueDao.updateQueue(listOf(QueueState("ep1", 0)))

        val updatedQueued = episodeDao.markDownloadingIfQueued("ep1")
        val updatedUnqueued = episodeDao.markDownloadingIfQueued("ep2")

        assertEquals(1, updatedQueued)
        assertEquals(0, updatedUnqueued)
        val fetchedQueued = episodeDao.getEpisodeById("ep1")
        val fetchedUnqueued = episodeDao.getEpisodeById("ep2")
        assertEquals(DownloadStatus.DOWNLOADING.value, fetchedQueued?.downloadStatus)
        assertEquals(null, fetchedQueued?.localFilePath)
        assertEquals(DownloadStatus.NOT_DOWNLOADED.value, fetchedUnqueued?.downloadStatus)
        assertEquals("/keep/path.mp3", fetchedUnqueued?.localFilePath)
    }

    @Test
    fun syncNetworkEpisodes_unchangedEpisodes_performsNoDatabaseWrites() = runBlocking {
        val podcast = Podcast("url1", "P1", "D1", "I1", "W1")
        podcastDao.insertPodcast(podcast)

        val networkEp = com.yuval.podcasts.data.db.entity.NetworkEpisode(
            id = "ep1",
            podcastFeedUrl = "url1",
            title = "Title",
            description = "Desc",
            audioUrl = "https://example.com/audio.mp3",
            imageUrl = null,
            episodeWebLink = null,
            pubDate = 1000L,
            duration = 100L
        )
        episodeDao.syncNetworkEpisodes(listOf(networkEp))

        fun readTotalChanges(): Int =
            database.openHelper.writableDatabase.query("SELECT total_changes()").use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

        val changesBeforeResync = readTotalChanges()
        val newCount = episodeDao.syncNetworkEpisodes(listOf(networkEp))
        val changesAfterResync = readTotalChanges()

        assertEquals(0, newCount)
        assertEquals("Unchanged episodes should not trigger DB writes", changesBeforeResync, changesAfterResync)

        val updatedCount = episodeDao.syncNetworkEpisodes(listOf(networkEp.copy(title = "New Title")))
        val changesAfterUpdate = readTotalChanges()

        assertEquals(0, updatedCount)
        assertEquals("Modified episode must trigger DB write", true, changesAfterUpdate > changesAfterResync)
        assertEquals("New Title", episodeDao.getEpisodeById("ep1")?.title)
    }

    @Test
    fun getEpisodesForPodcast_usesCompositeIndexWithoutTempBTree() = runBlocking {
        val details = mutableListOf<String>()
        database.openHelper.writableDatabase
            .query("EXPLAIN QUERY PLAN SELECT * FROM episodes WHERE podcastFeedUrl = 'url1' ORDER BY pubDate DESC")
            .use { cursor ->
                val detailIdx = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    details.add(cursor.getString(detailIdx))
                }
            }

        org.junit.Assert.assertFalse(
            "Query plan must use composite index without temp B-tree sort, got: $details",
            details.any { it.contains("USE TEMP B-TREE", ignoreCase = true) }
        )
    }
}
