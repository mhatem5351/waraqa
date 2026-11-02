package app.waraqa.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.waraqa.core.Point
import app.waraqa.core.Quad
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Builds a sensor-oriented JPEG from a known upright scene, runs it through the real save path, and
 * checks the file is upright and the quad still sits on the page: the end of the mapping chain.
 */
@RunWith(AndroidJUnit4::class)
class StillProcessorTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "still-test").apply { mkdirs() }

    private val page = Quad(Point(0.2f, 0.15f), Point(0.8f, 0.18f), Point(0.85f, 0.85f), Point(0.15f, 0.82f))

    /** Dark background, white page, and a red marker in the upright top-left corner of the frame. */
    private fun uprightScene(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(30, 30, 40))
        val paint = Paint().apply { color = Color.WHITE; isAntiAlias = true }
        val path = Path().apply {
            moveTo(page.topLeft.x * width, page.topLeft.y * height)
            lineTo(page.topRight.x * width, page.topRight.y * height)
            lineTo(page.bottomRight.x * width, page.bottomRight.y * height)
            lineTo(page.bottomLeft.x * width, page.bottomLeft.y * height)
            close()
        }
        canvas.drawPath(path, paint)
        paint.color = Color.RED
        canvas.drawRect(0f, 0f, width * 0.08f, height * 0.08f, paint)
        return bitmap
    }

    /** The scene as the sensor would deliver it: rotated so that [rotationDegrees] clockwise restores it. */
    private fun sensorJpeg(upright: Bitmap, rotationDegrees: Int): ByteArray {
        val toSensor = Matrix().apply { postRotate(-rotationDegrees.toFloat()) }
        val sensor = Bitmap.createBitmap(upright, 0, 0, upright.width, upright.height, toSensor, false)
        return ByteArrayOutputStream().also { sensor.compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray()
    }

    private fun Bitmap.isBright(u: Float, v: Float): Boolean {
        val c = getPixel((u * width).toInt().coerceIn(0, width - 1), (v * height).toInt().coerceIn(0, height - 1))
        return Color.red(c) > 200 && Color.green(c) > 200
    }

    private fun Bitmap.isRedAt(u: Float, v: Float): Boolean {
        val c = getPixel((u * width).toInt(), (v * height).toInt())
        return Color.red(c) > 180 && Color.green(c) < 70
    }

    private fun assertUprightWithPageOnQuad(saved: Bitmap, quad: Quad) {
        assertTrue("Red marker must be top-left", saved.isRedAt(0.02f, 0.02f))
        assertFalse("Marker must not be anywhere else", saved.isRedAt(0.98f, 0.02f))
        assertFalse(saved.isRedAt(0.98f, 0.98f))
        assertFalse(saved.isRedAt(0.02f, 0.98f))
        // Just inside each corner is page; just outside is background.
        val centerX = quad.corners().map { it.x }.average().toFloat()
        val centerY = quad.corners().map { it.y }.average().toFloat()
        for (corner in quad.corners()) {
            val inside = saved.isBright(corner.x + (centerX - corner.x) * 0.06f, corner.y + (centerY - corner.y) * 0.06f)
            val outside = saved.isBright(corner.x - (centerX - corner.x) * 0.06f, corner.y - (centerY - corner.y) * 0.06f)
            assertTrue("Inside corner $corner should be page", inside)
            assertFalse("Outside corner $corner should be background", outside)
        }
    }

    @Test
    fun everySensorRotationBecomesUprightAndKeepsTheQuadOnThePage() {
        val upright = uprightScene(900, 1200)
        for (rotation in listOf(0, 90, 180, 270)) {
            val jpeg = sensorJpeg(upright, rotation)
            val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            val target = File(dir, "rot$rotation.jpg")
            val still = RawStill(jpeg, decoded.width, decoded.height, Rect(0, 0, decoded.width, decoded.height), rotation)
            val saved = StillProcessor.save(still, target)
            assertEquals(900, saved.widthPx)
            assertEquals(1200, saved.heightPx)
            assertUprightWithPageOnQuad(BitmapFactory.decodeFile(target.path), page)
        }
    }

    @Test
    fun cropRectIsAppliedInBufferCoordinatesBeforeRotation() {
        // The upright 3:4 scene sits inside a wider buffer, as when a viewport crops a 16:9 stream.
        val upright = uprightScene(900, 1200)
        val sensorView = Bitmap.createBitmap(upright, 0, 0, 900, 1200, Matrix().apply { postRotate(-90f) }, false)
        val padded = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
        Canvas(padded).apply {
            drawColor(Color.MAGENTA)
            drawBitmap(sensorView, 200f, 0f, null)
        }
        val jpeg = ByteArrayOutputStream().also { padded.compress(Bitmap.CompressFormat.JPEG, 98, it) }.toByteArray()
        val target = File(dir, "crop.jpg")
        val saved = StillProcessor.save(RawStill(jpeg, 1600, 900, Rect(200, 0, 1400, 900), 90), target)
        assertEquals(900, saved.widthPx)
        assertEquals(1200, saved.heightPx)
        assertUprightWithPageOnQuad(BitmapFactory.decodeFile(target.path), page)
    }

    @Test
    fun cropIsScaledWhenTheJpegSizeDiffersFromTheReportedBuffer() {
        val upright = uprightScene(600, 800)
        val jpeg = sensorJpeg(upright, 90)
        val target = File(dir, "scaled.jpg")
        // Reported at twice the JPEG's real size, which some HALs do.
        val saved = StillProcessor.save(RawStill(jpeg, 1600, 1200, Rect(0, 0, 1600, 1200), 90), target)
        assertEquals(600, saved.widthPx)
        assertEquals(800, saved.heightPx)
    }

    @Test
    fun alreadyUprightFullFrameKeepsTheOriginalBytes() {
        val jpeg = sensorJpeg(uprightScene(300, 400), 0)
        val target = File(dir, "direct.jpg")
        StillProcessor.save(RawStill(jpeg, 300, 400, Rect(0, 0, 300, 400), 0), target)
        assertTrue(jpeg.contentEquals(target.readBytes()))
    }

    /** Found on the real phone: a shot held sideways kept the camera's EXIF tag and read as rotated. */
    @Test
    fun rotationsThatCancelOutDoNotKeepTheCamerasOrientationTag() {
        val upright = uprightScene(900, 1200)
        val sensor = Bitmap.createBitmap(upright, 0, 0, 900, 1200, Matrix().apply { postRotate(-90f) }, false)
        val source = File(dir, "tagged-source.jpg")
        source.outputStream().use { sensor.compress(Bitmap.CompressFormat.JPEG, 98, it) }
        ExifInterface(source.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val target = File(dir, "cancelled.jpg")
        val still = RawStill(source.readBytes(), 1200, 900, Rect(0, 0, 1200, 900), 90, extraRotationDegrees = 270)
        assertFalse(still.isAlreadyFinal)

        val saved = StillProcessor.save(still, target)

        assertEquals(1200, saved.widthPx)
        assertEquals(900, saved.heightPx)
        val orientation = ExifInterface(target.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        assertTrue("Orientation tag must be gone, was $orientation", orientation == ExifInterface.ORIENTATION_UNDEFINED || orientation == ExifInterface.ORIENTATION_NORMAL)
    }

    @Test
    fun corruptJpegFailsWithoutLeavingAFileBehind() {
        val target = File(dir, "corrupt.jpg")
        target.delete()
        var failed = false
        try {
            StillProcessor.save(RawStill(ByteArray(64) { 1 }, 100, 100, Rect(0, 0, 100, 100), 90), target)
        } catch (_: Exception) {
            failed = true
        }
        assertTrue(failed)
        assertFalse(target.exists())
        assertFalse(File(dir, "corrupt.jpg.tmp").exists())
    }

    @Test
    fun thumbnailIsSmallAndUpright() {
        val upright = uprightScene(3000, 4000)
        val jpeg = sensorJpeg(upright, 90)
        val thumb = StillProcessor.thumbnail(RawStill(jpeg, 4000, 3000, Rect(0, 0, 4000, 3000), 90), null, 320)
        assertNotNull(thumb)
        assertEquals(320, thumb.height)
        assertEquals(240, thumb.width)
        assertTrue(thumb.isRedAt(0.02f, 0.02f))
    }
}
