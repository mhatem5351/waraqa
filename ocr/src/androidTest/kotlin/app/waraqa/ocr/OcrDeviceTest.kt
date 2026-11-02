package app.waraqa.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.sqrt
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Run with `./gradlew :ocr:connectedDebugAndroidTest`, under the phone lock. Results go to logcat under the tag
 * WaraqaOcr. Runner arguments select a configuration: threads, batch, arena, rounds, parity.
 */
@RunWith(AndroidJUnit4::class)
class OcrDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val testAssets = instrumentation.context.assets
    private val arguments = InstrumentationRegistry.getArguments()
    private val work = File(context.cacheDir, "ocr-test").apply { mkdirs() }

    private val config = OcrConfig(
        threads = arguments.getString("threads")?.toInt() ?: OcrConfig().threads,
        maxBatch = arguments.getString("batch")?.toInt() ?: OcrConfig().maxBatch,
        cpuArena = arguments.getString("arena")?.toBoolean() ?: OcrConfig().cpuArena,
    )

    private fun report(line: String) {
        Log.i(TAG, line)
    }

    private fun asset(path: String) = testAssets.open(path).use { it.readBytes().decodeToString() }

    private fun copyAsset(path: String): File {
        val target = File(work, path.replace('/', '_'))
        testAssets.open(path).use { input -> FileOutputStream(target).use { input.copyTo(it) } }
        return target
    }

    /** Cold load must come first in the process, so a single test measures in a fixed order. */
    @Test
    fun coldLoadParityLatencyAndMemory() = runBlocking {
        report("config $config")
        val power = context.getSystemService(PowerManager::class.java)
        val cpus = File("/proc/self/status").readLines().firstOrNull { it.startsWith("Cpus_allowed_list") }?.trim()
        val freqs = (0..7).joinToString(",") { cpu ->
            runCatching { File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000 }.getOrDefault(0L).toString()
        }
        report("env $cpus cpuset=${runCatching { File("/proc/self/cpuset").readText().trim() }.getOrDefault("?")} interactive=${power.isInteractive} thermal=${power.currentThermalStatus} maxMHz=$freqs")
        val pages = OcrScoring.parseGt(asset("pages/gt.tsv"))
        val baseline = OcrScoring.parseBaseline(asset("pages/baseline.tsv"))
        val sampler = MemorySampler().apply { start() }

        val engine = PaddleOcrEngine(context, config)
        val coldStart = System.nanoTime()
        val firstFile = copyAsset("pages/clean/${pages[0].name}.png")
        engine.recognize(firstFile.path)
        report("cold first page total %.0f ms, of which model load %.0f ms".format((System.nanoTime() - coldStart) / 1e6, engine.loadMs))

        val boxes = WordBoxStats()
        val total = Score()
        val python = Score()
        val perCondition = linkedMapOf<String, Pair<Score, Score>>()
        val parity = arguments.getString("parity") != "false"
        for (page in if (parity) pages else emptyList()) {
            for ((condition, extension) in CONDITIONS) {
                val file = copyAsset("pages/$condition/${page.name}.$extension")
                engine.recognize(file.path)
                val result = engine.lastResult!!
                val score = OcrScoring.score(page, condition, result)
                val decoded = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, decoded)
                OcrScoring.scoreWordBoxes(page, condition, result, decoded.outWidth, decoded.outHeight, boxes)
                val expected = baseline.getValue("${page.name}|$condition")
                report("page ${page.name}|$condition kotlin $score | python $expected")
                total += score
                python += expected
                val pair = perCondition.getOrPut(condition) { Score() to Score() }
                pair.first += score
                pair.second += expected
                file.delete()
            }
        }
        perCondition.forEach { (condition, pair) -> report("parity $condition kotlin ${pair.first} | python ${pair.second}") }
        report("parity ALL kotlin $total | python $python")
        report("word boxes $boxes")

        val rounds = arguments.getString("rounds")?.toInt() ?: 3
        val latency = Latency()
        val at12mp = Score()
        for (page in pages) {
            val source = copyAsset("pages/clean/${page.name}.png")
            val (large, scale) = upscaleTo12Mp(source)
            source.delete()
            repeat(rounds) { round ->
                engine.recognize(large.path)
                // The first round warms the JIT and ONNX Runtime's arena.
                if (round > 0) latency.add(engine)
            }
            at12mp += OcrScoring.score(page, "clean", engine.lastResult!!, scale)
            assertTrue("Page decoded at ${engine.lastPagePixels} pixels", engine.lastPagePixels > 11_000_000)
            large.delete()
        }
        report("12mp clean accuracy $at12mp")
        report("12mp ${latency.summary()}")
        engine.close()
        sampler.stop()
        report(sampler.summary())

        if (parity) {
            assertTrue("CER regressed: $total vs $python", total.cer <= python.cer + 0.5)
            assertTrue("Recall regressed: $total vs $python", total.recall >= python.recall - 1.0)
        }
        assertTrue("12 MP accuracy: $at12mp", at12mp.cer <= 3.0)
    }

    @Test
    fun arabicWordsAreLogicalAndBoxesFollowTheInk() = runBlocking {
        val engine = createOcrEngine(context)
        try {
            val file = copyAsset("pages/clean/ar_prose_times.png")
            val page = engine.recognize(file.path)
            val text = page.plainText()
            report("sample: " + text.take(120))
            val words = page.lines.flatMap { it.words }
            assertTrue(words.isNotEmpty())
            assertTrue("logical Arabic expected", OcrScoring.norm(text).contains("في"))
            // A word and its reversal: the common function words must come out unreversed.
            assertTrue("reversed words found", !OcrScoring.norm(text).split(' ').contains("يف"))
            for (w in words) {
                assertTrue(w.box.left in 0f..1f && w.box.right in 0f..1f && w.box.top in 0f..1f && w.box.bottom in 0f..1f)
                assertTrue(w.box.left <= w.box.right && w.box.top <= w.box.bottom)
                assertTrue(w.text.none { it in 'ﹰ'..'﻾' })
            }
            for (line in page.lines.filter { it.words.count { w -> w.rightToLeft } >= 3 }) {
                val rtl = line.words.filter { it.rightToLeft }
                val inOrder = rtl.zipWithNext().count { (a, b) -> a.box.left >= b.box.left }
                assertTrue("RTL line must run right to left: ${rtl.map { it.text }}", inOrder >= (rtl.size - 1) * 0.8)
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun mixedLinesKeepLatinAndDigits() = runBlocking {
        val engine = createOcrEngine(context)
        try {
            val file = copyAsset("pages/clean/mixed_arial.png")
            val page = engine.recognize(file.path)
            val latin = page.lines.flatMap { it.words }.filter { w -> w.text.any { it in 'A'..'Z' || it in 'a'..'z' } }
            assertTrue("Latin words were dropped", latin.size >= 10)
            assertTrue("Latin words must be left-to-right", latin.all { !it.rightToLeft })
        } finally {
            engine.close()
        }
    }

    @Test
    fun corruptInputsThrowInsteadOfCrashing() = runBlocking {
        val engine = createOcrEngine(context)
        try {
            val jpeg = testAssets.open("pages/degraded/en_prose_arial.jpg").use { it.readBytes() }
            val garbage = ByteArray(4096) { (it * 31).toByte() }
            val headerOnly = jpeg.copyOf(64)
            // PNG signature and an IHDR claiming 30000 x 30000 pixels, with no image data after it.
            val hugePng = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52,
                0, 0, 0x75, 0x30, 0, 0, 0x75, 0x30, 8, 6, 0, 0, 0, 0x1C, 0x2A, 0x5E, 0x3B,
            )
            val cases = mapOf("empty" to ByteArray(0), "garbage" to garbage, "header" to headerOnly, "huge" to hugePng)
            for ((name, bytes) in cases) {
                val file = File(work, "corrupt_$name").apply { writeBytes(bytes) }
                try {
                    val result = engine.recognize(file.path)
                    report("corrupt $name decoded to ${result.lines.size} lines")
                } catch (e: IOException) {
                    report("corrupt $name threw ${e.message}")
                }
            }
            try {
                engine.recognize(File(work, "missing.jpg").path)
                fail("A missing file must throw")
            } catch (_: IOException) {
            }
            // A truncated JPEG may decode partially, but must not crash, and the engine must stay usable.
            val truncated = File(work, "truncated.jpg").apply { writeBytes(jpeg.copyOf(jpeg.size / 2)) }
            report("truncated gave " + engine.runCatching { recognize(truncated.path).lines.size })
            val good = File(work, "good.jpg").apply { writeBytes(jpeg) }
            assertTrue(engine.recognize(good.path).lines.size >= 5)
        } finally {
            engine.close()
        }
    }

    @Test
    fun blankPageGivesNoLines() = runBlocking {
        val engine = createOcrEngine(context)
        try {
            val bitmap = Bitmap.createBitmap(1000, 1400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            val file = File(work, "blank.png")
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            assertEquals(0, engine.recognize(file.path).lines.size)
        } finally {
            engine.close()
        }
    }

    @Test
    fun concurrentCallsSerialiseAndCloseIsClean() = runBlocking {
        val engine = createOcrEngine(context)
        val file = copyAsset("pages/degraded/en_prose_arial.jpg")
        val expected = engine.recognize(file.path).plainText()
        val results = List(4) { async { engine.recognize(file.path).plainText() } }.awaitAll()
        results.forEach { assertEquals(expected, it) }

        // Closing while a page is in progress must not free anything underneath it.
        val running = async { runCatching { engine.recognize(file.path) } }
        Thread.sleep(50)
        engine.close()
        engine.close()
        running.await()
        try {
            engine.recognize(file.path)
            fail("A closed engine must refuse work")
        } catch (_: IllegalStateException) {
        }
    }

    /** Scales a page to 12 MP and saves it as the JPEG a render step would write. */
    private fun upscaleTo12Mp(source: File): Pair<File, Double> {
        val page = BitmapFactory.decodeFile(source.path)
        val scale = sqrt(12_000_000.0 / (page.width * page.height))
        val w = (page.width * scale).toInt()
        val h = (page.height * scale).toInt()
        val large = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(large).drawBitmap(page, null, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        page.recycle()
        val file = File(work, source.name + "_12mp.jpg")
        FileOutputStream(file).use { large.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        large.recycle()
        return file to w.toDouble() / (w / scale)
    }

    private inner class Latency {
        private val rows = ArrayList<DoubleArray>()
        private var lines = 0
        private var batches = 0

        fun add(engine: PaddleOcrEngine) {
            val t = engine.lastResult!!.timings
            rows += doubleArrayOf(
                engine.lastDecodeMs, t.detectPrepareMs, t.detectRunMs, t.detectPostMs,
                t.cropMs, t.recogniseRunMs, t.rereadRunMs, t.assembleMs,
            )
            lines += engine.lastResult!!.fragments.size
            batches += t.batches
        }

        fun summary(): String {
            val names = listOf("decode", "detPrep", "detRun", "detPost", "crop", "recRun", "rereadRun", "assemble")
            val means = names.indices.map { i -> rows.sumOf { it[i] } / rows.size }
            val detect = means[1] + means[2] + means[3]
            val recognise = means[4] + means[5] + means[6] + means[7]
            return "mean over ${rows.size} runs, ${lines / rows.size} lines, ${batches / rows.size} batches: decode %.0f, detection %.0f, recognition %.0f, total %.0f ms | ".format(
                means[0], detect, recognise, means[0] + detect + recognise,
            ) + names.indices.joinToString(" ") { "%s=%.0f".format(names[it], means[it]) }
        }
    }

    private inner class MemorySampler {
        private val running = AtomicBoolean(true)
        private val peakNative = AtomicLong(0)
        private var worker: Thread? = null

        fun start() {
            worker = thread(name = "ocr-memory") {
                while (running.get()) {
                    peakNative.accumulateAndGet(Debug.getNativeHeapAllocatedSize()) { a, b -> maxOf(a, b) }
                    Thread.sleep(25)
                }
            }
        }

        fun stop() {
            running.set(false)
            worker?.join()
        }

        fun summary(): String {
            val status = File("/proc/self/status").readLines()
            val hwm = status.firstOrNull { it.startsWith("VmHWM") }?.trim().orEmpty()
            return "memory peak native heap %.0f MB, %s".format(peakNative.get() / 1e6, hwm)
        }
    }

    private companion object {
        const val TAG = "WaraqaOcr"
        val CONDITIONS = listOf("clean" to "png", "degraded" to "jpg", "enhanced" to "png")
    }
}
