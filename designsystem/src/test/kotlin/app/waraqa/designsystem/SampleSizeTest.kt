package app.waraqa.designsystem

import org.junit.Assert.assertEquals
import org.junit.Test

class SampleSizeTest {
    @Test
    fun keepsLongSideAtLeastTarget() {
        assertEquals(1, sampleSizeFor(400, 480))
        assertEquals(1, sampleSizeFor(800, 480))
        assertEquals(2, sampleSizeFor(960, 480))
        assertEquals(8, sampleSizeFor(4000, 480))
    }
}
