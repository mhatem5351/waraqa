package app.waraqa.ocr

import java.text.Normalizer

/** The spike's line-matched metric, ported so that Kotlin results compare directly with its Python numbers. */
internal class GtWord(val x0: Double, val x1: Double, val text: String)

internal class GtLine(val rtl: Boolean, val box: DoubleArray, val text: String, val words: List<GtWord> = emptyList())

/** Agreement between word boxes and ground truth along the line, for words that were read correctly. */
internal class WordBoxStats {
    private val sums = sortedMapOf<String, DoubleArray>()

    fun add(key: String, iou: Double) {
        val row = sums.getOrPut(key) { DoubleArray(3) }
        row[0] += 1.0
        row[1] += iou
        if (iou >= 0.7) row[2] += 1.0
    }

    fun mean(key: String) = sums[key]?.let { it[1] / it[0] } ?: 0.0

    override fun toString() = sums.entries.joinToString("; ") { (k, v) ->
        "%s n=%d meanIoU=%.3f frac>=0.7=%.3f".format(k, v[0].toInt(), v[1] / v[0], v[2] / v[0])
    }
}

internal class GtPage(val name: String, val category: String, val homography: DoubleArray?, val lines: List<GtLine>)

internal class Score(
    var lineCharErrors: Int = 0,
    var lineChars: Int = 0,
    var lineWordErrors: Int = 0,
    var lineWords: Int = 0,
    var pageCharErrors: Int = 0,
    var pageChars: Int = 0,
    var recalled: Int = 0,
    var recallTotal: Int = 0,
) {
    val cer get() = 100.0 * lineCharErrors / maxOf(1, lineChars)
    val wer get() = 100.0 * lineWordErrors / maxOf(1, lineWords)
    val pageCer get() = 100.0 * pageCharErrors / maxOf(1, pageChars)
    val recall get() = 100.0 * recalled / maxOf(1, recallTotal)

    operator fun plusAssign(o: Score) {
        lineCharErrors += o.lineCharErrors
        lineChars += o.lineChars
        lineWordErrors += o.lineWordErrors
        lineWords += o.lineWords
        pageCharErrors += o.pageCharErrors
        pageChars += o.pageChars
        recalled += o.recalled
        recallTotal += o.recallTotal
    }

    override fun toString() = "CER %.2f WER %.2f recall %.2f pageCER %.2f".format(cer, wer, recall, pageCer)
}

internal object OcrScoring {
    fun parseGt(text: String): List<GtPage> {
        val pages = ArrayList<GtPage>()
        var name = ""
        var category = ""
        var homography: DoubleArray? = null
        var lines = ArrayList<GtLine>()
        fun finish() {
            if (name.isNotEmpty()) pages += GtPage(name, category, homography, lines)
        }
        for (row in text.split('\n')) {
            if (row.isEmpty()) continue
            val cells = row.split('\t')
            if (cells[0] == "P") {
                finish()
                name = cells[1]
                category = cells[2]
                homography = if (cells[3] == "-") null else cells[3].split(',').map { it.toDouble() }.toDoubleArray()
                lines = ArrayList()
            } else {
                val words = cells.getOrNull(4).orEmpty().split('|').filter { it.isNotEmpty() }.map { entry ->
                    val parts = entry.split(',', limit = 3)
                    GtWord(parts[0].toDouble(), parts[1].toDouble(), parts[2])
                }
                lines += GtLine(cells[1] == "rtl", cells[2].split(',').map { it.toDouble() }.toDoubleArray(), cells[3], words)
            }
        }
        finish()
        return pages
    }

    fun parseBaseline(text: String): Map<String, Score> = text.split('\n').filter { it.isNotEmpty() }.associate { row ->
        val c = row.split('\t')
        val v = c.drop(2).map { it.toInt() }
        "${c[0]}|${c[1]}" to Score(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])
    }

    /** [scale] maps ground-truth pixels to the pixels of the image that was recognised. */
    fun score(gt: GtPage, condition: String, result: OcrResult, scale: Double = 1.0): Score {
        val h = if (condition == "clean") null else gt.homography
        val boxes = gt.lines.map { gtBox(it, h, scale) }
        val perLine = List(gt.lines.size) { ArrayList<Fragment>() }
        val unmatched = ArrayList<Fragment>()
        for (f in result.fragments) {
            if (f.words.isEmpty()) continue
            var best = -1
            var bestOverlap = 0.0
            boxes.forEachIndexed { i, b ->
                val overlapY = minOf(f.quad.maxY, b.maxY) - maxOf(f.quad.minY, b.minY)
                val overlapX = minOf(f.quad.maxX, b.maxX) - maxOf(f.quad.minX, b.minX)
                if (overlapY > 0 && overlapX > 0) {
                    val v = overlapY / maxOf(1.0, minOf(f.quad.maxY - f.quad.minY, b.maxY - b.minY))
                    if (v > bestOverlap) {
                        best = i
                        bestOverlap = v
                    }
                }
            }
            if (best >= 0 && bestOverlap >= 0.3) perLine[best] += f else unmatched += f
        }

        val score = Score()
        val references = ArrayList<String>()
        gt.lines.forEachIndexed { i, line ->
            val ordered = if (line.rtl) perLine[i].sortedByDescending { it.quad.centerX } else perLine[i].sortedBy { it.quad.centerX }
            val hypothesis = norm(ordered.joinToString(" ") { f -> f.words.joinToString(" ") { it.text } })
            val reference = norm(line.text)
            references += reference
            score.lineCharErrors += levenshtein(reference.toList(), hypothesis.toList())
            score.lineChars += reference.length
            val refWords = words(reference)
            score.lineWordErrors += levenshtein(refWords, words(hypothesis))
            score.lineWords += refWords.size
        }
        val extra = norm(unmatched.joinToString(" ") { f -> f.words.joinToString(" ") { it.text } })
        score.lineCharErrors += extra.length
        score.lineWordErrors += words(extra).size

        val page = norm(result.page.plainText())
        val referencePage = norm(references.joinToString(" "))
        score.pageCharErrors = levenshtein(referencePage.toList(), page.toList())
        score.pageChars = referencePage.length
        val available = HashMap<String, Int>()
        for (w in bag(page)) available[w] = (available[w] ?: 0) + 1
        for (w in bag(referencePage)) {
            score.recallTotal++
            val left = available[w] ?: 0
            if (left > 0) {
                available[w] = left - 1
                score.recalled++
            }
        }
        return score
    }

    /** The spike's word-box check: x-IoU of each ground-truth word against the best unused word on its line. */
    fun scoreWordBoxes(gt: GtPage, condition: String, result: OcrResult, pageWidth: Int, pageHeight: Int, stats: WordBoxStats, scale: Double = 1.0) {
        val h = if (condition == "clean") null else gt.homography
        for (line in gt.lines.filter { it.words.isNotEmpty() }) {
            val b = gtBox(line, h, scale)
            val onLine = result.fragments.filter { f ->
                val overlapY = minOf(f.quad.maxY, b.maxY) - maxOf(f.quad.minY, b.minY)
                val overlapX = minOf(f.quad.maxX, b.maxX) - maxOf(f.quad.minX, b.minX)
                overlapX > 0 && overlapY / maxOf(1.0, minOf(f.quad.maxY - f.quad.minY, b.maxY - b.minY)) >= 0.3
            }.flatMap { it.words }
            val used = HashSet<Int>()
            val ymid = (line.box[1] + line.box[3]) / 2
            for (word in line.words) {
                val x0 = mapX(word.x0, ymid, h) * scale
                val x1 = mapX(word.x1, ymid, h) * scale
                var best = -1
                var bestIou = 0.0
                onLine.forEachIndexed { i, w ->
                    if (i !in used) {
                        val a0 = w.box.left.toDouble() * pageWidth
                        val a1 = w.box.right.toDouble() * pageWidth
                        val inter = maxOf(0.0, minOf(a1, x1) - maxOf(a0, x0))
                        val iou = inter / maxOf(1e-6, maxOf(a1, x1) - minOf(a0, x0))
                        if (iou > bestIou) {
                            best = i
                            bestIou = iou
                        }
                    }
                }
                if (best >= 0) used += best
                val target = bareWord(norm(word.text))
                if (best >= 0 && bareWord(norm(onLine[best].text)) == target) {
                    val arabic = target.any { isArabicLetter(it) }
                    stats.add(if (!line.rtl) "ltrLine" else if (arabic) "rtlLine-arabic" else "rtlLine-latinOrDigit", bestIou)
                    if (!arabic && line.rtl && !onLine[best].rightToLeft) stats.add("rtlLine-latinOrDigit-ltrFlag", bestIou)
                }
            }
        }
    }

    private fun mapX(x: Double, y: Double, h: DoubleArray?): Double {
        if (h == null) return x
        return (h[0] * x + h[1] * y + h[2]) / (h[6] * x + h[7] * y + h[8])
    }

    private fun bareWord(w: String) = w.dropWhile { isPunctuationOrSymbol(it) }.dropLastWhile { isPunctuationOrSymbol(it) }

    /** Word recall regardless of order, for pages where lines are not in their normal places. */
    fun bagRecall(gt: GtPage, text: String): Double {
        val available = HashMap<String, Int>()
        for (w in bag(norm(text))) available[w] = (available[w] ?: 0) + 1
        val reference = bag(norm(gt.lines.joinToString(" ") { it.text }))
        var hits = 0
        for (w in reference) {
            val left = available[w] ?: 0
            if (left > 0) {
                available[w] = left - 1
                hits++
            }
        }
        return 100.0 * hits / maxOf(1, reference.size)
    }

    private class Bounds(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double)

    private fun gtBox(line: GtLine, h: DoubleArray?, scale: Double): Bounds {
        val b = line.box
        val px = doubleArrayOf(b[0], b[2], b[2], b[0])
        val py = doubleArrayOf(b[1], b[1], b[3], b[3])
        val xs = DoubleArray(4)
        val ys = DoubleArray(4)
        for (i in 0 until 4) {
            if (h == null) {
                xs[i] = px[i]
                ys[i] = py[i]
            } else {
                val w = h[6] * px[i] + h[7] * py[i] + h[8]
                xs[i] = (h[0] * px[i] + h[1] * py[i] + h[2]) / w
                ys[i] = (h[3] * px[i] + h[4] * py[i] + h[5]) / w
            }
        }
        return Bounds(xs.min() * scale, ys.min() * scale, xs.max() * scale, ys.max() * scale)
    }

    private val BIDI = Regex("[\\u200c-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val SPACES = Regex("\\s+")

    fun norm(text: String): String {
        val nfc = BIDI.replace(Normalizer.normalize(text, Normalizer.Form.NFC), "")
        val folded = StringBuilder(nfc.length)
        for (c in nfc) {
            if (c in 'ﭐ'..'﷿' || c in 'ﹰ'..'﻿') {
                folded.append(Normalizer.normalize(c.toString(), Normalizer.Form.NFKC))
            } else {
                folded.append(c)
            }
        }
        return SPACES.replace(folded, " ").trim()
    }

    private fun words(s: String) = if (s.isEmpty()) emptyList() else s.split(' ')

    private fun isPunctuationOrSymbol(c: Char) = when (Character.getType(c).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
        Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
        Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL,
        -> true
        else -> false
    }

    private fun bag(s: String) = words(s)
        .map { bareWord(it) }
        .filter { it.isNotEmpty() }

    fun <T> levenshtein(a: List<T>, b: List<T>): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var previous = IntArray(b.size + 1) { it }
        var current = IntArray(b.size + 1)
        for (i in a.indices) {
            current[0] = i + 1
            for (j in b.indices) {
                val substitute = previous[j] + if (a[i] == b[j]) 0 else 1
                current[j + 1] = minOf(substitute, previous[j + 1] + 1, current[j] + 1)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.size]
    }
}
