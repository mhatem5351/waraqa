package app.waraqa.data

import app.waraqa.core.Point
import app.waraqa.core.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

class NamingAndSizingTest {
    private val cairo = ZoneId.of("Africa/Cairo")
    private val sample = LocalDateTime.of(2026, 11, 2, 20, 40).atZone(cairo).toInstant().toEpochMilli()

    @Test
    fun datesFollowTheLocale() {
        assertEquals("2 Nov 2026, 20:40", Naming.localizedDateTime(sample, cairo, Locale.UK))
        assertTrue(Naming.localizedDateTime(sample, cairo, Locale.US).contains("Nov 2, 2026"))
        assertTrue(Naming.localizedDateTime(sample, cairo, Locale.forLanguageTag("ar-EG")).isNotBlank())
    }

    @Test
    fun fileNamesAreSafe() {
        assertEquals("Invoice.pdf", Naming.pdfFileName("Invoice"))
        assertEquals("a-b-c-d.pdf", Naming.pdfFileName("a/b\\c:d"))
        assertEquals("فاتورة أكتوبر.pdf", Naming.pdfFileName("  فاتورة   أكتوبر "))
        assertEquals("Waraqa scan.pdf", Naming.pdfFileName("///"))
        assertEquals("Waraqa scan.pdf", Naming.pdfFileName(""))
        assertEquals("Waraqa scan.pdf", Naming.pdfFileName("..."))
        assertEquals("a b.pdf", Naming.pdfFileName("a\nb"))
        assertEquals("نص.pdf", Naming.pdfFileName("‏نص‬"))
    }

    @Test
    fun longNamesAreCutWithoutBreakingACharacter() {
        val name = Naming.pdfFileName("😀".repeat(60))
        assertTrue(name.length <= 84)
        assertFalse(name.removeSuffix(".pdf").last().isHighSurrogate())
        val encoded = Naming.pdfFileName("ا".repeat(300)).toByteArray(Charsets.UTF_8)
        assertTrue("File names are limited to 255 bytes", encoded.size <= 255)
    }

    @Test
    fun pageSizeKeepsAspectWithA4ShortSide() {
        val (w, h) = Sizing.pageSizePoints(1654, 2339)
        assertEquals(595.28f, w, 0.01f)
        assertEquals(841.8f, h, 0.5f)
        val (lw, lh) = Sizing.pageSizePoints(2339, 1654)
        assertEquals(841.8f, lw, 0.5f)
        assertEquals(595.28f, lh, 0.01f)
    }

    @Test
    fun aVeryLongReceiptStaysInsideThePdfLimit() {
        val (w, h) = Sizing.pageSizePoints(100, 10_000)
        assertEquals(14_400f, h, 0.01f)
        assertEquals(144f, w, 0.01f)
    }

    @Test
    fun qualitiesMapToTheBrief() {
        assertEquals(1241, ExportSpec.SMALL.shortSidePx)
        assertEquals(1654, ExportSpec.BALANCED.shortSidePx)
        assertEquals(2481, ExportSpec.HIGH.shortSidePx)
        assertEquals(listOf(68, 78, 88), ExportSpec.entries.map { it.jpegQuality })
        assertEquals(ExportSpec.BALANCED, ExportSpec.of(PdfQuality.BALANCED))
    }

    @Test
    fun warpBudgetLandsTheShortSideOnTarget() {
        val budget = Sizing.warpPixelBudget(Quad.FULL, 3000, 4000, 1654)
        // A 3:4 page with a short side of 1654 has a long side of 2205.
        assertEquals(1654.0 * 2205.0, budget.toDouble(), 3000.0)
    }

    @Test
    fun warpBudgetUsesTheCroppedProportions() {
        val wideCrop = Quad(Point(0f, 0.4f), Point(1f, 0.4f), Point(1f, 0.6f), Point(0f, 0.6f))
        val budget = Sizing.warpPixelBudget(wideCrop, 1000, 1000, 100)
        assertEquals(100.0 * 500.0, budget.toDouble(), 5.0)
    }

    @Test
    fun smallOverflowsAreNotResampled() {
        assertEquals(1f, Sizing.scaleToShortSide(1000, 2000, 1000), 0f)
        assertEquals(1f, Sizing.scaleToShortSide(1020, 2000, 1000), 0f)
        assertEquals(0.5f, Sizing.scaleToShortSide(2000, 3000, 1000), 0.001f)
    }

    @Test
    fun onlyHugeOriginalsAreSubSampled() {
        assertEquals(1, Sizing.sampleSizeFor(3000, 4000))
        assertEquals(1, Sizing.sampleSizeFor(4000, 6000))
        assertEquals(2, Sizing.sampleSizeFor(8160, 6120))
        assertEquals(4, Sizing.sampleSizeFor(16320, 12240))
    }

    @Test
    fun thumbnailSamplingStaysAboveTheTarget() {
        assertEquals(1, Sizing.sampleSizeForLongSide(300, 400, 512))
        assertEquals(1, Sizing.sampleSizeForLongSide(600, 800, 512))
        assertEquals(4, Sizing.sampleSizeForLongSide(1654, 2339, 512))
    }
}
