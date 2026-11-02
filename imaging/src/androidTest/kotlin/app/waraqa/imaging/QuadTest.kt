package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.waraqa.core.Point
import app.waraqa.core.Quad
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuadTest {
    private val size = 256

    private fun assertClockwise(quad: Quad) {
        val c = quad.corners()
        for (i in 0 until 4) {
            val a = c[i]
            val b = c[(i + 1) % 4]
            val d = c[(i + 2) % 4]
            val cross = (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x)
            assertTrue("corner order isn't clockwise: $quad", cross > 0)
        }
    }

    @Test
    fun cornerOrderHoldsUnderRotation() {
        for (degrees in -40..40 step 5) {
            val truth = TestScenes.rotatedRect(0.5f, 0.5f, 0.27f, 0.36f, degrees.toFloat())
            val found = Imaging.quadFromMask(TestScenes.maskOf(truth, size), size, size)
            assertNotNull("no quad at $degrees degrees", found)
            assertClockwise(found!!)
            val error = cornerError(found, truth)
            assertTrue("at $degrees degrees error is ${error * size} px", error * size < 1.5f)
        }
    }

    @Test
    fun orderStaysClockwiseAtAnyAngleAndFirstEdgePointsRight() {
        for (degrees in 0 until 360 step 15) {
            val truth = TestScenes.rotatedRect(0.5f, 0.5f, 0.3f, 0.2f, degrees.toFloat())
            val found = Imaging.quadFromMask(TestScenes.maskOf(truth, size), size, size) ?: throw AssertionError("none at $degrees")
            assertClockwise(found)
            assertTrue("first edge should point right, $found at $degrees", found.topRight.x > found.topLeft.x)
        }
    }

    @Test
    fun softEdgesGiveSubPixelCorners() {
        val truth = Quad(Point(0.213f, 0.171f), Point(0.774f, 0.226f), Point(0.742f, 0.873f), Point(0.166f, 0.812f))
        val found = Imaging.quadFromMask(TestScenes.maskOf(truth, size, soft = true), size, size)
        assertNotNull(found)
        val error = cornerError(found!!, truth) * size
        assertTrue("soft mask corner error $error px", error < 0.5f)
    }

    @Test
    fun emptyAndNoisyMasksReturnNull() {
        assertNull(Imaging.quadFromMask(ByteArray(size * size), size, size))
        assertNull("a full mask shows no outline", Imaging.quadFromMask(ByteArray(size * size) { -1 }, size, size))
        val random = Random(9)
        for (density in listOf(0.02, 0.1, 0.3, 0.5, 0.6, 0.7, 0.8, 0.9, 0.97)) {
            val mask = ByteArray(size * size) { if (random.nextDouble() < density) -1 else 0 }
            assertNull("noise at density $density", Imaging.quadFromMask(mask, size, size))
        }
        val blocks = ByteArray(size * size) { i ->
            val x = i % size
            val y = i / size
            if (((x / 9) xor (y / 7)) % 2 == 0) -1 else 0
        }
        assertNull("blocky noise", Imaging.quadFromMask(blocks, size, size))
    }

    @Test
    fun implausibleShapesReturnNull() {
        val small = Quad(Point(0.4f, 0.4f), Point(0.58f, 0.4f), Point(0.58f, 0.58f), Point(0.4f, 0.58f))
        assertNull("below 5% of the frame", Imaging.quadFromMask(TestScenes.maskOf(small, size), size, size))

        val disc = ByteArray(size * size) { i ->
            val dx = i % size - 128
            val dy = i / size - 128
            if (dx * dx + dy * dy < 90 * 90) -1 else 0
        }
        assertNull("a disc has no four sides", Imaging.quadFromMask(disc, size, size))

        val triangle = ByteArray(size * size) { i ->
            val x = i % size
            val y = i / size
            if (y in 41..219 && abs(x - 128) < (y - 40) * 0.7f) -1 else 0
        }
        assertNull("a triangle has no four sides", Imaging.quadFromMask(triangle, size, size))
    }

    @Test
    fun aBumpOrABiteOnTheOutlineDoesNotMoveTheSides() {
        val truth = Quad(Point(0.2f, 0.15f), Point(0.8f, 0.15f), Point(0.8f, 0.85f), Point(0.2f, 0.85f))
        val bumped = TestScenes.maskOf(truth, size)
        for (y in 100 until 130) {
            for (x in 204 until 225) bumped[y * size + x] = -1
        }
        val fromBump = Imaging.quadFromMask(bumped, size, size) ?: throw AssertionError("no quad with bump")
        assertTrue("bump moved a corner ${cornerError(fromBump, truth) * size} px", cornerError(fromBump, truth) * size < 1.5f)

        val bitten = TestScenes.maskOf(truth, size)
        for (y in 90 until 140) {
            for (x in 170 until 205) bitten[y * size + x] = 0
        }
        val fromBite = Imaging.quadFromMask(bitten, size, size) ?: throw AssertionError("no quad with bite")
        assertTrue("bite moved a corner ${cornerError(fromBite, truth) * size} px", cornerError(fromBite, truth) * size < 1.5f)
    }

    @Test
    fun holesAndNotchesInThePageDoNotRejectIt() {
        val truth = Quad(Point(0.1f, 0.1f), Point(0.88f, 0.1f), Point(0.88f, 0.88f), Point(0.1f, 0.88f))
        val holed = TestScenes.maskOf(truth, size)
        for (y in 100 until 115) {
            for (x in 120 until 122) holed[y * size + x] = 0
        }
        val fromHole = Imaging.quadFromMask(holed, size, size) ?: throw AssertionError("rejected for a small hole")
        assertTrue(cornerError(fromHole, truth) * size < 1.5f)

        // A thumb over the bottom edge of the page.
        val notched = TestScenes.maskOf(truth, size)
        for (y in 208 until 226) {
            for (x in 120 until 132) notched[y * size + x] = 0
        }
        val fromNotch = Imaging.quadFromMask(notched, size, size) ?: throw AssertionError("rejected for a notch")
        assertTrue(cornerError(fromNotch, truth) * size < 1.5f)
    }

    @Test
    fun takesTheLargestRegionAndIgnoresSmallOnes() {
        val truth = Quad(Point(0.3f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.85f), Point(0.3f, 0.85f))
        val mask = TestScenes.maskOf(truth, size)
        for (y in 10 until 40) {
            for (x in 10 until 40) mask[y * size + x] = -1
        }
        val found = Imaging.quadFromMask(mask, size, size)
        assertNotNull(found)
        assertTrue(cornerError(found!!, truth) * size < 1.5f)
    }

    @Test
    fun rejectsAMaskOfTheWrongSize() {
        assertThrows(IllegalArgumentException::class.java) { Imaging.quadFromMask(ByteArray(10), 256, 256) }
        assertThrows(IllegalArgumentException::class.java) { Imaging.quadFromMask(ByteArray(0), 0, 0) }
    }

    private fun scene(background: Bitmap, quad: Quad, paper: Int = Color.rgb(238, 235, 226)): Bitmap {
        TestScenes.composite(background, TestScenes.textPage(1100, 1500, paper), quad)
        return background
    }

    @Test
    fun classicFindsAPageOnTextureAndOnPlainDesks() {
        val quad = TestScenes.projectedPage(0.7071f, 0.25f, -0.2f, 0.1f, 2000, 1500, 1800f, 1.6f)
        for ((name, background) in listOf(
            "texture" to TestScenes.texturedBackground(2000, 1500),
            "dark desk" to TestScenes.blank(2000, 1500, Color.rgb(50, 52, 60)),
            "light desk" to TestScenes.blank(2000, 1500, Color.rgb(176, 160, 136)),
        )) {
            val found = Imaging.detectQuadClassic(scene(background, quad)) ?: throw AssertionError("nothing on $name")
            val error = cornerError(found, quad)
            assertTrue("$name corner error $error", error < 0.012f)
            assertClockwise(found)
        }
    }

    @Test
    fun classicReturnsNullRatherThanGuessing() {
        val w = 1600
        val h = 1200
        assertNull("flat", Imaging.detectQuadClassic(TestScenes.blank(w, h, Color.GRAY)))

        val gradient = IntArray(w * h) { i -> Color.rgb((i % w) * 255 / w, (i / w) * 255 / h, 128) }
        assertNull("gradient", Imaging.detectQuadClassic(Bitmap.createBitmap(gradient, w, h, Bitmap.Config.ARGB_8888)))

        val random = Random(1)
        val noise = IntArray(w * h) { Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256)) }
        assertNull("noise", Imaging.detectQuadClassic(Bitmap.createBitmap(noise, w, h, Bitmap.Config.ARGB_8888)))

        val photo = TestScenes.blank(w, h)
        TestScenes.drawPhoto(photo, 0, 0, w, h)
        assertNull("photo", Imaging.detectQuadClassic(photo))

        assertNull("text filling the frame has no outline", Imaging.detectQuadClassic(TestScenes.textPage(w, h)))
    }
}
