package app.waraqa.capture

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Snaps a raw orientation reading to 0, 90, 180 or 270 with hysteresis. Scanning often happens with
 * the phone nearly flat, where readings wander: a change must be clearly past the halfway point.
 */
internal fun snapOrientation(current: Int, rawDegrees: Int, toleranceDegrees: Int = 30): Int {
    if (rawDegrees < 0) return current
    val raw = rawDegrees % 360
    for (candidate in intArrayOf(0, 90, 180, 270)) {
        val delta = abs(raw - candidate)
        if (minOf(delta, 360 - delta) <= toleranceDegrees) return candidate
    }
    return current
}

/** How far gravity may lean into the screen before the phone counts as lying flat over the page. */
private const val FLAT_Z_FRACTION = 0.6f

/**
 * The phone's physical orientation in degrees from an accelerometer reading, using the same convention
 * as OrientationEventListener: 90 when turned clockwise from portrait.
 *
 * Near flat this returns 0, meaning "as on screen". Pages are usually scanned lying on a desk, where
 * gravity says nothing about which way up the page is and a slight tilt would otherwise turn the saved
 * image sideways even though it looked upright in the viewfinder. Real device testing showed exactly that.
 */
internal fun orientationFromGravity(x: Float, y: Float, z: Float): Int {
    val magnitude = sqrt(x * x + y * y + z * z)
    if (magnitude < 1f || abs(z) > magnitude * FLAT_Z_FRACTION) return 0
    val angle = Math.toDegrees(atan2(y.toDouble(), -x.toDouble())).roundToInt()
    return ((90 - angle) % 360 + 360) % 360
}

/**
 * Extra clockwise rotation needed to make a shot upright, given the phone's physical orientation and
 * the display's rotation. Zero when the display already matches how the phone is held.
 */
internal fun uprightExtraRotation(deviceOrientation: Int, displayRotationDegrees: Int): Int =
    (deviceOrientation + displayRotationDegrees) % 360
