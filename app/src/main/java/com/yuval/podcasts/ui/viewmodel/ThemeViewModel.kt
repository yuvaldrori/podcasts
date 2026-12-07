package com.yuval.podcasts.ui.viewmodel

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.material3.ColorScheme
import androidx.core.graphics.scale
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.materialkolor.hct.Hct
import com.materialkolor.scheme.SchemeTonalSpot
import com.materialkolor.score.Score
import com.yuval.podcasts.data.Constants
import com.yuval.podcasts.data.repository.PodcastRepository
import com.yuval.podcasts.di.IoDispatcher
import com.yuval.podcasts.media.PlayerManager
import com.yuval.podcasts.ui.utils.toColorScheme
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.roundToInt

private const val QUANTIZE_SAMPLE_SIZE = 24
private const val QUANTIZE_RGB_5BIT_MASK = 0x00F8F8F8
private const val OPAQUE_ALPHA_MASK = 0xFF shl 24
private const val MIN_PIXEL_ALPHA = 128
private const val SCHEME_CACHE_MAX_SIZE = 64

private data class SchemeCacheKey(
    val imageUrl: String,
    val isDark: Boolean,
    val contrastBucket: Int
)

@HiltViewModel
class ThemeViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val playerManager: PlayerManager,
    private val repository: PodcastRepository,
    private val imageLoader: ImageLoader,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : ViewModel() {

    private val _dynamicColorScheme = MutableStateFlow<ColorScheme?>(null)
    val dynamicColorScheme: StateFlow<ColorScheme?> = _dynamicColorScheme.asStateFlow()

    private val isDarkThemeFlow = MutableStateFlow(
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    )
    @Volatile
    private var currentImageUrl: String? = null
    private val schemeCache = LruCache<SchemeCacheKey, ColorScheme>(SCHEME_CACHE_MAX_SIZE)

    init {
        viewModelScope.launch {
            @OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            val debouncedImageUrlFlow = playerManager.currentMediaId.flatMapLatest { id ->
                if (id == null) flowOf(null) else repository.getEpisodeWithPodcastFlow(id)
            }
                .map { it?.podcast?.imageUrl }
                .distinctUntilChanged()
                .debounce(Constants.DYNAMIC_THEME_DEBOUNCE_MS)

            combine(debouncedImageUrlFlow, isDarkThemeFlow) { podcastImageUrl, isDark ->
                podcastImageUrl to isDark
            }
                .distinctUntilChanged()
                .collectLatest { (podcastImageUrl, isDark) ->
                    currentImageUrl = podcastImageUrl
                    if (podcastImageUrl != null && podcastImageUrl.startsWith("http", ignoreCase = true)) {
                        val contrastLevel = readContrastLevel()
                        val cacheKey = SchemeCacheKey(podcastImageUrl, isDark, contrastBucket(contrastLevel))
                        val cached = schemeCache.get(cacheKey)
                        if (cached != null) {
                            _dynamicColorScheme.value = cached
                        } else {
                            val generated = generateColorScheme(podcastImageUrl, isDark, contrastLevel)
                            if (generated != null) {
                                schemeCache.put(cacheKey, generated)
                            }
                            _dynamicColorScheme.value = generated
                        }
                    } else {
                        _dynamicColorScheme.value = null
                    }
                }
        }
    }

    fun updateThemeMode(isDarkTheme: Boolean) {
        if (isDarkThemeFlow.value != isDarkTheme) {
            isDarkThemeFlow.value = isDarkTheme
            val url = currentImageUrl
            _dynamicColorScheme.value = if (url != null) {
                val contrastBucket = contrastBucket(readContrastLevel())
                schemeCache.get(SchemeCacheKey(url, isDarkTheme, contrastBucket))
            } else {
                null
            }
        }
    }

    private fun readContrastLevel(): Double =
        (context.getSystemService(UiModeManager::class.java)?.contrast ?: 0f)
            .toDouble()
            .coerceIn(-1.0, 1.0)

    private fun contrastBucket(contrastLevel: Double): Int = (contrastLevel * 100.0).roundToInt()

    private suspend fun generateColorScheme(
        imageUrl: String,
        isDarkTheme: Boolean,
        contrastLevel: Double
    ): ColorScheme? {
        val request = ImageRequest.Builder(context)
            .data(imageUrl)
            .size(QUANTIZE_SAMPLE_SIZE)
            .allowHardware(false)
            .build()

        val result = imageLoader.execute(request)
        if (result !is SuccessResult) return null
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap ?: return null
        return withContext(ioDispatcher) {
            extractSeedColor(bitmap)?.let { seedColorArgb ->
                SchemeTonalSpot(Hct.fromInt(seedColorArgb), isDarkTheme, contrastLevel).toColorScheme()
            }
        }
    }

    private fun extractSeedColor(bitmap: Bitmap): Int? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val sampled = if (bitmap.width > QUANTIZE_SAMPLE_SIZE || bitmap.height > QUANTIZE_SAMPLE_SIZE) {
            bitmap.scale(QUANTIZE_SAMPLE_SIZE, QUANTIZE_SAMPLE_SIZE, filter = false)
        } else {
            bitmap
        }
        return try {
            val pixels = IntArray(sampled.width * sampled.height)
            sampled.getPixels(pixels, 0, sampled.width, 0, 0, sampled.width, sampled.height)
            val histogram = HashMap<Int, Int>(pixels.size)
            for (pixel in pixels) {
                if ((pixel ushr 24) < MIN_PIXEL_ALPHA) continue
                val quantized = OPAQUE_ALPHA_MASK or (pixel and QUANTIZE_RGB_5BIT_MASK)
                histogram[quantized] = (histogram[quantized] ?: 0) + 1
            }
            if (histogram.isEmpty()) null else Score.score(histogram).firstOrNull()
        } finally {
            if (sampled !== bitmap) {
                sampled.recycle()
            }
        }
    }
}
