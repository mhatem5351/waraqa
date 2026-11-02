package app.waraqa.capture

import app.waraqa.detect.MonotonicClock

internal enum class CaptureHint { LOW_LIGHT, FIT_PAGE, MOVE_CLOSER, HOLD_STILL, NEXT_PAGE }

/**
 * Keeps hints from becoming noise: a problem must last before it is mentioned, a hint that appeared
 * stays long enough to read, and the same hint doesn't return right after it went away.
 */
internal class HintPolicy(
    private val clock: MonotonicClock,
    private val persistMillis: Long = 1_200,
    private val minVisibleMillis: Long = 1_800,
    private val repeatGapMillis: Long = 4_000,
) {
    private var candidate: CaptureHint? = null
    private var candidateSince = 0L
    private var shownSince = 0L
    private var lastHidden: CaptureHint? = null
    private var lastHiddenAt = 0L

    var shown: CaptureHint? = null
        private set

    fun update(wanted: CaptureHint?): CaptureHint? {
        val now = clock.nowMillis()
        if (wanted != candidate) {
            candidate = wanted
            candidateSince = now
        }
        val current = shown
        if (current != null) {
            val mayHide = now - shownSince >= minVisibleMillis
            if (wanted != current && mayHide) hide(current, now) else return shown
        }
        if (wanted != null && now - candidateSince >= persistMillis) {
            val repeatBlocked = wanted == lastHidden && now - lastHiddenAt < repeatGapMillis
            if (!repeatBlocked) {
                shown = wanted
                shownSince = now
            }
        }
        return shown
    }

    private fun hide(hint: CaptureHint, now: Long) {
        shown = null
        lastHidden = hint
        lastHiddenAt = now
    }
}
