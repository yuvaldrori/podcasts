package com.yuval.podcasts.media

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yuval.podcasts.data.db.entity.Episode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class MediaItemMapperTest {

    @Test
    fun testFromEpisodeWithLocalFileExists() {
        val tempFile = java.io.File.createTempFile("temp_audio", ".mp3").apply { deleteOnExit() }
        val episode = Episode(
            id = "test-id",
            podcastFeedUrl = "https://feed.url",
            title = "Test Episode",
            description = "Description",
            audioUrl = "https://audio.url",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = "https://image.url",
            localFilePath = tempFile.absolutePath,
            downloadStatus = 2
        )

        val mediaItem = MediaItemMapper.fromEpisode(episode)
        
        assertNotNull(mediaItem)
        assertEquals("test-id", mediaItem?.mediaId)
        assertEquals(tempFile.absolutePath, mediaItem?.requestMetadata?.mediaUri?.toString() ?: mediaItem?.localConfiguration?.uri?.toString())
        assertEquals("Test Episode", mediaItem?.mediaMetadata?.title)
        assertEquals("https://feed.url", mediaItem?.mediaMetadata?.artist)
        assertEquals("https://image.url", mediaItem?.mediaMetadata?.artworkUri?.toString())
        
        tempFile.delete()
    }

    @Test
    fun testFromEpisodeWithLocalFileMissingFallback() {
        val episode = Episode(
            id = "test-id",
            podcastFeedUrl = "https://feed.url",
            title = "Test Episode",
            description = "Description",
            audioUrl = "https://audio.url",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = "https://image.url",
            localFilePath = "/nonexistent/path/audio.mp3",
            downloadStatus = 2
        )

        val mediaItem = MediaItemMapper.fromEpisode(episode)
        
        assertNotNull(mediaItem)
        assertEquals("test-id", mediaItem?.mediaId)
        assertEquals("https://audio.url", mediaItem?.requestMetadata?.mediaUri?.toString() ?: mediaItem?.localConfiguration?.uri?.toString())
    }

    @Test
    fun testFromEpisodeNoLocalFileAndDefaultMetadataFallbacks() {
        val episode = Episode(
            id = "test-id",
            podcastFeedUrl = "https://feed.url",
            title = "Test Episode",
            description = "Description",
            audioUrl = "https://audio.url",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = null,
            localFilePath = null,
            downloadStatus = 0
        )

        val mediaItem = MediaItemMapper.fromEpisode(episode)
        
        assertNotNull(mediaItem)
        assertEquals("test-id", mediaItem?.mediaId)
        assertEquals("https://audio.url", mediaItem?.requestMetadata?.mediaUri?.toString() ?: mediaItem?.localConfiguration?.uri?.toString())
        assertEquals(null, mediaItem?.mediaMetadata?.artworkUri)
        assertEquals("Test Episode", mediaItem?.mediaMetadata?.title)
        assertEquals("https://feed.url", mediaItem?.mediaMetadata?.artist)
        assertEquals(null, mediaItem?.mediaMetadata?.albumTitle)
    }

    @Test
    fun testFromEpisodeWithFallbackToPodcastArtwork() {
        val episode = Episode(
            id = "test-id",
            podcastFeedUrl = "https://feed.url",
            title = "Test Episode",
            description = "Description",
            audioUrl = "https://audio.url",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = null,
            localFilePath = null,
            downloadStatus = 0
        )

        val mediaItem = MediaItemMapper.fromEpisode(episode, podcastImageUrl = "https://podcast.image.url")
        
        assertNotNull(mediaItem)
        assertEquals("test-id", mediaItem?.mediaId)
        assertEquals("https://podcast.image.url", mediaItem?.mediaMetadata?.artworkUri?.toString())
    }

    @Test
    fun testFromEpisodeEpisodeArtworkTakesPrecedenceOverPodcastArtwork() {
        val episode = Episode(
            id = "test-id",
            podcastFeedUrl = "https://feed.url",
            title = "Test Episode",
            description = "Description",
            audioUrl = "https://audio.url",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = "https://episode.image.url",
            localFilePath = null,
            downloadStatus = 0
        )

        val mediaItem = MediaItemMapper.fromEpisode(episode, podcastImageUrl = "https://podcast.image.url")
        
        assertNotNull(mediaItem)
        assertEquals("test-id", mediaItem?.mediaId)
        assertEquals("https://episode.image.url", mediaItem?.mediaMetadata?.artworkUri?.toString())
    }

    @Test
    fun testFromEpisodeWithPodcastTitle() {
        val episode = Episode(
            id = "test-id",
            podcastFeedUrl = "https://feed.url",
            title = "Test Episode",
            description = "Description",
            audioUrl = "https://audio.url",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = null,
            localFilePath = null,
            downloadStatus = 0
        )

        val mediaItem = MediaItemMapper.fromEpisode(
            episode,
            podcastImageUrl = "https://podcast.image.url",
            podcastTitle = "My Favorite Podcast"
        )
        
        assertNotNull(mediaItem)
        assertEquals("test-id", mediaItem?.mediaId)
        assertEquals("Test Episode", mediaItem?.mediaMetadata?.title)
        assertEquals("My Favorite Podcast", mediaItem?.mediaMetadata?.artist)
        assertEquals("My Favorite Podcast", mediaItem?.mediaMetadata?.albumTitle)
        assertEquals("https://podcast.image.url", mediaItem?.mediaMetadata?.artworkUri?.toString())
    }

    @Test
    fun testInferAudioMimeTypeRecognizesNonDefaultAudioExtensions() {
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_MP4, MediaItemMapper.inferAudioMimeType("https://cdn.example.com/ep.m4a?token=123"))
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_AAC, MediaItemMapper.inferAudioMimeType("https://cdn.example.com/ep.aac"))
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_OGG, MediaItemMapper.inferAudioMimeType("https://cdn.example.com/ep.ogg"))
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_WAV, MediaItemMapper.inferAudioMimeType("https://cdn.example.com/ep.wav"))
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_FLAC, MediaItemMapper.inferAudioMimeType("https://cdn.example.com/ep.flac"))
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_MPEG, MediaItemMapper.inferAudioMimeType("https://cdn.example.com/ep.unknown"))
    }

    @Test
    fun testFromEpisodePopulatesRemoteAudioUrlExtraAndMimeTypeAndPodcastEpisodeMediaType() {
        val tempFile = java.io.File.createTempFile("temp_cast_audio", ".m4a").apply { deleteOnExit() }
        try {
            val episode = Episode(
                id = "cast-ep-id",
                podcastFeedUrl = "https://feed.url",
                title = "Cast Episode",
                description = "Description",
                audioUrl = "https://cdn.example.com/cast_episode.m4a",
                pubDate = 123456789L,
                duration = 3600L,
                imageUrl = "https://image.url",
                localFilePath = tempFile.absolutePath,
                downloadStatus = 2
            )

            val mediaItem = MediaItemMapper.fromEpisode(episode)

            assertNotNull(mediaItem)
            assertEquals(tempFile.absolutePath, mediaItem?.localConfiguration?.uri?.toString())
            assertEquals(
                "https://cdn.example.com/cast_episode.m4a",
                mediaItem?.mediaMetadata?.extras?.getString(com.yuval.podcasts.data.Constants.EXTRA_REMOTE_AUDIO_URL)
            )
            assertEquals(
                androidx.media3.common.MimeTypes.AUDIO_MP4,
                mediaItem?.localConfiguration?.mimeType
            )
            assertEquals(
                androidx.media3.common.MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
                mediaItem?.mediaMetadata?.mediaType
            )
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testFromEpisodeWithBlankArtworkUrlReturnsNullArtworkUri() {
        val episode = Episode(
            id = "blank-art-id",
            podcastFeedUrl = "https://feed.url",
            title = "Blank Art Episode",
            description = "Description",
            audioUrl = "https://audio.url/ep.mp3",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = null,
            localFilePath = null,
            downloadStatus = 0
        )

        assertEquals(null, MediaItemMapper.fromEpisode(episode, podcastImageUrl = "")?.mediaMetadata?.artworkUri)
        assertEquals(null, MediaItemMapper.fromEpisode(episode, podcastImageUrl = "   ")?.mediaMetadata?.artworkUri)
    }

    @Test
    fun testFromEpisodeWithBlankEpisodeArtworkFallsBackToPodcastArtwork() {
        val episode = Episode(
            id = "blank-ep-art-id",
            podcastFeedUrl = "https://feed.url",
            title = "Blank Episode Art",
            description = "Description",
            audioUrl = "https://audio.url/ep.mp3",
            pubDate = 123456789L,
            duration = 3600L,
            imageUrl = "",
            localFilePath = null,
            downloadStatus = 0
        )

        assertEquals(
            "https://podcast.image.url",
            MediaItemMapper.fromEpisode(episode, podcastImageUrl = "https://podcast.image.url")?.mediaMetadata?.artworkUri?.toString()
        )
        assertEquals(
            "https://podcast.image.url",
            MediaItemMapper.fromEpisode(episode.copy(imageUrl = "   "), podcastImageUrl = "https://podcast.image.url")?.mediaMetadata?.artworkUri?.toString()
        )
    }
}

