package com.yuval.podcasts.utils

import android.content.Context
import com.yuval.podcasts.data.Constants
import java.io.File
import java.util.Locale

object StorageUtils {
    /**
     * Returns the directory where podcast audio files are stored.
     */
    fun getDownloadsDir(context: Context): File {
        return File(context.filesDir, Constants.DOWNLOAD_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
    }

    internal fun inferFileExtension(audioUrl: String?): String {
        if (audioUrl.isNullOrBlank()) return "mp3"
        val cleanPath = audioUrl.trim().substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            cleanPath.endsWith(".m4a") || cleanPath.endsWith(".mp4") -> "m4a"
            cleanPath.endsWith(".aac") -> "aac"
            cleanPath.endsWith(".ogg") || cleanPath.endsWith(".oga") -> "ogg"
            cleanPath.endsWith(".opus") -> "opus"
            cleanPath.endsWith(".wav") -> "wav"
            cleanPath.endsWith(".flac") -> "flac"
            else -> "mp3"
        }
    }

    /**
     * Generates a consistent file name for a podcast episode.
     * Uses SHA-1 hex to minimize collision risk and preserves supported audio extensions.
     */
    fun getFileName(episodeId: String, audioUrl: String? = null): String {
        val ext = inferFileExtension(audioUrl)
        return try {
            val hash = java.security.MessageDigest.getInstance("SHA-1")
                .digest(episodeId.toByteArray())
                .joinToString("") { "%02x".format(it) }
            "episode_${hash}.$ext"
        } catch (e: Exception) {
            "episode_${episodeId.hashCode()}.$ext"
        }
    }

    /**
     * Returns the [File] object for a specific episode ID.
     */
    fun getFileForEpisode(context: Context, episodeId: String, audioUrl: String? = null): File {
        return File(getDownloadsDir(context), getFileName(episodeId, audioUrl))
    }
}
