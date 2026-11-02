package app.waraqa.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    private fun n(text: String) = SearchText.normalize(text)

    @Test
    fun alefVariantsFold() {
        assertEquals(n("احمد"), n("أحمد"))
        assertEquals(n("اسلام"), n("إسلام"))
        assertEquals(n("امن"), n("آمن"))
        assertEquals(n("الله"), n("ٱلله"))
    }

    @Test
    fun taMarbutaAndYaFold() {
        assertEquals(n("مدرسه"), n("مدرسة"))
        assertEquals(n("علي"), n("على"))
        assertEquals(n("كرسي"), n("كرسى"))
        assertEquals(n("مومن"), n("مؤمن"))
        assertEquals(n("ماييه"), n("مائية"))
    }

    @Test
    fun tashkeelAndKashidaGo() {
        assertEquals("محمد", n("مُحَمَّد"))
        assertEquals("محمد", n("محـــمد"))
        assertEquals(n("كتب"), n("كَتَبَ"))
    }

    @Test
    fun presentationFormsFold() {
        // Letters in their initial, medial and final shapes, and lam-alef.
        assertEquals("كتاب", n("ﻛﺘﺎﺏ"))
        assertEquals("لا", n("ﻻ"))
    }

    @Test
    fun digitsFold() {
        assertEquals("2026", n("٢٠٢٦"))
        assertEquals("2026", n("۲۰۲۶"))
    }

    @Test
    fun latinCaseAndAccentsFold() {
        assertEquals("cafe", n("CAFÉ"))
        assertEquals("resume", n("Résumé"))
        assertEquals("invoice", n("INVOICE"))
        // Must not depend on a Turkish default locale.
        assertEquals("i", n("I"))
    }

    @Test
    fun whitespaceCollapses() {
        assertEquals("a b", n("  a \n\t b  "))
        assertEquals("a b", n("a  b"))
        assertEquals("", n("   "))
    }

    @Test
    fun bidiControlsGo() {
        assertEquals("نص", n("‫نص‬‏"))
    }

    @Test
    fun allTermsMustMatchInAnyOrder() {
        val page = n("الفاتورة الضريبية\nمدفوعة بالكامل")
        assertTrue(SearchText.matches(page, SearchText.tokens("مدفوعه الفاتوره")))
        assertTrue(SearchText.matches(page, SearchText.tokens("الضريبيه")))
        assertFalse(SearchText.matches(page, SearchText.tokens("الفاتورة مرفوضة")))
        assertFalse(SearchText.matches(page, SearchText.tokens("   ")))
    }

    @Test
    fun snippetCentresOnTheMatchAndUsesOriginalText() {
        val raw = "بداية النص " + "كلمة ".repeat(60) + "الفاتورة الضريبية" + " نهاية".repeat(60)
        val snippet = SearchText.snippet(raw, SearchText.tokens("الفاتوره"))
        assertNotNull(snippet)
        assertTrue(snippet!!, snippet.contains("الفاتورة"))
        assertTrue(snippet.startsWith("…") && snippet.endsWith("…"))
        assertTrue("Too long: ${snippet.length}", snippet.length <= 110)
    }

    @Test
    fun snippetMapsThroughTashkeel() {
        val raw = "قال مُحَمَّد إن\nالأمر"
        val snippet = SearchText.snippet(raw, SearchText.tokens("محمد"))
        assertEquals("قال مُحَمَّد إن الأمر", snippet)
    }

    @Test
    fun snippetOfShortTextHasNoEllipsis() {
        assertEquals("Invoice 12", SearchText.snippet("Invoice 12", listOf("invoice")))
        assertNull(SearchText.snippet("Invoice 12", listOf("receipt")))
    }

    @Test
    fun snippetKeepsSupplementaryCharactersWhole() {
        val raw = "😀".repeat(100) + "needle" + "😀".repeat(100)
        val snippet = SearchText.snippet(raw, listOf("needle"))!!
        snippet.forEachIndexed { i, c ->
            if (c.isHighSurrogate()) assertTrue(snippet[i + 1].isLowSurrogate())
            if (c.isLowSurrogate()) assertTrue(snippet[i - 1].isHighSurrogate())
        }
    }
}
