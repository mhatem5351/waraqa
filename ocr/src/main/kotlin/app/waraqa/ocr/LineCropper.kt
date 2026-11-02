package app.waraqa.ocr

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Longest recogniser input. Attention cost grows with width, and a wider line is squeezed rather than cut. */
internal const val MAX_REC_WIDTH = 4000

/** Cuts line quads out of a page and resamples them to recogniser height. Not thread-safe; buffers are reused. */
internal class LineCropper {
    private var region = IntArray(0)
    private var crop = ByteArray(0)

    /** Writes the line into [arena] as 48 rows of BGR, padded with white up to a width that is a multiple of 8. */
    fun cropLine(page: PagePixels, quad: LineQuad, arena: LineArena): LineImage {
        val w = max(quad.width.toInt(), 1)
        val h = max(quad.height.toInt(), 1)
        warp(page, quad, w, h)
        val sw = (w * REC_HEIGHT.toDouble() / h).roundToInt().coerceIn(16, MAX_REC_WIDTH)
        val pw = recWidth(sw)
        val image = arena.allocate(sw, pw)
        resampleCrop(crop, w, h, arena.bytes, image.offset, sw, REC_HEIGHT, pw)
        return image
    }

    private fun warp(page: PagePixels, quad: LineQuad, w: Int, h: Int) {
        val size = w * h * 3
        if (crop.size < size) crop = ByteArray(size)
        val x0 = max(floor(quad.minX).toInt() - 2, 0)
        val y0 = max(floor(quad.minY).toInt() - 2, 0)
        val x1 = min(floor(quad.maxX).toInt() + 3, page.width - 1)
        val y1 = min(floor(quad.maxY).toInt() + 3, page.height - 1)
        val rw = x1 - x0 + 1
        val rh = y1 - y0 + 1
        if (region.size < rw * rh) region = IntArray(rw * rh)
        page.read(x0, y0, rw, rh, region)
        val map = SquareToQuad(quad, w, h, x0, y0)
        // Above recogniser height the crop is area-averaged next, so bilinear loses nothing and is 4 times cheaper.
        if (h > REC_HEIGHT) warpBilinear(map, w, h, rw, rh) else warpCubic(map, w, h, rw, rh)
    }

    private fun warpBilinear(map: SquareToQuad, w: Int, h: Int, rw: Int, rh: Int) {
        val src = region
        val dst = crop
        var o = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val sx = map.x(x, y)
                val sy = map.y(x, y)
                val ix = floor(sx).toInt()
                val iy = floor(sy).toInt()
                val fx = ((sx - ix) * 256).toInt()
                val fy = ((sy - iy) * 256).toInt()
                val cx0 = ix.coerceIn(0, rw - 1)
                val cx1 = (ix + 1).coerceIn(0, rw - 1)
                val cy0 = iy.coerceIn(0, rh - 1) * rw
                val cy1 = (iy + 1).coerceIn(0, rh - 1) * rw
                val p00 = src[cy0 + cx0]
                val p01 = src[cy0 + cx1]
                val p10 = src[cy1 + cx0]
                val p11 = src[cy1 + cx1]
                val w00 = (256 - fx) * (256 - fy)
                val w01 = fx * (256 - fy)
                val w10 = (256 - fx) * fy
                val w11 = fx * fy
                dst[o++] = (((p00 and 255) * w00 + (p01 and 255) * w01 + (p10 and 255) * w10 + (p11 and 255) * w11 + 32768) shr 16).toByte()
                dst[o++] = (((p00 shr 8 and 255) * w00 + (p01 shr 8 and 255) * w01 + (p10 shr 8 and 255) * w10 + (p11 shr 8 and 255) * w11 + 32768) shr 16).toByte()
                dst[o++] = (((p00 shr 16 and 255) * w00 + (p01 shr 16 and 255) * w01 + (p10 shr 16 and 255) * w10 + (p11 shr 16 and 255) * w11 + 32768) shr 16).toByte()
            }
        }
    }

    private fun warpCubic(map: SquareToQuad, w: Int, h: Int, rw: Int, rh: Int) {
        val src = region
        val dst = crop
        val wx = FloatArray(4)
        val wy = FloatArray(4)
        var o = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val sx = map.x(x, y)
                val sy = map.y(x, y)
                val ix = floor(sx).toInt()
                val iy = floor(sy).toInt()
                cubicWeights((sx - ix).toFloat(), wx)
                cubicWeights((sy - iy).toFloat(), wy)
                var b = 0f
                var g = 0f
                var r = 0f
                for (j in 0 until 4) {
                    val row = (iy + j - 1).coerceIn(0, rh - 1) * rw
                    for (i in 0 until 4) {
                        val p = src[row + (ix + i - 1).coerceIn(0, rw - 1)]
                        val k = wx[i] * wy[j]
                        b += (p and 255) * k
                        g += (p shr 8 and 255) * k
                        r += (p shr 16 and 255) * k
                    }
                }
                dst[o++] = clampByte(b)
                dst[o++] = clampByte(g)
                dst[o++] = clampByte(r)
            }
        }
    }

    /** Heckbert's square-to-quad projective map, shifted into region coordinates. */
    private class SquareToQuad(q: LineQuad, private val w: Int, private val h: Int, ox: Int, oy: Int) {
        private val a: Double
        private val b: Double
        private val c: Double
        private val d: Double
        private val e: Double
        private val f: Double
        private val g: Double
        private val i: Double

        init {
            val x0 = q.xs[0] - ox
            val x1 = q.xs[1] - ox
            val x2 = q.xs[2] - ox
            val x3 = q.xs[3] - ox
            val y0 = q.ys[0] - oy
            val y1 = q.ys[1] - oy
            val y2 = q.ys[2] - oy
            val y3 = q.ys[3] - oy
            val sx = x0 - x1 + x2 - x3
            val sy = y0 - y1 + y2 - y3
            if (abs(sx) < 1e-9 && abs(sy) < 1e-9) {
                g = 0.0
                i = 0.0
            } else {
                val dx1 = x1 - x2
                val dx2 = x3 - x2
                val dy1 = y1 - y2
                val dy2 = y3 - y2
                val den = dx1 * dy2 - dx2 * dy1
                g = if (den == 0.0) 0.0 else (sx * dy2 - dx2 * sy) / den
                i = if (den == 0.0) 0.0 else (dx1 * sy - sx * dy1) / den
            }
            a = x1 - x0 + g * x1
            b = x3 - x0 + i * x3
            c = x0
            d = y1 - y0 + g * y1
            e = y3 - y0 + i * y3
            f = y0
        }

        fun x(px: Int, py: Int): Double {
            val u = px.toDouble() / w
            val v = py.toDouble() / h
            return (a * u + b * v + c) / (g * u + i * v + 1)
        }

        fun y(px: Int, py: Int): Double {
            val u = px.toDouble() / w
            val v = py.toDouble() / h
            return (d * u + e * v + f) / (g * u + i * v + 1)
        }
    }

    private companion object {
        fun clampByte(v: Float): Byte {
            val rounded = (v + 0.5f).toInt()
            return (if (rounded < 0) 0 else if (rounded > 255) 255 else rounded).toByte()
        }

        /** OpenCV's INTER_CUBIC kernel, a = -0.75. */
        fun cubicWeights(t: Float, out: FloatArray) {
            val a = -0.75f
            val t2 = t * t
            val t3 = t2 * t
            out[0] = a * t3 - 2 * a * t2 + a * t
            out[1] = (a + 2) * t3 - (a + 3) * t2 + 1
            out[2] = -(a + 2) * t3 + (2 * a + 3) * t2 - a * t
            out[3] = 1 - out[0] - out[1] - out[2]
        }
    }
}

internal fun recWidth(sw: Int): Int = (sw + REC_STRIDE - 1) / REC_STRIDE * REC_STRIDE

/**
 * Separable resize of interleaved 3-channel bytes into a sub-rectangle of [dst] whose rows are [dstStride] pixels
 * wide. Pixels from column [dw] to [dstStride] become white. Area averaging when shrinking, bilinear when enlarging,
 * with OpenCV's pixel-centre convention, chosen on the source height as the spike's recogniser preprocessing does.
 */
internal fun resampleCrop(
    src: ByteArray,
    sw: Int,
    sh: Int,
    dst: ByteArray,
    dstOffset: Int,
    dw: Int,
    dh: Int,
    dstStride: Int,
) {
    val area = sh > dh
    val tx = if (area && sw > dw) areaTaps(sw, dw) else linearTaps(sw, dw)
    val ty = if (area) areaTaps(sh, dh) else linearTaps(sh, dh)
    val accum = FloatArray(dw * 3)
    val rowOut = FloatArray(dw * 3)
    var cachedRow = -1
    for (y in 0 until dh) {
        accum.fill(0f)
        for (k in ty.start[y] until ty.start[y + 1]) {
            val sy = ty.index[k]
            val wy = ty.weight[k]
            if (sy != cachedRow) {
                resampleRow(src, sy * sw * 3, tx, rowOut, dw)
                cachedRow = sy
            }
            for (i in accum.indices) accum[i] += rowOut[i] * wy
        }
        var o = dstOffset + y * dstStride * 3
        for (i in accum.indices) {
            val v = (accum[i] + 0.5f).toInt()
            dst[o++] = (if (v < 0) 0 else if (v > 255) 255 else v).toByte()
        }
        val end = dstOffset + (y + 1) * dstStride * 3
        if (o < end) dst.fill(WHITE, o, end)
    }
}

private const val WHITE: Byte = -1

private fun resampleRow(src: ByteArray, srcOffset: Int, taps: Taps, out: FloatArray, dw: Int) {
    var o = 0
    for (x in 0 until dw) {
        var b = 0f
        var g = 0f
        var r = 0f
        for (k in taps.start[x] until taps.start[x + 1]) {
            val i = srcOffset + taps.index[k] * 3
            val w = taps.weight[k]
            b += (src[i].toInt() and 255) * w
            g += (src[i + 1].toInt() and 255) * w
            r += (src[i + 2].toInt() and 255) * w
        }
        out[o++] = b
        out[o++] = g
        out[o++] = r
    }
}

private class Taps(val start: IntArray, val index: IntArray, val weight: FloatArray)

private fun linearTaps(srcSize: Int, dstSize: Int): Taps {
    val scale = srcSize.toDouble() / dstSize
    val start = IntArray(dstSize + 1) { it * 2 }
    val index = IntArray(dstSize * 2)
    val weight = FloatArray(dstSize * 2)
    for (i in 0 until dstSize) {
        val x = (i + 0.5) * scale - 0.5
        val i0 = floor(x).toInt()
        val f = (x - i0).toFloat()
        index[i * 2] = i0.coerceIn(0, srcSize - 1)
        index[i * 2 + 1] = (i0 + 1).coerceIn(0, srcSize - 1)
        weight[i * 2] = 1 - f
        weight[i * 2 + 1] = f
    }
    return Taps(start, index, weight)
}

private fun areaTaps(srcSize: Int, dstSize: Int): Taps {
    val scale = srcSize.toDouble() / dstSize
    val start = IntArray(dstSize + 1)
    val index = IntArray(srcSize + dstSize + 2)
    val weight = FloatArray(srcSize + dstSize + 2)
    var n = 0
    for (i in 0 until dstSize) {
        start[i] = n
        val from = i * scale
        val to = (i + 1) * scale
        var s = floor(from).toInt()
        while (s < to && s < srcSize) {
            val cover = min(to, s + 1.0) - max(from, s.toDouble())
            if (cover > 1e-9) {
                index[n] = s
                weight[n] = (cover / scale).toFloat()
                n++
            }
            s++
        }
    }
    start[dstSize] = n
    return Taps(start, index, weight)
}
