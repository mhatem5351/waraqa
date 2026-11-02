package app.waraqa.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineTextTest {
    private fun tokens(visual: String): List<Token> {
        val out = ArrayList<Token>()
        var x = 0f
        var i = 0
        while (i < visual.length) {
            val cp = visual.codePointAt(i)
            val ch = String(Character.toChars(cp))
            out += Token(ch, x, x + 8, 0.9f)
            x += 8
            i += ch.length
        }
        return out
    }

    private fun logical(visual: String) = visualToLogical(tokens(visual)).joinToString("") { it.ch }

    private val page = LineQuad(doubleArrayOf(0.0, 1000.0, 1000.0, 0.0), doubleArrayOf(0.0, 0.0, 50.0, 50.0))

    private fun words(visual: String) = buildWords(tokens(visual), page, visual.length * 8, 1000, 1000)

    @Test
    fun arabicIsReversedToLogicalOrder() {
        assertEquals("مرحبا بالعالم", logical("ملاعلاب ابحرم"))
    }

    @Test
    fun latinAndDigitRunsStayInReadingOrderInsideArabic() {
        assertEquals("السعر USD 2024", logical("USD 2024 رعسلا"))
        assertEquals("فاتورة رقم INV-2024/15 بتاريخ", logical("خيراتب INV-2024/15 مقر ةروتاف"))
    }

    @Test
    fun lineWithNoArabicLetterIsUntouched() {
        assertEquals("Hello, world (test) 12", logical("Hello, world (test) 12"))
        assertEquals("1,234.50 (USD)", logical("1,234.50 (USD)"))
    }

    @Test
    fun bracketsMirrorInArabicLines() {
        assertEquals("(مرحبا)", logical("(ابحرم)"))
    }

    @Test
    fun combiningMarkFollowsItsLetterAfterReversal() {
        val word = "كَتَب"
        assertEquals(word, logical(word.reversed()))
    }

    @Test
    fun wordsComeBackInLogicalOrderWithBoxesOnTheirOwnInk() {
        val result = words("ملاعلاب ابحرم")
        assertEquals(listOf("مرحبا", "بالعالم"), result.map { it.text })
        assertTrue(result.all { it.rightToLeft })
        assertTrue("first logical word sits on the right", result[0].box.left > result[1].box.left)
    }

    @Test
    fun rightToLeftIsSetPerWord() {
        val result = words("INV-77 مقر")
        assertEquals(listOf("رقم", "INV-77"), result.map { it.text })
        assertTrue(result[0].rightToLeft)
        assertFalse(result[1].rightToLeft)
    }

    @Test
    fun presentationFormsFoldToBaseLetters() {
        assertEquals("لا", normalizeWord("ﻻ"))
        assertEquals("الله", normalizeWord("ﷲ"))
        assertEquals("أ", normalizeWord("أ"))
        assertEquals("ab", normalizeWord("a‏b"))
    }

    @Test
    fun dictionaryKeepsDuplicatesAndBlankIsClassZero() {
        val vocabulary = Vocabulary.parse("a\nb\na\n \n")
        assertEquals(5, vocabulary.size)
        assertEquals("", vocabulary[0])
        assertEquals("a", vocabulary[3])
        assertEquals(" ", vocabulary[4])
    }

    @Test
    fun ctcCollapsesRepeatsAndKeepsTiming() {
        val vocabulary = Vocabulary.parse("a\nb\n")
        val classes = vocabulary.size
        val frames = intArrayOf(1, 1, 0, 1, 2, 0)
        val probs = FloatArray(frames.size * classes)
        frames.forEachIndexed { t, c -> probs[t * classes + c] = 0.5f + t * 0.01f }
        val out = ArrayList<Token>()
        decodeCtc(probs, 0, frames.size, vocabulary, 8f, { it }, out)
        assertEquals(listOf("a", "a", "b"), out.map { it.ch })
        assertEquals(0f, out[0].x0, 0f)
        assertEquals(16f, out[0].x1, 0f)
        assertEquals(24f, out[1].x0, 0f)
        assertEquals(0.51f, out[0].prob, 1e-5f)
    }

    @Test
    fun emptyInputGivesNoWords() {
        assertTrue(buildWords(emptyList(), page, 16, 1000, 1000).isEmpty())
        assertNull(InkGap.plan(emptyList(), ByteArray(0), LineImage(0, 16, 16), IntArray(256), ByteArray(0)))
    }
}
