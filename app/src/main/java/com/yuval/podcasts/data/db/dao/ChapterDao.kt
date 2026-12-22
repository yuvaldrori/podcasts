package com.yuval.podcasts.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.yuval.podcasts.data.db.entity.Chapter
import kotlinx.coroutines.flow.Flow

@Dao
interface ChapterDao {
    @Query("SELECT * FROM chapters WHERE episodeId = :episodeId ORDER BY startTimeMs ASC")
    fun getChaptersForEpisode(episodeId: String): Flow<List<Chapter>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChapters(chapters: List<Chapter>)

    @Query("DELETE FROM chapters WHERE episodeId IN (:episodeIds)")
    suspend fun deleteChaptersBulk(episodeIds: List<String>)

    @Query("DELETE FROM chapters WHERE episodeId IN (SELECT id FROM episodes WHERE podcastFeedUrl = :feedUrl)")
    suspend fun deleteChaptersByPodcast(feedUrl: String)

    @Transaction
    suspend fun updateChaptersBulk(episodeIds: List<String>, chapters: List<Chapter>) {
        episodeIds.chunked(DELETE_CHUNK_SIZE).forEach { chunk ->
            deleteChaptersBulk(chunk)
        }
        if (chapters.isNotEmpty()) {
            insertChapters(chapters)
        }
    }

    companion object {
        private const val DELETE_CHUNK_SIZE = 500
    }
}
