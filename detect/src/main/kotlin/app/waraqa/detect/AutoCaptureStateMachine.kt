package app.waraqa.detect

import app.waraqa.core.Quad
import kotlin.math.abs
import kotlin.math.max

data class AutoCaptureConfig(
    /** How long the quad must stay put before the shutter fires. */
    val holdMillis: Long = 700,
    /** Maximum corner travel from the anchor while "holding still". */
    val stillTolerance: Float = 0.02f,
    /** Corners closer than this to the frame edge mean the page is probably cut off. */
    val frameMargin: Float = 0.004f,
    /** Consecutive frames without visible edges that stop arming, so one noisy frame doesn't. */
    val framesWithoutEdges: Int = 3,
    /** Smallest fraction of the frame the page must cover. */
    val minCoverage: Float = 0.18f,
    /** A frame is soft when its sharpness falls below this fraction of the recent peak. */
    val sharpnessRatio: Float = 0.55f,
    /** Consecutive soft frames that restart the hold, so one noisy frame doesn't. */
    val softFramesToBlock: Int = 2,
    /** Per-frame decay of the sharpness peak, so an old richly textured page stops counting. */
    val sharpnessPeakDecay: Float = 0.97f,
    /** No re-arm at all this soon after a shot. */
    val rearmLockoutMillis: Long = 800,
    /** How long the page must be absent to count as removed. */
    val removedMillis: Long = 800,
    /** Corner travel from the shot's position that counts as a new page when no content fingerprint exists. */
    val moveDistance: Float = 0.08f,
    /**
     * Signature distance that counts as different content. Measured on a real handwritten page: the same
     * page held by hand scores 0.25 to 0.55 and up to about 0.85 in rare spikes, other pages about 0.8 to 1.0.
     */
    val contentDistance: Float = 0.7f,
    /** A move or content change must last this long. A real change lasts forever; hand shake doesn't. */
    val changeConfirmMillis: Long = 400,
)

/**
 * Decides when to fire the shutter. A quad held steady, sharp and in frame fires once; after any shot
 * nothing fires until the scene has really changed. The duplicate guard is the point of this class.
 *
 * Pure Kotlin with an injected clock. Not thread-safe; call it from the analysis thread only.
 */
class AutoCaptureStateMachine(
    private val clock: MonotonicClock,
    private val config: AutoCaptureConfig = AutoCaptureConfig(),
) {
    enum class Phase {
        /** No page in view. */
        SEARCHING,

        /** A page is in view but [blocker] prevents arming. */
        BLOCKED,

        /** Holding still; [progress] is climbing. */
        ARMING,

        /** Take the picture now. Returned for exactly one update per shot. */
        FIRE,

        /** A shot was taken and the scene has not changed since. */
        WAITING_FOR_CHANGE,
    }

    enum class Blocker { NONE, OUT_OF_FRAME, TOO_SMALL, MOVING, NOT_SHARP }

    var phase: Phase = Phase.SEARCHING
        private set
    var blocker: Blocker = Blocker.NONE
        private set

    /** 0 to 1 while arming, otherwise 0. */
    var progress: Float = 0f
        private set

    /** Distance of the latest frame from the last shot, for tuning. Zero when there is no last shot. */
    var contentDistanceFromShot: Float = 0f
        private set
    var cornerDistanceFromShot: Float = 0f
        private set

    private var anchor: Quad? = null
    private var anchorMillis = 0L
    private var sharpnessPeak = 0f
    private var softFrames = 0
    private var edgelessFrames = 0

    private var shotQuad: Quad? = null
    private val shotSignature = FloatArray(FrameSampler.SIGNATURE_LENGTH)
    private var shotHasSignature = false
    private var shotMillis = 0L
    private var waiting = false
    private var absentSinceMillis = NOT_SET
    private var changeSinceMillis = NOT_SET

    /**
     * Feeds one analysed frame.
     *
     * @param quad the tracked outline, or null if none.
     * @param sharpness any measure that grows with focus; only compared with itself over time.
     * @param focusSettled false while autofocus is still scanning.
     * @param signature content fingerprint from [FrameSampler.signature], or null if unavailable.
     * @param edgesVisible false when the picture shows the page carrying on past a side of the quad.
     */
    fun update(
        quad: Quad?,
        sharpness: Float,
        focusSettled: Boolean,
        signature: FloatArray?,
        edgesVisible: Boolean = true,
    ): Phase {
        val now = clock.nowMillis()
        if (waiting && !sceneChanged(quad, signature, now)) {
            return publish(Phase.WAITING_FOR_CHANGE, Blocker.NONE, 0f)
        }
        waiting = false

        if (quad == null) {
            clearHold()
            edgelessFrames = 0
            return publish(Phase.SEARCHING, Blocker.NONE, 0f)
        }
        edgelessFrames = if (edgesVisible) 0 else edgelessFrames + 1
        if (!QuadMath.isInsideFrame(quad, config.frameMargin) || edgelessFrames >= config.framesWithoutEdges) {
            clearHold()
            return publish(Phase.BLOCKED, Blocker.OUT_OF_FRAME, 0f)
        }
        if (QuadMath.area(quad) < config.minCoverage) {
            clearHold()
            return publish(Phase.BLOCKED, Blocker.TOO_SMALL, 0f)
        }

        val currentAnchor = anchor
        if (currentAnchor == null || QuadMath.maxCornerDistance(quad, currentAnchor) > config.stillTolerance) {
            val wasHolding = currentAnchor != null
            anchor = quad
            anchorMillis = now
            softFrames = 0
            if (wasHolding) return publish(Phase.BLOCKED, Blocker.MOVING, 0f)
        }

        sharpnessPeak = max(sharpness, sharpnessPeak * config.sharpnessPeakDecay)
        softFrames = if (sharpness < sharpnessPeak * config.sharpnessRatio) softFrames + 1 else 0
        if (!focusSettled || softFrames >= config.softFramesToBlock) {
            anchorMillis = now
            return publish(Phase.BLOCKED, Blocker.NOT_SHARP, 0f)
        }

        val held = now - anchorMillis
        if (held < config.holdMillis) {
            return publish(Phase.ARMING, Blocker.NONE, held.toFloat() / config.holdMillis)
        }

        // The page came back to where it was with the same content, e.g. a hand passed over it.
        if (matchesLastShot(quad, signature)) {
            enterWaiting()
            return publish(Phase.WAITING_FOR_CHANGE, Blocker.NONE, 0f)
        }
        recordShot(quad, signature, now)
        return publish(Phase.FIRE, Blocker.NONE, 1f)
    }

    /** Records a shot taken by hand, so auto-capture doesn't immediately repeat it. */
    fun onManualCapture(quad: Quad?, signature: FloatArray?) {
        recordShot(quad, signature, clock.nowMillis())
        publish(Phase.WAITING_FOR_CHANGE, Blocker.NONE, 0f)
    }

    /**
     * Starts the hold over without forgetting the last shot. Use it after any gap in [update] calls,
     * so that time spent elsewhere doesn't count as the page having been held still.
     */
    fun restartHold() {
        clearHold()
        publish(if (waiting) Phase.WAITING_FOR_CHANGE else Phase.SEARCHING, Blocker.NONE, 0f)
    }

    /** Forgets everything, including the last shot, for example when auto-capture is toggled. */
    fun reset() {
        clearHold()
        waiting = false
        shotQuad = null
        shotHasSignature = false
        publish(Phase.SEARCHING, Blocker.NONE, 0f)
    }

    private fun sceneChanged(quad: Quad?, signature: FloatArray?, now: Long): Boolean {
        val lockedOut = now - shotMillis < config.rearmLockoutMillis
        if (quad == null) {
            changeSinceMillis = NOT_SET
            if (absentSinceMillis == NOT_SET) absentSinceMillis = now
            return !lockedOut && now - absentSinceMillis >= config.removedMillis
        }
        absentSinceMillis = NOT_SET
        if (!differsFromShot(quad, signature)) {
            changeSinceMillis = NOT_SET
            return false
        }
        if (changeSinceMillis == NOT_SET) changeSinceMillis = now
        return !lockedOut && now - changeSinceMillis >= config.changeConfirmMillis
    }

    private fun matchesLastShot(quad: Quad, signature: FloatArray?): Boolean =
        shotQuad != null && !differsFromShot(quad, signature)

    private fun differsFromShot(quad: Quad, signature: FloatArray?): Boolean {
        val last = shotQuad ?: return true
        cornerDistanceFromShot = QuadMath.maxCornerDistance(quad, last)
        contentDistanceFromShot = if (signature != null && shotHasSignature) signatureDistance(signature, shotSignature) else 0f
        // With a fingerprint available, position alone proves nothing: hand shake moves the same page around.
        return if (signature != null && shotHasSignature) {
            contentDistanceFromShot >= config.contentDistance
        } else {
            cornerDistanceFromShot >= config.moveDistance
        }
    }

    private fun recordShot(quad: Quad?, signature: FloatArray?, now: Long) {
        shotQuad = quad
        shotHasSignature = signature != null
        signature?.copyInto(shotSignature)
        shotMillis = now
        enterWaiting()
    }

    private fun enterWaiting() {
        waiting = true
        absentSinceMillis = NOT_SET
        changeSinceMillis = NOT_SET
        clearHold()
    }

    private fun clearHold() {
        anchor = null
        sharpnessPeak = 0f
        softFrames = 0
    }

    private fun publish(newPhase: Phase, newBlocker: Blocker, newProgress: Float): Phase {
        phase = newPhase
        blocker = newBlocker
        progress = newProgress
        return newPhase
    }

    companion object {
        private const val NOT_SET = Long.MIN_VALUE

        /** Mean absolute difference of two zero-mean, unit-variance signatures. */
        fun signatureDistance(a: FloatArray, b: FloatArray): Float {
            var sum = 0f
            for (i in a.indices) sum += abs(a[i] - b[i])
            return sum / a.size
        }
    }
}
