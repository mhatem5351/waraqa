package app.waraqa.detect

import app.waraqa.core.Point
import app.waraqa.core.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class FrameMetricsTest {
    private val w = 320
    private val h = 240
    private val g = FrameGeometry.fullBuffer(w, h, 90)

    private fun frame(luma: (Int, Int) -> Int): ByteArray {
        val out = ByteArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val p = (y * w + x) * 4
            val v = luma(x, y).coerceIn(0, 255).toByte()
            out[p] = v; out[p + 1] = v; out[p + 2] = v; out[p + 3] = -1
        }
        return out
    }

    private fun text(seed: Long): (Int, Int) -> Int {
        val r = Random(seed)
        // Rows of random blocks, loosely like lines of text.
        val cells = Array(30) { IntArray(40) { if (r.nextFloat() < 0.4f) 40 else 220 } }
        return { x, y -> cells[(y / 8).coerceIn(0, 29)][(x / 8).coerceIn(0, 39)] }
    }

    private fun blurred(src: (Int, Int) -> Int, radius: Int): (Int, Int) -> Int = { x, y ->
        var sum = 0; var n = 0
        for (dy in -radius..radius) for (dx in -radius..radius) { sum += src(x + dx, y + dy); n++ }
        sum / n
    }

    private fun signatureOf(rgba: ByteArray, quad: app.waraqa.core.Quad = page()): FloatArray {
        val out = FloatArray(FrameSampler.SIGNATURE_LENGTH)
        FrameSampler.signature(rgba, w * 4, g, quad, out)
        return out
    }

    @Test
    fun sharpFrameScoresHigherThanBlurredOne() {
        val region = floatArrayOf(0.2f, 0.2f, 0.8f, 0.8f)
        val out = FloatArray(2)
        FrameSampler.measure(frame(text(1)), w * 4, g, region, out)
        val sharp = out[0]
        FrameSampler.measure(frame(blurred(text(1), 3)), w * 4, g, region, out)
        assertTrue("sharp=$sharp blurred=${out[0]}", sharp > out[0] * 3)
    }

    @Test
    fun brightnessIsTheMeanLevel() {
        val out = FloatArray(2)
        FrameSampler.measure(frame { _, _ -> 90 }, w * 4, g, floatArrayOf(0.2f, 0.2f, 0.8f, 0.8f), out)
        assertEquals(90f, out[1], 0.5f)
        assertEquals(0f, out[0], 0.01f)
    }

    @Test
    fun degenerateRegionDoesNotThrow() {
        val out = FloatArray(2)
        FrameSampler.measure(frame { _, _ -> 90 }, w * 4, g, floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f), out)
        assertEquals(0f, out[0], 0f)
    }

    @Test
    fun samePageSignatureIsCloseUnderExposureChangeAndNoise() {
        val base = text(1)
        val noise = Random(5)
        val brighter = frame { x, y -> (base(x, y) * 0.8f + 20 + noise.nextGaussian() * 3).toInt() }
        val d = AutoCaptureStateMachine.signatureDistance(signatureOf(frame(base)), signatureOf(brighter))
        assertTrue("distance $d", d < AutoCaptureConfig().contentDistance / 2)
    }

    @Test
    fun differentPagesHaveDistantSignatures() {
        val d = AutoCaptureStateMachine.signatureDistance(signatureOf(frame(text(1))), signatureOf(frame(text(2))))
        assertTrue("distance $d", d > AutoCaptureConfig().contentDistance)
    }

    @Test
    fun signatureFollowsTheQuadSoAMovedPageStillMatches() {
        val base = text(1)
        val dxBuffer = 16 // 5% of the 320-pixel buffer width.
        val moved = frame { x, y -> base(x - dxBuffer, y) }
        // Only compare what both frames contain: the shift pulls in new pixels along one edge.
        val quad = page(0.25f, 0.25f, 0.75f, 0.75f)
        // Buffer x maps to upright v under a 90 degree rotation.
        val d = AutoCaptureStateMachine.signatureDistance(
            signatureOf(frame(base), quad),
            signatureOf(moved, quad.shifted(0f, 0.05f)),
        )
        assertTrue("distance $d", d < AutoCaptureConfig().contentDistance / 2)
    }

    /** White paper with lines of text out to [pageRight], in upright u, on a dark desk. */
    private fun pageOnDesk(pageLeft: Float, pageTop: Float, pageRight: Float, pageBottom: Float) = frame { x, y ->
        // Under a 90 degree rotation, upright u = 1 - y / h and v = x / w.
        val u = 1f - (y + 0.5f) / h
        val v = (x + 0.5f) / w
        val onPage = u in pageLeft..pageRight && v in pageTop..pageBottom
        when {
            !onPage -> 60
            x / 6 % 3 == 0 && y % 7 < 2 -> 50
            else -> 235
        }
    }

    @Test
    fun aPageWithAllItsEdgesInViewHasStrongEvidence() {
        val rgba = pageOnDesk(0.15f, 0.15f, 0.85f, 0.85f)
        val e = FrameSampler.edgeEvidence(rgba, w * 4, g, page(0.15f, 0.15f, 0.85f, 0.85f))
        assertTrue("evidence $e", e > 0.9f)
    }

    @Test
    fun aPageRunningOutOfFrameBehindAFalseSideHasWeakEvidence() {
        // The real page goes past the right of the frame, but the mask stopped at 0.9.
        val rgba = pageOnDesk(0.15f, 0.15f, 1.2f, 0.85f)
        val e = FrameSampler.edgeEvidence(rgba, w * 4, g, page(0.15f, 0.15f, 0.9f, 0.85f))
        assertTrue("evidence $e", e < 0.4f)
    }

    @Test
    fun aPageRunningOffTheBottomIsCaughtToo() {
        val rgba = pageOnDesk(0.15f, 0.15f, 0.85f, 1.2f)
        val e = FrameSampler.edgeEvidence(rgba, w * 4, g, page(0.15f, 0.15f, 0.85f, 0.88f))
        assertTrue("evidence $e", e < 0.4f)
    }

    @Test
    fun aDiagonalFalseSideAcrossTextHasWeakEvidence() {
        // What the quad fit produces for a page cut off at the left: one side slants across the text.
        val rgba = frame { x, y ->
            val v = (x + 0.5f) / w
            if (v !in 0.2f..0.85f) 60 else if (x % 12 < 2) 40 else 235
        }
        val slanted = Quad(Point(0.33f, 0.2f), Point(0.7f, 0.2f), Point(0.7f, 0.85f), Point(0.11f, 0.85f))
        val e = FrameSampler.edgeEvidence(rgba, w * 4, g, slanted)
        assertTrue("evidence $e", e < 0.4f)
    }

    @Test
    fun aWeakBindingWithADifferentSurfaceBeyondItStillCounts() {
        // Upright u = 1 - y / h and v = x / w. The page's left side is a pale strip of binding, close
        // to the page's own level, and the dark cover only starts further out.
        val rgba = frame { x, y ->
            val u = 1f - (y + 0.5f) / h
            val v = (x + 0.5f) / w
            when {
                v !in 0.15f..0.85f || u > 0.85f || u < 0.05f -> 60
                u < 0.15f -> 225
                else -> 235
            }
        }
        val e = FrameSampler.edgeEvidence(rgba, w * 4, g, page(0.15f, 0.15f, 0.85f, 0.85f))
        assertTrue("evidence $e", e > 0.9f)
    }

    @Test
    fun anEdgeVeryNearTheFrameBorderStillCounts() {
        val rgba = pageOnDesk(0.02f, 0.02f, 0.98f, 0.98f)
        val e = FrameSampler.edgeEvidence(rgba, w * 4, g, page(0.02f, 0.02f, 0.98f, 0.98f))
        assertTrue("evidence $e", e > 0.9f)
    }

    @Test
    fun flatPagesDoNotAmplifySensorNoiseIntoAChange() {
        val n1 = Random(1)
        val n2 = Random(2)
        val a = frame { _, _ -> (200 + n1.nextGaussian() * 2).toInt() }
        val b = frame { _, _ -> (200 + n2.nextGaussian() * 2).toInt() }
        val d = AutoCaptureStateMachine.signatureDistance(signatureOf(a), signatureOf(b))
        assertTrue("distance $d", d < AutoCaptureConfig().contentDistance)
    }
}
