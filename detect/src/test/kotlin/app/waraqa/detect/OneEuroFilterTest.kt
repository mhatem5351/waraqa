package app.waraqa.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class OneEuroFilterTest {
    private val frameMillis = 66L // 15 fps

    @Test
    fun firstValuePassesThroughUnchanged() {
        assertEquals(0.42f, OneEuroFilter().filter(0.42f, 0L), 0f)
    }

    @Test
    fun constantInputStaysConstant() {
        val f = OneEuroFilter()
        var t = 0L
        repeat(100) {
            assertEquals(0.5f, f.filter(0.5f, t), 1e-6f)
            t += frameMillis
        }
    }

    @Test
    fun jitterIsStronglyReducedWhileStill() {
        val f = OneEuroFilter()
        val random = Random(1)
        var t = 0L
        var rawSq = 0.0
        var outSq = 0.0
        repeat(600) { i ->
            val noise = (random.nextGaussian() * 0.003).toFloat()
            val out = f.filter(0.5f + noise, t)
            if (i > 30) {
                rawSq += noise * noise
                outSq += (out - 0.5f) * (out - 0.5f)
            }
            t += frameMillis
        }
        val ratio = sqrt(outSq / rawSq)
        assertTrue("Output jitter should be under 60% of input, was $ratio", ratio < 0.6)
    }

    @Test
    fun followsFastMotionWithSmallLag() {
        val f = OneEuroFilter()
        val speedPerSecond = 0.5f
        var t = 0L
        var value = 0.1f
        var out = value
        repeat(20) {
            out = f.filter(value, t)
            t += frameMillis
            value += speedPerSecond * frameMillis / 1000f
        }
        val lag = abs((value - speedPerSecond * frameMillis / 1000f) - out)
        assertTrue("Lag at half a frame per second should be under 4%, was $lag", lag < 0.04f)
    }

    @Test
    fun settlesAfterAStep() {
        val f = OneEuroFilter()
        var t = 0L
        repeat(10) { f.filter(0.2f, t); t += frameMillis }
        var out = 0f
        repeat(15) { out = f.filter(0.7f, t); t += frameMillis }
        assertEquals(0.7f, out, 0.01f)
    }

    @Test
    fun repeatedTimestampDoesNotProduceNaN() {
        val f = OneEuroFilter()
        f.filter(0.2f, 100L)
        val out = f.filter(0.3f, 100L)
        assertTrue(out.isFinite())
    }

    @Test
    fun resetForgetsHistory() {
        val f = OneEuroFilter()
        f.filter(0.2f, 0L)
        f.filter(0.2f, 66L)
        f.reset()
        assertEquals(0.9f, f.filter(0.9f, 132L), 0f)
    }

    @Test
    fun largeGapBehavesLikeAFreshJumpNotAnExplosion() {
        val f = OneEuroFilter()
        f.filter(0.2f, 0L)
        val out = f.filter(0.8f, 60_000L)
        assertTrue("Should stay between old and new, was $out", out in 0.2f..0.8f + 1e-4f)
    }
}
