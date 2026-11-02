package app.waraqa.detect

import app.waraqa.core.Point
import app.waraqa.core.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The classic bug: preview, analysis and still have different sizes and crops, so a quad found in
 * one lands in the wrong place in another. These tests model the sensor directly: a marker sits at a
 * known sensor position, each stream sees it through its own buffer window, crop and rotation, and
 * every stream must agree on where it is.
 */
class FrameMappingTest {
    /** One camera stream: the part of the sensor its buffer covers, and its viewport crop. */
    private class Stream(
        val width: Int,
        val height: Int,
        val sensorLeft: Float,
        val sensorTop: Float,
        val sensorRight: Float,
        val sensorBottom: Float,
        val geometry: FrameGeometry,
    ) {
        fun toSensorX(bufferX: Float) = sensorLeft + (sensorRight - sensorLeft) * bufferX / width
        fun toSensorY(bufferY: Float) = sensorTop + (sensorBottom - sensorTop) * bufferY / height
        fun render(paint: (Float, Float) -> Int): ByteArray {
            val out = ByteArray(width * height * 4)
            for (y in 0 until height) for (x in 0 until width) {
                val v = paint(toSensorX(x + 0.5f), toSensorY(y + 0.5f))
                val p = (y * width + x) * 4
                out[p] = v.toByte(); out[p + 1] = v.toByte(); out[p + 2] = v.toByte(); out[p + 3] = -1
            }
            return out
        }
    }

    // A 4:3 buffer on a 4:3 sensor, cropped by a 3:4 viewport: the whole buffer, rotated 90.
    private fun fourByThree(w: Int, h: Int, rotation: Int = 90) =
        Stream(w, h, 0f, 0f, 1f, 1f, FrameGeometry.fullBuffer(w, h, rotation))

    // A 16:9 buffer on a 4:3 sensor loses sensor height, so a 4:3 crop must also cut its sides.
    private fun sixteenByNine(w: Int, h: Int): Stream {
        val sensorHeight = (4f / 3f) * (h.toFloat() / w) // sensor is 4:3
        val top = (1f - sensorHeight) / 2f
        val cropW = h * 4 / 3
        val left = (w - cropW) / 2
        return Stream(w, h, 0f, top, 1f, top + sensorHeight, FrameGeometry(w, h, left, 0, left + cropW, h, 90))
    }

    // A 4:3 buffer sharing a viewport with that 16:9 stream: CameraX crops it to the common area.
    private fun fourByThreeSharingSixteenByNine(w: Int, h: Int): Stream {
        val left = w / 8
        val top = h / 8
        return Stream(w, h, 0f, 0f, 1f, 1f, FrameGeometry(w, h, left, top, w - left, h - top, 90))
    }

    private val markerX = 0.62f
    private val markerY = 0.41f
    private val paintMarker = { x: Float, y: Float ->
        if (abs(x - markerX) < 0.03f && abs(y - markerY) < 0.03f) 255 else 0
    }

    /** Finds the marker's centroid through the same sampler that feeds the model. */
    private fun locateViaModelInput(s: Stream): Pair<Float, Float> {
        val size = 256
        val tensor = FloatArray(size * size * 3)
        FrameSampler.toModelInput(s.render(paintMarker), s.width * 4, s.geometry, size, tensor)
        var sx = 0f; var sy = 0f; var count = 0f
        for (y in 0 until size) for (x in 0 until size) {
            val w = (tensor[(y * size + x) * 3] + 1f) / 2f
            sx += w * (x + 0.5f); sy += w * (y + 0.5f); count += w
        }
        assertTrue("Marker not visible", count > 0f)
        return Pair(sx / count / size, sy / count / size)
    }

    private fun assertMapsToMarker(s: Stream, u: Float, v: Float) {
        val sensorX = s.toSensorX(s.geometry.bufferX(u, v))
        val sensorY = s.toSensorY(s.geometry.bufferY(u, v))
        assertEquals("sensor x", markerX, sensorX, 0.012f)
        assertEquals("sensor y", markerY, sensorY, 0.012f)
    }

    @Test
    fun analysisQuadLandsOnTheMarkerInTheStill() {
        val (u, v) = locateViaModelInput(fourByThree(640, 480))
        assertMapsToMarker(fourByThree(4000, 3000), u, v)
    }

    @Test
    fun differentCropsAgreeInBothDirections() {
        // Analysis 4:3 and still 16:9, each cropped to the viewport, and the reverse. A mapping that
        // ignored the crop rect would be off by 12.5% of the width here.
        val a = fourByThreeSharingSixteenByNine(640, 480)
        val b = sixteenByNine(1920, 1080)
        val (u1, v1) = locateViaModelInput(a)
        assertMapsToMarker(b, u1, v1)
        val (u2, v2) = locateViaModelInput(b)
        assertMapsToMarker(a, u2, v2)
    }

    @Test
    fun ignoringTheCropWouldHaveFailed() {
        val b = sixteenByNine(1920, 1080)
        val (u, v) = locateViaModelInput(fourByThreeSharingSixteenByNine(640, 480))
        val naive = FrameGeometry.fullBuffer(1920, 1080, 90)
        val sensorX = b.toSensorX(naive.bufferX(u, v))
        val sensorY = b.toSensorY(naive.bufferY(u, v))
        assertTrue(abs(sensorX - markerX) > 0.02f || abs(sensorY - markerY) > 0.02f)
    }

    @Test
    fun uprightOrientationIsCorrectForEveryRotation() {
        // Buffer pixels at the top-left of the buffer, seen after rotating to upright.
        val cases = mapOf(
            0 to Pair(0f, 0f), // stays top-left
            90 to Pair(1f, 0f), // clockwise moves it to top-right
            180 to Pair(1f, 1f),
            270 to Pair(0f, 1f),
        )
        for ((rotation, expected) in cases) {
            val g = FrameGeometry.fullBuffer(400, 300, rotation)
            assertEquals("rotation $rotation x", 0f, g.bufferX(expected.first, expected.second), 1e-3f)
            assertEquals("rotation $rotation y", 0f, g.bufferY(expected.first, expected.second), 1e-3f)
        }
    }

    @Test
    fun uprightSizeSwapsAxesOnlyForQuarterTurns() {
        assertEquals(480, FrameGeometry.fullBuffer(640, 480, 90).uprightWidth)
        assertEquals(640, FrameGeometry.fullBuffer(640, 480, 90).uprightHeight)
        assertEquals(640, FrameGeometry.fullBuffer(640, 480, 180).uprightWidth)
    }

    @Test
    fun uprightCopyMatchesTheModelInputOrientation() {
        val g = FrameGeometry.fullBuffer(4, 2, 90)
        // Red left half, blue right half in the buffer.
        val rgba = ByteArray(4 * 2 * 4)
        for (y in 0 until 2) for (x in 0 until 4) {
            val p = (y * 4 + x) * 4
            if (x < 2) rgba[p] = -1 else rgba[p + 2] = -1
            rgba[p + 3] = -1
        }
        val out = IntArray(2 * 4)
        FrameSampler.toUprightArgb(rgba, 16, g, 2, 4, out)
        // Rotated clockwise, the buffer's left half becomes the top half.
        assertEquals(0xFFFF0000.toInt(), out[0])
        assertEquals(0xFF0000FF.toInt(), out[6])
    }

    @Test
    fun rowStrideLargerThanWidthIsRespected() {
        val w = 8; val h = 8; val stride = (w + 3) * 4
        val rgba = ByteArray(stride * h)
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * stride + x * 4
            rgba[p] = (if (x < 4) 255 else 0).toByte()
            rgba[p + 3] = -1
        }
        val g = FrameGeometry.fullBuffer(w, h, 0)
        val tensor = FloatArray(4 * 4 * 3)
        FrameSampler.toModelInput(rgba, stride, g, 4, tensor)
        assertEquals(1f, tensor[0], 1e-2f)
        assertEquals(-1f, tensor[3 * 3], 1e-2f)
    }

    @Test
    fun rotateCwKeepsTheFrameAndRelabelsCorners() {
        for (degrees in listOf(0, 90, 180, 270, 360, -90)) {
            assertEquals(Quad.FULL, QuadMath.rotateCw(Quad.FULL, degrees))
        }
    }

    @Test
    fun rotateCwMovesAPointWithTheImage() {
        val q = Quad(Point(0.1f, 0.2f), Point(0.5f, 0.2f), Point(0.5f, 0.6f), Point(0.1f, 0.6f))
        val r = QuadMath.rotateCw(q, 90)
        // The old bottom-left is now the top-left.
        assertEquals(1f - 0.6f, r.topLeft.x, 1e-5f)
        assertEquals(0.1f, r.topLeft.y, 1e-5f)
        // Still clockwise from the visual top-left: top-right is to its right.
        assertTrue(r.topRight.x > r.topLeft.x)
        assertTrue(r.bottomLeft.y > r.topLeft.y)
    }

    @Test
    fun fourQuarterTurnsAreTheIdentity() {
        val q = Quad(Point(0.1f, 0.2f), Point(0.5f, 0.25f), Point(0.55f, 0.6f), Point(0.12f, 0.66f))
        var r = q
        repeat(4) { r = QuadMath.rotateCw(r, 90) }
        assertEquals(q.topLeft.x, r.topLeft.x, 1e-5f)
        assertEquals(q.bottomLeft.y, r.bottomLeft.y, 1e-5f)
    }
}
