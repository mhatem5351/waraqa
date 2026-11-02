package app.waraqa.data

import java.text.Normalizer

/**
 * Folds text for matching: case, Latin accents and Arabic spelling variants compare equal.
 * Alef forms become alef, ta marbuta becomes ha, alef maqsura and ya with hamza become ya, waw with hamza becomes waw,
 * Persian ya and kaf become Arabic ones, tashkeel and kashida go, and Arabic-Indic digits become ASCII.
 */
/** Where a search for [query] matches in [text], for highlighting: exactly what [DocumentRepository.search] would find. */
fun searchMatchRanges(text: String, query: String): List<IntRange> = SearchText.matchRanges(text, query)

internal object SearchText {
    fun normalize(text: String): String = Folder(text, keepOffsets = false).run().text

    /** Query terms. A page matches when it holds all of them, so word order and line breaks don't matter. */
    fun tokens(query: String): List<String> =
        normalize(query).split(' ').filter { it.isNotEmpty() }

    fun matches(normalizedText: String, tokens: List<String>): Boolean =
        tokens.isNotEmpty() && tokens.all { normalizedText.contains(it) }

    /** Where [query]'s words occur in [raw], in [raw]'s own indices: sorted, merged and end inclusive. */
    fun matchRanges(raw: String, query: String): List<IntRange> {
        val terms = tokens(query)
        if (terms.isEmpty()) return emptyList()
        val folded = Folder(raw, keepOffsets = true).run()
        val hits = ArrayList<IntRange>()
        for (term in terms) {
            var from = 0
            while (true) {
                val at = folded.text.indexOf(term, from)
                if (at < 0) break
                val start = folded.offsets[at]
                val next = at + term.length
                val end = if (next < folded.text.length) folded.offsets[next] else raw.length
                // A match can end inside one source glyph, such as half of a lam-alef ligature: keep the whole glyph.
                hits += start until maxOf(end, start + 1)
                from = next
            }
        }
        hits.sortBy { it.first }
        val merged = ArrayList<IntRange>(hits.size)
        for (hit in hits) {
            val last = merged.lastOrNull()
            if (last != null && hit.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, hit.last)
            } else {
                merged += hit
            }
        }
        return merged
    }

    /** A short extract of [raw] around the first token found, or null if none is there. */
    fun snippet(raw: String, tokens: List<String>, maxLength: Int = 96): String? {
        val folded = Folder(raw, keepOffsets = true).run()
        for (token in tokens) {
            val at = folded.text.indexOf(token)
            if (at >= 0) {
                val start = folded.offsets[at]
                val end = if (at + token.length < folded.text.length) folded.offsets[at + token.length] else raw.length
                return cut(raw, start, end, maxLength)
            }
        }
        return null
    }

    private fun cut(raw: String, matchStart: Int, matchEnd: Int, maxLength: Int): String {
        val context = ((maxLength - (matchEnd - matchStart)) / 2).coerceAtLeast(8)
        var from = (matchStart - context).coerceAtLeast(0)
        var to = (matchEnd + context).coerceAtMost(raw.length)
        // Prefer to start and end on a word boundary when one is close.
        if (from > 0) {
            val space = raw.indexOfWhitespace(from, matchStart)
            if (space >= 0) from = space + 1
        }
        if (to < raw.length) {
            val space = raw.lastIndexOfWhitespace(matchEnd, to)
            if (space >= 0) to = space
        }
        if (from > 0 && Character.isLowSurrogate(raw[from])) from++
        if (to < raw.length && Character.isLowSurrogate(raw[to])) to++
        val body = raw.substring(from, to).trim().replace(WHITESPACE, " ")
        return (if (from > 0) "…" else "") + body + (if (to < raw.length) "…" else "")
    }

    private fun String.indexOfWhitespace(from: Int, until: Int): Int {
        for (i in from until until) if (this[i].isWhitespace()) return i
        return -1
    }

    private fun String.lastIndexOfWhitespace(from: Int, until: Int): Int {
        for (i in until - 1 downTo from) if (this[i].isWhitespace()) return i
        return -1
    }

    private val WHITESPACE = Regex("\\s+")

    class Folded(val text: String, val offsets: IntArray)

    private class Folder(private val raw: String, private val keepOffsets: Boolean) {
        private val out = StringBuilder(raw.length)
        private var offsets = if (keepOffsets) IntArray(raw.length + 8) else EMPTY
        private var source = 0

        fun run(): Folded {
            var i = 0
            while (i < raw.length) {
                val codePoint = raw.codePointAt(i)
                source = i
                fold(codePoint)
                i += Character.charCount(codePoint)
            }
            if (out.isNotEmpty() && out[out.length - 1] == ' ') out.setLength(out.length - 1)
            return Folded(out.toString(), offsets)
        }

        private fun fold(codePoint: Int) {
            when {
                codePoint < 0x80 -> when {
                    codePoint in 'A'.code..'Z'.code -> emit(codePoint + 32)
                    codePoint <= 0x20 -> space()
                    else -> emit(codePoint)
                }
                codePoint in 0x0600..0x06FF -> foldArabic(codePoint)
                else -> foldOther(codePoint)
            }
        }

        private fun foldArabic(codePoint: Int) {
            when (codePoint) {
                0x0622, 0x0623, 0x0625, 0x0671, 0x0672, 0x0673 -> emit(0x0627) // Alef forms.
                0x0629 -> emit(0x0647) // Ta marbuta.
                0x0649, 0x0626, 0x06CC -> emit(0x064A) // Alef maqsura, ya with hamza, Persian ya.
                0x0624 -> emit(0x0648) // Waw with hamza.
                0x06A9 -> emit(0x0643) // Persian kaf.
                0x0640 -> Unit // Kashida.
                in 0x0660..0x0669 -> emit('0'.code + codePoint - 0x0660)
                in 0x06F0..0x06F9 -> emit('0'.code + codePoint - 0x06F0)
                else -> when (Character.getType(codePoint).toByte()) {
                    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> Unit // Tashkeel and marks.
                    else -> emit(codePoint)
                }
            }
        }

        private fun foldOther(codePoint: Int) {
            when (Character.getType(codePoint).toByte()) {
                Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.FORMAT -> return
                Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.CONTROL -> {
                    space()
                    return
                }
                else -> Unit
            }
            val text = String(Character.toChars(codePoint))
            val decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD)
            if (decomposed == text) {
                emit(Character.toLowerCase(codePoint))
                return
            }
            // Accented letters, presentation forms and compatibility characters. The output is fully decomposed, so this ends.
            var i = 0
            while (i < decomposed.length) {
                val part = decomposed.codePointAt(i)
                fold(part)
                i += Character.charCount(part)
            }
        }

        private fun space() {
            if (out.isNotEmpty() && out[out.length - 1] != ' ') emit(' '.code)
        }

        private fun emit(codePoint: Int) {
            val before = out.length
            out.appendCodePoint(codePoint)
            if (keepOffsets) {
                if (out.length > offsets.size) offsets = offsets.copyOf(maxOf(offsets.size * 2, out.length))
                for (k in before until out.length) offsets[k] = source
            }
        }

        private companion object {
            val EMPTY = IntArray(0)
        }
    }
}
