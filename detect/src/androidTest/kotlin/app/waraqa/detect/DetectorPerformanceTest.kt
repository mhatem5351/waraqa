package app.waraqa.detect

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.waraqa.core.Point
import app.waraqa.core.Quad
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.tensorflow.lite.Interpreter

/** Real inference on the phone. Filter logcat by WaraqaBench. */
@RunWith(AndroidJUnit4::class)
class DetectorPerformanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().context
    private val size = LiteRtSegmentationModel.INPUT_SIZE
    private fun line(text: String) = Log.i("WaraqaBench", text)

    private fun report(name: String, millis: DoubleArray, setupMillis: Double) {
        val sorted = millis.sorted()
        line(
            "$name: setup=${"%.0f".format(setupMillis)} ms, median=${"%.1f".format(sorted[sorted.size / 2])} ms, " +
                "p95=${"%.1f".format(sorted[(sorted.size * 0.95).toInt()])} ms, " +
                "fps=${"%.0f".format(1000.0 / sorted[sorted.size / 2])}",
        )
    }

    private fun inputTensor(doc: SyntheticDocument): FloatArray {
        val input = FloatArray(size * size * 3)
        FrameSampler.toModelInput(doc.rgba, doc.rowStride, doc.geometry, size, input)
        return input
    }

    private fun benchCompiled(name: String, options: CompiledModel.Options, iterations: Int = 120) {
        val input = inputTensor(SyntheticDocument())
        val start = System.nanoTime()
        val model = CompiledModel.create(context.assets, LiteRtSegmentationModel.ASSET_NAME, options)
        val inputs = model.createInputBuffers()
        val outputs = model.createOutputBuffers()
        val setup = (System.nanoTime() - start) / 1e6
        val first = System.nanoTime()
        inputs[0].writeFloat(input)
        model.run(inputs, outputs)
        outputs[0].readFloat()
        line("$name: first inference ${"%.0f".format((System.nanoTime() - first) / 1e6)} ms")
        repeat(10) { inputs[0].writeFloat(input); model.run(inputs, outputs); outputs[0].readFloat() }
        val times = DoubleArray(iterations)
        for (i in times.indices) {
            val t = System.nanoTime()
            inputs[0].writeFloat(input)
            model.run(inputs, outputs)
            outputs[0].readFloat()
            times[i] = (System.nanoTime() - t) / 1e6
        }
        report(name, times, setup)
        inputs.forEach { it.close() }
        outputs.forEach { it.close() }
        model.close()
    }

    @Test
    fun cpuThreads() {
        for (threads in listOf(1, 2, 4)) {
            val options = CompiledModel.Options(Accelerator.CPU).apply {
                cpuOptions = CompiledModel.CpuOptions(threads, null, null)
            }
            benchCompiled("CompiledModel CPU $threads threads", options)
        }
    }

    /** Whether the older Interpreter API, with direct buffers and no per-frame array, is any better. */
    @Test
    fun interpreterApi() {
        val doc = SyntheticDocument()
        val input = inputTensor(doc)
        val direct = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder())
        val output = ByteBuffer.allocateDirect(size * size * 4).order(ByteOrder.nativeOrder())
        direct.asFloatBuffer().put(input)
        val bytes = context.assets.open(LiteRtSegmentationModel.ASSET_NAME).use { it.readBytes() }
        val modelBuffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        modelBuffer.put(bytes)
        modelBuffer.rewind()
        for (threads in listOf(2, 4)) {
            try {
                val start = System.nanoTime()
                val interpreter = Interpreter(modelBuffer, Interpreter.Options().setNumThreads(threads))
                val setup = (System.nanoTime() - start) / 1e6
                repeat(10) { direct.rewind(); output.rewind(); interpreter.run(direct, output) }
                val times = DoubleArray(120)
                for (i in times.indices) {
                    val t = System.nanoTime()
                    direct.rewind(); output.rewind()
                    interpreter.run(direct, output)
                    times[i] = (System.nanoTime() - t) / 1e6
                }
                report("Interpreter CPU $threads threads", times, setup)
                interpreter.close()
            } catch (t: Throwable) {
                line("Interpreter path failed: $t")
            }
        }
    }

    @Test
    fun preprocessingCost() {
        val doc = SyntheticDocument()
        val input = FloatArray(size * size * 3)
        repeat(50) { FrameSampler.toModelInput(doc.rgba, doc.rowStride, doc.geometry, size, input) }
        val resize = DoubleArray(200)
        for (i in resize.indices) {
            val t = System.nanoTime()
            FrameSampler.toModelInput(doc.rgba, doc.rowStride, doc.geometry, size, input)
            resize[i] = (System.nanoTime() - t) / 1e6
        }
        report("Resize to 256x256", resize, 0.0)
        val metrics = FloatArray(2)
        val signature = FloatArray(FrameSampler.SIGNATURE_LENGTH)
        val bounds = floatArrayOf(0.25f, 0.25f, 0.75f, 0.75f)
        val other = DoubleArray(200)
        for (i in other.indices) {
            val t = System.nanoTime()
            FrameSampler.measure(doc.rgba, doc.rowStride, doc.geometry, bounds, metrics)
            FrameSampler.signature(doc.rgba, doc.rowStride, doc.geometry, doc.quad, signature)
            other[i] = (System.nanoTime() - t) / 1e6
        }
        report("Sharpness and signature", other, 0.0)
    }

    /** The whole hot path as shipped, including how much it allocates per frame. */
    @Test
    fun fullPipeline() {
        val doc = SyntheticDocument()
        val start = System.nanoTime()
        val detector = DocumentDetector.create(context)
        val setup = (System.nanoTime() - start) / 1e6
        repeat(10) { detector.detect(doc.rgba, doc.rowStride, doc.geometry) }

        Debug.startAllocCounting()
        val times = DoubleArray(120)
        for (i in times.indices) {
            val t = System.nanoTime()
            detector.detect(doc.rgba, doc.rowStride, doc.geometry)
            times[i] = (System.nanoTime() - t) / 1e6
        }
        Debug.stopAllocCounting()
        val perFrame = Debug.getThreadAllocSize().toFloat() / times.size
        val detection = detector.detect(doc.rgba, doc.rowStride, doc.geometry)
        report("Full detect()", times, setup)
        line("Full detect() allocates ${"%.0f".format(perFrame / 1024)} KB per frame")
        line("Quad=${detection.quad} confidence=${detection.confidence} sharpness=${detection.sharpness} brightness=${detection.brightness}")
        detector.close()
    }

    /** The model should actually see the synthetic page, through the real preprocessing and rotation. */
    @Test
    fun maskCoversTheSyntheticPage() {
        val model = LiteRtSegmentationModel(context.assets)
        for (rotation in listOf(0, 90, 180, 270)) {
            val doc = SyntheticDocument(rotationDegrees = rotation)
            val probabilities = model.run(inputTensor(doc))
            var intersection = 0
            var union = 0
            for (y in 0 until size) for (x in 0 until size) {
                val truth = doc.isInsidePage((x + 0.5f) / size, (y + 0.5f) / size)
                val predicted = probabilities[y * size + x] >= 0.5f
                if (truth && predicted) intersection++
                if (truth || predicted) union++
            }
            val iou = intersection.toFloat() / union
            val scores = probabilities.sorted()
            line("Scores at rotation $rotation run from ${scores.first()} to ${scores.last()}")
            line("Mask IoU at buffer rotation $rotation: ${"%.3f".format(iou)}")
            assertTrue("Mask should match the page, IoU was $iou", iou > 0.8f)
        }
        model.close()
    }

    /** Real model, real native quad fit: a page cut off by the frame must not pass the edge check. */
    @Test
    fun cutOffPagesAreToldApartFromWholeOnes() {
        val detector = DocumentDetector.create(context)
        val cases = listOf(
            "whole" to Quad(Point(0.18f, 0.16f), Point(0.82f, 0.19f), Point(0.86f, 0.84f), Point(0.14f, 0.81f)),
            "near border" to Quad(Point(0.03f, 0.03f), Point(0.97f, 0.03f), Point(0.97f, 0.97f), Point(0.03f, 0.97f)),
            "off left" to Quad(Point(-0.15f, 0.2f), Point(0.7f, 0.2f), Point(0.7f, 0.85f), Point(-0.15f, 0.85f)),
            "off right" to Quad(Point(0.3f, 0.2f), Point(1.15f, 0.2f), Point(1.15f, 0.85f), Point(0.3f, 0.85f)),
            "off bottom" to Quad(Point(0.15f, 0.2f), Point(0.85f, 0.2f), Point(0.85f, 1.1f), Point(0.15f, 1.1f)),
            "off top" to Quad(Point(0.15f, -0.1f), Point(0.85f, -0.1f), Point(0.85f, 0.8f), Point(0.15f, 0.8f)),
        )
        for ((name, quad) in cases) {
            val doc = SyntheticDocument(quad = quad)
            val d = detector.detect(doc.rgba, doc.rowStride, doc.geometry)
            line("Case $name: quad=${d.quad} confidence=${d.confidence} edgeEvidence=${d.edgeEvidence}")
            if (name == "whole" || name == "near border") {
                assertTrue("$name should be found", d.quad != null)
                assertTrue("$name should have visible edges, was ${d.edgeEvidence}", d.edgeEvidence >= 0.4f)
            } else if (d.quad != null) {
                assertTrue("$name must not look whole, was ${d.edgeEvidence}", d.edgeEvidence < 0.4f)
            }
        }
        detector.close()
    }

    @Test
    fun outputShapeMatches() {
        val model = LiteRtSegmentationModel(context.assets)
        val out = model.run(FloatArray(size * size * 3))
        assertEquals(size * size, out.size)
        model.close()
    }
}
