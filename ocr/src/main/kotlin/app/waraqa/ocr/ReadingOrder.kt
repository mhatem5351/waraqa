package app.waraqa.ocr

import app.waraqa.core.OcrLine
import app.waraqa.core.OcrPage
import app.waraqa.core.OcrWord
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal class Fragment(val quad: LineQuad, val words: List<OcrWord>)

/**
 * Clusters detector fragments into rows from top to bottom, then orders each row by its dominant script. Table cells
 * in the same row therefore land on one line, right to left for Arabic and left to right for Latin. A row with no
 * letters, such as a row of numbers, follows the direction of the page. Positions are measured with the page's skew
 * removed, because 2 degrees across a full-width line already spans more than the gap between two lines.
 */
internal fun assembleReadingOrder(fragments: List<Fragment>): OcrPage {
    val present = fragments.filter { it.words.isNotEmpty() }
    if (present.isEmpty()) return OcrPage(emptyList())

    val pageRtl = letterBalance(present) > 0
    val skew = pageSkew(present)
    val cosine = cos(skew)
    val sine = sin(skew)
    fun rowPosition(f: Fragment) = f.quad.centerY * cosine - f.quad.centerX * sine
    fun columnPosition(f: Fragment) = f.quad.centerX * cosine + f.quad.centerY * sine

    val rows = ArrayList<MutableList<Fragment>>()
    for (fragment in present.sortedBy { rowPosition(it) }) {
        val row = rows.lastOrNull()
        if (row != null && abs(rowPosition(fragment) - row.sumOf { rowPosition(it) } / row.size) < 0.5 * fragment.quad.height) {
            row += fragment
        } else {
            rows += mutableListOf(fragment)
        }
    }

    val lines = rows.map { row ->
        val balance = letterBalance(row)
        val hasLetters = row.any { f -> f.words.any { w -> w.text.any { it.isLetter() } } }
        val rtl = if (hasLetters) balance >= 0 else pageRtl
        val ordered = if (rtl) row.sortedByDescending { columnPosition(it) } else row.sortedBy { columnPosition(it) }
        OcrLine(ordered.flatMap { it.words })
    }
    return OcrPage(lines)
}

/** Median angle of the lines long enough to measure one reliably, in radians. */
private fun pageSkew(fragments: List<Fragment>): Double {
    val angles = fragments.mapNotNull { f ->
        val q = f.quad
        val dx = q.xs[1] - q.xs[0]
        val dy = q.ys[1] - q.ys[0]
        if (dx > 2 * abs(dy) && q.width >= 3 * q.height) atan2(dy, dx) else null
    }.sorted()
    return if (angles.isEmpty()) 0.0 else angles[angles.size / 2]
}

/** Arabic letters minus Latin letters. */
private fun letterBalance(fragments: List<Fragment>): Int {
    var balance = 0
    for (fragment in fragments) {
        for (word in fragment.words) {
            for (c in word.text) {
                if (isArabicLetter(c)) balance++ else if (c in 'a'..'z' || c in 'A'..'Z') balance--
            }
        }
    }
    return balance
}
