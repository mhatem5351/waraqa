package app.waraqa.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import app.waraqa.core.Quad
import app.waraqa.imaging.Imaging
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

internal data class SavedImage(val widthPx: Int, val heightPx: Int)

/**
 * A captured JPEG as the camera delivered it: encoded sensor-oriented pixels, the crop of the shared
 * viewport, and how far it must turn to be upright. Pixels are made upright rather than flagged in
 * EXIF because the PDF writer embeds these bytes directly and PDF has no EXIF orientation.
 *
 * @param cameraRotationDegrees the rotation the camera reported, which its EXIF tag also states.
 * @param extraRotationDegrees further rotation because of how the phone was held.
 */
internal class RawStill(
    val jpeg: ByteArray,
    val bufferWidth: Int,
    val bufferHeight: Int,
    val crop: Rect,
    val cameraRotationDegrees: Int,
    val extraRotationDegrees: Int = 0,
) {
    val rotationDegrees: Int get() = (cameraRotationDegrees + extraRotationDegrees) % 360

    /**
     * The bytes can be kept as they are only if the camera itself said no rotation. When the two
     * rotations merely cancel out, the bytes still carry an EXIF tag that would turn the page sideways.
     */
    val isAlreadyFinal: Boolean
        get() = cameraRotationDegrees == 0 && extraRotationDegrees == 0 &&
            crop.left == 0 && crop.top == 0 && crop.right >= bufferWidth && crop.bottom >= bufferHeight
}

internal object StillProcessor {
    private const val SAVE_QUALITY = 95
    private const val THUMB_QUALITY_SOURCE_LONG_SIDE = 480

    /**
     * Writes an upright, viewport-cropped JPEG atomically: the target appears only when complete.
     * Blocking and memory-heavy (two 12 MP bitmaps at the peak), so run one at a time off the main thread.
     */
    fun save(still: RawStill, target: File): SavedImage {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            val saved = if (still.isAlreadyFinal) {
                FileOutputStream(temp).use { it.write(still.jpeg) }
                readSize(still.jpeg)
            } else {
                val upright = decodeUpright(still, sampleSize = 1)
                try {
                    FileOutputStream(temp).use { out ->
                        check(upright.compress(Bitmap.CompressFormat.JPEG, SAVE_QUALITY, out)) { "JPEG encode failed" }
                    }
                    SavedImage(upright.width, upright.height)
                } finally {
                    upright.recycle()
                }
            }
            check(temp.renameTo(target)) { "Could not move ${temp.name} into place" }
            return saved
        } finally {
            temp.delete()
        }
    }

    /** A small upright page image, rectified by [quad] when the native warp is available. */
    fun thumbnail(still: RawStill, quad: Quad?, longSide: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(still.jpeg, 0, still.jpeg.size, options)
        var sample = 1
        val sourceLong = max(options.outWidth, options.outHeight)
        while (sourceLong / (sample * 2) >= THUMB_QUALITY_SOURCE_LONG_SIDE) sample *= 2
        val upright = decodeUpright(still, sample)
        return shrink(rectify(upright, quad), longSide)
    }

    /** Rectifies [source] if possible, recycling it when a new bitmap replaces it. */
    fun rectify(source: Bitmap, quad: Quad?): Bitmap {
        if (quad == null) return source
        return try {
            val warped = Imaging.warp(source, quad)
            source.recycle()
            warped
        } catch (_: Throwable) {
            source // A missing rectified thumbnail is cosmetic; the raw frame works too.
        }
    }

    private fun shrink(source: Bitmap, longSide: Int): Bitmap {
        val scale = longSide.toFloat() / max(source.width, source.height)
        if (scale >= 1f) return source
        val w = (source.width * scale).toInt().coerceAtLeast(1)
        val h = (source.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, w, h, true)
        if (scaled !== source) source.recycle()
        return scaled
    }

    private fun readSize(jpeg: ByteArray): SavedImage {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        return SavedImage(options.outWidth, options.outHeight)
    }

    private fun decodeUpright(still: RawStill, sampleSize: Int): Bitmap {
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(still.jpeg, 0, still.jpeg.size, options)
            ?: throw IllegalArgumentException("Could not decode the captured JPEG")
        // The crop is in buffer pixels, and the decoded size may differ from the buffer size.
        val sx = decoded.width.toFloat() / still.bufferWidth
        val sy = decoded.height.toFloat() / still.bufferHeight
        val left = (still.crop.left * sx).toInt().coerceIn(0, decoded.width - 1)
        val top = (still.crop.top * sy).toInt().coerceIn(0, decoded.height - 1)
        val width = (still.crop.width() * sx).toInt().coerceIn(1, decoded.width - left)
        val height = (still.crop.height() * sy).toInt().coerceIn(1, decoded.height - top)
        val matrix = Matrix().apply { postRotate(still.rotationDegrees.toFloat()) }
        val upright = Bitmap.createBitmap(decoded, left, top, width, height, matrix, false)
        if (upright !== decoded) decoded.recycle()
        return upright
    }
}
