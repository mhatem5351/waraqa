package app.waraqa.detect

import app.waraqa.core.Point
import app.waraqa.core.Quad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reads RGBA_8888 frames through a [FrameGeometry]. Everything writes into caller-owned arrays, so
 * none of this allocates per frame. Fixed-point stepping is used because this runs for every pixel.
 */
object FrameSampler {
    const val SIGNATURE_SIZE = 16
    const val SIGNATURE_LENGTH = SIGNATURE_SIZE * SIGNATURE_SIZE

    private const val FIXED_ONE = 1 shl 16
    private const val SIGNATURE_SUBSAMPLES = 4

    /** Keeps flat signatures from turning sensor noise into apparent content. */
    private const val SIGNATURE_MIN_STD = 6f

    private const val EDGE_SAMPLES = 16
    private const val EDGE_BAND_STEPS = 4 // Each band is spread over 6% of the frame.
    private const val EDGE_NEAR_BAND_START = 0.01f
    private const val EDGE_FAR_BAND_START = 0.06f
    private const val EDGE_BAND_STEP = 0.02f
    private const val EDGE_MIN_STEP = 14

    /** FairScan's training input: value / 127.5 - 1. */
    private val NORMALISE = FloatArray(256) { it / 127.5f - 1f }

    /**
     * Bilinear resize of the upright crop into an interleaved RGB float tensor of [size] x [size].
     * The stretch to a square is deliberate: it is how the model was trained.
     */
    fun toModelInput(rgba: ByteArray, rowStride: Int, g: FrameGeometry, size: Int, out: FloatArray) {
        val stepU = 1f / size
        val xDi = (g.uX * stepU * FIXED_ONE).toInt()
        val yDi = (g.uY * stepU * FIXED_ONE).toInt()
        val xDj = (g.vX * stepU * FIXED_ONE).toInt()
        val yDj = (g.vY * stepU * FIXED_ONE).toInt()
        val half = 0.5f * stepU
        var rowX = ((g.bufferX(half, half) - 0.5f) * FIXED_ONE).toInt()
        var rowY = ((g.bufferY(half, half) - 0.5f) * FIXED_ONE).toInt()

        val minX = g.cropLeft
        val maxX = max(g.cropRight - 2, minX)
        val minY = g.cropTop
        val maxY = max(g.cropBottom - 2, minY)
        val lut = NORMALISE
        var o = 0
        for (j in 0 until size) {
            var fx = rowX
            var fy = rowY
            for (i in 0 until size) {
                var ix = fx shr 16
                var iy = fy shr 16
                var ax = (fx shr 8) and 0xFF
                var ay = (fy shr 8) and 0xFF
                if (ix < minX) { ix = minX; ax = 0 } else if (ix > maxX) { ix = maxX; ax = 255 }
                if (iy < minY) { iy = minY; ay = 0 } else if (iy > maxY) { iy = maxY; ay = 255 }
                val p = iy * rowStride + ix * 4
                val q = p + rowStride
                val bx = 256 - ax
                val by = 256 - ay
                for (c in 0..2) {
                    val top = (rgba[p + c].toInt() and 0xFF) * bx + (rgba[p + 4 + c].toInt() and 0xFF) * ax
                    val bottom = (rgba[q + c].toInt() and 0xFF) * bx + (rgba[q + 4 + c].toInt() and 0xFF) * ax
                    out[o++] = lut[(top * by + bottom * ay) shr 16]
                }
                fx += xDi
                fy += yDi
            }
            rowX += xDj
            rowY += yDj
        }
    }

    /** Nearest-neighbour upright copy into ARGB ints, for quick previews such as the capture snapshot. */
    fun toUprightArgb(rgba: ByteArray, rowStride: Int, g: FrameGeometry, width: Int, height: Int, out: IntArray) {
        var o = 0
        for (j in 0 until height) {
            val v = (j + 0.5f) / height
            for (i in 0 until width) {
                val u = (i + 0.5f) / width
                val x = g.bufferX(u, v).toInt().coerceIn(g.cropLeft, g.cropRight - 1)
                val y = g.bufferY(u, v).toInt().coerceIn(g.cropTop, g.cropBottom - 1)
                val p = y * rowStride + x * 4
                out[o++] = (0xFF shl 24) or
                    ((rgba[p].toInt() and 0xFF) shl 16) or
                    ((rgba[p + 1].toInt() and 0xFF) shl 8) or
                    (rgba[p + 2].toInt() and 0xFF)
            }
        }
    }

    /**
     * A small zero-mean, unit-variance luminance grid of the page interior, rectified by the quad.
     * Comparing two of these says whether the content changed, independent of where the page sits
     * and of exposure. The inset keeps the page edge and background out of it.
     */
    fun signature(rgba: ByteArray, rowStride: Int, g: FrameGeometry, q: Quad, out: FloatArray) {
        val inset = 0.12f
        val span = 1f - 2f * inset
        val n = SIGNATURE_SIZE
        val sub = SIGNATURE_SUBSAMPLES
        var total = 0f
        for (cy in 0 until n) {
            for (cx in 0 until n) {
                var cell = 0
                for (sy in 0 until sub) {
                    val t = inset + span * (cy + (sy + 0.5f) / sub) / n
                    val lx = q.topLeft.x + (q.bottomLeft.x - q.topLeft.x) * t
                    val ly = q.topLeft.y + (q.bottomLeft.y - q.topLeft.y) * t
                    val rx = q.topRight.x + (q.bottomRight.x - q.topRight.x) * t
                    val ry = q.topRight.y + (q.bottomRight.y - q.topRight.y) * t
                    for (sx in 0 until sub) {
                        val s = inset + span * (cx + (sx + 0.5f) / sub) / n
                        val u = lx + (rx - lx) * s
                        val v = ly + (ry - ly) * s
                        val x = g.bufferX(u, v).toInt().coerceIn(g.cropLeft, g.cropRight - 1)
                        val y = g.bufferY(u, v).toInt().coerceIn(g.cropTop, g.cropBottom - 1)
                        cell += rgba[y * rowStride + x * 4 + 1].toInt() and 0xFF
                    }
                }
                val value = cell.toFloat() / (sub * sub)
                out[cy * n + cx] = value
                total += value
            }
        }
        val mean = total / SIGNATURE_LENGTH
        var variance = 0f
        for (i in 0 until SIGNATURE_LENGTH) {
            val d = out[i] - mean
            variance += d * d
        }
        val std = max(sqrt(variance / SIGNATURE_LENGTH), SIGNATURE_MIN_STD)
        for (i in 0 until SIGNATURE_LENGTH) out[i] = (out[i] - mean) / std
    }

    /**
     * How much of the quad's weakest side shows a real step in brightness across it, from 0 to 1.
     *
     * The segmentation model never marks the outermost pixels, so a page running out of frame gets a
     * mask that stops short of the edge, up to 15% short, with a clean straight side. Its corners look
     * inside the frame. What gives it away is the picture: paper continues past that false side.
     *
     * Steps are counted by sign. A real edge steps the same way all along (paper brighter than desk),
     * while a false side crossing lines of text steps both ways and cancels out. Each side is compared
     * with a band next to it and one further out: a real page often has a weak boundary right at the
     * side, such as the torn binding of a notebook, with the different surface starting a little beyond.
     * On a cut-off page neither band shows a step, because it is paper all the way to the frame.
     */
    fun edgeEvidence(rgba: ByteArray, rowStride: Int, g: FrameGeometry, q: Quad): Float {
        val cx = (q.topLeft.x + q.topRight.x + q.bottomRight.x + q.bottomLeft.x) / 4f
        val cy = (q.topLeft.y + q.topRight.y + q.bottomRight.y + q.bottomLeft.y) / 4f
        return min(
            min(
                sideEvidence(rgba, rowStride, g, q.topLeft, q.topRight, cx, cy),
                sideEvidence(rgba, rowStride, g, q.topRight, q.bottomRight, cx, cy),
            ),
            min(
                sideEvidence(rgba, rowStride, g, q.bottomRight, q.bottomLeft, cx, cy),
                sideEvidence(rgba, rowStride, g, q.bottomLeft, q.topLeft, cx, cy),
            ),
        )
    }

    private fun sideEvidence(rgba: ByteArray, stride: Int, g: FrameGeometry, a: Point, b: Point, cx: Float, cy: Float): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val length = max(sqrt(dx * dx + dy * dy), 1e-4f)
        var nx = -dy / length
        var ny = dx / length
        // Point the normal away from the page centre.
        if (nx * ((a.x + b.x) / 2f - cx) + ny * ((a.y + b.y) / 2f - cy) < 0f) {
            nx = -nx
            ny = -ny
        }
        var netSteps = 0
        for (i in 0 until EDGE_SAMPLES) {
            val t = (i + 0.5f) / EDGE_SAMPLES
            val px = a.x + dx * t
            val py = a.y + dy * t
            val inside = bandLevel(rgba, stride, g, px, py, -nx, -ny, EDGE_NEAR_BAND_START)
            val nearStep = inside - bandLevel(rgba, stride, g, px, py, nx, ny, EDGE_NEAR_BAND_START)
            val farStep = inside - bandLevel(rgba, stride, g, px, py, nx, ny, EDGE_FAR_BAND_START)
            val step = if (abs(farStep) > abs(nearStep)) farStep else nearStep
            if (step >= EDGE_MIN_STEP) netSteps++ else if (step <= -EDGE_MIN_STEP) netSteps--
        }
        return abs(netSteps).toFloat() / EDGE_SAMPLES
    }

    // An average across a band beside the side: wide enough that lines of text running parallel to
    // the side even out, so only a real change of surface shows up as a step.
    private fun bandLevel(
        rgba: ByteArray,
        stride: Int,
        g: FrameGeometry,
        px: Float,
        py: Float,
        nx: Float,
        ny: Float,
        start: Float,
    ): Int {
        var sum = 0
        for (i in 0 until EDGE_BAND_STEPS) {
            val distance = start + EDGE_BAND_STEP * i
            val u = (px + nx * distance).coerceIn(0f, 1f)
            val v = (py + ny * distance).coerceIn(0f, 1f)
            val x = g.bufferX(u, v).toInt().coerceIn(g.cropLeft + 2, g.cropRight - 3)
            val y = g.bufferY(u, v).toInt().coerceIn(g.cropTop + 2, g.cropBottom - 3)
            var row = y - 2
            while (row <= y + 2) {
                var p = row * stride + (x - 2) * 4 + 1
                for (c in 0..2) {
                    sum += rgba[p].toInt() and 0xFF
                    p += 8
                }
                row += 2
            }
        }
        return sum / (9 * EDGE_BAND_STEPS)
    }

    /**
     * Sharpness as the variance of a 4-neighbour Laplacian on the green channel, and mean brightness,
     * both over the region given in normalised upright coordinates. Written to [out] as
     * (sharpness, brightness 0..255).
     */
    fun measure(rgba: ByteArray, rowStride: Int, g: FrameGeometry, bounds: FloatArray, out: FloatArray) {
        val x0 = g.bufferX(bounds[0], bounds[1])
        val y0 = g.bufferY(bounds[0], bounds[1])
        val x1 = g.bufferX(bounds[2], bounds[3])
        val y1 = g.bufferY(bounds[2], bounds[3])
        val left = max(min(x0, x1).toInt(), g.cropLeft + 1)
        val right = min(max(x0, x1).toInt(), g.cropRight - 2)
        val top = max(min(y0, y1).toInt(), g.cropTop + 1)
        val bottom = min(max(y0, y1).toInt(), g.cropBottom - 2)
        if (right <= left || bottom <= top) {
            out[0] = 0f
            out[1] = 0f
            return
        }
        // At most about 160 x 160 samples: enough for a stable statistic at a fixed small cost.
        val step = max(1, max(right - left, bottom - top) / 160)
        var count = 0
        var sumLum = 0L
        var sum = 0L
        var sumSq = 0L
        var y = top
        while (y <= bottom) {
            var p = y * rowStride + left * 4 + 1
            var x = left
            while (x <= right) {
                val c = rgba[p].toInt() and 0xFF
                val lap = (rgba[p - 4].toInt() and 0xFF) + (rgba[p + 4].toInt() and 0xFF) +
                    (rgba[p - rowStride].toInt() and 0xFF) + (rgba[p + rowStride].toInt() and 0xFF) - 4 * c
                sum += lap
                sumSq += lap * lap
                sumLum += c
                count++
                x += step
                p += step * 4
            }
            y += step
        }
        val mean = sum.toFloat() / count
        out[0] = sumSq.toFloat() / count - mean * mean
        out[1] = sumLum.toFloat() / count
    }
}
