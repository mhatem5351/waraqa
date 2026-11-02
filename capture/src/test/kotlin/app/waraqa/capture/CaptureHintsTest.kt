package app.waraqa.capture

import app.waraqa.detect.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CaptureHintsTest {
    private var now = 0L
    private val policy = HintPolicy(MonotonicClock { now })

    private fun at(millis: Long, wanted: CaptureHint?): CaptureHint? {
        now = millis
        return policy.update(wanted)
    }

    @Test
    fun aFlickeringProblemIsNeverMentioned() {
        var t = 0L
        repeat(50) {
            assertNull(at(t, CaptureHint.HOLD_STILL))
            t += 500
            assertNull(at(t, null))
            t += 100
        }
    }

    @Test
    fun aLastingProblemIsMentionedAfterItPersists() {
        assertNull(at(0, CaptureHint.MOVE_CLOSER))
        assertNull(at(1_100, CaptureHint.MOVE_CLOSER))
        assertEquals(CaptureHint.MOVE_CLOSER, at(1_200, CaptureHint.MOVE_CLOSER))
    }

    @Test
    fun aShownHintStaysLongEnoughToRead() {
        at(0, CaptureHint.MOVE_CLOSER)
        at(1_200, CaptureHint.MOVE_CLOSER)
        assertEquals(CaptureHint.MOVE_CLOSER, at(1_300, null))
        assertEquals(CaptureHint.MOVE_CLOSER, at(2_900, null))
        assertNull(at(3_000, null))
    }

    @Test
    fun theSameHintDoesNotReturnStraightAway() {
        at(0, CaptureHint.HOLD_STILL)
        at(1_200, CaptureHint.HOLD_STILL)
        at(3_000, null)
        // It has persisted long enough again, but it only just went away.
        at(3_100, CaptureHint.HOLD_STILL)
        assertNull(at(4_400, CaptureHint.HOLD_STILL))
        assertEquals(CaptureHint.HOLD_STILL, at(7_100, CaptureHint.HOLD_STILL))
    }

    @Test
    fun aDifferentHintIsNotDelayedByTheRepeatGap() {
        at(0, CaptureHint.HOLD_STILL)
        at(1_200, CaptureHint.HOLD_STILL)
        at(3_000, null)
        at(3_100, CaptureHint.FIT_PAGE)
        assertEquals(CaptureHint.FIT_PAGE, at(4_300, CaptureHint.FIT_PAGE))
    }

    @Test
    fun aNewProblemReplacesTheOldOneOnlyAfterTheMinimumTime() {
        at(0, CaptureHint.HOLD_STILL)
        at(1_200, CaptureHint.HOLD_STILL)
        assertEquals(CaptureHint.HOLD_STILL, at(1_400, CaptureHint.LOW_LIGHT))
        at(2_700, CaptureHint.LOW_LIGHT)
        assertEquals(CaptureHint.LOW_LIGHT, at(3_100, CaptureHint.LOW_LIGHT))
    }
}
