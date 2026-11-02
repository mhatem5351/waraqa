package app.waraqa.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionLogicTest {
    @Test
    fun dismissingTheFirstPromptCanBeAskedAgain() {
        assertFalse(isPermanentlyDenied(rationaleBefore = false, rationaleAfter = false, answeredInMillis = 1_500))
    }

    @Test
    fun aFirstRefusalCanBeAskedAgain() {
        assertFalse(isPermanentlyDenied(rationaleBefore = false, rationaleAfter = true, answeredInMillis = 1_500))
    }

    @Test
    fun aSecondRefusalIsPermanent() {
        assertTrue(isPermanentlyDenied(rationaleBefore = true, rationaleAfter = false, answeredInMillis = 1_500))
    }

    @Test
    fun anInstantRefusalMeansThePromptIsBlocked() {
        assertTrue(isPermanentlyDenied(rationaleBefore = false, rationaleAfter = false, answeredInMillis = 40))
    }

    @Test
    fun dismissingARepeatedPromptStaysAskable() {
        assertFalse(isPermanentlyDenied(rationaleBefore = true, rationaleAfter = true, answeredInMillis = 900))
    }
}
