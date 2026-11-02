package app.waraqa.imaging

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.waraqa.core.PageFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BinarizeTest {
    private val w = 1800
    private val h = 2500
    private val paper = Color.rgb(232, 228, 218)

    @Test
    fun keepsTextAndLeavesBlankPaperCleanUnderAShadow() {
        val truth = TestScenes.textPage(w, h, Color.WHITE, Color.BLACK)
        val page = TestScenes.textPage(w, h, paper, Color.rgb(25, 25, 25))
        TestScenes.applyShadow(page, 1f, 0.35f)
        TestScenes.addNoise(page, 3f)

        val bits = Imaging.binarize(page)

        var inkKept = 0
        var ink = 0
        var falseBlack = 0
        var blank = 0
        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                val l = truth.luma(x, y)
                if (l < 60) {
                    ink++
                    if (bits.isBlack(x, y)) inkKept++
                } else if (l > 250) {
                    blank++
                    if (bits.isBlack(x, y)) falseBlack++
                }
            }
        }
        val recall = inkKept.toDouble() / ink
        val falseRate = falseBlack.toDouble() / blank
        assertTrue("text recall $recall", recall > 0.97)
        assertTrue("false black rate $falseRate", falseRate < 0.02)

        val margin = blackFraction(bits, 10, 10, w - 10, (h * 0.10).toInt())
        assertEquals("top margin is clean", 0.0, margin, 1e-5)
        val bottom = blackFraction(bits, 10, (h * 0.90).toInt(), w - 10, h - 10)
        assertEquals("bottom margin, deepest shadow, is clean", 0.0, bottom, 1e-5)
    }

    @Test
    fun blankNoisyPaperStaysWhite() {
        val page = TestScenes.blank(w, h, Color.rgb(140, 138, 132))
        TestScenes.applyShadow(page, 1f, 0.55f)
        TestScenes.addNoise(page, 7f)
        val bits = Imaging.binarize(page)
        val black = blackFraction(bits, 0, 0, w, h)
        assertTrue("salt and pepper on blank paper: $black", black < 1e-4)
    }

    @Test
    fun fineDotsAndDiacriticsSurvive() {
        val page = TestScenes.textPage(w, h, paper, Color.rgb(30, 30, 30))
        val canvas = Canvas(page)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(45, 45, 45) }
        // Isolated dots the size of a nuqta at this resolution, in a blank margin.
        val positions = (0 until 40).map { 60f + it * 42f to h * 0.05f }
        for ((x, y) in positions) canvas.drawCircle(x, y, 2.5f, dot)
        TestScenes.applyShadow(page, 1f, 0.6f)

        val bits = Imaging.binarize(page)
        var kept = 0
        for ((x, y) in positions) {
            if (bits.isBlack(x.toInt(), y.toInt())) kept++
        }
        assertTrue("kept $kept of ${positions.size} dots", kept >= 39)
    }

    @Test
    fun thinFaintPrintStaysLegible() {
        val truth = TestScenes.textPage(w, h, Color.WHITE, Color.BLACK)
        val page = TestScenes.textPage(w, h, paper, Color.rgb(120, 118, 112))
        TestScenes.applyShadow(page, 1f, 0.7f)
        TestScenes.addNoise(page, 2f)
        val bits = Imaging.binarize(page)
        var ink = 0
        var kept = 0
        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                if (truth.luma(x, y) < 40) {
                    ink++
                    if (bits.isBlack(x, y)) kept++
                }
            }
        }
        assertTrue("faint ink recall ${kept.toDouble() / ink}", kept.toDouble() / ink > 0.9)
    }

    @Test
    fun solidBlackAreasStayBlack() {
        val page = TestScenes.blank(w, h, paper)
        Canvas(page).drawRect(500f, 700f, 1300f, 1500f, Paint().apply { color = Color.rgb(20, 20, 20) })
        TestScenes.addNoise(page, 3f)
        val bits = Imaging.binarize(page)
        assertTrue("panel interior is black", blackFraction(bits, 600, 800, 1200, 1400) > 0.999)
        assertTrue("paper around the panel stays white", blackFraction(bits, 100, 100, 400, 2400) < 1e-4)
    }

    @Test
    fun darkSlideKeepsWhiteTextOnBlack() {
        val page = TestScenes.textPage(w, h, Color.rgb(24, 26, 30), Color.WHITE)
        val bits = Imaging.binarize(page)
        assertTrue("background is black", blackFraction(bits, 10, 10, w - 10, 100) > 0.999)
        val truth = TestScenes.textPage(w, h, Color.BLACK, Color.WHITE)
        var ink = 0
        var kept = 0
        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                if (truth.luma(x, y) > 220) {
                    ink++
                    if (!bits.isBlack(x, y)) kept++
                }
            }
        }
        assertTrue("white text recall ${kept.toDouble() / ink}", kept.toDouble() / ink > 0.97)
    }

    @Test
    fun bwFilterRendersExactlyTheBinarizeResult() {
        val page = TestScenes.textPage(821, 1103, paper)
        TestScenes.applyShadow(page, 1f, 0.5f)
        val bits = Imaging.binarize(page)
        val rendered = Imaging.applyFilter(page, PageFilter.BW)
        assertEquals(page.width, bits.width)
        assertEquals(page.height, bits.height)
        assertEquals(((page.width + 7) / 8) * page.height, bits.bits.size)
        for (y in 0 until page.height) {
            for (x in 0 until page.width) {
                val expected = if (bits.isBlack(x, y)) Color.BLACK else Color.WHITE
                if (rendered.getPixel(x, y) != expected) throw AssertionError("Mismatch at $x,$y")
            }
        }
    }
}
