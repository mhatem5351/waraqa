package app.waraqa.app.crop

import android.graphics.Bitmap
import app.waraqa.core.Point
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Horizontal and vertical gradient strength of a small grey copy of the image, used to let a corner
 * handle settle on a real paper corner when one is very near. Built once, off the main thread;
 * looking up a snap is only a few thousand additions per move.
 */
class EdgeMap(private val width: Int, private val height: Int, private val gx: IntArray, private val gy: IntArray) {

    /**
     * The strongest corner-like point within [radius] (normalised to the image's long side) of
     * [near], or null if nothing there is corner-like enough to be worth pulling the handle to.
     */
    fun snapCorner(near: Point, radius: Float): Point? {
        val cx = (near.x * (width - 1)).roundToInt()
        val cy = (near.y * (height - 1)).roundToInt()
        val reach = max(1, (radius * max(width, height)).roundToInt())
        var best = THRESHOLD
        var bestX = -1
        var bestY = -1
        for (y in max(PATCH, cy - reach)..min(height - 1 - PATCH, cy + reach)) {
            for (x in max(PATCH, cx - reach)..min(width - 1 - PATCH, cx + reach)) {
                val score = cornerScore(x, y)
                if (score > best) {
                    best = score
                    bestX = x
                    bestY = y
                }
            }
        }
        if (bestX < 0) return null
        return Point(bestX / (width - 1f), bestY / (height - 1f))
    }

    // Weak on a straight edge, where only one direction has gradient; strong only where both do.
    private fun cornerScore(x: Int, y: Int): Int {
        var sumX = 0
        var sumY = 0
        for (j in y - PATCH..y + PATCH) {
            val row = j * width
            for (i in x - PATCH..x + PATCH) {
                sumX += gx[row + i]
                sumY += gy[row + i]
            }
        }
        return min(sumX, sumY)
    }

    companion object {
        private const val PATCH = 2
        private const val THRESHOLD = 700

        fun from(bitmap: Bitmap): EdgeMap {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return fromPixels(pixels, w, h)
        }

        internal fun fromPixels(argb: IntArray, w: Int, h: Int): EdgeMap {
            val grey = IntArray(w * h) { i ->
                val p = argb[i]
                (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
            }
            val gx = IntArray(w * h)
            val gy = IntArray(w * h)
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    gx[row + x] = abs(grey[row + x + 1] - grey[row + x - 1])
                    gy[row + x] = abs(grey[row + x + w] - grey[row + x - w])
                }
            }
            return EdgeMap(w, h, gx, gy)
        }
    }
}
