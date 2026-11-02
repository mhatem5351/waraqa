package app.waraqa.detect

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import app.waraqa.core.Point
import app.waraqa.core.Quad
import java.nio.ByteBuffer
import java.util.Random

/** A camera-like test frame: a white page with lines of "text" on a textured desk, slightly skewed. */
internal class SyntheticDocument(
    val bufferWidth: Int = 640,
    val bufferHeight: Int = 480,
    val rotationDegrees: Int = 90,
    val quad: Quad = Quad(Point(0.18f, 0.16f), Point(0.82f, 0.19f), Point(0.86f, 0.84f), Point(0.14f, 0.81f)),
) {
    val rgba: ByteArray
    val rowStride = bufferWidth * 4
    val geometry = FrameGeometry.fullBuffer(bufferWidth, bufferHeight, rotationDegrees)

    init {
        val w = if (rotationDegrees % 180 == 0) bufferWidth else bufferHeight
        val h = if (rotationDegrees % 180 == 0) bufferHeight else bufferWidth
        val upright = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(upright)
        val paint = Paint().apply { isAntiAlias = true }
        val random = Random(7)

        // A wooden desk: warm, dark, streaky.
        canvas.drawColor(Color.rgb(88, 60, 40))
        paint.strokeWidth = 2f
        repeat(220) {
            val y = random.nextFloat() * h
            val shade = 60 + random.nextInt(50)
            paint.color = Color.rgb(shade + 30, shade, shade - 20)
            canvas.drawLine(0f, y, w.toFloat(), y + random.nextFloat() * 12f - 6f, paint)
        }

        paint.color = Color.rgb(244, 242, 234)
        canvas.drawPath(path(w, h), paint)

        // Lines of text, drawn in the page's own skewed plane.
        canvas.save()
        canvas.clipPath(path(w, h))
        val toPage = Matrix()
        toPage.setPolyToPoly(
            floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), 0,
            floatArrayOf(
                quad.topLeft.x * w, quad.topLeft.y * h,
                quad.topRight.x * w, quad.topRight.y * h,
                quad.bottomRight.x * w, quad.bottomRight.y * h,
                quad.bottomLeft.x * w, quad.bottomLeft.y * h,
            ), 0, 4,
        )
        paint.color = Color.rgb(40, 40, 46)
        paint.strokeWidth = 2.2f
        val points = FloatArray(4)
        var line = 0.08f
        while (line < 0.94f) {
            var x = 0.08f
            while (x < 0.9f) {
                val word = 0.04f + random.nextFloat() * 0.1f
                points[0] = x; points[1] = line; points[2] = x + word; points[3] = line
                toPage.mapPoints(points)
                canvas.drawLine(points[0], points[1], points[2], points[3], paint)
                x += word + 0.02f
            }
            line += 0.045f
        }
        canvas.restore()

        val sensor = if (rotationDegrees == 0) upright else {
            Bitmap.createBitmap(upright, 0, 0, w, h, Matrix().apply { postRotate(-rotationDegrees.toFloat()) }, false)
        }
        check(sensor.width == bufferWidth && sensor.height == bufferHeight)
        val buffer = ByteBuffer.allocate(rowStride * bufferHeight)
        sensor.copyPixelsToBuffer(buffer)
        rgba = buffer.array()
    }

    private fun path(w: Int, h: Int) = Path().apply {
        moveTo(quad.topLeft.x * w, quad.topLeft.y * h)
        lineTo(quad.topRight.x * w, quad.topRight.y * h)
        lineTo(quad.bottomRight.x * w, quad.bottomRight.y * h)
        lineTo(quad.bottomLeft.x * w, quad.bottomLeft.y * h)
        close()
    }

    fun isInsidePage(u: Float, v: Float): Boolean {
        val c = quad.corners()
        var positive = 0
        for (i in 0..3) {
            val a = c[i]
            val b = c[(i + 1) % 4]
            if ((b.x - a.x) * (v - a.y) - (b.y - a.y) * (u - a.x) >= 0f) positive++
        }
        return positive == 4
    }
}
