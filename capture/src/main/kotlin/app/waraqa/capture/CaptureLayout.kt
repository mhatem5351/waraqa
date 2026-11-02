package app.waraqa.capture

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Sensor proportions. A 3:4 upright frame keeps the full field of view and all 12 MP. */
internal const val FRAME_ASPECT_LONG = 4
internal const val FRAME_ASPECT_SHORT = 3

internal data class FrameRect(val left: Int, val top: Int, val width: Int, val height: Int)

/**
 * Where the viewfinder goes, in pixels. It always shows the entire camera frame, because anything
 * cropped from the view would also be cropped from the scan. In portrait it spans the full width,
 * directly below the top controls, leaving the remaining height as a thumb zone for the shutter.
 */
internal fun viewfinderFrame(
    screenWidth: Int,
    screenHeight: Int,
    topControls: Int,
    bottomControls: Int,
): FrameRect {
    val portrait = screenHeight >= screenWidth
    val longSide = if (portrait) FRAME_ASPECT_LONG else FRAME_ASPECT_SHORT
    val shortSide = if (portrait) FRAME_ASPECT_SHORT else FRAME_ASPECT_LONG
    val maxHeight = max(screenHeight - bottomControls, 1)

    var width = screenWidth
    var height = (width.toFloat() * longSide / shortSide).roundToInt()
    if (height > maxHeight) {
        height = maxHeight
        width = (height.toFloat() * shortSide / longSide).roundToInt()
    }
    // Below the top controls if there is room, otherwise sliding up beneath them.
    val top = min(topControls, max(maxHeight - height, 0))
    return FrameRect((screenWidth - width) / 2, top, width, height)
}
