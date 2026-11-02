package app.waraqa.pdf

import app.waraqa.core.OcrLine
import app.waraqa.core.OcrPage
import java.text.Bidi
import java.text.Normalizer
import kotlin.math.abs

/** Turns OCR words into character codes for the glyphless font, shared across a whole file. */
internal class TextEncoder {
    /** Supplementary code point to its private-use character code. Written into the ToUnicode CMap at the end. */
    val supplementary = LinkedHashMap<Int, Int>()

    /**
     * Returns character codes in visual order, left to right on the page, or an empty array if nothing printable is left.
     *
     * The file holds Arabic in visual order, as PDFs from Word and Chrome do, because viewers rebuild logical order
     * from it. Tesseract's logical order under a mirrored `Tm` extracts reversed in MuPDF, pdf.js, PDFKit and pypdf, and
     * no logical-order alternative tried also works in PDFium. Visual order worked in all of them, and in poppler.
     */
    fun encode(text: String, rightToLeft: Boolean): IntArray {
        val clean = Normalizer.normalize(text, Normalizer.Form.NFC).trim()
        if (clean.isEmpty()) return IntArray(0)
        val out = IntArray(clean.length)
        var count = 0

        val chars = clean.toCharArray()
        if (!Bidi.requiresBidi(chars, 0, chars.size)) {
            count = appendRun(clean, 0, clean.length, reversed = false, out, count)
            return out.copyOf(count)
        }
        val direction = if (rightToLeft) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT
        val bidi = Bidi(clean, direction)
        val runs = bidi.runCount
        val levels = ByteArray(runs) { bidi.getRunLevel(it).toByte() }
        val order = Array<Any>(runs) { it }
        Bidi.reorderVisually(levels, 0, order, 0, runs)
        for (entry in order) {
            val run = entry as Int
            val reversed = bidi.getRunLevel(run) and 1 == 1
            count = appendRun(clean, bidi.getRunStart(run), bidi.getRunLimit(run), reversed, out, count)
        }
        return out.copyOf(count)
    }

    private fun appendRun(text: String, start: Int, end: Int, reversed: Boolean, out: IntArray, startCount: Int): Int {
        var count = startCount
        if (reversed) {
            var i = end
            while (i > start) {
                val codePoint = text.codePointBefore(i)
                i -= Character.charCount(codePoint)
                val code = codeFor(codePoint)
                if (code >= 0) out[count++] = code
            }
        } else {
            var i = start
            while (i < end) {
                val codePoint = text.codePointAt(i)
                i += Character.charCount(codePoint)
                val code = codeFor(codePoint)
                if (code >= 0) out[count++] = code
            }
        }
        return count
    }

    private fun codeFor(codePoint: Int): Int = when {
        codePoint == '\t'.code || codePoint == '\n'.code || codePoint == '\r'.code -> ' '.code
        codePoint < 0x20 || codePoint in 0x7F..0x9F -> DROPPED
        codePoint == 0x061C || codePoint == 0x200E || codePoint == 0x200F -> DROPPED // Bidi marks.
        codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069 -> DROPPED // Bidi embeddings and isolates.
        codePoint == 0xFEFF || codePoint == 0xFFFE || codePoint == 0xFFFF -> DROPPED
        codePoint in 0xD800..0xDFFF -> DROPPED // Lone surrogate.
        codePoint in PRIVATE_USE_START..PRIVATE_USE_END -> DROPPED // Those codes stand for supplementary characters.
        codePoint < 0x10000 -> codePoint
        else -> supplementary[codePoint] ?: run {
            val code = PRIVATE_USE_START + supplementary.size
            if (code > PRIVATE_USE_END) DROPPED else code.also { supplementary[codePoint] = it }
        }
    }

    private companion object {
        const val DROPPED = -1
        const val PRIVATE_USE_START = 0xE000
        const val PRIVATE_USE_END = 0xF8FF
    }
}

/**
 * Writes the invisible text of a page, following Tesseract's TessPDFRenderer::GetPDFTextObjects:
 * `3 Tr`, one `Tm` per word, and `Tz` to stretch the word's fixed-pitch advances over its box.
 */
internal object TextLayer {
    private const val FONT_NAME = "/F0"
    private const val SPACE = 0x20
    private const val MIN_FONT_SIZE = 1.0

    /** Words whose bottom edge stays within this fraction of the line's height sit on one shared baseline. */
    private const val BASELINE_TOLERANCE = 0.25f

    private class Placed(
        val codes: IntArray,
        val rightToLeft: Boolean,
        val left: Double,
        val width: Double,
        val fontSize: Double,
        val baseline: Double,
    ) {
        var spaceBefore = false
        var spaceAfter = false
    }

    fun append(out: StringBuilder, ocr: OcrPage, widthPt: Float, heightPt: Float, encoder: TextEncoder): Boolean {
        val start = out.length
        out.append("BT\n3 Tr\n")
        val before = out.length
        var lastSize = -1.0
        var lastStretch = -1.0
        for (line in ocr.lines) {
            for (word in place(line, widthPt, heightPt, encoder)) {
                // One equal slot per code point, marks included. Overlapping marks on their base loses letters in PDFKit.
                val advance = word.width / word.codes.size
                val stretch = 100.0 * advance * 1000.0 / (word.fontSize * GlyphlessFont.ADVANCE)
                if (word.fontSize != lastSize) {
                    out.append(FONT_NAME).append(' ').appendNumber(word.fontSize).append(" Tf\n")
                    lastSize = word.fontSize
                }
                if (stretch != lastStretch) {
                    out.appendNumber(stretch).append(" Tz\n")
                    lastStretch = stretch
                }
                val x = if (word.spaceBefore) word.left - advance else word.left
                out.append("1 0 0 1 ").appendNumber(x).append(' ').appendNumber(word.baseline).append(" Tm\n[<")
                if (word.spaceBefore) out.appendHex4(SPACE)
                word.codes.forEach { out.appendHex4(it) }
                if (word.spaceAfter) out.appendHex4(SPACE)
                out.append(">] TJ\n")
            }
        }
        if (out.length == before) {
            out.setLength(start)
            return false
        }
        out.append("ET\n")
        return true
    }

    /** Keeps the line's reading order, which is the file order, and works out where its spaces go. */
    private fun place(line: OcrLine, widthPt: Float, heightPt: Float, encoder: TextEncoder): List<Placed> {
        val words = line.words
        if (words.isEmpty()) return emptyList()
        // Viewers split lines when baselines wander, so nearby words share a line's median edges, as in Tesseract.
        val medianBottom = words.map { it.box.bottom }.sorted()[words.size / 2]
        val medianHeight = words.map { it.box.bottom - it.box.top }.sorted()[words.size / 2]

        val placed = ArrayList<Placed>(words.size)
        for (word in words) {
            val snapped = medianHeight > 0f && abs(word.box.bottom - medianBottom) <= BASELINE_TOLERANCE * medianHeight
            val bottom = (if (snapped) medianBottom else word.box.bottom).coerceIn(0f, 1f)
            val top = (if (snapped) medianBottom - medianHeight else word.box.top).coerceIn(0f, 1f)
            val left = word.box.left.coerceIn(0f, 1f) * widthPt.toDouble()
            val right = word.box.right.coerceIn(0f, 1f) * widthPt.toDouble()
            val height = (bottom - top) * heightPt.toDouble()
            if (right <= left || height <= 0.0) continue
            val codes = encoder.encode(word.text, word.rightToLeft)
            if (codes.isEmpty()) continue
            placed += Placed(
                codes = codes,
                rightToLeft = word.rightToLeft,
                left = left,
                width = right - left,
                fontSize = maxOf(height, MIN_FONT_SIZE),
                // The font's box runs from the baseline up one em, so the baseline is the box's bottom edge.
                baseline = heightPt * (1.0 - bottom),
            )
        }

        // Each gap on the page gets one space, on the side where the word's own text flow would put it.
        val leftToRight = placed.sortedBy { it.left }
        for (i in 0 until leftToRight.lastIndex) {
            val a = leftToRight[i]
            val b = leftToRight[i + 1]
            if (!a.rightToLeft) a.spaceAfter = true else b.spaceBefore = true
        }
        return placed
    }
}

private const val HEX_DIGITS = "0123456789ABCDEF"

internal fun StringBuilder.appendHex4(value: Int): StringBuilder {
    append(HEX_DIGITS[value shr 12 and 15])
    append(HEX_DIGITS[value shr 8 and 15])
    append(HEX_DIGITS[value shr 4 and 15])
    append(HEX_DIGITS[value and 15])
    return this
}

/** Fixed notation with up to three decimals. Never uses the locale or an exponent: both would corrupt a PDF. */
internal fun StringBuilder.appendNumber(value: Double): StringBuilder {
    var thousandths = Math.round(value * 1000.0)
    if (thousandths < 0) {
        append('-')
        thousandths = -thousandths
    }
    append(thousandths / 1000)
    val fraction = (thousandths % 1000).toInt()
    if (fraction != 0) {
        append('.')
        append(('0'.code + fraction / 100).toChar())
        val rest = fraction % 100
        if (rest != 0) {
            append(('0'.code + rest / 10).toChar())
            if (rest % 10 != 0) append(('0'.code + rest % 10).toChar())
        }
    }
    return this
}
