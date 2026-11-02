package app.waraqa.app.review

import org.junit.Assert.assertEquals
import org.junit.Test

class ReorderLogicTest {
    @Test
    fun moveKeepsOtherItemsInOrder() {
        assertEquals(listOf("b", "c", "a", "d"), mutableListOf("a", "b", "c", "d").apply { moveItem(0, 2) })
        assertEquals(listOf("d", "a", "b", "c"), mutableListOf("a", "b", "c", "d").apply { moveItem(3, 0) })
    }

    @Test
    fun invalidMovesAreIgnored() {
        assertEquals(listOf("a", "b"), mutableListOf("a", "b").apply { moveItem(5, 0) })
        assertEquals(listOf("a", "b"), mutableListOf("a", "b").apply { moveItem(0, -1) })
    }

    private val centers = listOf(0 to 50f, 2 to 250f, 3 to 350f)

    @Test
    fun staysUntilItsCentrePassesANeighboursCentre() {
        assertEquals(1, reorderTarget(1, 150f, centers))
        assertEquals(1, reorderTarget(1, 249f, centers))
        assertEquals(1, reorderTarget(1, 51f, centers))
    }

    @Test
    fun takesTheNeighbourSlotOncePassed() {
        assertEquals(2, reorderTarget(1, 251f, centers))
        assertEquals(0, reorderTarget(1, 49f, centers))
    }

    @Test
    fun aFastDragJumpsAllTheWay() {
        assertEquals(3, reorderTarget(1, 400f, centers))
    }
}
