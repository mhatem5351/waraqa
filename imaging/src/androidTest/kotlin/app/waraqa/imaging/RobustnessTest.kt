package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Debug
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.waraqa.core.PageFilter
import app.waraqa.core.Point
import app.waraqa.core.Quad
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RobustnessTest {
    private fun assertRejected(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test
    fun wrongBitmapConfigsAreRejected() {
        val configs = listOf(Bitmap.Config.RGB_565, Bitmap.Config.ALPHA_8, Bitmap.Config.RGBA_F16)
        for (config in configs) {
            val bitmap = Bitmap.createBitmap(64, 64, config)
            assertRejected { Imaging.warp(bitmap, Quad.FULL) }
            assertRejected { Imaging.applyFilter(bitmap, PageFilter.COLOR) }
            assertRejected { Imaging.applyFilter(bitmap, PageFilter.ORIGINAL) }
            assertRejected { Imaging.binarize(bitmap) }
            assertRejected { Imaging.resolveAutoFilter(bitmap) }
            assertRejected { Imaging.detectQuadClassic(bitmap) }
        }
    }

    @Test
    fun hardwareAndRecycledBitmapsAreRejected() {
        val soft = TestScenes.blank(64, 64)
        val hardware = soft.copy(Bitmap.Config.HARDWARE, false)
        assertRejected { Imaging.warp(hardware, Quad.FULL) }
        assertRejected { Imaging.binarize(hardware) }
        soft.recycle()
        assertRejected { Imaging.warp(soft, Quad.FULL) }
        assertRejected { Imaging.applyFilter(soft, PageFilter.GREY) }
        assertRejected { Imaging.binarize(soft) }
    }

    @Test
    fun badQuadsAreRejected() {
        val bitmap = TestScenes.blank(200, 200)
        val p = { x: Float, y: Float -> Point(x, y) }
        val cases = listOf(
            "counter-clockwise" to Quad(p(0.1f, 0.1f), p(0.1f, 0.9f), p(0.9f, 0.9f), p(0.9f, 0.1f)),
            "self-crossing" to Quad(p(0.1f, 0.1f), p(0.9f, 0.9f), p(0.9f, 0.1f), p(0.1f, 0.9f)),
            "concave" to Quad(p(0.1f, 0.1f), p(0.9f, 0.1f), p(0.3f, 0.3f), p(0.1f, 0.9f)),
            "a point" to Quad(p(0.5f, 0.5f), p(0.5f, 0.5f), p(0.5f, 0.5f), p(0.5f, 0.5f)),
            "not a number" to Quad(p(Float.NaN, 0.1f), p(0.9f, 0.1f), p(0.9f, 0.9f), p(0.1f, 0.9f)),
            "far outside" to Quad(p(-50f, 0f), p(50f, 0f), p(50f, 50f), p(-50f, 50f)),
        )
        for ((name, quad) in cases) {
            assertThrows(name, IllegalArgumentException::class.java) { Imaging.warp(bitmap, quad) }
        }
    }

    @Test
    fun tinyImagesAreHandled() {
        for ((w, h) in listOf(1 to 1, 1 to 40, 40 to 1, 2 to 2, 3 to 5, 17 to 9)) {
            val bitmap = TestScenes.blank(w, h, Color.rgb(200, 190, 180))
            for (filter in PageFilter.entries) {
                val out = Imaging.applyFilter(bitmap, filter)
                assertEquals(w, out.width)
                assertEquals(h, out.height)
            }
            assertEquals(w, Imaging.binarize(bitmap).width)
            Imaging.resolveAutoFilter(bitmap)
            Imaging.detectQuadClassic(bitmap)
            if (w >= 2 && h >= 2) Imaging.warp(bitmap, Quad.FULL)
        }
    }

    @Test
    fun concurrentCallsGiveTheSameResultsAsSerialOnes() {
        val page = TestScenes.textPage(1000, 1400, Color.rgb(235, 232, 222))
        TestScenes.applyShadow(page, 1f, 0.5f)
        val quad = TestScenes.projectedPage(0.7f, 0.2f, 0.1f, 0.05f, 1000, 1400, 1200f, 1.5f)
        val expectedColour = Imaging.applyFilter(page, PageFilter.COLOR).pixelArray()
        val expectedBits = Imaging.binarize(page).bits
        val expectedWarp = Imaging.warp(page, quad).pixelArray()

        val pool = Executors.newFixedThreadPool(6)
        try {
            val tasks = (0 until 18).map { i ->
                pool.submit(Callable {
                    when (i % 3) {
                        0 -> assertArrayEquals(expectedColour, Imaging.applyFilter(page, PageFilter.COLOR).pixelArray())
                        1 -> assertArrayEquals(expectedBits, Imaging.binarize(page).bits)
                        else -> assertArrayEquals(expectedWarp, Imaging.warp(page, quad).pixelArray())
                    }
                })
            }
            tasks.forEach { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun repeatedCallsDoNotLeakNativeMemory() {
        val page = TestScenes.textPage(1200, 1600, Color.rgb(235, 232, 222))
        val mask = TestScenes.maskOf(TestScenes.rotatedRect(0.5f, 0.5f, 0.3f, 0.4f, 10f), 256)
        val quad = TestScenes.rotatedRect(0.5f, 0.5f, 0.3f, 0.4f, 5f)
        fun cycle() {
            Imaging.warp(page, quad).recycle()
            Imaging.applyFilter(page, PageFilter.COLOR).recycle()
            Imaging.applyFilter(page, PageFilter.GREY).recycle()
            Imaging.applyFilter(page, PageFilter.BW).recycle()
            Imaging.resolveAutoFilter(page)
            Imaging.detectQuadClassic(page)
            Imaging.quadFromMask(mask, 256, 256)
            // A failing call has to release its bitmaps and buffers as well.
            runCatching { Imaging.warp(page, Quad(Point(0f, 0f), Point(0f, 0f), Point(0f, 0f), Point(0f, 0f))) }
        }
        repeat(5) { cycle() }
        System.gc()
        val before = Debug.getNativeHeapAllocatedSize()
        repeat(30) { cycle() }
        System.gc()
        System.runFinalization()
        val growth = Debug.getNativeHeapAllocatedSize() - before
        assertTrue("native heap grew by $growth bytes", growth < 8_000_000)
    }
}
