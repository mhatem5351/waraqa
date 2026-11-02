package app.waraqa.detect

import app.waraqa.core.Point
import app.waraqa.core.Quad

class FakeClock(var now: Long = 1_000L) : MonotonicClock {
    override fun nowMillis() = now
}

/** An axis-aligned page; shift it to simulate movement. */
fun page(left: Float = 0.2f, top: Float = 0.2f, right: Float = 0.8f, bottom: Float = 0.8f) =
    Quad(Point(left, top), Point(right, top), Point(right, bottom), Point(left, bottom))

fun Quad.shifted(dx: Float, dy: Float = 0f) = Quad(
    Point(topLeft.x + dx, topLeft.y + dy),
    Point(topRight.x + dx, topRight.y + dy),
    Point(bottomRight.x + dx, bottomRight.y + dy),
    Point(bottomLeft.x + dx, bottomLeft.y + dy),
)
