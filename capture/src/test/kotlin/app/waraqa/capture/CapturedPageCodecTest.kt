package app.waraqa.capture

import app.waraqa.core.CapturedPage
import app.waraqa.core.Point
import app.waraqa.core.Quad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CapturedPageCodecTest {
    private val quad = Quad(Point(0.1f, 0.2f), Point(0.9f, 0.21f), Point(0.88f, 0.8f), Point(0.12f, 0.79f))

    @Test
    fun roundTripsAPageWithAQuad() {
        val page = CapturedPage("/data/x/page_1.jpg", 3000, 4000, quad)
        assertEquals(page, CapturedPageCodec.decode(CapturedPageCodec.encode(page)))
    }

    @Test
    fun roundTripsAPageWithoutAQuad() {
        val page = CapturedPage("/data/x/page_1.jpg", 3000, 4000, null)
        assertEquals(page, CapturedPageCodec.decode(CapturedPageCodec.encode(page)))
    }

    @Test
    fun pathsMayContainTheSeparator() {
        val page = CapturedPage("/data/odd|dir,name/page.jpg", 10, 20, quad)
        assertEquals(page, CapturedPageCodec.decode(CapturedPageCodec.encode(page)))
    }

    @Test
    fun corruptTextIsRejectedRatherThanThrowing() {
        assertNull(CapturedPageCodec.decode("nonsense"))
        assertNull(CapturedPageCodec.decode("a|b|-|path"))
        assertNull(CapturedPageCodec.decode("10|20|0.1,0.2|path"))
    }
}
