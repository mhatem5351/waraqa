package app.waraqa.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureLayoutTest {
    // S24 Ultra at its default density: 1440 x 3120 pixels, 3.5 pixels per dp.
    private val phoneTop = 142 + 196 // Status bar plus the 56 dp top bar.
    private val phoneBottom = 78 + 518 // Navigation bar plus the 148 dp minimum thumb zone.

    @Test
    fun phoneFillsTheWidthWithTheWholeFrameBelowTheTopBar() {
        val f = viewfinderFrame(1440, 3120, phoneTop, phoneBottom)
        assertEquals(FrameRect(0, phoneTop, 1440, 1920), f)
        assertTrue("Thumb zone should stay", 3120 - f.top - f.height >= phoneBottom)
    }

    @Test
    fun frameKeepsTheExactCameraProportions() {
        for ((w, h) in listOf(1440 to 3120, 1080 to 2400, 720 to 1280, 1800 to 2400)) {
            val f = viewfinderFrame(w, h, 200, 400)
            assertEquals(4f / 3f, f.height.toFloat() / f.width, 0.005f)
        }
    }

    @Test
    fun shortScreenSlidesTheFrameUpUnderTheTopBarBeforeShrinkingIt() {
        val f = viewfinderFrame(1080, 1900, 300, 400)
        assertEquals(1080, f.width)
        assertEquals(1440, f.height)
        assertEquals(60, f.top)
    }

    @Test
    fun veryShortScreenShrinksAndCentresTheFrame() {
        val f = viewfinderFrame(1080, 1500, 200, 400)
        assertEquals(1100, f.height)
        assertEquals(825, f.width)
        assertEquals((1080 - 825) / 2, f.left)
        assertEquals(0, f.top)
    }

    @Test
    fun landscapeLargeScreenUsesALandscapeFrame() {
        val f = viewfinderFrame(2560, 1600, 100, 300)
        assertEquals(1300, f.height)
        assertEquals(4f / 3f, f.width.toFloat() / f.height, 0.005f)
        assertEquals(100.coerceAtMost(1600 - 300 - f.height), f.top)
        assertEquals((2560 - f.width) / 2, f.left)
    }

    @Test
    fun neverExtendsPastTheScreen() {
        for ((w, h) in listOf(100 to 100, 400 to 300, 300 to 400, 2000 to 800)) {
            val f = viewfinderFrame(w, h, 50, 80)
            assertTrue(f.left >= 0 && f.left + f.width <= w)
            assertTrue(f.top >= 0 && f.top + f.height <= h)
        }
    }
}
