package app.waraqa.ocr

import android.content.Context
import app.waraqa.core.OcrEngine
import app.waraqa.core.OcrPage
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Creates the on-device OCR engine. Models load on the first page, so this is safe to call on the main thread. */
fun createOcrEngine(context: Context): OcrEngine = PaddleOcrEngine(context.applicationContext)

/**
 * Serialises pages with a mutex. Buffers sized for the largest page so far are kept until [close], about 120 MB at
 * 12 MP, so close the engine when the OCR queue is empty.
 */
internal class PaddleOcrEngine(
    private val context: Context,
    private val config: OcrConfig = OcrConfig(),
) : OcrEngine {
    private val mutex = Mutex()
    private val closed = AtomicBoolean(false)
    private var pipeline: OcrPipeline? = null
    private var decoder: PageDecoder? = null

    /** Details of the most recent page, for tests and diagnostics. */
    @Volatile
    var lastResult: OcrResult? = null
        private set

    @Volatile
    var lastDecodeMs = 0.0
        private set

    @Volatile
    var lastPagePixels = 0L
        private set

    @Volatile
    var loadMs = 0.0
        private set

    override suspend fun recognize(imagePath: String): OcrPage = withContext(Dispatchers.Default) {
        try {
            mutex.withLock { recognizeLocked(imagePath) }
        } finally {
            releaseIfClosed()
        }
    }

    private suspend fun recognizeLocked(imagePath: String): OcrPage {
        check(!closed.get()) { "OCR engine is closed" }
        val job = currentCoroutineContext()
        try {
            val active = pipeline ?: load().also { pipeline = it }
            val pages = decoder ?: PageDecoder().also { decoder = it }
            val start = System.nanoTime()
            val page = pages.decode(imagePath)
            lastDecodeMs = (System.nanoTime() - start) / 1e6
            lastPagePixels = page.width.toLong() * page.height
            val result = active.recognize(page) { job.ensureActive() }
            lastResult = result
            return result.page
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("OCR failed: ${e.message}", e)
        } catch (e: OutOfMemoryError) {
            // Some buffers may have grown and others not, so nothing is reused after this.
            release()
            throw IOException("Not enough memory for OCR", e)
        } catch (e: LinkageError) {
            throw IOException("OCR runtime is unavailable", e)
        }
    }

    /** Never blocks. If a page is in progress, the resources go when it finishes. */
    override fun close() {
        closed.set(true)
        releaseIfClosed()
    }

    /**
     * Both [close] and [recognize] come here after their own step: one sets the flag then tries the lock, the other
     * unlocks then checks the flag, so whichever runs last sees both and releases.
     */
    private fun releaseIfClosed() {
        if (closed.get() && mutex.tryLock()) {
            try {
                release()
            } finally {
                mutex.unlock()
            }
        }
    }

    private fun release() {
        pipeline?.close()
        pipeline = null
        decoder?.release()
        decoder = null
    }

    private fun load(): OcrPipeline {
        val start = System.nanoTime()
        val models = OcrModels(
            detector = mapAsset("ocr/det.ort"),
            recogniser = mapAsset("ocr/rec_arabic.ort"),
            dictionary = context.assets.open("ocr/rec_arabic_dict.txt").use { it.readBytes().decodeToString() },
        )
        return OcrPipeline(models, config).also { loadMs = (System.nanoTime() - start) / 1e6 }
    }

    /** Maps an asset stored uncompressed, which keeps the model out of the heap. Falls back to a copy if it is compressed. */
    private fun mapAsset(path: String): ByteBuffer = try {
        // The mapping outlives the descriptor. The stream does not own it, so only the asset descriptor closes it.
        context.assets.openFd(path).use { fd ->
            FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    } catch (_: FileNotFoundException) {
        val bytes = context.assets.open(path).use { it.readBytes() }
        ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
    }
}
