package app.waraqa.detect

/**
 * Relates normalised coordinates of what the user sees (the upright crop) to pixels in a camera
 * buffer. All use cases bound to one viewport share the same normalised space, so a quad found in
 * the analysis frame means the same thing in the preview and in the still. This class is the only
 * place that knows about crop and rotation.
 *
 * @param rotationDegrees clockwise rotation that makes the buffer upright, as in CameraX ImageInfo.
 */
data class FrameGeometry(
    val bufferWidth: Int,
    val bufferHeight: Int,
    val cropLeft: Int,
    val cropTop: Int,
    val cropRight: Int,
    val cropBottom: Int,
    val rotationDegrees: Int,
) {
    val cropWidth: Int get() = cropRight - cropLeft
    val cropHeight: Int get() = cropBottom - cropTop
    private val swapsAxes = rotationDegrees == 90 || rotationDegrees == 270
    val uprightWidth: Int get() = if (swapsAxes) cropHeight else cropWidth
    val uprightHeight: Int get() = if (swapsAxes) cropWidth else cropHeight

    // Buffer position in continuous pixels: x = originX + uX * u + vX * v, and likewise for y.
    val originX: Float
    val originY: Float
    val uX: Float
    val uY: Float
    val vX: Float
    val vY: Float

    init {
        require(rotationDegrees == 0 || rotationDegrees == 90 || rotationDegrees == 180 || rotationDegrees == 270) {
            "Unsupported rotation $rotationDegrees"
        }
        require(cropLeft in 0 until cropRight && cropRight <= bufferWidth) { "Bad crop width" }
        require(cropTop in 0 until cropBottom && cropBottom <= bufferHeight) { "Bad crop height" }
        val w = cropWidth.toFloat()
        val h = cropHeight.toFloat()
        val l = cropLeft.toFloat()
        val t = cropTop.toFloat()
        when (rotationDegrees) {
            0 -> { originX = l; originY = t; uX = w; uY = 0f; vX = 0f; vY = h }
            90 -> { originX = l; originY = t + h; uX = 0f; uY = -h; vX = w; vY = 0f }
            180 -> { originX = l + w; originY = t + h; uX = -w; uY = 0f; vX = 0f; vY = -h }
            else -> { originX = l + w; originY = t; uX = 0f; uY = h; vX = -w; vY = 0f }
        }
    }

    fun bufferX(u: Float, v: Float): Float = originX + uX * u + vX * v
    fun bufferY(u: Float, v: Float): Float = originY + uY * u + vY * v

    companion object {
        fun fullBuffer(width: Int, height: Int, rotationDegrees: Int) =
            FrameGeometry(width, height, 0, 0, width, height, rotationDegrees)
    }
}
