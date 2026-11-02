package app.waraqa.data

import app.waraqa.core.OcrEngine
import app.waraqa.core.OcrPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class OcrQueueTest {
    private val queues = ArrayList<OcrQueue>()
    private val engines = AtomicInteger(0)
    private val closed = AtomicInteger(0)
    private val failures = Collections.synchronizedList(ArrayList<PageRef?>())
    private val processed = Collections.synchronizedList(ArrayList<PageRef>())

    private fun fakeEngine() = object : OcrEngine {
        override suspend fun recognize(imagePath: String) = OcrPage(emptyList())
        override fun close() {
            closed.incrementAndGet()
        }
    }

    private fun queue(
        idleMillis: Long = 60_000,
        settleMillis: Long = 0,
        engineFactory: () -> OcrEngine = {
            engines.incrementAndGet()
            fakeEngine()
        },
        process: suspend (OcrEngine, PageRef) -> Unit = { _, ref -> processed += ref },
    ) = OcrQueue(engineFactory, idleMillis, settleMillis, { ref, _ -> failures += ref }, process).also { queues += it }

    private fun refs(count: Int, document: String = "d") = List(count) { PageRef(document, "p$it") }

    private suspend fun awaitTrue(condition: () -> Boolean) {
        withTimeout(5_000) {
            while (!condition()) delay(5)
        }
    }

    @After
    fun tearDown() {
        queues.forEach { it.close() }
    }

    @Test
    fun processesInOrderOneAtATimeAndCountsDown() = runBlocking {
        val running = AtomicInteger(0)
        val maxRunning = AtomicInteger(0)
        val queue = queue(process = { _, ref ->
            maxRunning.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            delay(5)
            processed += ref
            running.decrementAndGet()
        })
        queue.enqueue(refs(20))
        assertEquals(20, queue.pending.value)
        awaitTrue { queue.pending.value == 0 }
        assertEquals(refs(20), processed.toList())
        assertEquals(1, maxRunning.get())
    }

    @Test
    fun aFailingPageDoesNotBlockOthers() = runBlocking {
        val queue = queue(process = { _, ref ->
            if (ref.pageId == "p2") throw IOException("boom")
            if (ref.pageId == "p3") throw OutOfMemoryError("native")
            processed += ref
        })
        queue.enqueue(refs(6))
        awaitTrue { queue.pending.value == 0 }
        assertEquals(listOf("p0", "p1", "p4", "p5"), processed.map { it.pageId })
        assertEquals(listOf("p2", "p3"), failures.map { it?.pageId })
    }

    @Test
    fun anEngineTimeoutDoesNotStopTheWorker() = runBlocking {
        val queue = queue(process = { _, ref ->
            if (ref.pageId == "p0") withTimeout(1) { delay(1_000) }
            processed += ref
        })
        queue.enqueue(refs(3))
        awaitTrue { processed.size == 2 }
        assertEquals(listOf("p0"), failures.map { it?.pageId })
    }

    @Test
    fun engineIsLazyAndReleasedWhenIdleThenReloaded() = runBlocking {
        val queue = queue(idleMillis = 60)
        delay(100)
        assertEquals("No work, no engine", 0, engines.get())
        queue.enqueue(refs(3))
        awaitTrue { processed.size == 3 }
        assertEquals(1, engines.get())
        assertEquals(0, closed.get())
        awaitTrue { closed.get() == 1 }
        queue.enqueue(refs(1, "other"))
        awaitTrue { processed.size == 4 }
        assertEquals(2, engines.get())
    }

    @Test
    fun engineStaysLoadedWhileWorkKeepsArriving() = runBlocking {
        val queue = queue(idleMillis = 200)
        repeat(6) { round ->
            queue.enqueue(refs(1, "d$round"))
            delay(50)
        }
        awaitTrue { processed.size == 6 }
        assertEquals(1, engines.get())
        assertEquals(0, closed.get())
    }

    @Test
    fun anEngineThatWontLoadEmptiesTheQueueAndCanRecover() = runBlocking {
        val attempts = AtomicInteger(0)
        val queue = queue(engineFactory = {
            if (attempts.incrementAndGet() == 1) throw IOException("no model")
            fakeEngine()
        })
        queue.enqueue(refs(5))
        awaitTrue { queue.pending.value == 0 }
        assertEquals(0, processed.size)
        assertEquals(listOf<PageRef?>(null), failures.toList())
        queue.enqueue(refs(2))
        awaitTrue { processed.size == 2 }
    }

    @Test
    fun duplicatesCollapseAndRemovedPagesDontRun() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val queue = queue(process = { _, ref ->
            gate.await()
            processed += ref
        })
        queue.enqueue(refs(1, "first"))
        awaitTrue { queue.pending.value == 1 }
        delay(30)
        queue.enqueue(refs(3))
        queue.enqueue(refs(3))
        assertEquals(4, queue.pending.value)
        queue.remove { it.pageId == "p1" }
        assertEquals(3, queue.pending.value)
        gate.complete(Unit)
        awaitTrue { queue.pending.value == 0 }
        assertEquals(listOf("first/p0", "d/p0", "d/p2"), processed.map { "${it.documentId}/${it.pageId}" })
    }

    @Test
    fun aPageQueuedAgainWhileRunningCountsOnceAndRunsAgain() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val queue = queue(process = { _, ref ->
            if (processed.isEmpty()) gate.await()
            processed += ref
        })
        val page = refs(1)
        queue.enqueue(page)
        delay(50)
        queue.enqueue(page)
        assertEquals(1, queue.pending.value)
        gate.complete(Unit)
        awaitTrue { processed.size == 2 }
    }

    @Test
    fun settleDelayWaitsForEditsToStop() = runBlocking {
        val queue = queue(settleMillis = 150)
        val start = System.nanoTime()
        queue.enqueue(refs(1))
        repeat(3) {
            delay(60)
            queue.enqueue(refs(1))
        }
        awaitTrue { processed.isNotEmpty() }
        val elapsedMillis = (System.nanoTime() - start) / 1_000_000
        assertTrue("Ran after $elapsedMillis ms", elapsedMillis >= 300)
        assertEquals(1, processed.size)
    }
}
