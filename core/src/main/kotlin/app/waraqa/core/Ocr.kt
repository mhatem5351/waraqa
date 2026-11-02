package app.waraqa.core

/** One recognised word. The text is Unicode in logical order, using base letters rather than presentation forms. */
data class OcrWord(
    val text: String,
    val box: Box,
    val rightToLeft: Boolean,
    val confidence: Float,
)

data class OcrLine(val words: List<OcrWord>)

data class OcrPage(val lines: List<OcrLine>) {
    /** Plain text in reading order, used for library search and copy. */
    fun plainText(): String = lines.joinToString("\n") { line ->
        line.words.joinToString(" ") { it.text }
    }
}

interface OcrEngine {
    /** Recognises text in a processed page image. Box coordinates are normalised to that image. */
    suspend fun recognize(imagePath: String): OcrPage

    /** Frees native resources. The engine is unusable afterwards. */
    fun close()
}
