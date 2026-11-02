package app.waraqa.detect

import app.waraqa.core.Point
import app.waraqa.core.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Geometry on normalised quads. Kept free of Android types so it runs in plain unit tests. */
object QuadMath {
    /** Fraction of the frame the quad covers (shoelace formula). */
    fun area(q: Quad): Float {
        val sum = q.topLeft.x * q.topRight.y - q.topRight.x * q.topLeft.y +
            q.topRight.x * q.bottomRight.y - q.bottomRight.x * q.topRight.y +
            q.bottomRight.x * q.bottomLeft.y - q.bottomLeft.x * q.bottomRight.y +
            q.bottomLeft.x * q.topLeft.y - q.topLeft.x * q.bottomLeft.y
        return abs(sum) * 0.5f
    }

    /** The largest distance any one corner moved between the two quads. */
    fun maxCornerDistance(a: Quad, b: Quad): Float = max(
        max(dist(a.topLeft, b.topLeft), dist(a.topRight, b.topRight)),
        max(dist(a.bottomRight, b.bottomRight), dist(a.bottomLeft, b.bottomLeft)),
    )

    /** True when every corner is at least [margin] away from the edge of the frame. */
    fun isInsideFrame(q: Quad, margin: Float): Boolean =
        inside(q.topLeft, margin) && inside(q.topRight, margin) &&
            inside(q.bottomRight, margin) && inside(q.bottomLeft, margin)

    /**
     * The same outline after the whole image is rotated clockwise by [degrees] (a multiple of 90).
     * Corners are relabelled so that top-left is still the top-left of the rotated image.
     */
    fun rotateCw(q: Quad, degrees: Int): Quad = when (((degrees % 360) + 360) % 360) {
        0 -> q
        90 -> Quad(cw90(q.bottomLeft), cw90(q.topLeft), cw90(q.topRight), cw90(q.bottomRight))
        180 -> Quad(cw180(q.bottomRight), cw180(q.bottomLeft), cw180(q.topLeft), cw180(q.topRight))
        270 -> Quad(cw270(q.topRight), cw270(q.bottomRight), cw270(q.bottomLeft), cw270(q.topLeft))
        else -> throw IllegalArgumentException("Rotation must be a multiple of 90, got $degrees")
    }

    /** Axis-aligned bounds as (left, top, right, bottom), written into [out]. */
    fun bounds(q: Quad, out: FloatArray) {
        out[0] = min(min(q.topLeft.x, q.topRight.x), min(q.bottomRight.x, q.bottomLeft.x))
        out[1] = min(min(q.topLeft.y, q.topRight.y), min(q.bottomRight.y, q.bottomLeft.y))
        out[2] = max(max(q.topLeft.x, q.topRight.x), max(q.bottomRight.x, q.bottomLeft.x))
        out[3] = max(max(q.topLeft.y, q.topRight.y), max(q.bottomRight.y, q.bottomLeft.y))
    }

    private fun dist(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
    private fun inside(p: Point, m: Float) = p.x >= m && p.x <= 1f - m && p.y >= m && p.y <= 1f - m
    private fun cw90(p: Point) = Point(1f - p.y, p.x)
    private fun cw180(p: Point) = Point(1f - p.x, 1f - p.y)
    private fun cw270(p: Point) = Point(p.y, 1f - p.x)
}
