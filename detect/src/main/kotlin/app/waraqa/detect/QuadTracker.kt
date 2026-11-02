package app.waraqa.detect

import app.waraqa.core.Quad

data class QuadTrackerConfig(
    /** Below this a detection counts as a miss. */
    val minConfidence: Float = 0.45f,
    /** Consecutive hits before a new page is shown, which hides one-frame false positives. */
    val hitsToAcquire: Int = 2,
    /** How long the last quad survives without a detection, which hides brief dropouts. */
    val holdMillis: Long = 400,
    /** A corner moving further than this in one update is suspicious rather than ordinary motion. */
    val jumpDistance: Float = 0.15f,
    /** Consecutive agreeing frames before such a jump is believed. */
    val framesToConfirmJump: Int = 2,
    /** Two jump candidates within this distance count as the same new position. */
    val jumpAgreement: Float = 0.08f,
)

/**
 * Turns raw per-frame detections into a stable outline: appears only after it has been confirmed,
 * survives short dropouts, ignores single wild frames, and smooths corners with a One-Euro filter.
 * Not thread-safe; call it from the analysis thread only.
 */
class QuadTracker(
    private val clock: MonotonicClock,
    private val config: QuadTrackerConfig = QuadTrackerConfig(),
) {
    private val filter = QuadFilter()
    private var lastHitMillis = 0L
    private var candidate: Quad? = null
    private var candidateHits = 0

    /** The smoothed outline, or null while no page is being tracked. */
    var quad: Quad? = null
        private set

    /** True while [quad] is being held through a dropout rather than freshly measured. */
    var isHeld: Boolean = false
        private set

    fun reset() {
        filter.reset()
        quad = null
        isHeld = false
        candidate = null
        candidateHits = 0
    }

    fun update(raw: Quad?, confidence: Float): Quad? {
        val now = clock.nowMillis()
        val hit = if (raw != null && confidence >= config.minConfidence) raw else null
        val current = quad
        when {
            hit == null -> onMiss(now, current)
            current == null -> acquire(hit, now)
            else -> track(hit, current, now)
        }
        return quad
    }

    private fun onMiss(now: Long, current: Quad?) {
        candidate = null
        candidateHits = 0
        if (current == null) return
        if (now - lastHitMillis > config.holdMillis) {
            reset()
        } else {
            isHeld = true
        }
    }

    private fun acquire(hit: Quad, now: Long) {
        if (countCandidate(hit) < config.hitsToAcquire) return
        startFrom(hit, now)
    }

    private fun track(hit: Quad, current: Quad, now: Long) {
        isHeld = false
        if (QuadMath.maxCornerDistance(hit, current) > config.jumpDistance) {
            // The old outline stays up and fresh until the new position has been seen again.
            lastHitMillis = now
            if (countCandidate(hit) >= config.framesToConfirmJump) startFrom(hit, now)
            return
        }
        candidate = null
        candidateHits = 0
        lastHitMillis = now
        quad = filter.filter(hit, now)
    }

    private fun countCandidate(hit: Quad): Int {
        val previous = candidate
        candidateHits = if (previous != null &&
            QuadMath.maxCornerDistance(previous, hit) <= config.jumpAgreement
        ) candidateHits + 1 else 1
        candidate = hit
        return candidateHits
    }

    private fun startFrom(hit: Quad, now: Long) {
        filter.reset()
        quad = filter.filter(hit, now)
        lastHitMillis = now
        isHeld = false
        candidate = null
        candidateHits = 0
    }
}
