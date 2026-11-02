package app.waraqa.detect

import app.waraqa.core.Point
import app.waraqa.core.Quad
import kotlin.math.PI
import kotlin.math.abs

/**
 * One-Euro filter (Casiez, Roussel, Vogel, CHI 2012): a low-pass whose cutoff rises with speed, so
 * jitter is removed while still and lag stays small while moving. Allocation free.
 */
class OneEuroFilter(
    private val minCutoffHz: Float = 1.0f,
    private val beta: Float = 6.0f,
    private val derivativeCutoffHz: Float = 1.0f,
) {
    private var initialised = false
    private var lastValue = 0f
    private var lastDerivative = 0f
    private var lastMillis = 0L

    fun reset() {
        initialised = false
    }

    fun filter(value: Float, nowMillis: Long): Float {
        if (!initialised) {
            initialised = true
            lastValue = value
            lastDerivative = 0f
            lastMillis = nowMillis
            return value
        }
        // A repeated timestamp would divide by zero, so it counts as one millisecond.
        val dt = (nowMillis - lastMillis).coerceAtLeast(1L) / 1000f
        lastMillis = nowMillis

        val derivative = (value - lastValue) / dt
        lastDerivative += alpha(derivativeCutoffHz, dt) * (derivative - lastDerivative)
        val cutoff = minCutoffHz + beta * abs(lastDerivative)
        lastValue += alpha(cutoff, dt) * (value - lastValue)
        return lastValue
    }

    private fun alpha(cutoffHz: Float, dt: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoffHz)
        return 1f / (1f + tau / dt)
    }
}

/** One filter per corner coordinate. */
class QuadFilter(minCutoffHz: Float = 1.0f, beta: Float = 6.0f) {
    private val filters = Array(8) { OneEuroFilter(minCutoffHz, beta) }

    fun reset() = filters.forEach { it.reset() }

    fun filter(q: Quad, nowMillis: Long): Quad = Quad(
        point(0, q.topLeft, nowMillis),
        point(2, q.topRight, nowMillis),
        point(4, q.bottomRight, nowMillis),
        point(6, q.bottomLeft, nowMillis),
    )

    private fun point(i: Int, p: Point, now: Long) =
        Point(filters[i].filter(p.x, now), filters[i + 1].filter(p.y, now))
}
