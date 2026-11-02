package app.waraqa.ocr

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO
import kotlin.math.sqrt
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the real pipeline on this machine against the bundled test pages, using desktop ONNX Runtime.
 * Set -Dwaraqa.pages to a directory with gt.tsv and baseline.tsv to score a different set.
 */
class JvmParityTest {
    private val root = File(System.getProperty("waraqa.pages") ?: "src/androidTest/assets/pages")

    private fun models(): OcrModels {
        fun direct(path: String): ByteBuffer {
            val bytes = File(path).readBytes()
            return ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
        }
        return OcrModels(
            direct("src/main/assets/ocr/det.ort"),
            direct("src/main/assets/ocr/rec_arabic.ort"),
            File("src/main/assets/ocr/rec_arabic_dict.txt").readText(),
        )
    }

    @Test
    fun matchesPythonBaseline() {
        val pages = OcrScoring.parseGt(File(root, "gt.tsv").readText())
        val baseline = OcrScoring.parseBaseline(File(root, "baseline.tsv").readText())
        val boxes = WordBoxStats()
        var recMs = 0.0
        var batches = 0
        val total = Score()
        val totalPython = Score()
        val perCondition = HashMap<String, Pair<Score, Score>>()
        OcrPipeline(models(), OcrConfig()).use { pipeline ->
            for (page in pages) {
                for ((condition, extension) in CONDITIONS) {
                    val image = ImageIO.read(File(root, "$condition/${page.name}.$extension"))
                    val result = pipeline.recognize(AwtPage(image))
                    val score = OcrScoring.score(page, condition, result)
                    OcrScoring.scoreWordBoxes(page, condition, result, image.width, image.height, boxes)
                    val python = baseline.getValue("${page.name}|$condition")
                    println("${page.name}|$condition kotlin: $score | python: $python | ${result.timings.batches} batches, ${result.timings.rereadSlices} slices")
                    recMs += result.timings.recogniseRunMs + result.timings.rereadRunMs
                    batches += result.timings.batches
                    total += score
                    totalPython += python
                    val pair = perCondition.getOrPut(condition) { Score() to Score() }
                    pair.first += score
                    pair.second += python
                }
            }
        }
        perCondition.forEach { (condition, pair) -> println("$condition kotlin: ${pair.first}\n$condition python: ${pair.second}") }
        println("ALL kotlin: $total\nALL python: $totalPython\nrec ms $recMs batches $batches\nword boxes: $boxes")
        assertTrue("Arabic word boxes: $boxes", boxes.mean("rtlLine-arabic") >= 0.8)
        assertTrue("Latin word boxes: $boxes", boxes.mean("ltrLine") >= 0.85)
        assertTrue("CER $total vs $totalPython", total.cer <= totalPython.cer + 0.5)
        assertTrue("recall $total vs $totalPython", total.recall >= totalPython.recall - 1.0)
    }

    /** Pages arrive at 12 MP on the phone, which takes other paths: stronger detector scaling, and area-averaged crops. */
    @Test
    fun accuracyHoldsAtTwelveMegapixels() {
        val pages = OcrScoring.parseGt(File(root, "gt.tsv").readText())
        val perCondition = linkedMapOf<String, Score>()
        val boxes = WordBoxStats()
        OcrPipeline(models(), OcrConfig()).use { pipeline ->
            for (page in pages) {
                for ((condition, extension) in CONDITIONS) {
                    val source = ImageIO.read(File(root, "$condition/${page.name}.$extension"))
                    val scale = sqrt(12_000_000.0 / (source.width * source.height))
                    val large = BufferedImage((source.width * scale).toInt(), (source.height * scale).toInt(), BufferedImage.TYPE_INT_RGB)
                    large.createGraphics().apply {
                        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                        drawImage(source, 0, 0, large.width, large.height, null)
                        dispose()
                    }
                    val actualScale = large.width.toDouble() / source.width
                    val result = pipeline.recognize(AwtPage(large))
                    perCondition.getOrPut(condition) { Score() } += OcrScoring.score(page, condition, result, actualScale)
                    OcrScoring.scoreWordBoxes(page, condition, result, large.width, large.height, boxes, actualScale)
                }
            }
        }
        val total = Score()
        perCondition.forEach { (condition, score) ->
            println("12mp $condition kotlin: $score")
            total += score
        }
        println("12mp ALL kotlin: $total\n12mp word boxes: $boxes")
        assertTrue("12 MP accuracy: $total", total.cer <= 3.0)
    }

    @Test
    fun verticalLinesReadInBothDirections() {
        val pages = OcrScoring.parseGt(File(root, "gt.tsv").readText()).associateBy { it.name }
        OcrPipeline(models(), OcrConfig()).use { pipeline ->
            for (name in listOf("en_prose_arial", "ar_prose_times")) {
                val page = pages[name] ?: continue
                val source = ImageIO.read(File(root, "clean/$name.png"))
                val clockwise = rotate(source, clockwise = true)
                val counter = rotate(source, clockwise = false)
                val cw = OcrScoring.bagRecall(page, pipeline.recognize(AwtPage(clockwise)).page.plainText())
                val ccw = OcrScoring.bagRecall(page, pipeline.recognize(AwtPage(counter)).page.plainText())
                println("vertical $name clockwise recall %.1f, counter-clockwise %.1f".format(cw, ccw))
                assertTrue("$name clockwise $cw", cw >= 85.0)
                assertTrue("$name counter-clockwise $ccw", ccw >= 85.0)
            }
        }
    }

    private fun rotate(source: BufferedImage, clockwise: Boolean): BufferedImage {
        val out = BufferedImage(source.height, source.width, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val rgb = source.getRGB(x, y)
                if (clockwise) out.setRGB(source.height - 1 - y, x, rgb) else out.setRGB(y, source.width - 1 - x, rgb)
            }
        }
        return out
    }

    private class AwtPage(private val image: BufferedImage) : PagePixels {
        override val width = image.width
        override val height = image.height

        override fun read(x: Int, y: Int, w: Int, h: Int, out: IntArray) {
            image.getRGB(x, y, w, h, out, 0, w)
        }

        /** OpenCV's INTER_LINEAR, the resize the spike measured. */
        override fun readScaled(w: Int, h: Int, out: IntArray) {
            val source = IntArray(width * height)
            image.getRGB(0, 0, width, height, source, 0, width)
            val scaleX = width.toDouble() / w
            val scaleY = height.toDouble() / h
            for (y in 0 until h) {
                val sy = (y + 0.5) * scaleY - 0.5
                val y0 = Math.floor(sy).toInt()
                val fy = sy - y0
                val r0 = y0.coerceIn(0, height - 1) * width
                val r1 = (y0 + 1).coerceIn(0, height - 1) * width
                for (x in 0 until w) {
                    val sx = (x + 0.5) * scaleX - 0.5
                    val x0 = Math.floor(sx).toInt()
                    val fx = sx - x0
                    val c0 = x0.coerceIn(0, width - 1)
                    val c1 = (x0 + 1).coerceIn(0, width - 1)
                    var pixel = 0xff shl 24
                    for (shift in intArrayOf(0, 8, 16)) {
                        val a = source[r0 + c0] shr shift and 255
                        val b = source[r0 + c1] shr shift and 255
                        val c = source[r1 + c0] shr shift and 255
                        val d = source[r1 + c1] shr shift and 255
                        val v = (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
                        pixel = pixel or ((v + 0.5).toInt().coerceIn(0, 255) shl shift)
                    }
                    out[y * w + x] = pixel
                }
            }
        }
    }

    private companion object {
        val CONDITIONS = listOf("clean" to "png", "degraded" to "jpg", "enhanced" to "png")
    }
}
