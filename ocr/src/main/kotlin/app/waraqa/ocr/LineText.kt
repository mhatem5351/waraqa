package app.waraqa.ocr

import app.waraqa.core.Box
import app.waraqa.core.OcrWord
import java.text.Normalizer

private val LTR_ATOM = Regex(
    "[A-Za-z0-9\\u0660-\\u0669\\u06f0-\\u06f9]" +
        "(?:[A-Za-z0-9\\u0660-\\u0669\\u06f0-\\u06f9 ,.:/@_%+&\\-]*[A-Za-z0-9\\u0660-\\u0669\\u06f0-\\u06f9%])?",
)

internal fun isArabicLetter(c: Char): Boolean = c in 'ؠ'..'ي' || c in 'ٮ'..'ۓ'

internal fun isArabicLetter(s: String): Boolean = s.any { isArabicLetter(it) }

private fun isDigitOrLatinLetter(c: Char) =
    c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in '٠'..'٩' || c in '۰'..'۹'

private fun mirror(ch: String): String = when (ch) {
    "(" -> ")"
    ")" -> "("
    "[" -> "]"
    "]" -> "["
    "{" -> "}"
    "}" -> "{"
    "<" -> ">"
    ">" -> "<"
    else -> ch
}

/**
 * Reorders visual tokens to logical order. The Arabic recogniser emits image order, left to right.
 * A line with no Arabic letter is already logical; Paddle's own reversal scrambles such lines at commas.
 * Otherwise the line is reversed, keeping each Latin or digit run in its reading order, and brackets are mirrored.
 */
internal fun visualToLogical(tokens: List<Token>): List<Token> {
    if (tokens.none { isArabicLetter(it.ch) }) return tokens
    val text = StringBuilder(tokens.size)
    val tokenAt = IntArray(tokens.sumOf { it.ch.length })
    tokens.forEachIndexed { index, token ->
        for (k in token.ch.indices) tokenAt[text.length + k] = index
        text.append(token.ch)
    }
    val parts = ArrayList<List<Token>>()
    var i = 0
    while (i < text.length) {
        val match = LTR_ATOM.matchAt(text, i)
        if (match != null) {
            val first = tokenAt[i]
            val last = tokenAt[match.range.last]
            parts += tokens.subList(first, last + 1)
            i = match.range.last + 1
        } else {
            val token = tokens[tokenAt[i]]
            parts += listOf(Token(mirror(token.ch), token.x0, token.x1, token.prob, token.word))
            i += token.ch.length
        }
    }
    parts.reverse()
    return parts.flatten()
}

private val BIDI_CONTROLS = Regex("[\\u200c-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")

/** NFC with presentation forms folded to base letters and bidi controls removed. */
internal fun normalizeWord(text: String): String {
    val stripped = BIDI_CONTROLS.replace(text, "")
    val folded = StringBuilder(stripped.length)
    for (c in stripped) {
        val presentation = c in 'ﭐ'..'﷿' || c in 'ﹰ'..'﻾'
        if (presentation) folded.append(Normalizer.normalize(c.toString(), Normalizer.Form.NFKC)) else folded.append(c)
    }
    return Normalizer.normalize(folded, Normalizer.Form.NFC)
}

/**
 * Builds the words of one line in logical order, from visual tokens.
 *
 * Boxes come from CTC frames: each visual word spans its first to last frame, widened by 0.6 of the line's character
 * pitch because CTC activations are narrower than glyphs, and capped at the midpoint to the neighbouring word.
 * They are then interpolated along the quad's top and bottom edges.
 */
internal fun buildWords(
    visual: List<Token>,
    quad: LineQuad,
    sw: Int,
    pageWidth: Int,
    pageHeight: Int,
    paddingFraction: Float = 0.6f,
): List<OcrWord> {
    if (visual.isEmpty()) return emptyList()

    val groups = ArrayList<IntArray>()
    var start = -1
    visual.forEachIndexed { i, t ->
        if (t.isSpace) {
            if (start >= 0) groups += intArrayOf(start, i - 1)
            start = -1
        } else if (start < 0) {
            start = i
        }
    }
    if (start >= 0) groups += intArrayOf(start, visual.size - 1)
    if (groups.isEmpty()) return emptyList()

    val characters = groups.sumOf { it[1] - it[0] + 1 }
    val span = groups.sumOf { (visual[it[1]].x1 - visual[it[0]].x0).toDouble() }
    val pitch = (span / characters).toFloat()
    val pad = paddingFraction * pitch

    val boxes = Array(groups.size) { g ->
        val range = groups[g]
        var x0 = visual[range[0]].x0 - pad
        var x1 = visual[range[1]].x1 + pad
        if (g > 0) x0 = maxOf(x0, (visual[groups[g - 1][1]].x1 + visual[range[0]].x0) / 2)
        if (g + 1 < groups.size) x1 = minOf(x1, (visual[range[1]].x1 + visual[groups[g + 1][0]].x0) / 2)
        for (i in range[0]..range[1]) visual[i].word = g
        interpolate(quad, (x0 / sw).coerceIn(0f, 1f), (x1 / sw).coerceIn(0f, 1f), pageWidth, pageHeight)
    }

    val words = ArrayList<OcrWord>(groups.size)
    val current = ArrayList<Token>()
    val lineHasArabic = visual.any { isArabicLetter(it.ch) }

    fun flush() {
        if (current.isEmpty()) return
        val raw = current.joinToString("") { it.ch }
        val text = normalizeWord(raw)
        if (text.isNotEmpty()) {
            val hasLtr = raw.any { isDigitOrLatinLetter(it) }
            val rtl = isArabicLetter(raw) || (lineHasArabic && !hasLtr)
            val confidence = current.sumOf { it.prob.toDouble() }.toFloat() / current.size
            words += OcrWord(text, boxes[current[0].word], rtl, confidence)
        }
        current.clear()
    }

    for (token in visualToLogical(visual)) {
        if (token.isSpace) flush() else current += token
    }
    flush()
    return words
}

private fun interpolate(q: LineQuad, r0: Float, r1: Float, pageWidth: Int, pageHeight: Int): Box {
    var minX = Double.MAX_VALUE
    var maxX = -Double.MAX_VALUE
    var minY = Double.MAX_VALUE
    var maxY = -Double.MAX_VALUE
    fun include(x: Double, y: Double) {
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
    }
    for (r in doubleArrayOf(r0.toDouble(), r1.toDouble())) {
        include(q.xs[0] + (q.xs[1] - q.xs[0]) * r, q.ys[0] + (q.ys[1] - q.ys[0]) * r)
        include(q.xs[3] + (q.xs[2] - q.xs[3]) * r, q.ys[3] + (q.ys[2] - q.ys[3]) * r)
    }
    return Box(
        (minX / pageWidth).toFloat().coerceIn(0f, 1f),
        (minY / pageHeight).toFloat().coerceIn(0f, 1f),
        (maxX / pageWidth).toFloat().coerceIn(0f, 1f),
        (maxY / pageHeight).toFloat().coerceIn(0f, 1f),
    )
}
