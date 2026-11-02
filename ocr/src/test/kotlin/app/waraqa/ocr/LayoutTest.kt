package app.waraqa.ocr

import app.waraqa.core.Box
import app.waraqa.core.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {
    private fun fragment(text: String, x0: Double, y0: Double, x1: Double, y1: Double) = Fragment(
        LineQuad(doubleArrayOf(x0, x1, x1, x0), doubleArrayOf(y0, y0, y1, y1)),
        text.split(' ').map { OcrWord(it, Box(0f, 0f, 1f, 1f), it.any { c -> isArabicLetter(c) }, 1f) },
    )

    @Test
    fun rtlTableRowsReadFromTheRight() {
        val page = assembleReadingOrder(
            listOf(
                fragment("السعر", 100.0, 10.0, 200.0, 40.0),
                fragment("الصنف", 500.0, 12.0, 600.0, 42.0),
                fragment("50", 100.0, 60.0, 200.0, 90.0),
                fragment("قلم", 500.0, 61.0, 600.0, 91.0),
            ),
        )
        assertEquals("الصنف السعر\nقلم 50", page.plainText())
    }

    @Test
    fun ltrTableRowsReadFromTheLeft() {
        val page = assembleReadingOrder(
            listOf(
                fragment("Price", 500.0, 10.0, 600.0, 40.0),
                fragment("Item", 100.0, 12.0, 200.0, 42.0),
                fragment("50", 500.0, 60.0, 600.0, 90.0),
                fragment("Pen", 100.0, 61.0, 200.0, 91.0),
            ),
        )
        assertEquals("Item Price\nPen 50", page.plainText())
    }

    @Test
    fun numberOnlyRowFollowsPageDirection() {
        val latin = assembleReadingOrder(
            listOf(
                fragment("Item Price", 100.0, 10.0, 600.0, 40.0),
                fragment("1", 100.0, 60.0, 200.0, 90.0),
                fragment("2", 500.0, 60.0, 600.0, 90.0),
            ),
        )
        assertEquals("Item Price\n1 2", latin.plainText())
        val arabic = assembleReadingOrder(
            listOf(
                fragment("الصنف السعر", 100.0, 10.0, 600.0, 40.0),
                fragment("1", 100.0, 60.0, 200.0, 90.0),
                fragment("2", 500.0, 60.0, 600.0, 90.0),
            ),
        )
        assertEquals("الصنف السعر\n2 1", arabic.plainText())
    }

    @Test
    fun paragraphLinesKeepTopToBottomOrder() {
        val page = assembleReadingOrder(
            listOf(
                fragment("third", 50.0, 120.0, 900.0, 150.0),
                fragment("first", 50.0, 20.0, 900.0, 50.0),
                fragment("second", 50.0, 70.0, 900.0, 100.0),
            ),
        )
        assertEquals("first\nsecond\nthird", page.plainText())
    }

    private fun skewed(text: String, x0: Double, y0: Double, x1: Double, y1: Double, degrees: Double): Fragment {
        val a = Math.toRadians(degrees)
        val xs = doubleArrayOf(x0, x1, x1, x0)
        val ys = doubleArrayOf(y0, y0, y1, y1)
        return Fragment(
            LineQuad(
                DoubleArray(4) { xs[it] * Math.cos(a) - ys[it] * Math.sin(a) },
                DoubleArray(4) { xs[it] * Math.sin(a) + ys[it] * Math.cos(a) },
            ),
            text.split(' ').map { OcrWord(it, Box(0f, 0f, 1f, 1f), false, 1f) },
        )
    }

    @Test
    fun skewedParagraphLinesDoNotMerge() {
        for (degrees in doubleArrayOf(-5.0, -2.0, 2.0, 5.0)) {
            val page = assembleReadingOrder(
                (0 until 6).map { skewed("line$it", 100.0, 300.0 + it * 60, 2500.0, 340.0 + it * 60, degrees) },
            )
            assertEquals("at $degrees degrees", (0 until 6).joinToString("\n") { "line$it" }, page.plainText())
        }
    }

    @Test
    fun skewedTableCellsStayOnTheirRow() {
        val page = assembleReadingOrder(
            listOf(
                skewed("full width heading line", 100.0, 100.0, 2500.0, 140.0, 3.0),
                skewed("Item", 100.0, 200.0, 300.0, 240.0, 3.0),
                skewed("Price", 2300.0, 200.0, 2500.0, 240.0, 3.0),
                skewed("Pen", 100.0, 260.0, 300.0, 300.0, 3.0),
                skewed("50", 2300.0, 260.0, 2500.0, 300.0, 3.0),
            ),
        )
        assertEquals("full width heading line\nItem Price\nPen 50", page.plainText())
    }

    @Test
    fun verticalTurnsKeepCornersOnTheSameOutline() {
        val quad = LineQuad(doubleArrayOf(10.0, 30.0, 30.0, 10.0), doubleArrayOf(0.0, 0.0, 200.0, 200.0))
        val up = quad.readingUpwards()
        assertEquals(200.0, up.width, 1e-9)
        assertEquals(20.0, up.height, 1e-9)
        assertEquals(10.0, up.xs[0], 1e-9)
        assertEquals(200.0, up.ys[0], 1e-9)
        val down = quad.readingDownwards()
        assertEquals(200.0, down.width, 1e-9)
        assertEquals(30.0, down.xs[0], 1e-9)
        assertEquals(0.0, down.ys[0], 1e-9)
    }

    @Test
    fun minAreaRectIsTightOnASquareAndWidenedOnAllSides() {
        val hull = doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 4.0, 0.0, 4.0)
        val rect = assertNotNullRect(hull, 2.0)
        val xs = (0 until 4).map { rect[it * 2] }
        val ys = (0 until 4).map { rect[it * 2 + 1] }
        assertEquals(-2.0, xs.min(), 1e-9)
        assertEquals(12.0, xs.max(), 1e-9)
        assertEquals(-2.0, ys.min(), 1e-9)
        assertEquals(6.0, ys.max(), 1e-9)
    }

    private fun assertNotNullRect(hull: DoubleArray, widen: Double): DoubleArray {
        val rect = minAreaRectWidened(hull, widen, 3.0)
        assertNotNull(rect)
        return rect!!
    }

    @Test
    fun postProcessorFindsSeparateLines() {
        val w = 200
        val h = 60
        val scores = FloatArray(w * h)
        fun blob(x0: Int, y0: Int, x1: Int, y1: Int, v: Float) {
            for (y in y0..y1) for (x in x0..x1) scores[y * w + x] = v
        }
        blob(10, 5, 150, 15, 0.9f)
        blob(10, 30, 180, 42, 0.8f)
        blob(170, 5, 190, 7, 0.35f) // Above threshold, but its mean is below the box threshold.
        val quads = DbPostProcessor().process(scores, w, h, 400, 120)
        assertEquals(2, quads.size)
        assertTrue(quads[0].centerY < quads[1].centerY)
        assertTrue(quads[0].width > 280)
        assertTrue(quads[0].height in 22.0..50.0)
    }

    @Test
    fun postProcessorSurvivesDegenerateMaps() {
        assertTrue(DbPostProcessor().process(FloatArray(32 * 32), 32, 32, 32, 32).isEmpty())
        assertTrue(DbPostProcessor().process(FloatArray(32 * 32) { 1f }, 32, 32, 32, 32).size == 1)
        // A line one pixel thick retraces itself, and a checkerboard touches itself everywhere.
        val thin = FloatArray(32 * 32)
        for (x in 2 until 30) thin[10 * 32 + x] = 0.9f
        DbPostProcessor().process(thin, 32, 32, 32, 32)
        val board = FloatArray(32 * 32) { if ((it % 32 + it / 32) % 2 == 0) 0.9f else 0f }
        DbPostProcessor().process(board, 32, 32, 32, 32)
    }
}
