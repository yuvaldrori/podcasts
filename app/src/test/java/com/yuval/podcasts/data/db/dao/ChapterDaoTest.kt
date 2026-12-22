package com.yuval.podcasts.data.db.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.yuval.podcasts.data.db.AppDatabase
import com.yuval.podcasts.data.db.entity.Chapter
import com.yuval.podcasts.data.db.entity.Episode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChapterDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var chapterDao: ChapterDao
    private lateinit var episodeDao: EpisodeDao

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        chapterDao = database.chapterDao()
        episodeDao = database.episodeDao()
    }

    @After
    fun teardown() {
        database.close()
    }

    @Test
    fun deleteChaptersBulk_deletesOnlyTargetedEpisodes() = runBlocking {
        val ep1 = Episode("ep1", "f", "T1", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "f", "T2", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        val ep3 = Episode("ep3", "f", "T3", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1, ep2, ep3))

        // Setup chapters
        chapterDao.insertChapters(listOf(
            Chapter(episodeId = "ep1", title = "C1", startTimeMs = 0),
            Chapter(episodeId = "ep2", title = "C2", startTimeMs = 0),
            Chapter(episodeId = "ep3", title = "C3", startTimeMs = 0)
        ))

        // Bulk delete chapters for ep1 and ep2
        chapterDao.deleteChaptersBulk(listOf("ep1", "ep2"))

        assertEquals(0, chapterDao.getChaptersForEpisode("ep1").first().size)
        assertEquals(0, chapterDao.getChaptersForEpisode("ep2").first().size)
        assertEquals(1, chapterDao.getChaptersForEpisode("ep3").first().size)
    }

    @Test
    fun updateChaptersBulk_replacesOnlyTargetedEpisodesChapters() = runBlocking {
        val ep1 = Episode("ep1", "f", "T1", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "f", "T2", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1, ep2))

        // Initial chapters for both episodes
        chapterDao.insertChapters(
            listOf(
                Chapter(episodeId = "ep1", title = "Old", startTimeMs = 0),
                Chapter(episodeId = "ep2", title = "Keep Me", startTimeMs = 500)
            )
        )

        // Bulk update only ep1
        val newChapters = listOf(Chapter(episodeId = "ep1", title = "New", startTimeMs = 100))
        chapterDao.updateChaptersBulk(listOf("ep1"), newChapters)

        val ep1Results = chapterDao.getChaptersForEpisode("ep1").first()
        assertEquals(1, ep1Results.size)
        assertEquals("New", ep1Results[0].title)
        assertEquals(100L, ep1Results[0].startTimeMs)

        val ep2Results = chapterDao.getChaptersForEpisode("ep2").first()
        assertEquals(1, ep2Results.size)
        assertEquals("Keep Me", ep2Results[0].title)
        assertEquals(500L, ep2Results[0].startTimeMs)
    }

    @Test
    fun deleteChaptersByPodcast_deletesOnlyTargetPodcastChapters() = runBlocking {
        val ep1 = Episode("ep1", "feed1", "T1", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "feed2", "T2", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1, ep2))

        chapterDao.insertChapters(
            listOf(
                Chapter(episodeId = "ep1", title = "C1", startTimeMs = 0),
                Chapter(episodeId = "ep2", title = "C2", startTimeMs = 0)
            )
        )

        chapterDao.deleteChaptersByPodcast("feed1")

        assertEquals(0, chapterDao.getChaptersForEpisode("ep1").first().size)
        assertEquals(1, chapterDao.getChaptersForEpisode("ep2").first().size)
    }

    @Test
    fun updateChaptersBulk_withOverThousandEpisodes_chunksDeletesAndHandlesEmptyChapters() = runBlocking {
        val episodeIds = (0 until 1050).map { "ep_$it" }
        val episodes = episodeIds.map { id ->
            Episode(id, "feed1", "Title $id", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        }
        val otherEpisode = Episode("other_ep", "feed2", "Other", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(episodes + otherEpisode)

        chapterDao.insertChapters(
            listOf(
                Chapter(episodeId = "ep_0", title = "First", startTimeMs = 0),
                Chapter(episodeId = "ep_500", title = "Middle", startTimeMs = 100),
                Chapter(episodeId = "ep_1049", title = "Last", startTimeMs = 200),
                Chapter(episodeId = "other_ep", title = "Keep", startTimeMs = 300)
            )
        )

        chapterDao.updateChaptersBulk(episodeIds, emptyList())

        assertEquals(0, chapterDao.getChaptersForEpisode("ep_0").first().size)
        assertEquals(0, chapterDao.getChaptersForEpisode("ep_500").first().size)
        assertEquals(0, chapterDao.getChaptersForEpisode("ep_1049").first().size)
        assertEquals(1, chapterDao.getChaptersForEpisode("other_ep").first().size)
    }

    @Test
    fun updateChaptersBulk_skipsWritesWhenChaptersUnchanged() = runBlocking {
        val ep1 = Episode("ep1", "f", "T1", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "f", "T2", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1, ep2))

        chapterDao.insertChapters(
            listOf(
                Chapter(episodeId = "ep1", title = "Intro", startTimeMs = 0),
                Chapter(episodeId = "ep1", title = "Topic", startTimeMs = 1000, url = "https://example.com"),
                Chapter(episodeId = "ep2", title = "Keep", startTimeMs = 500)
            )
        )

        val initialEp1Ids = chapterDao.getChaptersForEpisode("ep1").first().map { it.id }
        val initialEp2Ids = chapterDao.getChaptersForEpisode("ep2").first().map { it.id }

        // Pass identical content with ep1 chapters in reverse order (id = 0L)
        chapterDao.updateChaptersBulk(
            listOf("ep1", "ep2"),
            listOf(
                Chapter(episodeId = "ep1", title = "Topic", startTimeMs = 1000, url = "https://example.com"),
                Chapter(episodeId = "ep1", title = "Intro", startTimeMs = 0),
                Chapter(episodeId = "ep2", title = "Keep", startTimeMs = 500)
            )
        )

        assertEquals(initialEp1Ids, chapterDao.getChaptersForEpisode("ep1").first().map { it.id })
        assertEquals(initialEp2Ids, chapterDao.getChaptersForEpisode("ep2").first().map { it.id })

        // Now modify only ep1's chapter; ep2's row ID must remain unchanged
        chapterDao.updateChaptersBulk(
            listOf("ep1", "ep2"),
            listOf(
                Chapter(episodeId = "ep1", title = "Intro Updated", startTimeMs = 0),
                Chapter(episodeId = "ep1", title = "Topic", startTimeMs = 1000, url = "https://example.com"),
                Chapter(episodeId = "ep2", title = "Keep", startTimeMs = 500)
            )
        )

        val updatedEp1 = chapterDao.getChaptersForEpisode("ep1").first()
        assertEquals("Intro Updated", updatedEp1[0].title)
        assertEquals(initialEp2Ids, chapterDao.getChaptersForEpisode("ep2").first().map { it.id })
    }

    @Test
    fun updateChaptersBulk_skipsWritesWhenBothExistingAndIncomingAreEmpty() = runBlocking {
        val ep1 = Episode("ep1", "f", "T1", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        val ep2 = Episode("ep2", "f", "T2", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1, ep2))

        val spyDao = io.mockk.spyk(chapterDao)
        spyDao.updateChaptersBulk(listOf("ep1"), emptyList())
        spyDao.updateChaptersBulk(emptyList(), emptyList())

        assertEquals(0, chapterDao.getChaptersForEpisode("ep1").first().size)
        io.mockk.coVerify(exactly = 0) { spyDao.deleteChaptersBulk(any()) }
        io.mockk.coVerify(exactly = 0) { spyDao.insertChapters(any()) }

        // Positive control verifying the spy intercepts Room DAO calls
        chapterDao.insertChapters(listOf(Chapter(episodeId = "ep2", title = "Existing", startTimeMs = 0)))
        spyDao.updateChaptersBulk(listOf("ep2"), emptyList())
        io.mockk.coVerify(exactly = 1) { spyDao.deleteChaptersBulk(listOf("ep2")) }
        assertEquals(0, chapterDao.getChaptersForEpisode("ep2").first().size)
    }

    @Test
    fun updateChaptersBulk_handlesNullVsEmptyUrlWithoutSpuriousRewrite() = runBlocking {
        val ep1 = Episode("ep1", "f", "T1", "D", "A", null, null, 0L, 0L, 0, null, false, 0L, null)
        episodeDao.insertEpisodes(listOf(ep1))

        chapterDao.insertChapters(
            listOf(
                Chapter(episodeId = "ep1", title = "Dup", startTimeMs = 1000, url = null),
                Chapter(episodeId = "ep1", title = "Dup", startTimeMs = 1000, url = "")
            )
        )
        val initialIds = chapterDao.getChaptersForEpisode("ep1").first().map { it.id }

        chapterDao.updateChaptersBulk(
            listOf("ep1"),
            listOf(
                Chapter(episodeId = "ep1", title = "Dup", startTimeMs = 1000, url = ""),
                Chapter(episodeId = "ep1", title = "Dup", startTimeMs = 1000, url = null)
            )
        )

        assertEquals(initialIds, chapterDao.getChaptersForEpisode("ep1").first().map { it.id })
    }
}
