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

    @Query("SELECT * FROM chapters WHERE episodeId IN (:episodeIds)")
    suspend fun getChaptersForEpisodesChunkSync(episodeIds: List<String>): List<Chapter>

    @Query("DELETE FROM chapters WHERE episodeId IN (:episodeIds)")
    suspend fun deleteChaptersBulk(episodeIds: List<String>)

    @Query("DELETE FROM chapters WHERE episodeId IN (SELECT id FROM episodes WHERE podcastFeedUrl = :feedUrl)")
    suspend fun deleteChaptersByPodcast(feedUrl: String)

    @Transaction
    suspend fun updateChaptersBulk(episodeIds: List<String>, chapters: List<Chapter>) {
        if (episodeIds.isEmpty()) return
        val distinctEpisodeIds = episodeIds.distinct()
        val existingByEpisode = distinctEpisodeIds
            .chunked(QUERY_CHUNK_SIZE)
            .flatMap { chunk -> getChaptersForEpisodesChunkSync(chunk) }
            .groupBy { it.episodeId }
        val incomingByEpisode = chapters.groupBy { it.episodeId }

        val changedEpisodeIds = distinctEpisodeIds.filter { episodeId ->
            normalizeChapters(existingByEpisode[episodeId]) != normalizeChapters(incomingByEpisode[episodeId])
        }
        if (changedEpisodeIds.isEmpty()) return

        val episodeIdsToDelete = changedEpisodeIds.filter { it in existingByEpisode }
        episodeIdsToDelete.chunked(QUERY_CHUNK_SIZE).forEach { chunk ->
            deleteChaptersBulk(chunk)
        }
        val chaptersToInsert = changedEpisodeIds.flatMap { incomingByEpisode[it].orEmpty() }
        if (chaptersToInsert.isNotEmpty()) {
            insertChapters(chaptersToInsert)
        }
    }

    companion object {
        private const val QUERY_CHUNK_SIZE = 500
        private val CHAPTER_CONTENT_COMPARATOR = compareBy<Chapter>(
            { it.startTimeMs },
            { it.title },
            { it.url },
            { it.imageUrl }
        )

        private fun normalizeChapters(chapters: List<Chapter>?): List<Chapter> {
            if (chapters.isNullOrEmpty()) return emptyList()
            return chapters.map { it.copy(id = 0L) }.sortedWith(CHAPTER_CONTENT_COMPARATOR)
        }
    }
}
