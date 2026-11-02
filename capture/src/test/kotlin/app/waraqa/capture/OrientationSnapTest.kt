package app.waraqa.capture

import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationSnapTest {
    @Test
    fun clearReadingsSnapToTheNearestQuarterTurn() {
        assertEquals(0, snapOrientation(90, 10))
        assertEquals(0, snapOrientation(90, 350))
        assertEquals(90, snapOrientation(0, 85))
        assertEquals(180, snapOrientation(0, 200))
        assertEquals(270, snapOrientation(0, 250))
    }

    @Test
    fun readingsNearTheMiddleKeepTheCurrentValue() {
        assertEquals(0, snapOrientation(0, 45))
        assertEquals(90, snapOrientation(90, 45))
        assertEquals(90, snapOrientation(90, 135))
        assertEquals(180, snapOrientation(180, 225))
    }

    @Test
    fun anUnknownReadingKeepsTheCurrentValue() {
        assertEquals(270, snapOrientation(270, -1))
    }

    @Test
    fun gravityGivesTheSameAnglesAsTheSystemListener() {
        // Accelerometers read +g on whichever axis points up.
        assertEquals(0, orientationFromGravity(0f, 9.8f, 0f)) // Upright portrait.
        assertEquals(90, orientationFromGravity(-9.8f, 0f, 0f)) // Top of the phone turned to the right.
        assertEquals(180, orientationFromGravity(0f, -9.8f, 0f))
        assertEquals(270, orientationFromGravity(9.8f, 0f, 0f))
    }

    @Test
    fun aPhoneHeldFlatOverThePageTrustsTheScreen() {
        assertEquals(0, orientationFromGravity(0f, 0f, 9.8f))
        // Tilted sideways by 30 degrees, as seen in real use: this must not rotate the saved page.
        assertEquals(0, orientationFromGravity(4.9f, 0f, 8.5f))
        assertEquals(0, orientationFromGravity(-4.9f, 0f, 8.5f))
    }

    @Test
    fun aPhoneHeldUpInLandscapeRotates() {
        // Tilted back 30 degrees from vertical, as when shooting a whiteboard.
        assertEquals(90, orientationFromGravity(-8.5f, 0f, 4.9f))
    }

    @Test
    fun noReadingMeansNoRotation() {
        assertEquals(0, orientationFromGravity(0f, 0f, 0f))
    }

    @Test
    fun portraitNeedsNoExtraRotation() {
        assertEquals(0, uprightExtraRotation(0, 0))
    }

    @Test
    fun phoneTurnedClockwiseWithLockedPortraitDisplayTurnsTheShotClockwise() {
        assertEquals(90, uprightExtraRotation(90, 0))
        assertEquals(270, uprightExtraRotation(270, 0))
    }

    @Test
    fun aDisplayThatFollowsThePhoneNeedsNoExtraRotation() {
        // Turned clockwise by 90, an auto-rotating display reports ROTATION_270, and vice versa.
        assertEquals(0, uprightExtraRotation(90, 270))
        assertEquals(0, uprightExtraRotation(270, 90))
        assertEquals(0, uprightExtraRotation(180, 180))
    }
}
