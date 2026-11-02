package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.waraqa.core.PageFilter
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Times every operation on a 12 MP input and saves before/after samples into app-private storage for inspection. */
@RunWith(AndroidJUnit4::class)
class PerformanceTest {
    private val outDir = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "imaging").apply { mkdirs() }
    private val report = StringBuilder()

    private inline fun <T> measure(name: String, runs: Int = 7, block: () -> T): Double {
        val times = DoubleArray(runs)
        for (i in 0 until runs) {
            val start = System.nanoTime()
            val result = block()
            times[i] = (System.nanoTime() - start) / 1e6
            (result as? Bitmap)?.recycle()
        }
        times.sort()
        val line = "%-28s median %8.2f ms   min %8.2f ms   max %8.2f ms".format(name, times[runs / 2], times[0], times[runs - 1])
        Log.i(TAG, line)
        report.appendLine(line)
        return times[runs / 2]
    }

    private fun save(bitmap: Bitmap, name: String, scale: Int = 1) {
        val out = if (scale > 1) Bitmap.createScaledBitmap(bitmap, bitmap.width / scale, bitmap.height / scale, true) else bitmap
        File(outDir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (out !== bitmap) out.recycle()
    }

    private fun crop(bitmap: Bitmap, x: Int, y: Int, w: Int, h: Int): Bitmap = Bitmap.createBitmap(bitmap, x, y, w, h)

    @Test
    fun timingsOn12MegapixelInput() {
        val w = 3000
        val h = 4000
        val page = TestScenes.textPage(w, h, Color.rgb(238, 234, 224))
        TestScenes.drawStamp(page, w * 0.72f, h * 0.82f, 260f, Color.rgb(200, 30, 40))
        TestScenes.drawPhoto(page, (w * 0.14f).toInt(), (h * 0.70f).toInt(), (w * 0.4f).toInt(), (h * 0.18f).toInt())
        TestScenes.applyShadow(page, 1f, 0.42f)
        TestScenes.addNoise(page, 2.5f)

        // A captured scene: the same page, tilted on a desk, in a full 12 MP frame.
        val scene = TestScenes.texturedBackground(w, h)
        val quad = TestScenes.projectedPage(0.7071f, 0.22f, -0.15f, 0.04f, w, h, 3400f, 1.25f)
        TestScenes.composite(scene, page, quad)

        report.appendLine("device: ${android.os.Build.MODEL}, input ${w}x$h (${w * h / 1_000_000} MP)")
        val warped = Imaging.warp(scene, quad)
        report.appendLine("warp output: ${warped.width}x${warped.height}")

        val warpMs = measure("warp (tilted page)") { Imaging.warp(scene, quad) }
        measure("warp (tilted, CW90)") { Imaging.warp(scene, quad, Rotation.CW90) }
        measure("warp (full frame)") { Imaging.warp(scene, Quad.FULL) }
        measure("warp (0.5 MP preview)") { Imaging.warp(scene, quad, Rotation.NONE, 500_000) }

        val colourMs = measure("filter COLOR") { Imaging.applyFilter(page, PageFilter.COLOR) }
        val greyMs = measure("filter GREY") { Imaging.applyFilter(page, PageFilter.GREY) }
        val bwMs = measure("filter BW") { Imaging.applyFilter(page, PageFilter.BW) }
        measure("binarize") { Imaging.binarize(page) }
        measure("filter ORIGINAL") { Imaging.applyFilter(page, PageFilter.ORIGINAL) }
        val autoMs = measure("resolveAutoFilter") { Imaging.resolveAutoFilter(page) }
        measure("detectQuadClassic") { Imaging.detectQuadClassic(scene) }

        val mask = TestScenes.maskOf(TestScenes.rotatedRect(0.5f, 0.5f, 0.3f, 0.42f, 12f), 256, soft = true)
        val maskMs = measure("quadFromMask 256x256", runs = 201) { Imaging.quadFromMask(mask, 256, 256) }

        File(outDir, "timings.txt").writeText(report.toString())
        Log.i(TAG, report.toString())

        assertTrue("warp took $warpMs ms", warpMs < 150.0)
        assertTrue("warp and COLOR took ${warpMs + colourMs} ms", warpMs + colourMs < 250.0)
        assertTrue("warp and GREY took ${warpMs + greyMs} ms", warpMs + greyMs < 250.0)
        assertTrue("warp and BW took ${warpMs + bwMs} ms", warpMs + bwMs < 250.0)
        assertTrue("auto took $autoMs ms", autoMs < 60.0)
        assertTrue("quadFromMask took $maskMs ms", maskMs < 3.0)
    }

    @Test
    fun saveBeforeAndAfterSamples() {
        val w = 1800
        val h = 2500
        val page = TestScenes.textPage(w, h, Color.rgb(238, 233, 220))
        TestScenes.drawStamp(page, w * 0.74f, h * 0.84f, 170f, Color.rgb(200, 30, 40))
        TestScenes.drawPhoto(page, (w * 0.14f).toInt(), (h * 0.68f).toInt(), (w * 0.42f).toInt(), (h * 0.2f).toInt())
        TestScenes.applyShadow(page, 1f, 0.42f)
        TestScenes.addNoise(page, 2.5f)

        save(page, "page_before", 2)
        val colour = Imaging.applyFilter(page, PageFilter.COLOR)
        val grey = Imaging.applyFilter(page, PageFilter.GREY)
        val bw = Imaging.applyFilter(page, PageFilter.BW)
        save(colour, "page_color", 2)
        save(grey, "page_grey", 2)
        save(bw, "page_bw", 2)

        // Full-resolution crops of the Arabic, to judge dots and diacritics.
        val cx = (w * 0.3f).toInt()
        val cy = (h * 0.13f).toInt()
        save(crop(page, cx, cy, 1000, 420), "text_before")
        save(crop(colour, cx, cy, 1000, 420), "text_color")
        save(crop(bw, cx, cy, 1000, 420), "text_bw")

        val quad = TestScenes.projectedPage(0.7071f, 0.25f, -0.2f, 0.06f, 3000, 4000, 3400f, 1.3f)
        val scene = TestScenes.texturedBackground(3000, 4000)
        TestScenes.composite(scene, page, quad)
        // Draws the outline in a copy, so the capture itself stays clean for the warp.
        val marked = scene.copy(Bitmap.Config.ARGB_8888, true)
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GREEN
            style = Paint.Style.STROKE
            strokeWidth = 8f
        }
        val detected = Imaging.detectQuadClassic(scene)
        if (detected != null) {
            val c = detected.corners()
            val canvas = Canvas(marked)
            for (i in 0 until 4) {
                val a = c[i]
                val b = c[(i + 1) % 4]
                canvas.drawLine(a.x * 3000, a.y * 4000, b.x * 3000, b.y * 4000, outline)
            }
        }
        save(marked, "scene_detected", 4)
        val warped = Imaging.warp(scene, quad)
        save(warped, "warp_after", 3)
        save(Imaging.applyFilter(warped, PageFilter.COLOR), "warp_after_color", 3)
        assertTrue(File(outDir, "page_color.png").length() > 0)
    }

    private companion object {
        const val TAG = "WaraqaImaging"
    }
}
