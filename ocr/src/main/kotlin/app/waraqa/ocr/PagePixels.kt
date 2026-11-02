package app.waraqa.ocr

/** Read access to a decoded page. Pixels are packed 0xAARRGGBB. Kept free of Android types so the pipeline can run on a JVM. */
internal interface PagePixels {
    val width: Int
    val height: Int

    /** Copies a rectangle into [out], tightly packed. */
    fun read(x: Int, y: Int, w: Int, h: Int, out: IntArray)

    /** Resamples the whole page bilinearly to [w] x [h] into [out], tightly packed. */
    fun readScaled(w: Int, h: Int, out: IntArray)
}
