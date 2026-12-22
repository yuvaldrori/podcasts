package com.yuval.podcasts.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import com.yuval.podcasts.data.db.entity.DownloadStatus
import com.yuval.podcasts.data.db.entity.NetworkEpisode
import com.yuval.podcasts.data.db.entity.Episode
import com.yuval.podcasts.data.db.entity.EpisodeWithPodcast
import kotlinx.coroutines.flow.Flow

@Dao
interface EpisodeDao {
    @Query("SELECT * FROM episodes WHERE podcastFeedUrl = :feedUrl ORDER BY pubDate DESC")
    fun getEpisodesForPodcast(feedUrl: String): Flow<List<Episode>>

    @Transaction
    @Query("""
        SELECT * FROM episodes 
        WHERE isPlayed = 0 
        AND id NOT IN (SELECT episodeId FROM queue) 
        ORDER BY pubDate DESC 
        LIMIT :limit
    """)
    fun getUnplayedEpisodesWithPodcast(limit: Int = com.yuval.podcasts.data.Constants.UNPLAYED_EPISODES_LIMIT): Flow<List<EpisodeWithPodcast>>

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT 1 FROM episodes 
            WHERE isPlayed = 0 
            AND id NOT IN (SELECT episodeId FROM queue) 
            LIMIT :limit
        )
    """)
    fun getUnplayedEpisodeCount(limit: Int = com.yuval.podcasts.data.Constants.UNPLAYED_EPISODES_LIMIT): Flow<Int>

    @Upsert
    suspend fun upsertEpisodes(episodes: List<Episode>)

    @Transaction
    suspend fun syncNetworkEpisodes(episodes: List<NetworkEpisode>): Int {
        if (episodes.isEmpty()) return 0
        
        val episodesByFeed = episodes.groupBy { it.podcastFeedUrl }
        var newEpisodesCount = 0
        val episodesToUpsert = mutableListOf<Episode>()

        for ((feedUrl, feedEpisodes) in episodesByFeed) {
            val existingEpisodes = getEpisodesForPodcastSync(feedUrl).associateBy { it.id }
            for (networkEp in feedEpisodes) {
                val existing = existingEpisodes[networkEp.id]
                if (existing == null) {
                    newEpisodesCount++
                }
                val merged = networkEp.mergeWithLocal(existing)
                if (merged != existing) {
                    episodesToUpsert.add(merged)
                }
            }
        }

        if (episodesToUpsert.isNotEmpty()) {
            upsertEpisodes(episodesToUpsert)
        }
        return newEpisodesCount
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEpisodes(episodes: List<Episode>)

    @Query("SELECT * FROM episodes WHERE podcastFeedUrl = :feedUrl ORDER BY pubDate DESC")
    suspend fun getEpisodesForPodcastSync(feedUrl: String): List<Episode>

    @Query("DELETE FROM episodes WHERE podcastFeedUrl = :feedUrl")
    suspend fun deleteEpisodesByPodcast(feedUrl: String)

    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun getEpisodeById(id: String): Episode?

    @Query("SELECT * FROM episodes WHERE id = :id")
    fun getEpisodeByIdFlow(id: String): Flow<Episode?>

    @Transaction
    @Query("SELECT * FROM episodes WHERE id = :id")
    fun getEpisodeWithPodcastFlow(id: String): Flow<EpisodeWithPodcast?>

    @Transaction
    @Query("SELECT * FROM episodes WHERE id = :id")
    suspend fun getEpisodeWithPodcast(id: String): EpisodeWithPodcast?

    /** Marks a queued episode as downloading; returns 0 if the episode is no longer in the queue. */
    @Query("UPDATE episodes SET downloadStatus = :status, localFilePath = NULL WHERE id = :id AND id IN (SELECT episodeId FROM queue)")
    suspend fun markDownloadingIfQueued(
        id: String,
        status: Int = DownloadStatus.DOWNLOADING.value
    ): Int

    @Query("UPDATE episodes SET downloadStatus = :status, localFilePath = :path WHERE id = :id")
    suspend fun updateDownloadStatus(id: String, status: Int, path: String?)

    @Query("UPDATE episodes SET downloadStatus = :status, localFilePath = :path WHERE id = :id AND downloadStatus = :expectedStatus")
    suspend fun updateDownloadStatusAfterSuccess(id: String, status: Int, path: String?, expectedStatus: Int = DownloadStatus.DOWNLOADING.value): Int

    @Query("UPDATE episodes SET isPlayed = :isPlayed, completedAt = :completedAt WHERE id = :id")
    suspend fun updatePlaybackStatus(id: String, isPlayed: Boolean, completedAt: Long? = null)

    /** Marks an episode played and resets its resume position in a single atomic update. */
    @Query("UPDATE episodes SET isPlayed = 1, completedAt = :completedAt, lastPlayedPosition = 0 WHERE id = :id")
    suspend fun markPlayedAndResetPosition(id: String, completedAt: Long)

    @Query("UPDATE episodes SET lastPlayedPosition = :position WHERE id = :id")
    suspend fun updateLastPlayedPosition(id: String, position: Long)

    @Query("UPDATE episodes SET isPlayed = 1, completedAt = :completedAt, lastPlayedPosition = 0 WHERE isPlayed = 0 AND id NOT IN (SELECT episodeId FROM queue)")
    suspend fun markAllUnplayedAsPlayed(completedAt: Long)

    @Query("SELECT * FROM episodes WHERE downloadStatus IN (:downloading, :downloaded)")
    suspend fun getDownloadedOrDownloadingEpisodes(
        downloading: Int = DownloadStatus.DOWNLOADING.value,
        downloaded: Int = DownloadStatus.DOWNLOADED.value
    ): List<Episode>
}
