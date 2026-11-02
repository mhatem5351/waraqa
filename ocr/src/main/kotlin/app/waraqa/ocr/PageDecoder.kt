package app.waraqa.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.io.IOException

/**
 * Decoded pixel budget. A 12 MP page must stay at full size whatever its shape, and sampling halves each side, so
 * the smallest result of sampling a page just over this budget is 5 MP, still more than OCR needs.
 */
private const val MAX_DECODED_PIXELS = 20_000_000L

/** Decodes pages into a reused bitmap, because a 12 MP ARGB page is 48 MB. */
internal class PageDecoder {
    private var pageBitmap: Bitmap? = null
    private var scaledBitmap: Bitmap? = null
    private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun decode(path: String): PagePixels {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Not a readable image: $path")

        var sample = 1
        while (bounds.outWidth.toLong() * bounds.outHeight / (sample * sample) > MAX_DECODED_PIXELS) sample *= 2

        val bitmap = decodeReusing(path, sample) ?: throw IOException("Could not decode image: $path")
        if (bitmap.width <= 0 || bitmap.height <= 0) throw IOException("Empty image: $path")
        return BitmapPage(bitmap)
    }

    private fun decodeReusing(path: String, sample: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sample
            inMutable = true
            inScaled = false
        }
        val existing = pageBitmap
        if (existing != null) {
            options.inBitmap = existing
            try {
                BitmapFactory.decodeFile(path, options)?.let { bitmap ->
                    keep(bitmap)
                    return bitmap
                }
            } catch (_: IllegalArgumentException) {
                // It did not fit into the existing bitmap. Decode into a new one below.
            }
            options.inBitmap = null
        }
        val bitmap = BitmapFactory.decodeFile(path, options) ?: return null
        keep(bitmap)
        return bitmap
    }

    private fun keep(bitmap: Bitmap) {
        val previous = pageBitmap
        if (previous != null && previous !== bitmap) previous.recycle()
        pageBitmap = bitmap
    }

    fun release() {
        pageBitmap?.recycle()
        pageBitmap = null
        scaledBitmap?.recycle()
        scaledBitmap = null
    }

    private inner class BitmapPage(private val bitmap: Bitmap) : PagePixels {
        override val width get() = bitmap.width
        override val height get() = bitmap.height

        override fun read(x: Int, y: Int, w: Int, h: Int, out: IntArray) {
            bitmap.getPixels(out, 0, w, x, y, w, h)
        }

        override fun readScaled(w: Int, h: Int, out: IntArray) {
            if (w == width && h == height) {
                bitmap.getPixels(out, 0, w, 0, 0, w, h)
                return
            }
            val target = scaledTarget(w, h)
            target.eraseColor(Color.TRANSPARENT) // Otherwise an image with alpha blends over the previous page.
            Canvas(target).drawBitmap(bitmap, Rect(0, 0, width, height), Rect(0, 0, w, h), scalePaint)
            target.getPixels(out, 0, w, 0, 0, w, h)
        }

        private fun scaledTarget(w: Int, h: Int): Bitmap {
            val existing = scaledBitmap
            if (existing != null && existing.allocationByteCount >= w * h * 4) {
                if (existing.width != w || existing.height != h) existing.reconfigure(w, h, Bitmap.Config.ARGB_8888)
                return existing
            }
            existing?.recycle()
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { scaledBitmap = it }
        }
    }
}
