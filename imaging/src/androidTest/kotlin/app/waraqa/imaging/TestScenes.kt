package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.text.TextPaint
import app.waraqa.core.Point
import app.waraqa.core.Quad
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Synthetic pages and scenes. Everything is drawn from code, so the true geometry and tones are known. */
internal object TestScenes {
    const val ARABIC = "بِسْمِ اللَّهِ الرَّحْمَنِ الرَّحِيمِ، تُعَدُّ الوَرَقَةُ وَثِيقَةً رَسْمِيَّةً فِيهَا نُقَاطٌ وَحَرَكَاتٌ صَغِيرَةٌ"
    const val ARABIC_PLAIN = "يقرأ الموظف هذا الخطاب بعناية ثم يوقعه ويختمه بالختم الرسمي للشركة ويرسل نسخة منه إلى الإدارة"
    const val ENGLISH = "The quick brown fox jumps over the lazy dog. Invoice 48213, total due 1,275.40 EGP."

    fun blank(width: Int, height: Int, color: Int = Color.WHITE): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    /** Black text on [paper] filling the page's middle, with blank margins of 12% on every side. */
    fun textPage(width: Int, height: Int, paper: Int = Color.WHITE, ink: Int = Color.BLACK): Bitmap {
        val page = blank(width, height, paper)
        drawText(Canvas(page), width, height, ink)
        return page
    }

    fun drawText(canvas: Canvas, width: Int, height: Int, ink: Int = Color.BLACK) {
        val size = width / 34f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textSize = size
        }
        val left = width * 0.12f
        val right = width * 0.88f
        var y = height * 0.12f + size
        var line = 0
        while (y < height * 0.88f) {
            val text = when (line % 3) {
                0 -> ARABIC
                1 -> ARABIC_PLAIN
                else -> ENGLISH
            }
            // Measured clipping keeps a long line inside the text block.
            val fit = paint.breakText(text, true, right - left, null)
            val shown = text.substring(0, fit)
            val x = if (line % 3 == 2) left else right - paint.measureText(shown)
            canvas.drawText(shown, x, y, paint)
            y += size * 1.6f
            line++
        }
    }

    /** Multiplies the page by a linear light falloff, from [from] at the top-left to [to] at the bottom-right. */
    fun applyShadow(bitmap: Bitmap, from: Float, to: Float) {
        val canvas = Canvas(bitmap)
        val paint = Paint().apply {
            shader = LinearGradient(
                0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(),
                grey(from), grey(to), Shader.TileMode.CLAMP,
            )
            xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
        }
        canvas.drawRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), paint)
    }

    fun addNoise(bitmap: Bitmap, sigma: Float, seed: Int = 7) {
        val rng = java.util.Random(seed.toLong())
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (i in pixels.indices) {
            val e = (rng.nextGaussian() * sigma).toInt()
            val c = pixels[i]
            pixels[i] = Color.argb(
                255,
                (Color.red(c) + e).coerceIn(0, 255),
                (Color.green(c) + e).coerceIn(0, 255),
                (Color.blue(c) + e).coerceIn(0, 255),
            )
        }
        bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    /** A ring-and-bar stamp, as a thin coloured line drawing. */
    fun drawStamp(bitmap: Bitmap, cx: Float, cy: Float, radius: Float, color: Int) {
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = radius / 10f
        }
        canvas.drawCircle(cx, cy, radius, paint)
        canvas.drawCircle(cx, cy, radius * 0.6f, paint)
        canvas.drawLine(cx - radius * 0.5f, cy, cx + radius * 0.5f, cy, paint)
    }

    /** A photo-like block: smooth colour gradients with sharp structure and grain. */
    fun drawPhoto(bitmap: Bitmap, x0: Int, y0: Int, width: Int, height: Int, colourful: Boolean = true) {
        val random = Random(3)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val u = x.toFloat() / width
                val v = y.toFloat() / height
                var r = 120 + 100 * sin(u * 5f) * cos(v * 3f)
                var g = 90 + 70 * cos(u * 2f + v * 4f)
                var b = 60 + 120 * v * (1 - u)
                if (v > 0.65f) {
                    r = 60 + 40 * u
                    g = 120 + 30 * sin(u * 20f)
                    b = 50f
                }
                if (hypot(u - 0.7f, v - 0.25f) < 0.14f) {
                    r = 250f
                    g = 240f
                    b = 200f
                }
                val grain = random.nextInt(-6, 7)
                pixels[y * width + x] = if (colourful) {
                    Color.rgb(clamp(r + grain), clamp(g + grain), clamp(b + grain))
                } else {
                    val l = clamp(0.3f * r + 0.6f * g + 0.1f * b + grain)
                    Color.rgb(l, l, l)
                }
            }
        }
        bitmap.setPixels(pixels, 0, width, x0, y0, width, height)
    }

    /** A wood-like background with enough structure to fool a detector that only looks for edges. */
    fun texturedBackground(width: Int, height: Int): Bitmap {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val n = ((x / 23) xor (y / 17)) % 28
                pixels[y * width + x] = Color.rgb(112 + n, 90 + n, 70 + n)
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
    }

    /** Draws [page] onto [scene] so that it fills [quad]. */
    fun composite(scene: Bitmap, page: Bitmap, quad: Quad) {
        val w = scene.width.toFloat()
        val h = scene.height.toFloat()
        val src = floatArrayOf(
            0f, 0f, page.width.toFloat(), 0f,
            page.width.toFloat(), page.height.toFloat(), 0f, page.height.toFloat(),
        )
        val c = quad.corners()
        val dst = floatArrayOf(
            c[0].x * w, c[0].y * h, c[1].x * w, c[1].y * h,
            c[2].x * w, c[2].y * h, c[3].x * w, c[3].y * h,
        )
        val matrix = Matrix().apply { setPolyToPoly(src, 0, dst, 0, 4) }
        Canvas(scene).drawBitmap(page, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    /**
     * The image of a page of [aspect] (width over height) seen through a pinhole camera, returning normalised corners.
     * Angles are in radians. This is what a real capture produces, so the true aspect ratio is known.
     */
    fun projectedPage(
        aspect: Float,
        tiltX: Float,
        tiltY: Float,
        roll: Float,
        imageWidth: Int,
        imageHeight: Int,
        focal: Float,
        distance: Float,
    ): Quad {
        val halfW = aspect / 2f
        val halfH = 0.5f
        val corners = listOf(-halfW to -halfH, halfW to -halfH, halfW to halfH, -halfW to halfH)
        val projected = corners.map { (px, py) ->
            val x1 = px
            val y1 = py * cos(tiltX)
            val z1 = py * sin(tiltX)
            val x2 = x1 * cos(tiltY) + z1 * sin(tiltY)
            val z2 = -x1 * sin(tiltY) + z1 * cos(tiltY)
            val x3 = x2 * cos(roll) - y1 * sin(roll)
            val y3 = x2 * sin(roll) + y1 * cos(roll)
            val z = z2 + distance
            Point(
                (focal * x3 / z + imageWidth / 2f) / imageWidth,
                (focal * y3 / z + imageHeight / 2f) / imageHeight,
            )
        }
        return Quad(projected[0], projected[1], projected[2], projected[3])
    }

    /** Rasterises a clockwise normalised quad. With [soft], edges carry real coverage values, as a model's output would. */
    fun maskOf(quad: Quad, size: Int, soft: Boolean = false): ByteArray {
        val samples = if (soft) 4 else 1
        val mask = ByteArray(size * size)
        val c = quad.corners()
        for (y in 0 until size) {
            for (x in 0 until size) {
                var hits = 0
                for (sy in 0 until samples) {
                    for (sx in 0 until samples) {
                        val px = (x + (sx + 0.5f) / samples) / size
                        val py = (y + (sy + 0.5f) / samples) / size
                        var inside = true
                        for (i in 0 until 4) {
                            val a = c[i]
                            val b = c[(i + 1) % 4]
                            if ((b.x - a.x) * (py - a.y) - (b.y - a.y) * (px - a.x) < 0) inside = false
                        }
                        if (inside) hits++
                    }
                }
                mask[y * size + x] = (hits * 255 / (samples * samples)).toByte()
            }
        }
        return mask
    }

    fun rotatedRect(cx: Float, cy: Float, halfW: Float, halfH: Float, degrees: Float): Quad {
        val a = Math.toRadians(degrees.toDouble()).toFloat()
        fun corner(x: Float, y: Float) = Point(
            cx + x * cos(a) - y * sin(a),
            cy + x * sin(a) + y * cos(a),
        )
        return Quad(corner(-halfW, -halfH), corner(halfW, -halfH), corner(halfW, halfH), corner(-halfW, halfH))
    }

    private fun grey(level: Float): Int {
        val v = (level * 255).toInt().coerceIn(0, 255)
        return Color.rgb(v, v, v)
    }

    private fun clamp(v: Float) = v.toInt().coerceIn(0, 255)
}

internal data class ToneStats(val mean: Double, val std: Double, val min: Int, val max: Int) {
    val range: Int get() = max - min
}

internal fun Bitmap.luma(x: Int, y: Int): Int {
    val c = getPixel(x, y)
    return (77 * Color.red(c) + 150 * Color.green(c) + 29 * Color.blue(c)) shr 8
}

internal fun Bitmap.toneStats(x0: Int, y0: Int, x1: Int, y1: Int, step: Int = 3): ToneStats {
    var sum = 0.0
    var squares = 0.0
    var count = 0
    var min = 255
    var max = 0
    var y = y0
    while (y < y1) {
        var x = x0
        while (x < x1) {
            val l = luma(x, y)
            sum += l
            squares += (l * l).toDouble()
            count++
            if (l < min) min = l
            if (l > max) max = l
            x += step
        }
        y += step
    }
    val mean = sum / count
    return ToneStats(mean, sqrt((squares / count - mean * mean).coerceAtLeast(0.0)), min, max)
}

internal fun Bitmap.pixelArray(): IntArray = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

internal fun blackFraction(bits: app.waraqa.core.BinaryImage, x0: Int, y0: Int, x1: Int, y1: Int): Double {
    var black = 0
    for (y in y0 until y1) {
        for (x in x0 until x1) {
            if (bits.isBlack(x, y)) black++
        }
    }
    return black.toDouble() / ((x1 - x0) * (y1 - y0))
}

internal fun app.waraqa.core.BinaryImage.isBlack(x: Int, y: Int): Boolean =
    (bits[y * rowBytes + x / 8].toInt() and (0x80 ushr (x and 7))) != 0

internal fun cornerError(a: Quad, b: Quad): Float =
    a.corners().zip(b.corners()).maxOf { (p, q) -> maxOf(abs(p.x - q.x), abs(p.y - q.y)) }
