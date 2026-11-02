package app.waraqa.ocr

/**
 * The Arabic recogniser silently drops Latin and digits inside Arabic lines. This finds ink it did not account for, so
 * that just those slices can be read again and spliced back. Mixed Latin recall went from 69% to 97% in the spike, for
 * about 4% more recogniser work.
 */
internal object InkGap {
    private const val MIN_GAP = 7
    private const val SLICE_BORDER = 6

    /** Part of a line in visual order: recognised tokens, or a column range that must be read again. */
    sealed interface Part {
        class Read(val tokens: List<Token>) : Part
        class Reread(val x0: Int, val x1: Int) : Part
    }

    /** Returns null when the line needs no re-read. */
    fun plan(tokens: List<Token>, bgr: ByteArray, image: LineImage, histogram: IntArray, gray: ByteArray): List<Part>? {
        if (tokens.none { isArabicLetter(it.ch) }) return null
        val segments = inkSegments(bgr, image, histogram, gray)
        val letterCount = tokens.count { !it.isSpace }
        if (segments.isEmpty() || letterCount < 2) return null

        val count = segments.size / 2
        val perSegment = List(count) { ArrayList<Token>() }
        for (t in tokens) perSegment[nearestSegment((t.x0 + t.x1) / 2, segments)] += t

        val densities = ArrayList<Double>()
        for (i in 0 until count) {
            if (perSegment[i].size >= 3) {
                densities += perSegment[i].count { !it.isSpace } / (segments[i * 2 + 1] - segments[i * 2] + 1).toDouble()
            }
        }
        val density = if (densities.isEmpty()) 1.0 / 18 else median(densities)
        val uncovered = BooleanArray(count) {
            val width = segments[it * 2 + 1] - segments[it * 2] + 1
            perSegment[it].count { t -> !t.isSpace } < 0.4 * density * width && width >= MIN_GAP
        }
        if (uncovered.none { it }) return null

        val parts = ArrayList<Part>()
        var i = 0
        while (i < count) {
            if (uncovered[i]) {
                var j = i
                while (j + 1 < count && uncovered[j + 1]) j++
                parts += Part.Reread(segments[i * 2], segments[j * 2 + 1])
                i = j + 1
            } else {
                parts += Part.Read(perSegment[i])
                i++
            }
        }
        return parts
    }

    /** Copies columns around a re-read range into [arena], with a replicated border. Returns the slice and its x offset. */
    fun cutSlice(arena: LineArena, source: LineImage, part: Part.Reread): Pair<LineImage, Int> {
        val from = maxOf(0, part.x0 - 2)
        val to = minOf(source.pw, part.x1 + 3)
        val width = to - from + SLICE_BORDER * 2
        val slice = arena.allocate(width, recWidth(width))
        val bytes = arena.bytes
        for (row in 0 until REC_HEIGHT) {
            val srcRow = source.offset + row * source.pw * 3
            val dstRow = slice.offset + row * slice.pw * 3
            for (x in 0 until width) {
                val sx = (from + x - SLICE_BORDER).coerceIn(from, to - 1)
                for (c in 0 until 3) bytes[dstRow + x * 3 + c] = bytes[srcRow + sx * 3 + c]
            }
            bytes.fill(-1, dstRow + width * 3, dstRow + slice.pw * 3)
        }
        return slice to from - SLICE_BORDER
    }

    /** Joins parts back into visual tokens. Re-read text is always delimited by spaces. Spaces are collapsed and trimmed. */
    fun splice(parts: List<Part>, reread: Map<Part.Reread, List<Token>>): List<Token> {
        val out = ArrayList<Token>()
        for (part in parts) {
            when (part) {
                is Part.Read -> out += part.tokens
                is Part.Reread -> {
                    val text = reread[part].orEmpty().dropWhile { it.isSpace }.dropLastWhile { it.isSpace }
                    out += Token(" ", part.x0.toFloat(), part.x0.toFloat(), 0f)
                    out += text
                    out += Token(" ", part.x1.toFloat(), part.x1.toFloat(), 0f)
                }
            }
        }
        return collapseSpaces(out)
    }

    fun collapseSpaces(tokens: List<Token>): List<Token> {
        val out = ArrayList<Token>(tokens.size)
        for (t in tokens) {
            if (t.isSpace && (out.isEmpty() || out.last().isSpace)) continue
            out += t
        }
        if (out.isNotEmpty() && out.last().isSpace) out.removeAt(out.size - 1)
        return out
    }

    /** Word-like ink runs in a line image, as x0,x1 pairs in columns. Columns need 2 dark pixels, and runs split at 7 blank columns. */
    internal fun inkSegments(bgr: ByteArray, image: LineImage, histogram: IntArray, gray: ByteArray): IntArray {
        val pixels = REC_HEIGHT * image.pw
        histogram.fill(0)
        var s = image.offset
        for (i in 0 until pixels) {
            val b = bgr[s].toInt() and 255
            val g = bgr[s + 1].toInt() and 255
            val r = bgr[s + 2].toInt() and 255
            // BT.601 in OpenCV's fixed point.
            val y = (b * 1868 + g * 9617 + r * 4899 + 8192) shr 14
            gray[i] = y.toByte()
            histogram[y]++
            s += 3
        }
        val threshold = otsu(histogram, pixels)
        val ink = BooleanArray(image.sw)
        for (x in 0 until image.sw) {
            var dark = 0
            for (row in 0 until REC_HEIGHT) {
                if ((gray[row * image.pw + x].toInt() and 255) <= threshold) dark++
            }
            ink[x] = dark >= 2
        }
        val segments = IntList()
        val n = ink.size
        var x = 0
        while (x < n) {
            if (!ink[x]) {
                x++
                continue
            }
            var end = x
            var gap = 0
            var j = x + 1
            while (j < n) {
                if (ink[j]) {
                    end = j
                    gap = 0
                } else {
                    gap++
                    if (gap >= MIN_GAP) break
                }
                j++
            }
            segments.add(x)
            segments.add(end)
            x = j + 1
        }
        return IntArray(segments.size) { segments[it] }
    }

    /** Port of OpenCV's getThreshVal_Otsu_8u. Pixels at or below the result count as ink. */
    private fun otsu(histogram: IntArray, total: Int): Int {
        val scale = 1.0 / total
        var mu = 0.0
        for (i in 0..255) mu += i.toDouble() * histogram[i]
        mu *= scale
        var mu1 = 0.0
        var q1 = 0.0
        var maxSigma = 0.0
        var maxValue = 0
        for (i in 0..255) {
            val p = histogram[i] * scale
            mu1 *= q1
            q1 += p
            val q2 = 1.0 - q1
            if (minOf(q1, q2) < 2.220446049250313E-16 || maxOf(q1, q2) > 1.0 - 2.220446049250313E-16) continue
            mu1 = (mu1 + i * p) / q1
            val mu2 = (mu - q1 * mu1) / q2
            val sigma = q1 * q2 * (mu1 - mu2) * (mu1 - mu2)
            if (sigma > maxSigma) {
                maxSigma = sigma
                maxValue = i
            }
        }
        return maxValue
    }

    private fun nearestSegment(center: Float, segments: IntArray): Int {
        var best = 0
        var bestDistance = Float.MAX_VALUE
        for (i in 0 until segments.size / 2) {
            val x0 = segments[i * 2]
            val x1 = segments[i * 2 + 1]
            val distance = if (center >= x0 && center <= x1) 0f else minOf(kotlin.math.abs(center - x0), kotlin.math.abs(center - x1))
            if (distance < bestDistance) {
                bestDistance = distance
                best = i
            }
        }
        return best
    }

    private fun median(values: MutableList<Double>): Double {
        values.sort()
        val n = values.size
        return if (n % 2 == 1) values[n / 2] else (values[n / 2 - 1] + values[n / 2]) / 2
    }
}
