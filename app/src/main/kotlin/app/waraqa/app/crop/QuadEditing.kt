package app.waraqa.app.crop

import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Maps between normalised points of the upright source image and view pixels, with the image fitted
 * inside the view and shown in the page's current rotation. Dragging on a rotated page therefore
 * still stores an unrotated quad, which is why rotating never loses the crop.
 */
class CropGeometry(
    viewWidth: Float,
    viewHeight: Float,
    imageWidth: Int,
    imageHeight: Int,
    val rotation: Rotation,
    inset: Float,
) {
    private val turned = rotation == Rotation.CW90 || rotation == Rotation.CW270
    private val shownWidth = (if (turned) imageHeight else imageWidth).toFloat()
    private val shownHeight = (if (turned) imageWidth else imageHeight).toFloat()

    /** View pixels per image pixel. */
    val scale = min((viewWidth - 2 * inset) / shownWidth, (viewHeight - 2 * inset) / shownHeight).coerceAtLeast(0.0001f)
    val width = shownWidth * scale
    val height = shownHeight * scale
    val left = (viewWidth - width) / 2f
    val top = (viewHeight - height) / 2f

    fun toView(point: Point): Point {
        val u: Float
        val v: Float
        when (rotation) {
            Rotation.NONE -> { u = point.x; v = point.y }
            Rotation.CW90 -> { u = 1f - point.y; v = point.x }
            Rotation.CW180 -> { u = 1f - point.x; v = 1f - point.y }
            Rotation.CW270 -> { u = point.y; v = 1f - point.x }
        }
        return Point(left + u * width, top + v * height)
    }

    /** The image point under a view position, clamped to the image. */
    fun toImage(x: Float, y: Float): Point {
        val u = ((x - left) / width).coerceIn(0f, 1f)
        val v = ((y - top) / height).coerceIn(0f, 1f)
        return when (rotation) {
            Rotation.NONE -> Point(u, v)
            Rotation.CW90 -> Point(v, 1f - u)
            Rotation.CW180 -> Point(1f - u, 1f - v)
            Rotation.CW270 -> Point(1f - v, u)
        }
    }
}

/** What a finger can hold: a corner (0..3) or the edge starting at that corner (4..7, clockwise). */
internal object Handles {
    const val COUNT = 8
    fun isCorner(handle: Int) = handle < 4
    fun edgeStart(handle: Int) = handle - 4
    fun edgeEnd(handle: Int) = (handle - 4 + 1) % 4
}

internal fun Quad.corner(index: Int): Point = when (index) {
    0 -> topLeft
    1 -> topRight
    2 -> bottomRight
    else -> bottomLeft
}

internal fun Quad.withCorner(index: Int, point: Point): Quad = when (index) {
    0 -> copy(topLeft = point)
    1 -> copy(topRight = point)
    2 -> copy(bottomRight = point)
    else -> copy(bottomLeft = point)
}

internal fun Quad.lerpTo(target: Quad, t: Float): Quad {
    fun mix(a: Point, b: Point) = Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    return Quad(mix(topLeft, target.topLeft), mix(topRight, target.topRight), mix(bottomRight, target.bottomRight), mix(bottomLeft, target.bottomLeft))
}

private const val MIN_AREA = 0.002f

// Imaging.warp refuses a corner whose cross product is under 1 square pixel of the bitmap it's given,
// and filter previews warp small bitmaps. This is far above that limit at any preview size.
private const val MIN_CORNER_CROSS = 0.001f

/**
 * What Imaging.warp accepts, with margin: strictly convex and clockwise on screen, with no corner
 * nearly flat, inside the image and not collapsed to a sliver. Only a quad passing this may be saved.
 */
internal fun Quad.isUsable(): Boolean {
    val points = corners()
    if (points.any { it.x !in 0f..1f || it.y !in 0f..1f }) return false
    for (i in 0 until 4) {
        val a = points[i]
        val b = points[(i + 1) % 4]
        val c = points[(i + 2) % 4]
        val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        if (cross < MIN_CORNER_CROSS) return false
    }
    var area = 0f
    for (i in 0 until 4) {
        val a = points[i]
        val b = points[(i + 1) % 4]
        area += a.x * b.y - b.x * a.y
    }
    return area / 2f >= MIN_AREA
}

/**
 * Keeps a drag from breaking the outline: a move that would is refused and the handle stays put. A
 * quad that was already unusable, from old data, accepts every move, or it could never be repaired.
 */
private fun Quad.accepting(moved: Quad): Quad = if (moved.isUsable() || !isUsable()) moved else this

/** Moves one corner, or returns this quad unchanged if the move would make it unusable. */
internal fun Quad.movingCorner(index: Int, point: Point): Quad = accepting(withCorner(index, point))

/**
 * Slides one edge along its own normal, in view space so that the feel is the same on any aspect
 * ratio. Both corners stay inside the image, and the move is refused if the shape would break.
 */
internal fun Quad.movingEdge(handle: Int, dx: Float, dy: Float, geometry: CropGeometry): Quad {
    val startIndex = Handles.edgeStart(handle)
    val endIndex = Handles.edgeEnd(handle)
    val a = geometry.toView(corner(startIndex))
    val b = geometry.toView(corner(endIndex))
    val ex = b.x - a.x
    val ey = b.y - a.y
    val length = hypot(ex, ey)
    if (length < 1f) return this
    val nx = -ey / length
    val ny = ex / length
    val along = dx * nx + dy * ny
    val newStart = geometry.toImage(a.x + nx * along, a.y + ny * along)
    val newEnd = geometry.toImage(b.x + nx * along, b.y + ny * along)
    return accepting(withCorner(startIndex, newStart).withCorner(endIndex, newEnd))
}
