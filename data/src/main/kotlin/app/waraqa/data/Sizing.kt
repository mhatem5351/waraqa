package app.waraqa.data

import app.waraqa.core.Point
import app.waraqa.core.Quad
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What each export quality means. DPI values are relative to a page whose short side is A4's width. */
internal enum class ExportSpec(val dpi: Int, val jpegQuality: Int) {
    SMALL(150, 68),
    BALANCED(200, 78),
    HIGH(300, 88),
    ;

    val shortSidePx: Int get() = (A4_SHORT_SIDE_INCHES * dpi).roundToInt()

    companion object {
        fun of(quality: PdfQuality) = when (quality) {
            PdfQuality.SMALL -> SMALL
            PdfQuality.BALANCED -> BALANCED
            PdfQuality.HIGH -> HIGH
        }
    }
}

internal object Sizing {
    const val THUMB_LONG_SIDE = 512
    const val THUMB_JPEG_QUALITY = 80

    /** Bilevel pages need more pixels than JPEG ones and G4 keeps them small, so every quality gets the same 300 dpi. */
    val BINARY_SHORT_SIDE_PX = ExportSpec.HIGH.shortSidePx

    /** Decoding an original above this sub-samples it. No page needs more, and 2 x 96 MB is the budget per render. */
    const val MAX_DECODE_PIXELS = 24_000_000L

    /** The most a PDF page can be, per the PDF implementation limits. */
    private const val MAX_PAGE_POINTS = 14_400f

    /** Short side of the page in points: A4's width, so a landscape page isn't scaled down by its long edge. */
    private const val A4_SHORT_SIDE_POINTS = 595.28f

    fun pageSizePoints(widthPx: Int, heightPx: Int): Pair<Float, Float> {
        require(widthPx > 0 && heightPx > 0) { "Empty page" }
        val ratio = max(widthPx, heightPx).toFloat() / min(widthPx, heightPx)
        var short = A4_SHORT_SIDE_POINTS
        var long = short * ratio
        if (long > MAX_PAGE_POINTS) {
            short *= MAX_PAGE_POINTS / long
            long = MAX_PAGE_POINTS
        }
        return if (widthPx <= heightPx) short to long else long to short
    }

    fun sampleSizeFor(widthPx: Int, heightPx: Int, maxPixels: Long = MAX_DECODE_PIXELS): Int {
        var sample = 1
        while ((widthPx / sample).toLong() * (heightPx / sample) > maxPixels) sample *= 2
        return sample
    }

    fun sampleSizeForLongSide(widthPx: Int, heightPx: Int, target: Int): Int {
        var sample = 1
        while (max(widthPx, heightPx) / (sample * 2) >= target) sample *= 2
        return sample
    }

    /**
     * The pixel budget to hand to the warp so that the page's short side lands on [shortSide] pixels.
     * The warp averages when it downscales, which looks better and costs less than warping full size and scaling after.
     */
    fun warpPixelBudget(quad: Quad, sourceWidth: Int, sourceHeight: Int, shortSide: Int): Int {
        fun length(a: Point, b: Point) = hypot((a.x - b.x) * sourceWidth, (a.y - b.y) * sourceHeight)
        val width = max(length(quad.topLeft, quad.topRight), length(quad.bottomLeft, quad.bottomRight)).coerceAtLeast(1f)
        val height = max(length(quad.topLeft, quad.bottomLeft), length(quad.topRight, quad.bottomRight)).coerceAtLeast(1f)
        val ratio = max(width, height) / min(width, height)
        return (shortSide.toLong() * shortSide * ratio).toLong().coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
    }

    /** The scale that brings a page within [shortSide]. Under 3% over isn't worth a resample. */
    fun scaleToShortSide(widthPx: Int, heightPx: Int, shortSide: Int): Float {
        val scale = shortSide.toFloat() / min(widthPx, heightPx)
        return if (scale >= 0.97f) 1f else scale
    }
}

private const val A4_SHORT_SIDE_INCHES = 8.27
