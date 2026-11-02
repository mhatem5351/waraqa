package app.waraqa.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.waraqa.core.CapturedPage
import app.waraqa.core.Document
import app.waraqa.core.OcrEngine
import app.waraqa.core.OcrPage
import app.waraqa.core.PageEdit
import app.waraqa.core.PageFilter
import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/** Needs the real native Imaging library, and runs on the phone. */
@RunWith(AndroidJUnit4::class)
class DocumentRepositoryDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val repositories = ArrayList<DocumentRepository>()
    private val captures get() = File(context.cacheDir, "captures").also { it.mkdirs() }
    private val documentsRoot get() = File(context.filesDir, "documents")

    /** PDFs meant for checking with desktop tools. Stays until the test package is uninstalled. */
    private val pulled get() = File(context.getExternalFilesDir(null), "pdf").also { it.mkdirs() }

    private val recognised = AtomicInteger(0)
    private val enginesClosed = AtomicInteger(0)

    private inner class FakeEngine(
        private val result: OcrPage = TestPages.SAMPLE_OCR,
        private val failWhen: (String) -> Boolean = { false },
    ) : OcrEngine {
        override suspend fun recognize(imagePath: String): OcrPage {
            assertTrue("OCR must run on a render", imagePath.contains("/render/"))
            if (failWhen(imagePath)) throw IOException("Unreadable by design")
            recognised.incrementAndGet()
            return result
        }

        override fun close() {
            enginesClosed.incrementAndGet()
        }
    }

    private fun repository(
        engine: () -> OcrEngine = { FakeEngine() },
        idleMillis: Long = 60_000,
    ) = DocumentRepository(context, engine, idleMillis, ocrSettleMillis = 0).also { repositories += it }

    /** A repository whose OCR never gets to run, for tests about everything else. */
    private fun quietRepository() = repository(engine = { throw IOException("No OCR in this test") })

    private fun capture(seed: Long, width: Int = 1200, height: Int = 1600): CapturedPage =
        TestPages.write(File(captures, "c$seed-${System.nanoTime()}.jpg"), seed, width, height)

    private fun blocking(block: suspend () -> Unit) = runBlocking { withTimeout(300_000) { block() } }

    private suspend fun DocumentRepository.awaitOcrIdle() {
        ocrProgress.first { it.pendingPages == 0 }
    }

    private suspend fun awaitTrue(what: String, condition: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + 120_000
        while (!condition()) {
            assertTrue("Timed out waiting for $what", System.currentTimeMillis() < deadline)
            delay(10)
        }
    }

    private fun bounds(file: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        return options.outWidth to options.outHeight
    }

    private fun uriBytes(uri: Uri): ByteArray =
        context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }

    private fun latin1(bytes: ByteArray) = String(bytes, Charsets.ISO_8859_1)

    /** Saves [uri]'s bytes for the desktop checks and returns them. */
    private fun keep(uri: Uri, name: String): ByteArray {
        val bytes = uriBytes(uri)
        File(pulled, name).writeBytes(bytes)
        return bytes
    }

    private fun report(line: String) {
        Log.i("WaraqaMeasure", line)
        val results = android.os.Bundle().apply { putString("stream", "MEASURE $line\n") }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, results)
    }

    @Before
    fun clean() {
        documentsRoot.deleteRecursively()
        captures.deleteRecursively()
        File(context.cacheDir, "share").deleteRecursively()
        File(context.cacheDir, "import").deleteRecursively()
    }

    @After
    fun close() {
        repositories.forEach { it.close() }
    }

    @Test
    fun createMovesFilesAndWritesTheLayout() = blocking {
        val repo = quietRepository()
        val pages = List(2) { capture(it.toLong()) }
        val document = repo.createDocument(pages)

        assertTrue(document.title, document.title.isNotBlank())
        assertEquals(2, document.pages.size)
        assertEquals(TestPages.SHEET, document.pages[0].edit.quad)
        pages.forEach { assertFalse("Capture should have moved", File(it.imagePath).exists()) }
        val dir = File(documentsRoot, document.id)
        assertTrue(File(dir, "manifest.json").isFile)
        document.pages.forEach { assertTrue(File(dir, "pages/${it.id}.jpg").isFile) }
        assertEquals(listOf(document), repo.documents.value)
        assertEquals(document.pages[1].let { File(dir, "pages/${it.id}.jpg") }, repo.originalFile(document.id, document.pages[1].id))
    }

    @Test
    fun aMissingCaptureFailsCleanly() = blocking {
        val repo = quietRepository()
        val good = capture(1)
        assertThrows(java.io.FileNotFoundException::class.java) {
            runBlocking { repo.createDocument(listOf(good, CapturedPage("/nonexistent.jpg", 10, 10, null))) }
        }
        assertTrue("A failed create hands the capture back", File(good.imagePath).exists())
        assertTrue(repo.documents.value.isEmpty())
        assertTrue(documentsRoot.list()!!.isEmpty())
    }

    @Test
    fun mutationsPersistAndSurviveARestart() = blocking {
        val first = quietRepository()
        var document = first.createDocument(List(3) { capture(it.toLong()) }, title = "  Receipts ")
        assertEquals("Receipts", document.title)
        val ids = document.pages.map { it.id }

        document = first.movePage(document.id, 0, 2)
        assertEquals(listOf(ids[1], ids[2], ids[0]), document.pages.map { it.id })
        document = first.updatePage(document.id, ids[1], PageEdit(Quad.FULL, Rotation.CW90, PageFilter.GREY))
        document = first.rename(document.id, "فاتورة")
        document = first.addPages(document.id, listOf(capture(9)))
        assertEquals(4, document.pages.size)
        document = first.deletePage(document.id, ids[2])!!
        assertEquals(3, document.pages.size)
        assertFalse(first.originalFile(document.id, ids[2]).exists())
        first.close()

        val second = quietRepository()
        val reloaded = second.documents.first { it.isNotEmpty() }
        assertEquals(listOf(document), reloaded)
    }

    @Test
    fun documentsAreOrderedByUpdateAndDeletionWorks() = blocking {
        val repo = quietRepository()
        val a = repo.createDocument(listOf(capture(1)))
        delay(5)
        val b = repo.createDocument(listOf(capture(2)))
        assertEquals(listOf(b.id, a.id), repo.documents.value.map { it.id })
        delay(5)
        repo.rename(a.id, "Touched")
        assertEquals(listOf(a.id, b.id), repo.documents.value.map { it.id })

        assertNull("Deleting the last page removes the document", repo.deletePage(b.id, b.pages.single().id))
        assertEquals(listOf(a.id), repo.documents.value.map { it.id })
        repo.delete(a.id)
        assertTrue(repo.documents.value.isEmpty())
        assertTrue(documentsRoot.list()!!.isEmpty())
        assertThrows(NoSuchElementException::class.java) { runBlocking { repo.rename(a.id, "x") } }
    }

    /** Unsynchronised, these lose updates: each would read the same pages and write back its own version. */
    @Test
    fun concurrentMutationsAreSerialised() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(List(4) { capture(it.toLong(), 200, 300) })
        val extras = List(12) { capture(100L + it, 200, 300) }
        withContext(Dispatchers.Default) {
            val adds = extras.map { page -> async { repo.addPages(document.id, listOf(page)) } }
            val renames = List(12) { i -> async { repo.rename(document.id, "Title $i") } }
            val moves = List(12) { i -> async { repo.movePage(document.id, 0, i % 4) } }
            (adds + renames + moves).awaitAll()
        }
        val current = repo.documents.value.single()
        assertEquals(16, current.pages.size)
        assertEquals(16, current.pages.distinctBy { it.id }.size)
        repo.close()
        val reloaded = quietRepository().documents.first { it.isNotEmpty() }.single()
        assertEquals(current, reloaded)
    }

    @Test
    fun corruptManifestsAreSkippedAndGoodOnesLoad() = blocking {
        val first = quietRepository()
        val good = first.createDocument(listOf(capture(1)))
        val partial = first.createDocument(listOf(capture(2)))
        val garbage = first.createDocument(listOf(capture(3)))
        val empty = first.createDocument(listOf(capture(4)))
        val noManifest = first.createDocument(listOf(capture(5)))
        first.close()

        val manifest = { id: String -> File(documentsRoot, "$id/manifest.json") }
        manifest(partial.id).writeText(manifest(partial.id).readText().take(40))
        manifest(garbage.id).writeBytes(ByteArray(512) { (it * 7).toByte() })
        manifest(empty.id).writeText("")
        manifest(noManifest.id).delete()
        File(documentsRoot, "stray-file").writeText("not a document")
        File(documentsRoot, "..bad name").mkdirs()
        // Left by a crash in the middle of a create or a delete.
        File(documentsRoot, ".new-abc/pages").mkdirs()
        File(documentsRoot, ".trash-abc/pages").mkdirs()

        val second = quietRepository()
        val documents = second.documents.first { it.isNotEmpty() }
        assertEquals(listOf(good.id), documents.map { it.id })
        assertFalse(File(documentsRoot, ".new-abc").exists())
        assertFalse(File(documentsRoot, ".trash-abc").exists())
        assertTrue("Unreadable documents stay on disk, in case they can be saved", File(documentsRoot, partial.id).exists())
    }

    @Test
    fun renderIsCachedUntilTheEditChanges() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)))
        val pageId = document.pages.single().id

        val first = repo.renderedFile(document.id, pageId)
        val firstThumb = repo.thumbnailFile(document.id, pageId)
        assertTrue(first.length() > 0)
        val (width, height) = bounds(firstThumb)
        assertEquals(512, max(width, height))
        val renderTime = first.lastModified()
        val firstBytes = first.readBytes()
        val firstThumbBytes = firstThumb.readBytes()
        delay(1100)

        assertEquals(renderTime, repo.renderedFile(document.id, pageId).lastModified())

        repo.updatePage(document.id, pageId, document.pages.single().edit.copy(rotation = Rotation.CW90))
        val rotated = repo.renderedFile(document.id, pageId)
        assertNotEquals(renderTime, rotated.lastModified())
        assertFalse(firstBytes.contentEquals(rotated.readBytes()))
        val (rw, rh) = bounds(rotated)
        assertEquals("Rotation swaps the sides", height > width, rw > rh)
        assertFalse(firstThumbBytes.contentEquals(repo.thumbnailFile(document.id, pageId).readBytes()))

        val time = rotated.lastModified()
        delay(1100)
        repo.updatePage(document.id, pageId, repo.documents.value.single().pages.single().edit.copy(filter = PageFilter.GREY))
        assertNotEquals(time, repo.renderedFile(document.id, pageId).lastModified())
    }

    @Test
    fun aDeletedRenderOrDamagedStateIsRegenerated() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)))
        val pageId = document.pages.single().id
        val render = repo.renderedFile(document.id, pageId)
        render.delete()
        assertTrue(repo.renderedFile(document.id, pageId).length() > 0)
        File(render.parentFile, "$pageId.state").writeText("x")
        assertTrue(repo.renderedFile(document.id, pageId).length() > 0)
    }

    @Test
    fun aBadCropStillRenders() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)))
        val page = document.pages.single()
        val concave = Quad(Point(0f, 0f), Point(1f, 0f), Point(0.5f, 0.2f), Point(0f, 1f))
        val counterClockwise = Quad(Point(0f, 0f), Point(0f, 1f), Point(1f, 1f), Point(1f, 0f))
        val bowTie = Quad(Point(0f, 0f), Point(1f, 1f), Point(1f, 0f), Point(0f, 1f))
        for (quad in listOf(concave, counterClockwise, bowTie)) {
            repo.updatePage(document.id, page.id, page.edit.copy(quad = quad))
            val render = repo.renderedFile(document.id, page.id)
            assertTrue(render.length() > 0)
            // Falls back to the whole 3:4 image, and the export path takes the same route.
            val (width, height) = bounds(render)
            assertEquals(3f / 4f, width.toFloat() / height, 0.01f)
            assertTrue(uriBytes(repo.exportPdfForSharing(document.id, PdfQuality.HIGH)).isNotEmpty())
        }
    }

    @Test
    fun aMissingOriginalIsAnExceptionNotACrash() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)))
        val pageId = document.pages.single().id
        repo.originalFile(document.id, pageId).writeBytes(ByteArray(100))
        assertThrows(IOException::class.java) { runBlocking { repo.renderedFile(document.id, pageId) } }
    }

    @Test
    fun retakeReplacesTheOriginalAndItsResults() = blocking {
        val repo = repository()
        val document = repo.createDocument(listOf(capture(1)))
        val pageId = document.pages.single().id
        repo.awaitOcrIdle()
        awaitTrue("first OCR") { repo.ocr(document.id, pageId) != null }
        val before = repo.renderedFile(document.id, pageId).readBytes()

        val retake = capture(2, 1000, 1400)
        val updated = repo.replacePageImage(document.id, pageId, retake)
        assertEquals(1000, updated.pages.single().widthPx)
        assertFalse(File(retake.imagePath).exists())
        assertFalse(before.contentEquals(repo.renderedFile(document.id, pageId).readBytes()))
        awaitTrue("OCR after the retake") { recognised.get() >= 2 && repo.ocr(document.id, pageId) != null }
    }

    @Test
    fun ocrRunsInTheBackgroundAndSearchFindsIt() = blocking {
        val repo = repository()
        val document = repo.createDocument(List(3) { capture(it.toLong()) }, title = "Tax papers")
        repo.awaitOcrIdle()
        awaitTrue("all pages") { recognised.get() == 3 }
        val pageId = document.pages[0].id
        assertEquals(TestPages.SAMPLE_OCR, repo.ocr(document.id, pageId))

        // Spelling variants the user might type, against the text "الفاتورة الضريبية".
        for (query in listOf("الفاتوره", "الضريبيه", "الفَاتُورَة", "INVOICE", "12345", "number invoice")) {
            val hits = repo.search(query)
            assertEquals(query, 3, hits.size)
            assertEquals(pageId, hits[0].pageId)
            assertEquals(document.id, hits[0].documentId)
        }
        assertTrue(repo.search("الفاتوره")[0].snippet, repo.search("الفاتوره")[0].snippet.contains("الفاتورة"))
        assertEquals("Tax papers", repo.search("papers").single().snippet)
        assertTrue(repo.search("nothing like this").isEmpty())
        assertTrue(repo.search("   ").isEmpty())
    }

    @Test
    fun searchIndexIsRebuiltAfterARestart() = blocking {
        val first = repository()
        val document = first.createDocument(listOf(capture(1)))
        awaitTrue("OCR") { first.ocr(document.id, document.pages[0].id) != null }
        first.close()
        val second = quietRepository()
        second.documents.first { it.isNotEmpty() }
        assertEquals(1, second.search("الضريبية").size)
    }

    @Test
    fun editsThatMoveTextInvalidateOcrAndOthersDont() = blocking {
        val repo = repository()
        val document = repo.createDocument(listOf(capture(1)))
        val page = document.pages.single()
        awaitTrue("OCR") { repo.ocr(document.id, page.id) != null }
        assertEquals(1, recognised.get())

        repo.updatePage(document.id, page.id, page.edit.copy(filter = PageFilter.GREY))
        repo.awaitOcrIdle()
        assertEquals("Same text, same boxes", 1, recognised.get())
        assertNotNull(repo.ocr(document.id, page.id))

        repo.updatePage(document.id, page.id, page.edit.copy(filter = PageFilter.BW))
        awaitTrue("OCR after BW") { recognised.get() == 2 && repo.ocr(document.id, page.id) != null }

        repo.updatePage(document.id, page.id, page.edit.copy(rotation = Rotation.CW180, filter = PageFilter.BW))
        assertNull("Old boxes are wrong now", repo.ocr(document.id, page.id))
        assertTrue(repo.search("Invoice").isEmpty())
        awaitTrue("OCR after rotation") { recognised.get() == 3 && repo.ocr(document.id, page.id) != null }
        assertEquals(1, repo.search("Invoice").size)

        val cropped = page.edit.copy(rotation = Rotation.CW180, filter = PageFilter.BW, quad = Quad.FULL)
        repo.updatePage(document.id, page.id, cropped)
        assertNull(repo.ocr(document.id, page.id))
        awaitTrue("OCR after crop") { recognised.get() == 4 }
    }

    @Test
    fun aFailingPageDoesntBlockOthersAndIsRetriedOnlyAFewTimes() = blocking {
        val failingPage = arrayOfNulls<String>(1)
        val attempts = AtomicInteger(0)
        val engine = {
            FakeEngine(failWhen = { path ->
                val failing = failingPage[0]?.let { path.contains(it) } == true
                if (failing) attempts.incrementAndGet()
                failing
            })
        }
        var repo = repository(engine)
        val document = repo.createDocument(List(3) { capture(it.toLong()) })
        // The first page may slip through before this is set, so pick the last.
        failingPage[0] = document.pages[2].id
        repo.awaitOcrIdle()
        awaitTrue("other pages") { recognised.get() >= 2 }
        awaitTrue("the attempt") { attempts.get() >= 1 }
        assertNotNull(repo.ocr(document.id, document.pages[0].id))
        assertNotNull(repo.ocr(document.id, document.pages[1].id))
        assertNull(repo.ocr(document.id, document.pages[2].id))
        repo.close()

        // Every restart derives the pending page again, until the limit.
        repeat(4) {
            repo = repository(engine)
            repo.documents.first { it.isNotEmpty() }
            delay(200)
            repo.awaitOcrIdle()
            repo.close()
        }
        assertEquals(3, attempts.get())
    }

    @Test
    fun pendingOcrSurvivesARestart() = blocking {
        val first = quietRepository()
        val document = first.createDocument(List(2) { capture(it.toLong()) })
        first.close()

        val second = repository()
        second.documents.first { it.isNotEmpty() }
        awaitTrue("OCR after the restart") {
            second.ocr(document.id, document.pages[0].id) != null && second.ocr(document.id, document.pages[1].id) != null
        }
        assertEquals(2, recognised.get())
        second.awaitOcrIdle()
    }

    @Test
    fun theEngineIsLazyAndReleasedWhenIdle() = blocking {
        val created = AtomicInteger(0)
        val repo = repository(engine = {
            created.incrementAndGet()
            FakeEngine()
        }, idleMillis = 300)
        delay(500)
        assertEquals("No pages, no engine", 0, created.get())
        val document = repo.createDocument(listOf(capture(1)))
        awaitTrue("OCR") { repo.ocr(document.id, document.pages[0].id) != null }
        assertEquals(1, created.get())
        awaitTrue("release") { enginesClosed.get() == 1 }
    }

    @Test
    fun anEditDuringRecognitionDiscardsTheResult() = blocking {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val repo = repository(engine = {
            object : OcrEngine {
                override suspend fun recognize(imagePath: String): OcrPage {
                    entered.complete(Unit)
                    release.await()
                    return TestPages.SAMPLE_OCR
                }

                override fun close() = Unit
            }
        })
        val document = repo.createDocument(listOf(capture(1)))
        val page = document.pages.single()
        entered.await()
        repo.updatePage(document.id, page.id, page.edit.copy(rotation = Rotation.CW90))
        release.complete(Unit)
        delay(100)
        val edited = repo.documents.value.single().pages.single()
        assertEquals(Rotation.CW90, edited.edit.rotation)
        // Queued again by the edit, this time stored against the new geometry.
        awaitTrue("the second run") { repo.ocr(document.id, page.id) != null }
    }

    @Test
    fun exportWorksWithoutWaitingForOcrAndBeforeAnyRender() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(List(3) { capture(it.toLong()) }, title = "مستند: 1/2")
        val uri = repo.exportPdfForSharing(document.id)
        assertEquals("${context.packageName}.files", uri.authority)
        assertTrue(uri.toString(), uri.toString().endsWith(".pdf"))
        assertTrue(uri.lastPathSegment, uri.lastPathSegment!!.endsWith("مستند- 1-2.pdf"))
        val bytes = uriBytes(uri)
        val text = latin1(bytes)
        assertTrue(text.startsWith("%PDF-"))
        assertTrue(text.trimEnd().endsWith("%%EOF"))
        assertFalse("No OCR yet, so no font", text.contains("GlyphLessFont"))
        assertEquals(3, openPdf(bytes) { it.pageCount })
    }

    @Test
    fun exportsAreIndependentAndOldOnesGetCleanedUp() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)), title = "Same name")
        val a = repo.exportPdfForSharing(document.id)
        val b = repo.exportPdfForSharing(document.id)
        assertNotEquals(a, b)
        assertTrue(uriBytes(a).isNotEmpty() && uriBytes(b).isNotEmpty())

        val share = File(context.cacheDir, "share")
        val old = share.listFiles()!!.first()
        old.setLastModified(System.currentTimeMillis() - 3L * 24 * 3600 * 1000)
        repo.exportPdfForSharing(document.id)
        assertFalse("Files older than a day go", old.exists())
    }

    @Test
    fun bwPagesBecomeG4AndOthersStayJpeg() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(List(2) { capture(it.toLong(), 2000, 2800) })
        val bw = document.pages[0]
        val colour = document.pages[1]
        repo.updatePage(document.id, bw.id, bw.edit.copy(filter = PageFilter.BW))
        repo.updatePage(document.id, colour.id, colour.edit.copy(filter = PageFilter.COLOR))

        val bytes = keep(repo.exportPdfForSharing(document.id), "bw_and_colour.pdf")
        val text = latin1(bytes)
        assertTrue(text.contains("/CCITTFaxDecode"))
        assertTrue(text.contains("/K -1"))
        assertTrue(text.contains("/DCTDecode"))
        openPdf(bytes) { pdf ->
            assertEquals(2, pdf.pageCount)
            val page = pdf.openPage(0)
            val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            page.close()
            // Binarised text on white: mostly white, with some black, and not inverted.
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val dark = pixels.count { Color.red(it) < 128 }
            assertTrue("Share of dark pixels: ${dark.toFloat() / pixels.size}", dark in (pixels.size / 500)..(pixels.size / 3))
        }
    }

    @Test
    fun aDamagedRenderIsRebuiltDuringExport() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)))
        val page = document.pages.single()
        val render = repo.renderedFile(document.id, page.id)
        render.writeBytes(ByteArray(64))
        val bytes = uriBytes(repo.exportPdfForSharing(document.id))
        assertEquals(1, openPdf(bytes) { it.pageCount })
    }

    @Test
    fun exportHasASearchableTextLayerOnThePhoneItself() = blocking {
        val repo = repository()
        val document = repo.createDocument(listOf(capture(1)), title = "Text layer")
        awaitTrue("OCR") { repo.ocr(document.id, document.pages[0].id) != null }
        val bytes = keep(repo.exportPdfForSharing(document.id), "text_layer_fake_ocr.pdf")
        assertTrue(latin1(bytes).contains("GlyphLessFont"))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            openPdf(bytes) { pdf ->
                val page = pdf.openPage(0)
                val text = page.textContents.joinToString("\n") { it.text }
                report("android PdfRenderer text: $text")
                for (word in listOf("Invoice", "12345", "الفاتورة", "الضريبية", "مدفوعة", "نموذج", "PDF", "الجديد")) {
                    assertTrue("$word in: $text", text.contains(word))
                    assertTrue("$word not found by search", page.searchText(word).isNotEmpty())
                }
                page.close()
            }
        }
    }

    @Test
    fun savesToDownloadsAndToAPickedFile() = blocking {
        val repo = quietRepository()
        val document = repo.createDocument(listOf(capture(1)), title = "Waraqa test delete me")
        val uri = repo.savePdfToDownloads(document.id)
        try {
            assertTrue(latin1(uriBytes(uri)).startsWith("%PDF-"))
            val projection = arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.IS_PENDING)
            context.contentResolver.query(uri, projection, null, null, null)!!.use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.getString(0), cursor.getString(0).startsWith("Waraqa test delete me"))
                assertEquals("Visible once finished", 0, cursor.getInt(1))
            }
        } finally {
            context.contentResolver.delete(uri, null, null)
        }

        // A longer file already at the target must not leave a tail behind the PDF.
        val picked = File(captures, "picked.pdf")
        picked.writeBytes(ByteArray(20_000_000) { 'x'.code.toByte() })
        repo.writePdf(document.id, Uri.fromFile(picked), PdfQuality.SMALL)
        val text = latin1(picked.readBytes())
        assertTrue(text.startsWith("%PDF-"))
        assertTrue(text.trimEnd().endsWith("%%EOF"))
    }

    @Test
    fun importRespectsExifAndMakesAnUprightJpeg() = blocking {
        val repo = quietRepository()
        val source = File(captures, "exif.jpg")
        // Landscape pixels flagged "rotate 90" are a portrait picture.
        val bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val red = IntArray(100 * 100) { Color.RED }
        bitmap.setPixels(red, 0, 100, 0, 0, 100, 100) // Red in the top-left of the pixels, so top-right when upright.
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        ExifInterface(source.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }

        val page = repo.importImage(Uri.fromFile(source))
        assertEquals(600, page.widthPx)
        assertEquals(800, page.heightPx)
        assertEquals(600 to 800, bounds(File(page.imagePath)))
        assertTrue("The source is the user's", source.exists())
        val upright = BitmapFactory.decodeFile(page.imagePath)
        assertTrue(Color.red(upright.getPixel(550, 50)) > 200 && Color.green(upright.getPixel(550, 50)) < 80)
        assertTrue(Color.green(upright.getPixel(50, 50)) > 200)
        upright.recycle()

        val document = repo.createDocument(listOf(page))
        assertEquals(600, document.pages[0].widthPx)
    }

    @Test
    fun importDetectsThePageOutline() = blocking {
        val repo = quietRepository()
        val source = File(captures, "desk.jpg")
        TestPages.write(source, 3, 1500, 2000)
        val page = repo.importImage(Uri.fromFile(source))
        val quad = page.detectedQuad
        assertNotNull("The sheet on the desk should be found", quad)
        assertEquals(TestPages.SHEET.topLeft.x, quad!!.topLeft.x, 0.05f)
        assertEquals(TestPages.SHEET.bottomRight.y, quad.bottomRight.y, 0.05f)
    }

    @Test
    fun importDownscalesAbsurdImagesAndFlattensTransparency() = blocking {
        val repo = quietRepository()
        val source = File(captures, "huge.png")
        val huge = Bitmap.createBitmap(6000, 5000, Bitmap.Config.ARGB_8888)
        huge.eraseColor(Color.TRANSPARENT)
        source.outputStream().use { huge.compress(Bitmap.CompressFormat.PNG, 0, it) }
        huge.recycle()

        val page = repo.importImage(Uri.fromFile(source))
        val pixels = page.widthPx.toLong() * page.heightPx
        assertTrue("$pixels pixels", pixels in 15_000_000..16_100_000)
        assertEquals(6f / 5f, page.widthPx.toFloat() / page.heightPx, 0.01f)
        val sample = BitmapFactory.Options().apply { inSampleSize = 16 }
        val decoded = BitmapFactory.decodeFile(page.imagePath, sample)
        assertEquals("Transparency becomes white, not black", 255, Color.red(decoded.getPixel(5, 5)))
        decoded.recycle()
    }

    @Test
    fun importRejectsThingsThatArentImages() = blocking {
        val repo = quietRepository()
        val text = File(captures, "notes.jpg").apply { writeText("This is not a picture at all") }
        val error = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.importImage(Uri.fromFile(text)) }
        }
        assertTrue(error.message, error.message!!.contains("image"))
        val empty = File(captures, "empty.png").apply { writeBytes(ByteArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.importImage(Uri.fromFile(empty)) } }
    }

    @Test
    fun theDefaultTitleIsLocalised() = blocking {
        val repo = quietRepository()
        val title = repo.createDocument(listOf(capture(1))).title
        val date = Naming.localizedDateTime(System.currentTimeMillis())
        assertTrue("$title should hold the year of $date", title.contains(date.take(2)))
    }

    /** Numbers for the report. The asserts are the targets in ARCHITECTURE.md. */
    @Test
    fun measureTenPageExports() = blocking {
        val repo = quietRepository()
        val pages = List(10) { capture(100L + it, 3000, 4000) }
        val originals = pages.sumOf { File(it.imagePath).length() }
        report("originals: 10 pages, 12 MP, ${originals / 1024} KB")
        val document = repo.createDocument(pages)
        val id = document.id

        document.pages.forEach { page -> repo.updatePage(id, page.id, page.edit.copy(filter = PageFilter.COLOR)) }
        var start = System.nanoTime()
        val rendered = withContext(Dispatchers.Default) {
            repo.documents.value.single().pages.map { async { repo.renderedFile(id, it.id) } }.awaitAll()
        }
        report("first render, COLOR, concurrency 2: ${(System.nanoTime() - start) / 1_000_000} ms total, ${rendered.sumOf { it.length() } / 1024} KB")

        for (quality in PdfQuality.entries) {
            start = System.nanoTime()
            val uri = repo.exportPdfForSharing(id, quality)
            val firstMs = (System.nanoTime() - start) / 1_000_000
            start = System.nanoTime()
            val again = repo.exportPdfForSharing(id, quality)
            val againMs = (System.nanoTime() - start) / 1_000_000
            val bytes = keep(uri, "ten_pages_${quality.name.lowercase()}.pdf")
            assertEquals(10, openPdf(bytes) { it.pageCount })
            report("$quality COLOR: first ${firstMs} ms, cached ${againMs} ms, ${bytes.size / 1024} KB")
            assertEquals(bytes.size, uriBytes(again).size)
            if (quality == PdfQuality.BALANCED) assertTrue("Target is under 1 s, took $againMs ms", againMs < 1000)
        }

        repo.documents.value.single().pages.forEach { page -> repo.updatePage(id, page.id, page.edit.copy(filter = PageFilter.BW)) }
        for (quality in PdfQuality.entries) {
            start = System.nanoTime()
            val uri = repo.exportPdfForSharing(id, quality)
            val firstMs = (System.nanoTime() - start) / 1_000_000
            start = System.nanoTime()
            repo.exportPdfForSharing(id, quality)
            val againMs = (System.nanoTime() - start) / 1_000_000
            val bytes = keep(uri, "ten_pages_bw_${quality.name.lowercase()}.pdf")
            report("$quality BW: first ${firstMs} ms, cached ${againMs} ms, ${bytes.size / 1024} KB")
        }
    }

    @Test
    fun measureLibraryScanWith500Documents() = blocking {
        val template = Document("template", "Sample", 1L, 2L, List(5) { i ->
            app.waraqa.core.Page("page$i", 3000, 4000, PageEdit(TestPages.SHEET))
        })
        val ids = List(500) { "doc$it" }
        ids.forEachIndexed { i, id ->
            val dir = File(documentsRoot, id)
            listOf("pages", "render", "thumb", "ocr").forEach { File(dir, it).mkdirs() }
            File(dir, "manifest.json").writeText(ManifestCodec.encode(template.copy(id = id, title = "Doc $i", updatedAtMillis = i.toLong())))
            repeat(5) { p -> File(dir, "ocr/page$p.json").writeText("{}") }
        }
        val start = System.nanoTime()
        val repo = quietRepository()
        val documents = repo.documents.first { it.isNotEmpty() }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(500, documents.size)
        assertEquals("doc499", documents[0].id)
        report("library scan: 500 documents, 5 pages each: $ms ms")
        assertTrue("Scan took $ms ms", ms < 1000)
    }

    /** Real OCR on a real render, all the way to a searchable PDF. Needs the :ocr module's models. */
    @Test
    fun endToEndWithTheRealEngine() = blocking {
        val repo = DocumentRepository(context).also { repositories += it }
        val document = repo.createDocument(listOf(capture(7, 3000, 4000), capture(8, 3000, 4000)), title = "End to end")
        val start = System.nanoTime()
        awaitTrue("OCR") {
            document.pages.all { repo.ocr(document.id, it.id) != null }
        }
        report("real OCR: 2 pages in ${(System.nanoTime() - start) / 1_000_000} ms including renders")
        val text = repo.ocr(document.id, document.pages[0].id)!!.plainText()
        report("real OCR text starts: ${text.take(300).replace('\n', ' ')}")
        assertTrue("Empty OCR result", text.isNotBlank())

        val bytes = keep(repo.exportPdfForSharing(document.id), "real_ocr.pdf")
        assertTrue(latin1(bytes).contains("GlyphLessFont"))
        assertTrue(repo.search("invoice").isNotEmpty())
        assertTrue("Arabic search found nothing in: $text", repo.search("الفاتوره").isNotEmpty())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            openPdf(bytes) { pdf ->
                val page = pdf.openPage(0)
                assertTrue(page.searchText("Invoice").isNotEmpty())
                page.close()
            }
        }
    }

    private fun <T> openPdf(bytes: ByteArray, block: (PdfRenderer) -> T): T {
        val file = File(captures, "check-${System.nanoTime()}.pdf")
        file.writeBytes(bytes)
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { return block(it) }
            }
        } finally {
            file.delete()
        }
    }
}
