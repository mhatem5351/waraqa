package app.waraqa.detect

/** Milliseconds on a clock that never goes backwards. Passed in so time-based logic can be tested. */
fun interface MonotonicClock {
    fun nowMillis(): Long
}
