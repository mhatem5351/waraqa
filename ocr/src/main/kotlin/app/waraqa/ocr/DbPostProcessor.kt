package app.waraqa.ocr

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * DB detector post-processing: threshold, contours, then a tight box around each one.
 *
 * The unclip distance comes from the contour itself, not from its min-area rectangle. The rectangle version makes
 * boxes about 2.5 times the kernel height, which on dense small Arabic pulled neighbouring lines into the crop
 * (spike: CER 9% to 56%). A contour that touches itself would be an invalid polygon, so it falls back to its convex
 * hull rather than losing the line.
 *
 * Only the min-area rectangle of the unclipped polygon is needed. That rectangle equals the min-area rectangle of the
 * polygon's hull widened by the unclip distance on all sides, so no general polygon offsetting is required.
 */
internal class DbPostProcessor(
    private val threshold: Float = 0.3f,
    private val boxThreshold: Float = 0.6f,
    private val unclipRatio: Double = 1.5,
    private val minSide: Double = 3.0,
) {
    private var mask = ByteArray(0)
    private var visited = IntArray(0)
    private var visitId = 0

    private val polyX = IntList()
    private val polyY = IntList()
    private val crossings = DoubleList()

    private val neighbour = IntArray(8)

    /** Scores are a [mapW] x [mapH] probability map. Returned quads are scaled to the [pageW] x [pageH] page. */
    fun process(scores: FloatArray, mapW: Int, mapH: Int, pageW: Int, pageH: Int): List<LineQuad> {
        prepare(scores, mapW, mapH)
        val quads = ArrayList<LineQuad>()
        val stride = mapW + 2
        for (d in 0 until 8) neighbour[d] = DY[d] * stride + DX[d]

        for (y in 1..mapH) {
            val row = y * stride
            for (x in 1..mapW) {
                val i = row + x
                val value = mask[i].toInt()
                if (value == 0) continue
                val startDir = when {
                    value == 1 && mask[i - 1].toInt() == 0 -> DIR_W
                    value > 0 && mask[i + 1].toInt() == 0 -> DIR_E
                    else -> -1
                }
                if (startDir < 0) continue
                val mean = trace(i, startDir, scores, mapW, mapH)
                if (mean < boxThreshold) continue
                boxFromContour()?.let { quads += scaleToPage(it, mapW, mapH, pageW, pageH) }
            }
        }
        quads.sortWith(compareBy<LineQuad> { it.minY }.thenBy { it.minX })
        return quads
    }

    private fun prepare(scores: FloatArray, w: Int, h: Int) {
        val size = (w + 2) * (h + 2)
        if (mask.size < size) {
            mask = ByteArray(size)
            visited = IntArray(size)
            visitId = 0
        } else {
            mask.fill(0, 0, size)
        }
        if (visitId > Int.MAX_VALUE / 2) {
            visited.fill(0)
            visitId = 0
        }
        val stride = w + 2
        for (y in 0 until h) {
            val dst = (y + 1) * stride + 1
            val src = y * w
            for (x in 0 until w) mask[dst + x] = if (scores[src + x] > threshold) 1 else 0
        }
    }

    /**
     * Suzuki-Abe border following, the algorithm behind OpenCV's findContours with RETR_LIST. Leaves the contour with
     * collinear runs removed in [polyX]/[polyY]. Returns the mean score over the filled contour, or -1 when it
     * has under 4 vertices.
     */
    private fun trace(start: Int, startDir: Int, scores: FloatArray, w: Int, h: Int): Float {
        polyX.clear()
        polyY.clear()
        val stride = w + 2
        var dir = startDir
        var found = -1
        for (k in 0 until 8) {
            val d = (startDir + k) and 7
            if (mask[start + neighbour[d]].toInt() != 0) {
                found = d
                dir = d
                break
            }
        }
        if (found < 0) {
            mask[start] = MARK_RIGHT_ZERO
            return -1f
        }

        visitId += 2
        val firstNext = start + neighbour[found]
        var cur = start
        var prevDir = dir
        var lastMove = -1
        selfTouching = false
        var sum = 0.0
        var count = 0
        while (true) {
            if (visited[cur] == visitId) {
                selfTouching = true
            } else {
                visited[cur] = visitId
                sum += score(scores, cur, stride, w)
                count++
            }
            var k = prevDir
            var eastZero = false
            var next = -1
            var move = -1
            for (step in 0 until 8) {
                k = (k + 7) and 7
                val n = cur + neighbour[k]
                if (mask[n].toInt() != 0) {
                    next = n
                    move = k
                    break
                }
                if (k == DIR_E) eastZero = true
            }
            if (eastZero) {
                mask[cur] = MARK_RIGHT_ZERO
            } else if (mask[cur].toInt() == 1) {
                mask[cur] = MARK_VISITED
            }
            if (move != lastMove) {
                polyX.add(cur % stride - 1)
                polyY.add(cur / stride - 1)
                lastMove = move
            }
            if (next == start && cur == firstNext) break
            prevDir = (move + 4) and 7
            cur = next
        }
        if (polyX.size < 4) return -1f
        return fillMean(scores, w, sum, count)
    }

    private var selfTouching = false

    private fun score(scores: FloatArray, maskIndex: Int, stride: Int, w: Int): Float {
        val x = maskIndex % stride - 1
        val y = maskIndex / stride - 1
        return scores[y * w + x]
    }

    /** Adds the polygon's interior to the score sum. Border pixels were already counted while tracing. */
    private fun fillMean(scores: FloatArray, w: Int, borderSum: Double, borderCount: Int): Float {
        var sum = borderSum
        var count = borderCount
        val n = polyX.size
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
        for (i in 0 until n) {
            val y = polyY[i]
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val stride = w + 2
        val fillId = visitId
        for (y in minY..maxY) {
            crossings.clear()
            for (i in 0 until n) {
                val j = if (i + 1 == n) 0 else i + 1
                val y0 = polyY[i]
                val y1 = polyY[j]
                if (y0 == y1) continue
                val lo = minOf(y0, y1)
                val hi = maxOf(y0, y1)
                if (y < lo || y >= hi) continue
                crossings.add(polyX[i] + (y - y0).toDouble() * (polyX[j] - polyX[i]) / (y1 - y0))
            }
            crossings.sort()
            var c = 0
            while (c + 1 < crossings.size) {
                val from = ceil(crossings[c]).toInt()
                val to = floor(crossings[c + 1]).toInt()
                for (x in from..to) {
                    val index = (y + 1) * stride + x + 1
                    if (visited[index] != fillId) {
                        visited[index] = fillId
                        sum += scores[y * w + x]
                        count++
                    }
                }
                c += 2
            }
        }
        return (sum / count).toFloat()
    }

    /** Applies area, perimeter and size filters and returns four rectangle corners in map pixels, or null. */
    private fun boxFromContour(): DoubleArray? {
        val hull = convexHull(polyX, polyY)
        var area: Double
        var perimeter: Double
        if (selfTouching) {
            if (hull.size / 2 < 4) return null
            area = polygonArea(hull)
            perimeter = polygonPerimeter(hull)
        } else {
            val n = polyX.size
            val points = DoubleArray(n * 2)
            for (i in 0 until n) {
                points[i * 2] = polyX[i].toDouble()
                points[i * 2 + 1] = polyY[i].toDouble()
            }
            area = polygonArea(points)
            perimeter = polygonPerimeter(points)
        }
        if (area < 16 || perimeter == 0.0) return null
        return minAreaRectWidened(hull, area * unclipRatio / perimeter, minSide)
    }

    private fun scaleToPage(rect: DoubleArray, mapW: Int, mapH: Int, pageW: Int, pageH: Int): LineQuad {
        val scaleX = pageW.toDouble() / mapW
        val scaleY = pageH.toDouble() / mapH
        val xs = DoubleArray(4) { (rect[it * 2] * scaleX).coerceIn(0.0, pageW - 1.0) }
        val ys = DoubleArray(4) { (rect[it * 2 + 1] * scaleY).coerceIn(0.0, pageH - 1.0) }
        var tl = 0
        var br = 0
        var tr = 0
        var bl = 0
        for (i in 1 until 4) {
            if (xs[i] + ys[i] < xs[tl] + ys[tl]) tl = i
            if (xs[i] + ys[i] > xs[br] + ys[br]) br = i
            if (ys[i] - xs[i] < ys[tr] - xs[tr]) tr = i
            if (ys[i] - xs[i] > ys[bl] - xs[bl]) bl = i
        }
        return LineQuad(
            doubleArrayOf(xs[tl], xs[tr], xs[br], xs[bl]),
            doubleArrayOf(ys[tl], ys[tr], ys[br], ys[bl]),
        )
    }

    private companion object {
        const val DIR_E = 0
        const val DIR_W = 4
        const val MARK_VISITED: Byte = 2
        const val MARK_RIGHT_ZERO: Byte = -2

        // Clockwise on screen, starting east.
        val DX = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
        val DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
    }
}

/** Andrew's monotone chain. Returns x,y pairs. */
internal fun convexHull(xs: IntList, ys: IntList): DoubleArray {
    val n = xs.size
    val order = LongArray(n) { (xs[it].toLong() shl 32) or (ys[it].toLong() and 0xffffffffL) }
    order.sort()
    val hx = IntArray(n * 2 + 1)
    val hy = IntArray(n * 2 + 1)
    var k = 0
    fun cross(ax: Int, ay: Int, bx: Int, by: Int, cx: Int, cy: Int): Long =
        (bx - ax).toLong() * (cy - ay) - (by - ay).toLong() * (cx - ax)

    var previous = Long.MIN_VALUE
    for (v in order) {
        if (v == previous) continue
        previous = v
        val x = (v shr 32).toInt()
        val y = v.toInt()
        while (k >= 2 && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], x, y) <= 0) k--
        hx[k] = x
        hy[k] = y
        k++
    }
    val lower = k + 1
    previous = Long.MIN_VALUE
    for (i in n - 1 downTo 0) {
        val v = order[i]
        if (v == previous) continue
        previous = v
        val x = (v shr 32).toInt()
        val y = v.toInt()
        while (k >= lower && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], x, y) <= 0) k--
        hx[k] = x
        hy[k] = y
        k++
    }
    if (k > 1) k--
    return DoubleArray(k * 2) { if (it % 2 == 0) hx[it / 2].toDouble() else hy[it / 2].toDouble() }
}

internal fun polygonArea(points: DoubleArray): Double {
    val n = points.size / 2
    var twice = 0.0
    for (i in 0 until n) {
        val j = if (i + 1 == n) 0 else i + 1
        twice += points[i * 2] * points[j * 2 + 1] - points[j * 2] * points[i * 2 + 1]
    }
    return kotlin.math.abs(twice) / 2
}

internal fun polygonPerimeter(points: DoubleArray): Double {
    val n = points.size / 2
    var length = 0.0
    for (i in 0 until n) {
        val j = if (i + 1 == n) 0 else i + 1
        length += hypot(points[j * 2] - points[i * 2], points[j * 2 + 1] - points[i * 2 + 1])
    }
    return length
}

/**
 * Smallest rectangle around a convex hull widened by [widen] on every side, as four x,y corners.
 * Returns null when its short side is below [minSide].
 */
internal fun minAreaRectWidened(hull: DoubleArray, widen: Double, minSide: Double): DoubleArray? {
    val n = hull.size / 2
    if (n < 2) return null
    var best = Double.MAX_VALUE
    var bestUx = 1.0
    var bestUy = 0.0
    var uMin = 0.0
    var uMax = 0.0
    var vMin = 0.0
    var vMax = 0.0
    var width = 0.0
    var height = 0.0
    for (i in 0 until n) {
        val j = if (i + 1 == n) 0 else i + 1
        val ex = hull[j * 2] - hull[i * 2]
        val ey = hull[j * 2 + 1] - hull[i * 2 + 1]
        val len = hypot(ex, ey)
        if (len == 0.0) continue
        val ux = ex / len
        val uy = ey / len
        var u0 = Double.MAX_VALUE
        var u1 = -Double.MAX_VALUE
        var v0 = Double.MAX_VALUE
        var v1 = -Double.MAX_VALUE
        for (p in 0 until n) {
            val x = hull[p * 2]
            val y = hull[p * 2 + 1]
            val u = x * ux + y * uy
            val v = -x * uy + y * ux
            if (u < u0) u0 = u
            if (u > u1) u1 = u
            if (v < v0) v0 = v
            if (v > v1) v1 = v
        }
        val w = u1 - u0 + 2 * widen
        val h = v1 - v0 + 2 * widen
        val area = w * h
        if (area < best) {
            best = area
            bestUx = ux
            bestUy = uy
            uMin = u0 - widen
            uMax = u1 + widen
            vMin = v0 - widen
            vMax = v1 + widen
            width = w
            height = h
        }
    }
    if (best == Double.MAX_VALUE || minOf(width, height) < minSide) return null
    fun cornerX(u: Double, v: Double) = u * bestUx - v * bestUy
    fun cornerY(u: Double, v: Double) = u * bestUy + v * bestUx
    return doubleArrayOf(
        cornerX(uMin, vMin), cornerY(uMin, vMin),
        cornerX(uMax, vMin), cornerY(uMax, vMin),
        cornerX(uMax, vMax), cornerY(uMax, vMax),
        cornerX(uMin, vMax), cornerY(uMin, vMax),
    )
}

/** Minimal growable int list, to avoid boxing on the contour hot path. */
internal class IntList {
    private var data = IntArray(256)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int) = data[i]

    fun clear() {
        size = 0
    }
}

internal class DoubleList {
    private var data = DoubleArray(32)
    var size = 0
        private set

    fun add(v: Double) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int) = data[i]

    fun sort() = data.sort(0, size)

    fun clear() {
        size = 0
    }
}
