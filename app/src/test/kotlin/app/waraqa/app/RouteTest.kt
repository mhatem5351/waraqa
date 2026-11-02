package app.waraqa.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteTest {
    @Test
    fun everyRouteSurvivesEncoding() {
        val routes = listOf(
            Route.Library,
            Route.Capture(),
            Route.Capture("doc"),
            Route.Capture("doc", "page"),
            Route.Review("doc"),
            Route.Review("doc", "page"),
            Route.Crop("doc", "page"),
        )
        for (route in routes) assertEquals(route, decodeRoute(route.encode()))
    }

    @Test
    fun malformedInputIsDropped() {
        assertNull(decodeRoute(""))
        assertNull(decodeRoute("Z"))
        assertNull(decodeRoute("R"))
        assertNull(decodeRoute("X\u001Fdoc"))
    }
}
