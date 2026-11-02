package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WarpTest {
    private val pose = TestScenes.projectedPage(
        aspect = 0.7071f, tiltX = 0.30f, tiltY = -0.25f, roll = 0.08f,
        imageWidth = 3000, imageHeight = 2000, focal = 2400f, distance = 1.45f,
    )

    @Test
    fun knownQuadOnTexturedBackgroundWarpsBackToThePage() {
        val page = TestScenes.textPage(1000, 1414, Color.rgb(240, 238, 230))
        val markers = listOf(0.06f to 0.06f, 0.94f to 0.06f, 0.94f to 0.94f, 0.06f to 0.94f, 0.5f to 0.06f, 0.06f to 0.5f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 20, 20) }
        for ((u, v) in markers) Canvas(page).drawCircle(u * page.width, v * page.height, 9f, paint)
        val scene = TestScenes.texturedBackground(3000, 2000)
        TestScenes.composite(scene, page, pose)

        val out = Imaging.warp(scene, pose)

        val aspect = out.width.toFloat() / out.height
        assertEquals("aspect ratio", 0.7071f, aspect, 0.7071f * 0.015f)

        // Every marker lands where it was drawn, relative to the page.
        for ((u, v) in markers) {
            val (x, y) = redCentroid(out, u * out.width, v * out.height, out.width * 0.03f)
            assertEquals("marker $u,$v x", u * out.width, x, 1.5f)
            assertEquals("marker $u,$v y", v * out.height, y, 1.5f)
        }

        // Tones match too, once both are soft enough that double resampling of text edges doesn't count.
        val factor = 4
        val softOut = Bitmap.createScaledBitmap(out, out.width / factor, out.height / factor, true)
        val softTruth = Bitmap.createScaledBitmap(page, out.width / factor, out.height / factor, true)
        var error = 0L
        var count = 0
        for (y in 2 until softOut.height - 2) {
            for (x in 2 until softOut.width - 2) {
                error += abs(softOut.luma(x, y) - softTruth.luma(x, y))
                count++
            }
        }
        val meanError = error.toDouble() / count
        assertTrue("mean abs error $meanError", meanError < 5.0)
        assertTrue("page corners should be paper, not background", out.luma(3, 3) > 200)
        assertTrue(out.luma(out.width - 4, out.height - 4) > 200)
    }

    private fun redCentroid(bitmap: Bitmap, cx: Float, cy: Float, radius: Float): Pair<Float, Float> {
        var sumX = 0f
        var sumY = 0f
        var weight = 0f
        val x0 = (cx - radius).toInt().coerceAtLeast(0)
        val x1 = (cx + radius).toInt().coerceAtMost(bitmap.width - 1)
        val y0 = (cy - radius).toInt().coerceAtLeast(0)
        val y1 = (cy + radius).toInt().coerceAtMost(bitmap.height - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val c = bitmap.getPixel(x, y)
                val red = (Color.red(c) - Color.green(c)).coerceAtLeast(0).toFloat()
                sumX += (x + 0.5f) * red
                sumY += (y + 0.5f) * red
                weight += red
            }
        }
        assertTrue("marker near $cx,$cy not found", weight > 0)
        return sumX / weight to sumY / weight
    }

    @Test
    fun aspectRatioRecoversTheTruePageAcrossPoses() {
        val scene = Bitmap.createBitmap(3000, 4000, Bitmap.Config.ARGB_8888)
        var worst = 0f
        for (aspect in listOf(0.7071f, 1f, 1.414f)) {
            for (tiltX in listOf(-0.4f, -0.2f, 0f, 0.2f, 0.4f)) {
                for (tiltY in listOf(-0.3f, 0f, 0.3f)) {
                    val quad = TestScenes.projectedPage(aspect, tiltX, tiltY, 0.05f, 3000, 4000, 3000f, 2.2f)
                    val out = Imaging.warp(scene, quad, Rotation.NONE, 1_000_000)
                    val found = out.width.toFloat() / out.height
                    worst = maxOf(worst, abs(found / aspect - 1f))
                    out.recycle()
                }
            }
        }
        // Includes the rounding of a roughly 1 MP output size. Averaging edge lengths is off by up to 13% here.
        assertTrue("worst aspect error $worst", worst < 0.02f)
    }

    @Test
    fun outputNeverExceedsTheSourceDetailInTheQuad() {
        val scene = Bitmap.createBitmap(2000, 2000, Bitmap.Config.ARGB_8888)
        val quad = Quad(Point(0.4f, 0.4f), Point(0.6f, 0.4f), Point(0.6f, 0.6f), Point(0.4f, 0.6f))
        val out = Imaging.warp(scene, quad)
        assertEquals(400, out.width)
        assertEquals(400, out.height)
    }

    @Test
    fun fullQuadWithoutRotationIsAnExactCopy() {
        val source = TestScenes.texturedBackground(601, 401)
        val out = Imaging.warp(source, Quad.FULL)
        assertArrayEquals(source.pixelArray(), out.pixelArray())
    }

    @Test
    fun rotationMatchesRotatingTheUnrotatedResult() {
        val scene = TestScenes.texturedBackground(1200, 900)
        TestScenes.composite(scene, TestScenes.textPage(500, 700), pose)
        val plain = Imaging.warp(scene, pose)
        for (rotation in listOf(Rotation.CW90, Rotation.CW180, Rotation.CW270)) {
            val turned = Imaging.warp(scene, pose, rotation)
            val quarter = rotation == Rotation.CW90 || rotation == Rotation.CW270
            assertEquals(if (quarter) plain.height else plain.width, turned.width)
            assertEquals(if (quarter) plain.width else plain.height, turned.height)
            var error = 0L
            var count = 0
            for (y in 0 until plain.height step 7) {
                for (x in 0 until plain.width step 7) {
                    val other = when (rotation) {
                        Rotation.CW90 -> turned.luma(plain.height - 1 - y, x)
                        Rotation.CW180 -> turned.luma(plain.width - 1 - x, plain.height - 1 - y)
                        else -> turned.luma(y, plain.width - 1 - x)
                    }
                    error += abs(plain.luma(x, y) - other)
                    count++
                }
            }
            assertTrue("$rotation differs by ${error.toDouble() / count}", error.toDouble() / count < 1.0)
        }
    }

    @Test
    fun downscalingAveragesInsteadOfAliasing() {
        // Averaging seven by seven pixels divides white noise's deviation by about seven, while a sampler that
        // just picks pixels keeps most of it.
        val size = 1600
        val random = java.util.Random(4)
        val pixels = IntArray(size * size) {
            val l = random.nextInt(256)
            Color.rgb(l, l, l)
        }
        val source = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        val input = source.toneStats(0, 0, size, size, step = 1)
        val out = Imaging.warp(source, Quad.FULL, Rotation.NONE, 230 * 230)
        assertEquals(230.0, sqrt((out.width * out.height).toDouble()), 2.0)
        val stats = out.toneStats(2, 2, out.width - 2, out.height - 2, step = 1)
        assertEquals("average tone is kept", input.mean, stats.mean, 2.0)
        assertTrue("deviation ${input.std} only fell to ${stats.std}", stats.std < input.std * 0.25)
    }

    @Test
    fun uniformColourIsReproducedExactly() {
        val source = TestScenes.blank(200, 200, Color.rgb(10, 200, 90))
        val out = Imaging.warp(source, Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f)))
        assertEquals(Bitmap.Config.ARGB_8888, out.config)
        assertEquals(Color.rgb(10, 200, 90), out.getPixel(out.width / 2, out.height / 2))
    }
}
