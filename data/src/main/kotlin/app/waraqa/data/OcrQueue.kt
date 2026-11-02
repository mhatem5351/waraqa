package app.waraqa.data

import app.waraqa.core.OcrEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors

internal data class PageRef(val documentId: String, val pageId: String)

/**
 * One background worker that recognises one page at a time.
 *
 * The engine loads on the first page and is released after [idleMillis] with nothing to do. A page that fails is
 * reported and dropped. If the engine itself won't load, the queue empties and tries again when more work arrives.
 * Nothing here is durable: the repository rebuilds the queue from pages without OCR files.
 *
 * @param settleMillis waits this long after the last enqueue, so a burst of edits to one page runs OCR once
 */
internal class OcrQueue(
    private val engineFactory: () -> OcrEngine,
    private val idleMillis: Long,
    private val settleMillis: Long,
    private val onFailure: (PageRef?, Throwable) -> Unit,
    private val process: suspend (OcrEngine, PageRef) -> Unit,
) {
    private val lock = Any()
    private val queued = LinkedHashSet<PageRef>()
    private var running: PageRef? = null
    private var lastEnqueueNanos = 0L

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val executor = Executors.newSingleThreadExecutor { task ->
        // Android maps NORM_PRIORITY - 1 to THREAD_PRIORITY_BACKGROUND.
        Thread(task, "waraqa-ocr").apply {
            priority = Thread.NORM_PRIORITY - 1
            isDaemon = true
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
    private val pendingState = MutableStateFlow(0)

    val pending: StateFlow<Int> get() = pendingState

    init {
        scope.launch { loop() }
    }

    fun enqueue(pages: Collection<PageRef>) {
        if (pages.isEmpty()) return
        synchronized(lock) {
            queued.addAll(pages)
            lastEnqueueNanos = System.nanoTime()
            publish()
        }
        wake.trySend(Unit)
    }

    fun remove(predicate: (PageRef) -> Boolean) {
        synchronized(lock) {
            queued.removeAll(predicate)
            publish()
        }
    }

    fun close() {
        scope.cancel()
        executor.shutdownNow()
    }

    private suspend fun loop() {
        var engine: OcrEngine? = null
        try {
            while (true) {
                val next = takeNext()
                if (next == null) {
                    val current = engine
                    if (current == null) {
                        wake.receive()
                    } else if (withTimeoutOrNull(idleMillis) { wake.receive() } == null) {
                        engine = null
                        closeQuietly(current)
                    }
                    continue
                }

                val loaded = engine ?: try {
                    engineFactory().also { engine = it }
                } catch (e: Throwable) {
                    onFailure(null, e)
                    synchronized(lock) {
                        queued.clear()
                        running = null
                        publish()
                    }
                    continue
                }

                try {
                    process(loaded, next)
                } catch (e: Throwable) {
                    // An engine's own timeout is a CancellationException too. Only ours may stop the worker.
                    if (e is CancellationException) currentCoroutineContext().ensureActive()
                    onFailure(next, e)
                }
                synchronized(lock) {
                    running = null
                    publish()
                }
            }
        } finally {
            engine?.let(::closeQuietly)
        }
    }

    private suspend fun takeNext(): PageRef? {
        while (true) {
            val wait = synchronized(lock) {
                if (queued.isEmpty()) return null
                val waited = (System.nanoTime() - lastEnqueueNanos) / 1_000_000
                if (waited >= settleMillis) {
                    val next = queued.first()
                    queued.remove(next)
                    running = next
                    publish()
                    return next
                }
                settleMillis - waited
            }
            delay(wait)
        }
    }

    private fun closeQuietly(engine: OcrEngine) {
        try {
            engine.close()
        } catch (e: Throwable) {
            onFailure(null, e)
        }
    }

    /** A page being re-queued while it runs still counts as one. */
    private fun publish() {
        val inFlight = running
        pendingState.value = queued.size + if (inFlight != null && inFlight !in queued) 1 else 0
    }
}
