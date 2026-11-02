package app.waraqa.designsystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.max

/** A small file-to-bitmap loader: an LRU of decoded images plus sampled decoding off the main thread. */
object ImageLoader {
    private class Entry(val bitmap: ImageBitmap, val fileStamp: Long, val bytes: Int, val fullSize: Boolean)

    private val maxBytes = minOf(96L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 3).toInt()

    private val cache = object : LruCache<String, Entry>(maxBytes) {
        override fun sizeOf(key: String, value: Entry): Int = value.bytes
    }

    // A fast fling through the grid must not queue dozens of concurrent decodes.
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(3)

    /** Whatever is cached for [key], regardless of the file's age. Safe on the main thread. */
    fun peek(key: String): ImageBitmap? = cache.get(key)?.bitmap

    /**
     * Decodes [file] so that its long side is at least [targetPx], reusing the cached copy when the
     * file is unchanged. Returns null if the file is unreadable.
     */
    suspend fun load(key: String, file: File, targetPx: Int): ImageBitmap? = withContext(decodeDispatcher) {
        val stamp = file.lastModified()
        cache.get(key)
            ?.takeIf { it.fileStamp == stamp && (it.fullSize || max(it.bitmap.width, it.bitmap.height) >= targetPx) }
            ?.let { return@withContext it.bitmap }
        coroutineContext.ensureActive()
        val bitmap = decodeSampled(file, targetPx) ?: return@withContext null
        val fullSize = max(bitmap.width, bitmap.height) >= sourceLongSide(file)
        bitmap.asImageBitmap().also { cache.put(key, Entry(it, stamp, bitmap.allocationByteCount, fullSize)) }
    }

    private fun sourceLongSide(file: File): Int {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        return max(bounds.outWidth, bounds.outHeight)
    }

    /**
     * Sampled decode. Hardware bitmaps skip the texture upload on first draw, which is where scroll
     * jank usually comes from, but they can't be read back: use [software] for pixel access.
     */
    fun decodeSampled(file: File, targetPx: Int, software: Boolean = false): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(max(bounds.outWidth, bounds.outHeight), targetPx)
            inPreferredConfig = if (software) Bitmap.Config.ARGB_8888 else Bitmap.Config.HARDWARE
        }
        return try {
            BitmapFactory.decodeFile(file.path, options)
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

/** The largest power of two that still leaves the long side at least [targetPx]. */
internal fun sampleSizeFor(longSide: Int, targetPx: Int): Int {
    var sample = 1
    while (longSide / (sample * 2) >= targetPx) sample *= 2
    return sample
}

@Immutable
data class LoadedImage(val bitmap: ImageBitmap?, val failed: Boolean, val fromMemory: Boolean)

/**
 * Loads an image for [key]. A new [revision] re-checks the file without blanking what's on screen,
 * so a re-render swaps in place.
 *
 * @param file returns the file to decode; may do slow work such as rendering it. Null means failure.
 */
@Composable
fun rememberLoadedImage(
    key: String,
    revision: Any?,
    targetPx: Int,
    file: suspend () -> File?,
): State<LoadedImage> {
    val cached = remember(key) { ImageLoader.peek(key) }
    return produceState(LoadedImage(cached, failed = false, fromMemory = cached != null), key, revision, targetPx) {
        if (cached != null && value.bitmap !== cached) value = LoadedImage(cached, failed = false, fromMemory = true)
        try {
            val source = file()
            val decoded = source?.let { ImageLoader.load(key, it, targetPx) }
            value = when {
                decoded != null -> LoadedImage(decoded, failed = false, fromMemory = decoded === cached)
                else -> value.copy(failed = true)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            value = value.copy(failed = true)
        }
    }
}

/** A file-backed image that fades in unless it was already in memory. */
@Composable
fun CachedImage(
    key: String,
    revision: Any?,
    targetPx: Int,
    file: suspend () -> File?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    failure: @Composable BoxScope.() -> Unit = {},
) {
    val state = rememberLoadedImage(key, revision, targetPx, file).value
    Box(modifier) {
        val bitmap = state.bitmap
        if (bitmap != null) {
            val fade = remember { Animatable(if (state.fromMemory) 1f else 0f) }
            LaunchedEffect(Unit) { fade.animateTo(1f, tween(180)) }
            Image(
                bitmap = bitmap,
                contentDescription = contentDescription,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = fade.value },
                contentScale = contentScale,
                filterQuality = FilterQuality.Medium,
            )
        } else if (state.failed) {
            failure()
        }
    }
}
