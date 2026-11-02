package app.waraqa.core

/** A point in normalised image coordinates: (0,0) is top-left and (1,1) is bottom-right. */
data class Point(val x: Float, val y: Float)

/**
 * A document outline in normalised coordinates of the upright source image.
 * Corners run clockwise from the page's top-left.
 */
data class Quad(
    val topLeft: Point,
    val topRight: Point,
    val bottomRight: Point,
    val bottomLeft: Point,
) {
    fun corners(): List<Point> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    companion object {
        /** The whole image, used when no document was found or the user chooses "no crop". */
        val FULL = Quad(Point(0f, 0f), Point(1f, 0f), Point(1f, 1f), Point(0f, 1f))
    }
}

/** A rectangle in normalised page coordinates after crop and rotation. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)
