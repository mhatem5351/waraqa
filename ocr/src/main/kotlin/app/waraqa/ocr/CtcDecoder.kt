package app.waraqa.ocr

/**
 * Class table of the recogniser. Class 0 is the CTC blank, and class i is dictionary line i - 1.
 * Lines must not be deduplicated or trimmed: the dictionary repeats some characters, and each index is a class of its
 * own. The last line is the space token.
 */
internal class Vocabulary private constructor(private val entries: Array<String>) {
    val size: Int get() = entries.size

    operator fun get(cls: Int): String = entries[cls]

    companion object {
        const val BLANK = 0

        fun parse(text: String): Vocabulary {
            val lines = text.split('\n').filter { it.isNotEmpty() }
            return Vocabulary(Array(lines.size + 1) { if (it == 0) "" else lines[it - 1] })
        }
    }
}

/**
 * Greedy CTC over [frames] frames starting at [offset] in [probs], appending tokens in visual order.
 * Tokens carry their frame extent in recogniser-input pixels.
 */
internal fun decodeCtc(
    probs: FloatArray,
    offset: Int,
    frames: Int,
    vocabulary: Vocabulary,
    framePixels: Float,
    pixelMap: (Float) -> Float,
    out: MutableList<Token>,
) {
    val classes = vocabulary.size
    var previous = Vocabulary.BLANK
    var start = 0
    var best = 0f
    fun flush(end: Int) {
        if (previous != Vocabulary.BLANK) {
            out += Token(vocabulary[previous], pixelMap(start * framePixels), pixelMap((end + 1) * framePixels), best)
        }
    }
    for (t in 0 until frames) {
        val base = offset + t * classes
        var cls = 0
        var value = probs[base]
        for (c in 1 until classes) {
            val v = probs[base + c]
            if (v > value) {
                value = v
                cls = c
            }
        }
        if (t == 0 || cls != previous) {
            if (t > 0) flush(t - 1)
            previous = cls
            start = t
            best = value
        } else if (value > best) {
            best = value
        }
    }
    if (frames > 0) flush(frames - 1)
}
