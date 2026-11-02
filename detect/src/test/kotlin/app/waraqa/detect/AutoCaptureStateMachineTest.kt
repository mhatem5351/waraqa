package app.waraqa.detect

import app.waraqa.core.Quad
import app.waraqa.detect.AutoCaptureStateMachine.Blocker
import app.waraqa.detect.AutoCaptureStateMachine.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class AutoCaptureStateMachineTest {
    private val clock = FakeClock()
    private val machine = AutoCaptureStateMachine(clock)
    private val frameMillis = 66L

    private val contentA = signatureOf(seed = 1)
    private val contentB = signatureOf(seed = 2)

    private fun signatureOf(seed: Int): FloatArray {
        val r = Random(seed.toLong())
        return FloatArray(FrameSampler.SIGNATURE_LENGTH) { r.nextGaussian().toFloat() }
    }

    private fun step(
        quad: Quad? = page(),
        sharpness: Float = 100f,
        focused: Boolean = true,
        signature: FloatArray? = contentA,
    ): Phase {
        clock.now += frameMillis
        return machine.update(quad, sharpness, focused, signature)
    }

    /** Runs frames for [millis] and returns how many times the shutter fired. */
    private fun run(
        millis: Long,
        quad: Quad? = page(),
        sharpness: Float = 100f,
        focused: Boolean = true,
        signature: FloatArray? = contentA,
    ): Int {
        var fired = 0
        var elapsed = 0L
        while (elapsed < millis) {
            if (step(quad, sharpness, focused, signature) == Phase.FIRE) fired++
            elapsed += frameMillis
        }
        return fired
    }

    private fun fireOnce(quad: Quad = page(), signature: FloatArray = contentA) {
        assertEquals("Setup: expected one shot", 1, run(1000, quad, signature = signature))
    }

    // --- Arming ---

    @Test
    fun noPageMeansSearching() {
        assertEquals(Phase.SEARCHING, step(quad = null))
        assertEquals(0f, machine.progress, 0f)
    }

    @Test
    fun steadyPageFiresAfterTheHoldAndNotBefore() {
        assertEquals(0, run(600))
        assertEquals(Phase.ARMING, machine.phase)
        assertEquals(1, run(200))
    }

    @Test
    fun firesExactlyAtTheConfiguredHold() {
        machine.update(page(), 100f, true, contentA)
        clock.now += 699
        assertEquals(Phase.ARMING, machine.update(page(), 100f, true, contentA))
        clock.now += 1
        assertEquals(Phase.FIRE, machine.update(page(), 100f, true, contentA))
    }

    @Test
    fun progressClimbsMonotonicallyWhileArming() {
        var last = -1f
        repeat(9) {
            step()
            assertEquals(Phase.ARMING, machine.phase)
            assertTrue(machine.progress > last)
            assertTrue(machine.progress < 1f)
            last = machine.progress
        }
    }

    @Test
    fun fireIsReportedForOneUpdateOnly() {
        assertEquals(1, run(3000))
        assertEquals(Phase.WAITING_FOR_CHANGE, machine.phase)
    }

    @Test
    fun jitterInsideToleranceDoesNotRestartTheHold() {
        var fired = 0
        var i = 0
        while (i < 12) {
            val q = page().shifted(if (i % 2 == 0) 0.005f else -0.005f)
            if (step(q) == Phase.FIRE) fired++
            i++
        }
        assertEquals(1, fired)
    }

    @Test
    fun movementRestartsTheHold() {
        run(600)
        assertEquals(Phase.BLOCKED, step(page().shifted(0.03f)))
        assertEquals(Blocker.MOVING, machine.blocker)
        assertEquals(0f, machine.progress, 0f)
        assertEquals(0, run(600, page().shifted(0.03f)))
    }

    @Test
    fun slowDriftCannotFoolTheAnchor() {
        // Every frame is near the previous one, but the page keeps travelling.
        var fired = 0
        var x = 0f
        repeat(60) {
            x += 0.003f
            if (step(page().shifted(x - 0.1f)) == Phase.FIRE) fired++
        }
        assertEquals(0, fired)
    }

    @Test
    fun losingThePageRestartsTheHold() {
        run(600)
        assertEquals(Phase.SEARCHING, step(quad = null))
        assertEquals(0, run(600))
    }

    // --- Rejections ---

    @Test
    fun cornerOutOfFrameNeverFires() {
        val cut = page(left = 0f, right = 0.7f)
        assertEquals(0, run(3000, cut))
        assertEquals(Blocker.OUT_OF_FRAME, machine.blocker)
    }

    @Test
    fun cornerPastTheFrameNeverFires() {
        assertEquals(0, run(3000, page(left = -0.02f, right = 0.7f)))
        assertEquals(0, run(3000, page(top = 0.1f, bottom = 1.01f)))
        assertEquals(Blocker.OUT_OF_FRAME, machine.blocker)
    }

    @Test
    fun aPageCarryingOnPastTheQuadNeverFires() {
        // The corners look fine, but the picture says a side of the quad isn't a real edge.
        var fired = 0
        repeat(60) {
            clock.now += frameMillis
            if (machine.update(page(), 100f, true, contentA, edgesVisible = false) == Phase.FIRE) fired++
        }
        assertEquals(0, fired)
        assertEquals(Blocker.OUT_OF_FRAME, machine.blocker)
    }

    @Test
    fun oneFrameWithoutEdgesDoesNotRestartTheHold() {
        repeat(5) { step() }
        val before = machine.progress
        clock.now += frameMillis
        machine.update(page(), 100f, true, contentA, edgesVisible = false)
        assertEquals(Phase.ARMING, machine.phase)
        assertTrue(machine.progress > before)
    }

    @Test
    fun cornersJustInsideTheFrameAreAccepted() {
        assertEquals(1, run(1000, page(left = 0.01f, top = 0.01f, right = 0.99f, bottom = 0.99f)))
    }

    @Test
    fun tooSmallPageNeverFires() {
        assertEquals(0, run(3000, page(left = 0.4f, top = 0.4f, right = 0.6f, bottom = 0.6f)))
        assertEquals(Blocker.TOO_SMALL, machine.blocker)
    }

    @Test
    fun focusScanningBlocksAndRestartsTheHold() {
        run(500)
        assertEquals(Phase.BLOCKED, step(focused = false))
        assertEquals(Blocker.NOT_SHARP, machine.blocker)
        assertEquals(0, run(600))
    }

    @Test
    fun softFramesBlockAfterAPeakWasSeen() {
        step(sharpness = 100f)
        step(sharpness = 20f)
        assertEquals(Phase.BLOCKED, step(sharpness = 20f))
        assertEquals(Blocker.NOT_SHARP, machine.blocker)
    }

    @Test
    fun aSingleSoftFrameDoesNotRestartTheHold() {
        repeat(5) { step() }
        val before = machine.progress
        step(sharpness = 10f)
        assertTrue(machine.progress > before)
    }

    @Test
    fun blankPageWithLowButSteadySharpnessStillFires() {
        assertEquals(1, run(1000, sharpness = 3f))
    }

    @Test
    fun sharpnessRecoversAfterRefocus() {
        step(sharpness = 100f)
        repeat(4) { step(sharpness = 10f) }
        assertEquals(1, run(1200, sharpness = 100f))
    }

    // --- The duplicate guard ---

    @Test
    fun samePageNeverFiresTwiceHoweverLongItStays() {
        fireOnce()
        assertEquals(0, run(60_000))
    }

    @Test
    fun handShakeAfterAShotDoesNotRearm() {
        fireOnce()
        var fired = 0
        val random = Random(3)
        repeat(300) {
            val dx = (random.nextFloat() - 0.5f) * 0.06f
            if (step(page().shifted(dx)) == Phase.FIRE) fired++
        }
        assertEquals(0, fired)
    }

    @Test
    fun aBriefTrackerDropoutAfterAShotDoesNotRearm() {
        fireOnce()
        assertEquals(0, run(500, quad = null))
        assertEquals(0, run(5000))
    }

    @Test
    fun pageRemovedAndNewOneInSamePlaceFires() {
        fireOnce()
        assertEquals(0, run(1000, quad = null))
        assertEquals(Phase.SEARCHING, machine.phase)
        assertEquals(1, run(1000, signature = contentB))
    }

    @Test
    fun aHandPassingOverThePageDoesNotDuplicate() {
        // The page vanishes long enough to count as removed, then returns unchanged.
        fireOnce()
        assertEquals(0, run(1500, quad = null))
        assertEquals(0, run(5000))
        assertEquals(Phase.WAITING_FOR_CHANGE, machine.phase)
    }

    @Test
    fun samePageMovedByHandDoesNotFireAgain() {
        fireOnce()
        val moved = page().shifted(0.1f, 0.1f)
        assertEquals(0, run(5000, moved))
        assertEquals(Phase.WAITING_FOR_CHANGE, machine.phase)
    }

    @Test
    fun newPageInADifferentPositionFires() {
        fireOnce()
        val moved = page().shifted(0.1f, 0.1f)
        assertEquals(1, run(1500, moved, signature = contentB))
    }

    @Test
    fun movingAwayAndBackDoesNotDuplicate() {
        fireOnce()
        assertEquals(0, run(300, page().shifted(0.1f, 0.1f)))
        assertEquals(0, run(5000))
    }

    @Test
    fun contentChangeInPlaceFires() {
        // A page turned in a book, or a new sheet dropped exactly on top of the old one.
        fireOnce()
        assertEquals(1, run(1500, signature = contentB))
    }

    @Test
    fun oneNoisySignatureFrameDoesNotRearm() {
        fireOnce()
        repeat(3) {
            step(signature = contentB)
            run(300)
        }
        assertEquals(0, run(2000))
    }

    @Test
    fun signatureNoiseBelowThresholdDoesNotRearm() {
        fireOnce()
        val random = Random(9)
        var fired = 0
        repeat(300) {
            val noisy = FloatArray(contentA.size) { i -> contentA[i] + (random.nextGaussian() * 0.2).toFloat() }
            if (step(signature = noisy) == Phase.FIRE) fired++
        }
        assertEquals(0, fired)
    }

    @Test
    fun realHandShakeSignatureNoiseDoesNotRearm() {
        // The levels measured on a real page held by hand: median 0.44, peaks at 0.55.
        fireOnce()
        val random = Random(11)
        var fired = 0
        repeat(600) {
            val noisy = FloatArray(contentA.size) { i -> contentA[i] + (random.nextGaussian() * 0.55).toFloat() }
            if (step(signature = noisy) == Phase.FIRE) fired++
        }
        assertEquals(0, fired)
    }

    @Test
    fun aBriefSpikeAboveTheContentThresholdDoesNotRearm() {
        fireOnce()
        repeat(10) {
            run(198, signature = contentB) // Shorter than the confirmation time.
            run(198)
        }
        assertEquals(0, run(2000))
    }

    @Test
    fun changeInsideTheLockoutMustPersistPastIt() {
        fireOnce()
        step(signature = contentB) // right after the shot
        assertEquals(Phase.WAITING_FOR_CHANGE, machine.phase)
        assertEquals(1, run(2000, signature = contentB))
    }

    @Test
    fun rearmingStillRequiresAFullHold() {
        while (step() != Phase.FIRE) Unit
        var elapsedUntilFire = 0L
        while (step(signature = contentB) != Phase.FIRE) {
            elapsedUntilFire += frameMillis
            assertTrue("Never fired", elapsedUntilFire < 5000)
        }
        // The lockout (800) ends the wait, then a 700 ms hold comes on top.
        assertTrue("Fired too soon: $elapsedUntilFire", elapsedUntilFire >= 800 + 700 - frameMillis)
    }

    @Test
    fun scanningAStackOfPagesFiresOncePerPage() {
        var fired = 0
        for (i in 1..5) {
            fired += run(1200, signature = signatureOf(i))
            fired += run(1000, quad = null)
        }
        assertEquals(5, fired)
    }

    // --- Manual shots and reset ---

    @Test
    fun manualShotAlsoGuardsAgainstDuplicates() {
        run(300)
        machine.onManualCapture(page(), contentA)
        assertEquals(Phase.WAITING_FOR_CHANGE, machine.phase)
        assertEquals(0, run(5000))
    }

    @Test
    fun manualShotDuringArmingCancelsTheAutoShot() {
        run(600)
        machine.onManualCapture(page(), contentA)
        assertEquals(0, run(200))
    }

    @Test
    fun resetAllowsImmediateRearming() {
        fireOnce()
        machine.reset()
        assertEquals(1, run(1000))
    }

    @Test
    fun restartHoldStopsTimeAwayFromCountingAsHolding() {
        run(600)
        machine.restartHold()
        clock.now += 5_000
        assertEquals(Phase.ARMING, step())
        assertEquals(0, run(600))
        assertEquals(1, run(200))
    }

    @Test
    fun restartHoldKeepsTheDuplicateGuard() {
        fireOnce()
        machine.restartHold()
        clock.now += 5_000
        assertEquals(0, run(3000))
    }

    @Test
    fun missingSignaturesStillAllowMoveAndRemoveToRearm() {
        fireOnce(signature = contentA)
        assertEquals(0, run(3000, signature = null))
        assertEquals(1, run(1500, page().shifted(0.1f), signature = null))
    }

    @Test
    fun signatureDistanceIsZeroForIdenticalAndLargeForUnrelated() {
        assertEquals(0f, AutoCaptureStateMachine.signatureDistance(contentA, contentA), 0f)
        assertNotEquals(0f, AutoCaptureStateMachine.signatureDistance(contentA, contentB))
        assertTrue(AutoCaptureStateMachine.signatureDistance(contentA, contentB) > AutoCaptureConfig().contentDistance)
    }
}
