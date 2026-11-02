package app.waraqa.ocr

import kotlin.math.hypot

/** A text line outline in page pixels. Corners run top-left, top-right, bottom-right, bottom-left in reading orientation. */
internal class LineQuad(val xs: DoubleArray, val ys: DoubleArray) {
    val width: Double get() = maxOf(dist(0, 1), dist(3, 2))
    val height: Double get() = maxOf(dist(0, 3), dist(1, 2))
    val centerX: Double get() = xs.sum() / 4
    val centerY: Double get() = ys.sum() / 4
    val minX: Double get() = xs.min()
    val maxX: Double get() = xs.max()
    val minY: Double get() = ys.min()
    val maxY: Double get() = ys.max()

    private fun dist(a: Int, b: Int) = hypot(xs[a] - xs[b], ys[a] - ys[b])

    /** Same outline with text reading upwards the page, for vertical lines turned 90 degrees counter-clockwise. */
    fun readingUpwards() = LineQuad(
        doubleArrayOf(xs[3], xs[0], xs[1], xs[2]),
        doubleArrayOf(ys[3], ys[0], ys[1], ys[2]),
    )

    /** Same outline with text reading downwards the page, for vertical lines turned 90 degrees clockwise. */
    fun readingDownwards() = LineQuad(
        doubleArrayOf(xs[1], xs[2], xs[3], xs[0]),
        doubleArrayOf(ys[1], ys[2], ys[3], ys[0]),
    )
}

/**
 * One recognised character in VISUAL order (left to right in the image).
 * [x0] and [x1] are in recogniser-input pixels of the line, so they survive splicing of re-read slices.
 */
internal class Token(val ch: String, val x0: Float, val x1: Float, val prob: Float, var word: Int = -1) {
    val isSpace: Boolean get() = ch == " "
}

/** A line image in the shared arena: 48 rows of [pw] BGR pixels, with real content in the first [sw] columns. */
internal class LineImage(val offset: Int, val sw: Int, val pw: Int)

/** Grow-only store of line images, so that a page does not allocate one array per line. */
internal class LineArena {
    var bytes = ByteArray(1 shl 20)
        private set
    private var used = 0

    fun reset() {
        used = 0
    }

    fun allocate(sw: Int, pw: Int): LineImage {
        val size = REC_HEIGHT * pw * 3
        if (used + size > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, used + size))
        val image = LineImage(used, sw, pw)
        used += size
        return image
    }
}

internal const val REC_HEIGHT = 48

/** The recogniser downsamples width by 8: an input of width W gives W / 8 frames. */
internal const val REC_STRIDE = 8
