package app.waraqa.detect

import app.waraqa.core.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentDetectorTest {
    private val size = 32

    private class FakeModel(private val scores: FloatArray, override val inputSize: Int) : SegmentationModel {
        override fun run(input: FloatArray) = scores
        override fun close() = Unit
    }

    private val rgba = ByteArray(32 * 32 * 4) { -1 }
    private val geometry = FrameGeometry.fullBuffer(32, 32, 90)

    private fun detector(scores: FloatArray, finder: (ByteArray, Int, Int) -> Quad?) =
        DocumentDetector(FakeModel(scores, size), finder)

    @Test
    fun maskIsAGradedRampCrossingAtTheThreshold() {
        val scores = FloatArray(size * size) { 0.5f }
        scores[1] = -100f
        scores[2] = 100f
        scores[3] = 0.4f
        scores[4] = 0.6f
        var seen: ByteArray? = null
        detector(scores) { mask, _, _ -> seen = mask.copyOf(); null }.detect(rgba, 128, geometry)
        val mask = seen!!
        assertEquals(128, mask[0].toInt() and 255)
        assertEquals(0, mask[1].toInt() and 255)
        assertEquals(255, mask[2].toInt() and 255)
        assertTrue((mask[3].toInt() and 255) < 128)
        assertTrue((mask[4].toInt() and 255) > 128)
    }

    @Test
    fun decisiveScoresGiveHighConfidenceAndWeakOnesLow() {
        val whole = page(0f, 0f, 1f, 1f)
        val strong = detector(FloatArray(size * size) { 9f }) { _, _, _ -> whole }.detect(rgba, 128, geometry)
        assertEquals(1f, strong.confidence, 0.01f)
        val weak = detector(FloatArray(size * size) { 1f }) { _, _, _ -> whole }.detect(rgba, 128, geometry)
        assertEquals(0.25f, weak.confidence, 0.01f)
    }

    @Test
    fun aQuadMuchLargerThanTheMaskLowersConfidence() {
        val scores = FloatArray(size * size) { if (it < size * size / 4) 9f else -9f }
        val d = detector(scores) { _, _, _ -> page(0f, 0f, 1f, 1f) }.detect(rgba, 128, geometry)
        assertEquals(0.25f, d.confidence, 0.01f)
    }

    @Test
    fun anEmptyMaskSkipsTheQuadFit() {
        var called = false
        val d = detector(FloatArray(size * size) { -5f }) { _, _, _ -> called = true; null }.detect(rgba, 128, geometry)
        assertNull(d.quad)
        assertEquals(0f, d.confidence, 0f)
        assertTrue(!called)
    }

    @Test
    fun aNativeFailureBecomesNoPageFound() {
        val d = detector(FloatArray(size * size) { 9f }) { _, _, _ -> throw IllegalStateException("native") }
            .detect(rgba, 128, geometry)
        assertNull(d.quad)
    }

    @Test
    fun theResultObjectIsReused() {
        val detector = detector(FloatArray(size * size) { -5f }) { _, _, _ -> null }
        assertSame(detector.detect(rgba, 128, geometry), detector.detect(rgba, 128, geometry))
    }
}
