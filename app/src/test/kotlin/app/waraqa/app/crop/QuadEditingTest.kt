package app.waraqa.app.crop

import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QuadEditingTest {
    private val tol = 1e-3f

    @Test
    fun viewMappingRoundTripsInEveryRotation() {
        for (rotation in Rotation.entries) {
            val g = CropGeometry(1000f, 1600f, 3000, 4000, rotation, 20f)
            val p = Point(0.2f, 0.7f)
            val v = g.toView(p)
            val back = g.toImage(v.x, v.y)
            assertEquals("$rotation x", p.x, back.x, tol)
            assertEquals("$rotation y", p.y, back.y, tol)
        }
    }

    @Test
    fun rotationPlacesImageCornersWhereAClockwiseTurnWould() {
        val g = CropGeometry(1000f, 1000f, 400, 400, Rotation.CW90, 0f)
        // The source's top-left corner ends up at the top right of the view.
        val topLeft = g.toView(Point(0f, 0f))
        assertEquals(g.left + g.width, topLeft.x, tol)
        assertEquals(g.top, topLeft.y, tol)
    }

    @Test
    fun touchesOutsideTheImageClampToIt() {
        val g = CropGeometry(1000f, 1000f, 500, 1000, Rotation.NONE, 0f)
        val p = g.toImage(-500f, 5000f)
        assertEquals(0f, p.x, tol)
        assertEquals(1f, p.y, tol)
    }

    @Test
    fun usableQuadsAreConvexClockwiseAndNotTiny() {
        assertTrue(Quad.FULL.isUsable())
        val bowtie = Quad.FULL.copy(topRight = Point(1f, 1f), bottomRight = Point(1f, 0f))
        assertFalse(bowtie.isUsable())
        val dented = Quad.FULL.copy(topLeft = Point(0.9f, 0.9f))
        assertFalse(dented.isUsable())
        val sliver = Quad(Point(0.5f, 0.5f), Point(0.51f, 0.5f), Point(0.51f, 0.51f), Point(0.5f, 0.51f))
        assertFalse(sliver.isUsable())
    }

    @Test
    fun counterClockwiseAndFlatCornersAreRejectedLikeImagingDoes() {
        val counterClockwise = Quad(Point(0f, 0f), Point(0f, 1f), Point(1f, 1f), Point(1f, 0f))
        assertFalse(counterClockwise.isUsable())
        // Top-right lies almost on the line between its neighbours: convex in theory, but no real corner.
        val nearlyFlat = Quad(Point(0f, 0f), Point(0.5f, 0.0001f), Point(1f, 0f), Point(0.5f, 1f))
        assertFalse(nearlyFlat.isUsable())
        val outside = Quad.FULL.copy(topLeft = Point(-0.1f, 0f))
        assertFalse(outside.isUsable())
    }

    @Test
    fun usableMeansWarpAcceptsItEvenAtPreviewResolution() {
        // Mirrors warp.cpp's quadIsConvex at the smallest bitmap filter previews use.
        fun warpAccepts(q: Quad, w: Int, h: Int): Boolean {
            val p = q.corners().map { Pair(it.x * w.toDouble(), it.y * h.toDouble()) }
            return (0 until 4).all { i ->
                val (ax, ay) = p[i]
                val (bx, by) = p[(i + 1) % 4]
                val (cx, cy) = p[(i + 2) % 4]
                (bx - ax) * (cy - by) - (by - ay) * (cx - bx) > 1.0
            }
        }
        val random = java.util.Random(42)
        var usable = 0
        repeat(20_000) {
            val q = Quad(
                Point(random.nextFloat(), random.nextFloat()),
                Point(random.nextFloat(), random.nextFloat()),
                Point(random.nextFloat(), random.nextFloat()),
                Point(random.nextFloat(), random.nextFloat()),
            )
            if (q.isUsable()) {
                usable++
                assertTrue("$q", warpAccepts(q, 288, 384))
            }
        }
        assertTrue("sample too small: $usable", usable > 100)
    }

    @Test
    fun aBrokenStoredQuadCanStillBeRepaired() {
        val broken = Quad(Point(1f, 1f), Point(0f, 1f), Point(0f, 0f), Point(0.9f, 0.9f))
        assertFalse(broken.isUsable())
        val moved = broken.movingCorner(0, Point(0.5f, 0.5f))
        assertEquals(Point(0.5f, 0.5f), moved.topLeft)
    }

    @Test
    fun aCornerMoveThatBreaksTheShapeIsRefused() {
        val q = Quad.FULL
        assertSame(q, q.movingCorner(0, Point(0.95f, 0.95f)))
        assertEquals(Point(0.1f, 0.1f), q.movingCorner(0, Point(0.1f, 0.1f)).topLeft)
    }

    @Test
    fun anEdgeOnlyMovesAlongItsNormal() {
        val g = CropGeometry(1000f, 1000f, 1000, 1000, Rotation.NONE, 0f)
        val q = Quad(Point(0.2f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        // Dragging the top edge sideways and down: only the downward part counts.
        val moved = q.movingEdge(4, dx = 100f, dy = 50f, geometry = g)
        assertEquals(0.2f, moved.topLeft.x, tol)
        assertEquals(0.25f, moved.topLeft.y, tol)
        assertEquals(0.8f, moved.topRight.x, tol)
        assertEquals(0.25f, moved.topRight.y, tol)
        assertEquals(q.bottomLeft, moved.bottomLeft)
    }

    @Test
    fun edgeMovesClampToTheImage() {
        val g = CropGeometry(1000f, 1000f, 1000, 1000, Rotation.NONE, 0f)
        val q = Quad(Point(0.2f, 0.1f), Point(0.8f, 0.1f), Point(0.8f, 0.8f), Point(0.2f, 0.8f))
        val moved = q.movingEdge(4, dx = 0f, dy = -900f, geometry = g)
        assertEquals(0f, moved.topLeft.y, tol)
        assertEquals(0f, moved.topRight.y, tol)
    }

    @Test
    fun cornerSnapFindsARealCornerButNotAStraightEdgeOrFlatArea() {
        val w = 100
        val h = 100
        // A bright rectangle on a dark background with its top-left corner at (30, 30).
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if (x >= 30 && y >= 30) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        }
        val map = EdgeMap.fromPixels(pixels, w, h)
        val snapped = map.snapCorner(Point(0.33f, 0.28f), 0.08f)!!
        assertEquals(0.30f, snapped.x, 0.03f)
        assertEquals(0.30f, snapped.y, 0.03f)
        assertEquals(null, map.snapCorner(Point(0.6f, 0.3f), 0.05f))
        assertEquals(null, map.snapCorner(Point(0.8f, 0.8f), 0.05f))
    }
}
