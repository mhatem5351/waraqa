package app.waraqa.data

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchMatchRangesTest {
    private fun hits(text: String, query: String) = searchMatchRanges(text, query).map { text.substring(it) }

    @Test
    fun isCaseInsensitive() {
        assertEquals(listOf("Invoice"), hits("Invoice 42", "invoice"))
    }

    @Test
    fun ignoresArabicMarksInTextAndQuery() {
        assertEquals(listOf("مُسْتَنَد"), hits("هذا مُسْتَنَد مهم", "مستند"))
        assertEquals(listOf("مستند"), hits("هذا مستند مهم", "مُسْتَنَد"))
    }

    @Test
    fun unifiesArabicLetterVariants() {
        assertEquals(listOf("أحمد"), hits("السيد أحمد", "احمد"))
        assertEquals(listOf("فاتورة"), hits("فاتورة كهرباء", "فاتوره"))
        assertEquals(listOf("مصطفى"), hits("مصطفى", "مصطفي"))
    }

    @Test
    fun ignoresKashida() {
        assertEquals(listOf("كتـــاب"), hits("كتـــاب", "كتاب"))
    }

    @Test
    fun matchesEveryWordAndMergesAdjacent() {
        assertEquals(listOf("red", "blue"), hits("red and blue", "blue red"))
        assertEquals(listOf("abcd"), hits("abcd", "ab cd"))
    }

    @Test
    fun treatsDigitScriptsAlike() {
        assertEquals(listOf("٢٠٢٦"), hits("سنة ٢٠٢٦", "2026"))
    }

    @Test
    fun matchesWhatTheRepositorySearchFolds() {
        assertEquals(listOf("Résumé"), hits("My Résumé.pdf", "resume"))
        assertEquals(listOf("کتاب"), hits("کتاب", "كتاب"))
        assertEquals(listOf("علی"), hits("علی", "علي"))
        assertEquals(listOf("\uFEFB"), hits("\uFEFB", "لا"))
    }

    @Test
    fun blankQueryMatchesNothing() {
        assertEquals(emptyList<String>(), hits("anything", "   "))
    }
}
