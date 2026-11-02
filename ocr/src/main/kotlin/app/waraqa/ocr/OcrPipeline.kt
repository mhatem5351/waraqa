package app.waraqa.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import app.waraqa.core.OcrPage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class OcrConfig(
    val threads: Int = 4,
    val detectorMaxSide: Int = 1920,
    val maxBatch: Int = 8,
    /** ONNX Runtime's arena keeps its high-water mark until close. Without it, peak native memory falls by about 400 MB for 10% more time. */
    val cpuArena: Boolean = false,
)

/** Models must be direct buffers that stay valid while the pipeline is open; sessions reference them without copying. */
internal class OcrModels(val detector: ByteBuffer, val recogniser: ByteBuffer, val dictionary: String)

internal class OcrTimings {
    var detectPrepareMs = 0.0
    var detectRunMs = 0.0
    var detectPostMs = 0.0
    var cropMs = 0.0
    var recogniseRunMs = 0.0
    var rereadRunMs = 0.0
    var assembleMs = 0.0
    var batches = 0
    var rereadSlices = 0
}

internal class OcrResult(val page: OcrPage, val fragments: List<Fragment>, val timings: OcrTimings)

/** The whole OCR flow on one page. Reuses its buffers between pages, so it is not thread-safe. */
internal class OcrPipeline(private val models: OcrModels, private val config: OcrConfig = OcrConfig()) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val vocabulary = Vocabulary.parse(models.dictionary)

    private val postProcessor = DbPostProcessor()
    private val arena = LineArena()
    private val cropper = LineCropper()

    private var detectorPixels = IntArray(0)
    private var detectorInput = EMPTY_FLOATS
    private var detectorOutputBuffer = EMPTY_FLOATS
    private var detectorScores = FloatArray(0)
    private var planeRow = FloatArray(0)

    private var recogniserInput = EMPTY_FLOATS
    private var recogniserOutputBuffer = EMPTY_FLOATS
    private var recogniserProbs = FloatArray(0)

    private val histogram = IntArray(256)
    private val gray = ByteArray(REC_HEIGHT * (MAX_REC_WIDTH + REC_STRIDE))

    // Sessions come last: nothing after them can fail and leave them open with no owner.
    private val detector = createSession(models.detector)
    private val recogniser = try {
        createSession(models.recogniser)
    } catch (t: Throwable) {
        detector.close()
        throw t
    }
    private val detectorOutput = detector.outputNames.first()
    private val recogniserOutput = recogniser.outputNames.first()

    private fun createSession(model: ByteBuffer): OrtSession {
        OrtSession.SessionOptions().use { options ->
            options.setInterOpNumThreads(1)
            options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            options.setIntraOpNumThreads(config.threads)
            options.setCPUArenaAllocator(config.cpuArena)
            options.addConfigEntry("session.use_ort_model_bytes_directly", "1")
            return environment.createSession(model.duplicate(), options)
        }
    }

    /** [checkpoint] runs between expensive steps, and may throw to cancel. */
    fun recognize(page: PagePixels, checkpoint: () -> Unit = {}): OcrResult {
        val timings = OcrTimings()
        val quads = detect(page, timings)
        checkpoint()
        val fragments = recogniseLines(page, quads, timings, checkpoint)
        val start = System.nanoTime()
        val result = assembleReadingOrder(fragments)
        timings.assembleMs += elapsedMs(start)
        return OcrResult(result, fragments, timings)
    }

    private fun detect(page: PagePixels, timings: OcrTimings): List<LineQuad> {
        var start = System.nanoTime()
        val ratio = min(1.0, config.detectorMaxSide.toDouble() / max(page.width, page.height))
        val w = max(32, (page.width * ratio / 32).roundToInt() * 32)
        val h = max(32, (page.height * ratio / 32).roundToInt() * 32)
        val pixels = w * h
        if (detectorPixels.size < pixels) {
            detectorPixels = IntArray(pixels)
            detectorScores = FloatArray(pixels)
            detectorInput = allocateFloats(pixels * 3)
            detectorOutputBuffer = allocateFloats(pixels)
        }
        if (planeRow.size < w) planeRow = FloatArray(w)
        page.readScaled(w, h, detectorPixels)
        fillDetectorInput(w, h)
        timings.detectPrepareMs += elapsedMs(start)

        start = System.nanoTime()
        val input = detectorInput.duplicate().apply { position(0); limit(pixels * 3) }
        val output = detectorOutputBuffer.duplicate().apply { position(0); limit(pixels) }
        OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, h.toLong(), w.toLong())).use { inputTensor ->
            OnnxTensor.createTensor(environment, output, longArrayOf(1, 1, h.toLong(), w.toLong())).use { outputTensor ->
                detector.run(mapOf(INPUT_NAME to inputTensor), mapOf(detectorOutput to outputTensor)).close()
            }
        }
        timings.detectRunMs += elapsedMs(start)

        start = System.nanoTime()
        detectorOutputBuffer.duplicate().apply { position(0); limit(pixels) }.get(detectorScores, 0, pixels)
        val quads = postProcessor.process(detectorScores, w, h, page.width, page.height)
        timings.detectPostMs += elapsedMs(start)
        return quads
    }

    private fun fillDetectorInput(w: Int, h: Int) {
        val row = planeRow
        val buffer = detectorInput
        val source = detectorPixels
        for (channel in 0 until 3) {
            val table = DETECTOR_TABLES[channel]
            val shift = channel * 8
            buffer.position(channel * w * h)
            for (y in 0 until h) {
                val base = y * w
                for (x in 0 until w) row[x] = table[source[base + x] shr shift and 255]
                buffer.put(row, 0, w)
            }
        }
        buffer.clear()
    }

    private class LineJob(val quad: LineQuad, val image: LineImage) {
        var tokens: List<Token> = emptyList()
        val confidence: Float
            get() = if (tokens.isEmpty()) 0f else tokens.sumOf { it.prob.toDouble() }.toFloat() / tokens.size
    }

    private fun recogniseLines(
        page: PagePixels,
        quads: List<LineQuad>,
        timings: OcrTimings,
        checkpoint: () -> Unit,
    ): List<Fragment> {
        if (quads.isEmpty()) return emptyList()
        var start = System.nanoTime()
        arena.reset()
        val typicalHeight = quads.map { min(it.width, it.height) }.sorted()[quads.size / 2]
        // A tall box is either a single glyph, read as it is, or a vertical line. Only a long one can be the latter,
        // and with no angle classifier both turns are tried and the more confident reading wins.
        val lines = quads.map { quad ->
            if (quad.height >= 1.5 * quad.width && quad.height >= 2.5 * typicalHeight) {
                val up = quad.readingUpwards()
                val down = quad.readingDownwards()
                listOf(LineJob(up, cropper.cropLine(page, up, arena)), LineJob(down, cropper.cropLine(page, down, arena)))
            } else {
                listOf(LineJob(quad, cropper.cropLine(page, quad, arena)))
            }
        }
        timings.cropMs += elapsedMs(start)

        start = System.nanoTime()
        val jobs = lines.flatten()
        val read = readImages(jobs.map { it.image }, IntArray(jobs.size), checkpoint, timings)
        jobs.forEachIndexed { i, job -> job.tokens = read[i] }
        timings.recogniseRunMs += elapsedMs(start)

        val chosen = lines.map { candidates -> candidates.maxBy { it.confidence } }

        start = System.nanoTime()
        val visual = readGaps(chosen, checkpoint, timings)
        timings.rereadRunMs += elapsedMs(start)

        start = System.nanoTime()
        val fragments = chosen.mapIndexed { i, job ->
            Fragment(job.quad, buildWords(visual[i], job.quad, job.image.sw, page.width, page.height))
        }
        timings.assembleMs += elapsedMs(start)
        return fragments
    }

    /** Runs the ink-gap re-read and returns the final visual tokens of each line. */
    private fun readGaps(lines: List<LineJob>, checkpoint: () -> Unit, timings: OcrTimings): List<List<Token>> {
        val plans = lines.map { InkGap.plan(it.tokens, arena.bytes, it.image, histogram, gray) }
        val slices = ArrayList<LineImage>()
        val offsets = IntList()
        val owners = ArrayList<InkGap.Part.Reread>()
        lines.forEachIndexed { i, line ->
            plans[i]?.forEach { part ->
                if (part is InkGap.Part.Reread) {
                    val (slice, offset) = InkGap.cutSlice(arena, line.image, part)
                    slices += slice
                    offsets.add(offset)
                    owners += part
                }
            }
        }
        timings.rereadSlices += slices.size
        val reread = HashMap<InkGap.Part.Reread, List<Token>>(slices.size)
        if (slices.isNotEmpty()) {
            val results = readImages(slices, IntArray(slices.size) { offsets[it] }, checkpoint, timings)
            owners.forEachIndexed { i, part -> reread[part] = results[i] }
        }
        return lines.mapIndexed { i, line ->
            val plan = plans[i]
            if (plan == null) InkGap.collapseSpaces(line.tokens) else InkGap.splice(plan, reread)
        }
    }

    /**
     * Reads images in batches of exactly equal width. The recogniser's global pooling sees any padding, and padding a
     * line by up to a fifth took one page's CER from 0% to 41%. Mixed-width batches were also slower on the phone.
     * Results line up with [images]. Token positions are shifted by [xOffsets].
     */
    private fun readImages(
        images: List<LineImage>,
        xOffsets: IntArray,
        checkpoint: () -> Unit,
        timings: OcrTimings,
    ): List<List<Token>> {
        val results = arrayOfNulls<List<Token>>(images.size)
        val order = images.indices.sortedBy { images[it].pw }
        var i = 0
        while (i < order.size) {
            val width = images[order[i]].pw
            var j = i + 1
            while (
                j < order.size &&
                j - i < config.maxBatch &&
                images[order[j]].pw == width &&
                width * (j - i + 1) <= MAX_BATCH_PIXEL_WIDTH
            ) {
                j++
            }
            readBatch(order.subList(i, j), images, xOffsets, results)
            timings.batches++
            checkpoint()
            i = j
        }
        return results.map { it.orEmpty() }
    }

    private fun readBatch(members: List<Int>, images: List<LineImage>, xOffsets: IntArray, results: Array<List<Token>?>) {
        val count = members.size
        val width = images[members[0]].pw
        val frames = width / REC_STRIDE
        val classes = vocabulary.size
        val inputSize = count * 3 * REC_HEIGHT * width
        val outputSize = count * frames * classes
        if (recogniserInput.capacity() < inputSize) recogniserInput = allocateFloats(inputSize)
        if (recogniserOutputBuffer.capacity() < outputSize) recogniserOutputBuffer = allocateFloats(outputSize)
        if (recogniserProbs.size < outputSize) recogniserProbs = FloatArray(outputSize)
        if (planeRow.size < width) planeRow = FloatArray(width)

        val buffer = recogniserInput
        buffer.clear()
        val row = planeRow
        val bytes = arena.bytes
        for (index in members) {
            val image = images[index]
            for (channel in 0 until 3) {
                for (r in 0 until REC_HEIGHT) {
                    var s = image.offset + r * image.pw * 3 + channel
                    for (x in 0 until width) {
                        row[x] = REC_TABLE[bytes[s].toInt() and 255]
                        s += 3
                    }
                    buffer.put(row, 0, width)
                }
            }
        }

        val input = recogniserInput.duplicate().apply { position(0); limit(inputSize) }
        val output = recogniserOutputBuffer.duplicate().apply { position(0); limit(outputSize) }
        val inputShape = longArrayOf(count.toLong(), 3, REC_HEIGHT.toLong(), width.toLong())
        val outputShape = longArrayOf(count.toLong(), frames.toLong(), classes.toLong())
        OnnxTensor.createTensor(environment, input, inputShape).use { inputTensor ->
            OnnxTensor.createTensor(environment, output, outputShape).use { outputTensor ->
                recogniser.run(mapOf(INPUT_NAME to inputTensor), mapOf(recogniserOutput to outputTensor)).close()
            }
        }
        recogniserOutputBuffer.duplicate().apply { position(0); limit(outputSize) }.get(recogniserProbs, 0, outputSize)

        members.forEachIndexed { b, index ->
            val image = images[index]
            val shift = xOffsets[index].toFloat()
            val tokens = ArrayList<Token>()
            decodeCtc(
                recogniserProbs,
                b * frames * classes,
                frames,
                vocabulary,
                REC_STRIDE.toFloat(),
                { it + shift },
                tokens,
            )
            results[index] = tokens
        }
    }

    override fun close() {
        recogniser.close()
        detector.close()
    }

    private companion object {
        const val INPUT_NAME = "x"

        const val MAX_BATCH_PIXEL_WIDTH = 12800

        val EMPTY_FLOATS: FloatBuffer = allocateFloats(0)

        // Indexed by byte value. The input is B, G, R, and the ImageNet means apply in listed order to those channels,
        // which is how the spike's measured pipeline fed OpenCV images.
        val DETECTOR_TABLES = arrayOf(
            FloatArray(256) { (it / 255f - 0.485f) / 0.229f },
            FloatArray(256) { (it / 255f - 0.456f) / 0.224f },
            FloatArray(256) { (it / 255f - 0.406f) / 0.225f },
        )
        val REC_TABLE = FloatArray(256) { it / 127.5f - 1f }

        fun allocateFloats(count: Int): FloatBuffer =
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        fun elapsedMs(startNanos: Long) = (System.nanoTime() - startNanos) / 1e6
    }
}
