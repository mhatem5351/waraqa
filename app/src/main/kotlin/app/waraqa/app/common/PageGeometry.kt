package app.waraqa.app.common

import app.waraqa.core.Page
import app.waraqa.core.Point
import app.waraqa.core.Rotation
import kotlin.math.hypot

/** The width/height ratio the processed page will have, known without decoding it. */
fun Page.outputAspect(): Float {
    val w = widthPx.coerceAtLeast(1).toFloat()
    val h = heightPx.coerceAtLeast(1).toFloat()
    fun length(a: Point, b: Point) = hypot((a.x - b.x) * w, (a.y - b.y) * h)
    val quad = edit.quad
    val across = (length(quad.topLeft, quad.topRight) + length(quad.bottomLeft, quad.bottomRight)) / 2f
    val down = (length(quad.topLeft, quad.bottomLeft) + length(quad.topRight, quad.bottomRight)) / 2f
    if (across <= 0f || down <= 0f) return 0.75f
    val aspect = across / down
    val turned = edit.rotation == Rotation.CW90 || edit.rotation == Rotation.CW270
    return (if (turned) 1f / aspect else aspect).coerceIn(0.2f, 5f)
}

/** Identifies an edit state for image caching, so a changed crop, rotation or filter is a new image. */
fun Page.imageKey(documentId: String): String = "$documentId/$id/${edit.hashCode()}"
