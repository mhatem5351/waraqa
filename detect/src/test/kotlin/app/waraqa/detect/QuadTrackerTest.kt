package app.waraqa.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuadTrackerTest {
    private val clock = FakeClock()
    private val tracker = QuadTracker(clock)

    private fun feed(raw: app.waraqa.core.Quad?, confidence: Float = 0.9f): app.waraqa.core.Quad? {
        clock.now += 66
        return tracker.update(raw, confidence)
    }

    @Test
    fun singleFalsePositiveIsNotShown() {
        assertNull(feed(page()))
        assertNull(feed(null))
        assertNull(feed(page()))
    }

    @Test
    fun twoAgreeingFramesAcquire() {
        assertNull(feed(page()))
        assertNotNull(feed(page()))
    }

    @Test
    fun disagreeingFramesDoNotAcquire() {
        assertNull(feed(page()))
        assertNull(feed(page().shifted(0.1f)))
    }

    @Test
    fun lowConfidenceCountsAsAMiss() {
        assertNull(feed(page(), confidence = 0.1f))
        assertNull(feed(page(), confidence = 0.1f))
    }

    @Test
    fun briefDropoutKeepsTheQuad() {
        feed(page()); feed(page())
        repeat(5) { // 330 ms
            assertNotNull(feed(null))
            assertTrue(tracker.isHeld)
        }
        assertNotNull(feed(page()))
        assertFalse(tracker.isHeld)
    }

    @Test
    fun longDropoutLosesTheQuad() {
        feed(page()); feed(page())
        repeat(6) { feed(null) } // 396 ms: still inside the hold
        assertNotNull(tracker.quad)
        feed(null) // 462 ms
        assertNull(tracker.quad)
    }

    @Test
    fun aSingleWildFrameIsIgnored() {
        feed(page()); val settled = feed(page())!!
        val out = feed(page().shifted(0.3f))!!
        assertEquals(settled.topLeft.x, out.topLeft.x, 1e-4f)
    }

    @Test
    fun aConfirmedJumpIsFollowedAtOnce() {
        feed(page()); feed(page())
        val moved = page(left = 0.05f, right = 0.45f)
        feed(moved)
        val out = feed(moved)!!
        assertEquals(0.05f, out.topLeft.x, 1e-4f)
    }

    @Test
    fun ordinaryMotionIsSmoothedNotJumped() {
        feed(page()); val start = feed(page())!!
        val out = feed(page().shifted(0.05f))!!
        assertTrue(out.topLeft.x > start.topLeft.x)
        assertTrue(out.topLeft.x < start.topLeft.x + 0.05f)
    }

    @Test
    fun wildFramesDoNotExpireTheHold() {
        feed(page()); feed(page())
        repeat(3) {
            feed(page().shifted(0.3f * if (it % 2 == 0) 1f else -1f))
        }
        assertNotNull(tracker.quad)
    }

    @Test
    fun resetClearsEverything() {
        feed(page()); feed(page())
        tracker.reset()
        assertNull(tracker.quad)
        assertNull(feed(page()))
    }
}
