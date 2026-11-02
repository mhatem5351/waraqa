package app.waraqa.data

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.FileProvider
import app.waraqa.core.CapturedPage
import app.waraqa.core.Document
import app.waraqa.core.OcrEngine
import app.waraqa.core.OcrPage
import app.waraqa.core.Page
import app.waraqa.core.PageEdit
import app.waraqa.core.PageFilter
import app.waraqa.core.Quad
import app.waraqa.core.Rotation
import app.waraqa.ocr.createOcrEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class SearchHit(val documentId: String, val pageId: String, val snippet: String)

/** The state of background text recognition across the library. */
data class OcrProgress(val pendingPages: Int)

enum class PdfQuality { SMALL, BALANCED, HIGH }

/** The single entry point to stored documents. Create one instance per process. All suspend functions are main-safe. */
class DocumentRepository internal constructor(
    context: Context,
    engineFactory: () -> OcrEngine,
    ocrIdleMillis: Long,
    ocrSettleMillis: Long,
) {
    constructor(context: Context) : this(
        context,
        { createOcrEngine(context.applicationContext) },
        ocrIdleMillis = 30_000,
        ocrSettleMillis = 1_500,
    )

    private val appContext: Context = context.applicationContext
    private val layout = Layout(appContext.filesDir, appContext.cacheDir)
    private val renderer = PageRenderer(layout)
    private val importer = ImageImporter(appContext.contentResolver, layout)
    private val searchIndex = SearchIndex(layout)
    private val exporter = PdfExporter(renderer, ::readOcrQuietly)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loaded = CompletableDeferred<Unit>()
    private val documentLocks = ConcurrentHashMap<String, Mutex>()

    private val documentsState = MutableStateFlow<List<Document>>(emptyList())
    private val ocrProgressState = MutableStateFlow(OcrProgress(0))
    private val isLoadedState = MutableStateFlow(false)

    private val ocrQueue = OcrQueue(
        engineFactory = engineFactory,
        idleMillis = ocrIdleMillis,
        settleMillis = ocrSettleMillis,
        onFailure = { ref, error -> Log.w(TAG, "OCR failed for ${ref?.pageId ?: "engine"}", error) },
        process = ::recognizeAndStore,
    )

    /** All documents, most recently updated first. */
    val documents: StateFlow<List<Document>> = documentsState.asStateFlow()
    val ocrProgress: StateFlow<OcrProgress> = ocrProgressState.asStateFlow()

    /** False until the library has been read from disk, so that an empty [documents] can be told from a loading one. */
    val isLoaded: StateFlow<Boolean> = isLoadedState.asStateFlow()

    init {
        scope.launch {
            try {
                documentsState.value = loadAll()
            } catch (e: Exception) {
                Log.e(TAG, "Can't read the library", e)
            } finally {
                loaded.complete(Unit)
                isLoadedState.value = true
            }
            // After the list is up, at leisure: the app is usable before any of this finishes.
            cleanUpCaches()
            enqueuePendingOcr(documentsState.value)
        }
        scope.launch {
            ocrQueue.pending.collect { pending -> ocrProgressState.value = OcrProgress(pending) }
        }
    }

    suspend fun createDocument(pages: List<CapturedPage>, title: String? = null): Document = io {
        require(pages.isNotEmpty()) { "A document needs at least one page" }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        // Built aside and renamed into place, so a crash halfway leaves nothing a scan would mistake for a document.
        val staging = File(layout.documentsRoot, Layout.NEW_PREFIX + id)
        val moved = ArrayList<Pair<File, File>>(pages.size)
        val document = try {
            layout.createDocumentDirs(staging)
            val newPages = pages.map { adopt(it, File(staging, "pages"), moved) }
            val document = Document(id, title?.trim()?.ifEmpty { null } ?: defaultTitle(now), now, now, newPages)
            Files.writeAtomically(File(staging, Layout.MANIFEST), ManifestCodec.encode(document), durable = true)
            if (!staging.renameTo(layout.documentDir(id))) throw IOException("Can't publish document $id")
            document
        } catch (e: Throwable) {
            undoMoves(moved)
            staging.deleteRecursively()
            throw e
        }
        publish(document)
        ocrQueue.enqueue(document.pages.map { PageRef(id, it.id) })
        document
    }

    suspend fun addPages(documentId: String, pages: List<CapturedPage>): Document = mutate(documentId) { current ->
        val pagesDir = File(layout.documentDir(documentId), "pages")
        val moved = ArrayList<Pair<File, File>>(pages.size)
        val updated = try {
            val newPages = pages.map { adopt(it, pagesDir, moved) }
            save(current.copy(pages = current.pages + newPages, updatedAtMillis = System.currentTimeMillis()))
        } catch (e: Throwable) {
            undoMoves(moved)
            throw e
        }
        ocrQueue.enqueue(updated.pages.takeLast(pages.size).map { PageRef(documentId, it.id) })
        updated
    }

    suspend fun replacePageImage(documentId: String, pageId: String, page: CapturedPage): Document = mutate(documentId) { current ->
        val old = current.page(pageId)
        val source = File(page.imagePath)
        if (!source.isFile) throw FileNotFoundException("No captured image at ${page.imagePath}")
        val (width, height) = capturedSize(page)
        val original = layout.original(documentId, pageId)
        val incoming = File(original.parentFile, "$pageId.incoming")
        Files.move(source, incoming)
        val replacement = old.copy(
            widthPx = width,
            heightPx = height,
            edit = old.edit.copy(quad = page.detectedQuad ?: Quad.FULL, rotation = Rotation.NONE),
        )
        val updated = try {
            save(current.withPage(replacement))
        } catch (e: Throwable) {
            Files.move(incoming, source)
            throw e
        }
        // The renderer and OCR key on the original's size and time, but retake must never reuse results by chance.
        forgetOcr(documentId, pageId)
        renderer.invalidate(documentId, pageId)
        if (!incoming.renameTo(original)) throw IOException("Can't replace $original")
        ocrQueue.enqueue(listOf(PageRef(documentId, pageId)))
        updated
    }

    suspend fun updatePage(documentId: String, pageId: String, edit: PageEdit): Document = mutate(documentId) { current ->
        val old = current.page(pageId)
        if (old.edit == edit) return@mutate current
        val replacement = old.copy(edit = edit)
        val invalidatesOcr = ocrKey(documentId, old) != ocrKey(documentId, replacement)
        // Before the manifest: a crash in between costs one OCR run, never a wrong text layer.
        if (invalidatesOcr) forgetOcr(documentId, pageId)
        try {
            save(current.withPage(replacement))
        } finally {
            // Also when the save failed, because the old result is gone either way.
            if (invalidatesOcr) ocrQueue.enqueue(listOf(PageRef(documentId, pageId)))
        }
    }

    /** Applies [change] to every page and writes the manifest once, so "apply to all" costs one save however long the document is. */
    suspend fun updatePages(documentId: String, change: (PageEdit) -> PageEdit): Document = mutate(documentId) { current ->
        val updatedPages = current.pages.map { it.copy(edit = change(it.edit)) }
        if (updatedPages == current.pages) return@mutate current
        val stale = current.pages.zip(updatedPages)
            .filter { (old, new) -> ocrKey(documentId, old) != ocrKey(documentId, new) }
            .map { (_, new) -> new.id }
        stale.forEach { forgetOcr(documentId, it) }
        val updated = save(current.copy(pages = updatedPages, updatedAtMillis = System.currentTimeMillis()))
        ocrQueue.enqueue(stale.map { PageRef(documentId, it) })
        updated
    }

    suspend fun deletePage(documentId: String, pageId: String): Document? = io {
        lockFor(documentId).withLock {
            val current = find(documentId)
            current.page(pageId)
            if (current.pages.size == 1) {
                deleteDocument(documentId)
                return@io null
            }
            val updated = save(current.copy(pages = current.pages.filter { it.id != pageId }, updatedAtMillis = System.currentTimeMillis()))
            forget(documentId, pageId)
            layout.original(documentId, pageId).delete()
            updated
        }
    }

    suspend fun movePage(documentId: String, fromIndex: Int, toIndex: Int): Document = mutate(documentId) { current ->
        require(fromIndex in current.pages.indices && toIndex in current.pages.indices) {
            "Move $fromIndex to $toIndex is outside ${current.pages.size} pages"
        }
        if (fromIndex == toIndex) return@mutate current
        val pages = current.pages.toMutableList()
        pages.add(toIndex, pages.removeAt(fromIndex))
        save(current.copy(pages = pages, updatedAtMillis = System.currentTimeMillis()))
    }

    suspend fun rename(documentId: String, title: String): Document = mutate(documentId) { current ->
        val trimmed = title.trim()
        if (trimmed.isEmpty() || trimmed == current.title) return@mutate current
        save(current.copy(title = trimmed, updatedAtMillis = System.currentTimeMillis()))
    }

    suspend fun delete(documentId: String): Unit = io {
        lockFor(documentId).withLock { deleteDocument(documentId) }
        documentLocks.remove(documentId)
    }

    /** The untouched capture, used by the crop screen. */
    fun originalFile(documentId: String, pageId: String): File = layout.original(documentId, pageId)

    /** The processed page, rendered if missing or stale. */
    suspend fun renderedFile(documentId: String, pageId: String): File = io {
        val document = find(documentId)
        renderer.rendered(documentId, document.page(pageId))
    }

    /** A small processed preview, rendered if missing or stale. */
    suspend fun thumbnailFile(documentId: String, pageId: String): File = io {
        val document = find(documentId)
        renderer.thumbnail(documentId, document.page(pageId))
    }

    /** Copies a picked image into the app and detects its page outline. */
    suspend fun importImage(uri: Uri): CapturedPage = withContext(Dispatchers.IO) { importer.import(uri) }

    suspend fun ocr(documentId: String, pageId: String): OcrPage? = io {
        val document = find(documentId)
        readOcrQuietly(document, document.page(pageId))
    }

    suspend fun search(query: String): List<SearchHit> = io {
        searchIndex.search(query, documentsState.value)
    }

    /** A file-size estimate for a PDF at [quality], from the renders already on disk. Never renders anything. */
    suspend fun estimatePdfBytes(documentId: String, quality: PdfQuality): Long = io {
        val document = find(documentId)
        document.pages.sumOf { page -> estimatePageBytes(layout, documentId, page, ExportSpec.of(quality)) } + PDF_OVERHEAD_BYTES
    }

    /** Writes the PDF to the share cache and returns a content URI for a share intent. */
    suspend fun exportPdfForSharing(documentId: String, quality: PdfQuality = PdfQuality.BALANCED): Uri = io {
        val document = find(documentId)
        cleanUpShareFiles()
        // A directory per export keeps the friendly file name without two exports replacing each other.
        val directory = File(layout.shareRoot, UUID.randomUUID().toString())
        if (!directory.mkdirs()) throw IOException("Can't create $directory")
        val file = File(directory, Naming.pdfFileName(document.title))
        try {
            Files.writeAtomically(file) { stream ->
                val buffered = stream.buffered(BUFFER_BYTES)
                exporter.export(document, quality, buffered)
                buffered.flush()
            }
        } catch (e: Throwable) {
            directory.deleteRecursively()
            throw e
        }
        FileProvider.getUriForFile(appContext, "${appContext.packageName}.files", file)
    }

    /** Saves the PDF in the public Downloads folder through MediaStore and returns its URI. */
    suspend fun savePdfToDownloads(documentId: String, quality: PdfQuality = PdfQuality.BALANCED): Uri = io {
        val document = find(documentId)
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, Naming.pdfFileName(document.title))
            put(MediaStore.Downloads.MIME_TYPE, PDF_MIME_TYPE)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Can't create a file in Downloads")
        try {
            writePdfTo(document, uri, quality, "w")
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        uri
    }

    /** Writes the PDF to a location the user picked through the Storage Access Framework. */
    suspend fun writePdf(documentId: String, target: Uri, quality: PdfQuality = PdfQuality.BALANCED): Unit = io {
        // "wt" truncates: otherwise overwriting a longer file would leave its tail after the PDF.
        writePdfTo(find(documentId), target, quality, "wt")
    }

    private suspend fun writePdfTo(document: Document, uri: Uri, quality: PdfQuality, mode: String) {
        val stream = appContext.contentResolver.openOutputStream(uri, mode) ?: throw IOException("Can't open $uri")
        stream.use {
            val buffered = it.buffered(BUFFER_BYTES)
            exporter.export(document, quality, buffered)
            buffered.flush()
        }
    }

    private suspend fun recognizeAndStore(engine: OcrEngine, ref: PageRef) {
        val document = documentsState.value.firstOrNull { it.id == ref.documentId } ?: return
        val page = document.pages.firstOrNull { it.id == ref.pageId } ?: return
        if (layout.ocr(ref.documentId, ref.pageId).exists()) return

        // Counted before running, so a page that kills the process natively can't crash the app on every launch.
        val attemptsFile = layout.ocrAttempts(ref.documentId, ref.pageId)
        val attempts = readAttempts(attemptsFile)
        if (attempts >= MAX_OCR_ATTEMPTS) return
        Files.writeAtomically(attemptsFile, (attempts + 1).toString())

        val key = ocrKey(ref.documentId, page)
        val render = renderer.rendered(ref.documentId, page)
        val result = engine.recognize(render.path)

        lockFor(ref.documentId).withLock {
            // An edit may have landed while recognising. It has queued this page again, so this result is thrown away.
            val current = documentsState.value.firstOrNull { it.id == ref.documentId }
                ?.pages?.firstOrNull { it.id == ref.pageId } ?: return
            if (ocrKey(ref.documentId, current) != key) return
            val plainText = result.plainText()
            Files.writeAtomically(layout.ocrText(ref.documentId, ref.pageId), plainText)
            // The JSON is the marker that the page is done, so it goes last.
            Files.writeAtomically(layout.ocr(ref.documentId, ref.pageId), OcrCodec.encode(key, result))
            attemptsFile.delete()
            searchIndex.put(ref, plainText)
        }
    }

    private fun readOcrQuietly(document: Document, page: Page): OcrPage? {
        val file = layout.ocr(document.id, page.id)
        if (!file.exists()) return null
        return try {
            val stored = OcrCodec.decode(file.readText())
            if (stored.key == ocrKey(document.id, page)) stored.page else null
        } catch (e: Exception) {
            Log.w(TAG, "Dropping unreadable OCR for page ${page.id}", e)
            file.delete()
            ocrQueue.enqueue(listOf(PageRef(document.id, page.id)))
            null
        }
    }

    /**
     * What a recognition result depends on. Crop and rotation move every box. COLOR, GREY and AUTO show the same text,
     * so switching between them keeps the result, while BW and ORIGINAL can read differently and run again.
     */
    private fun ocrKey(documentId: String, page: Page): String {
        val original = layout.original(documentId, page.id)
        val quad = page.edit.quad.corners().joinToString(",") { "${it.x.toRawBits()},${it.y.toRawBits()}" }
        val toneClass = when (page.edit.filter) {
            PageFilter.BW -> "bw"
            PageFilter.ORIGINAL -> "original"
            PageFilter.AUTO, PageFilter.COLOR, PageFilter.GREY -> "tone"
        }
        return Hashing.hash("${original.length()}|${original.lastModified()}|$quad|${page.edit.rotation}|$toneClass")
    }

    private fun forgetOcr(documentId: String, pageId: String) {
        Files.deleteAll(
            layout.ocr(documentId, pageId),
            layout.ocrText(documentId, pageId),
            layout.ocrAttempts(documentId, pageId),
        )
        searchIndex.remove(PageRef(documentId, pageId))
    }

    private fun forget(documentId: String, pageId: String) {
        val ref = PageRef(documentId, pageId)
        ocrQueue.remove { it == ref }
        forgetOcr(documentId, pageId)
        renderer.invalidate(documentId, pageId)
    }

    private fun deleteDocument(documentId: String) {
        find(documentId)
        // The rename is the delete. A crash during the slow part leaves trash that the next start clears.
        val trash = File(layout.documentsRoot, Layout.TRASH_PREFIX + documentId)
        if (!layout.documentDir(documentId).renameTo(trash)) throw IOException("Can't delete document $documentId")
        ocrQueue.remove { it.documentId == documentId }
        searchIndex.removeDocument(documentId)
        documentsState.update { list -> list.filter { it.id != documentId } }
        trash.deleteRecursively()
    }

    private fun enqueuePendingOcr(documents: List<Document>) {
        val pending = ArrayList<PageRef>()
        for (document in documents) {
            val names = File(layout.documentDir(document.id), "ocr").list()?.toHashSet() ?: emptySet()
            for (page in document.pages) {
                if ("${page.id}.json" in names) continue
                val gaveUp = "${page.id}.attempts" in names &&
                    readAttempts(layout.ocrAttempts(document.id, page.id)) >= MAX_OCR_ATTEMPTS
                if (!gaveUp) pending += PageRef(document.id, page.id)
            }
        }
        ocrQueue.enqueue(pending)
    }

    private fun readAttempts(file: File): Int =
        try {
            file.readText().trim().toInt()
        } catch (_: Exception) {
            0
        }

    private suspend fun loadAll(): List<Document> {
        val names = layout.documentsRoot.list() ?: return emptyList()
        val parallel = Dispatchers.IO.limitedParallelism(4)
        val documents = coroutineScope {
            names.map { name ->
                async(parallel) {
                    if (name.startsWith(Layout.NEW_PREFIX) || name.startsWith(Layout.TRASH_PREFIX)) {
                        File(layout.documentsRoot, name).deleteRecursively()
                        null
                    } else {
                        loadOne(name)
                    }
                }
            }.awaitAll()
        }
        return documents.filterNotNull().sortedByDescending { it.updatedAtMillis }
    }

    /** Never throws: one bad document must not cost the user their library. */
    private fun loadOne(name: String): Document? {
        if (!Ids.isValid(name)) {
            Log.w(TAG, "Skipping unexpected entry $name in the library")
            return null
        }
        return try {
            ManifestCodec.decode(layout.manifest(name).readText(), name)
        } catch (e: Exception) {
            Log.e(TAG, "Skipping document $name: its manifest is unreadable", e)
            null
        }
    }

    private fun cleanUpCaches() {
        val cutoff = System.currentTimeMillis() - CACHE_FILE_MAX_AGE_MILLIS
        importer.deleteAbandoned(cutoff)
        cleanUpShareFiles()
    }

    /** Receiving apps usually copy right away, but a mail draft may read later, so files stay for a day. */
    private fun cleanUpShareFiles() {
        val cutoff = System.currentTimeMillis() - CACHE_FILE_MAX_AGE_MILLIS
        layout.shareRoot.listFiles()?.forEach { entry ->
            if (entry.lastModified() < cutoff) entry.deleteRecursively()
        }
    }

    private fun adopt(page: CapturedPage, pagesDir: File, moved: MutableList<Pair<File, File>>): Page {
        val source = File(page.imagePath)
        if (!source.isFile) throw FileNotFoundException("No captured image at ${page.imagePath}")
        val (width, height) = capturedSize(page)
        val id = UUID.randomUUID().toString()
        val target = File(pagesDir, "$id.jpg")
        Files.move(source, target)
        moved += source to target
        return Page(id, width, height, PageEdit(quad = page.detectedQuad ?: Quad.FULL))
    }

    private fun capturedSize(page: CapturedPage): Pair<Int, Int> {
        if (page.widthPx > 0 && page.heightPx > 0) return page.widthPx to page.heightPx
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(page.imagePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Not a readable image: ${page.imagePath}")
        return options.outWidth to options.outHeight
    }

    /** The captured files stay the caller's after a failure. */
    private fun undoMoves(moved: List<Pair<File, File>>) {
        moved.forEach { (source, target) ->
            try {
                Files.move(target, source)
            } catch (e: Exception) {
                Log.w(TAG, "Can't return $target", e)
            }
        }
    }

    private fun defaultTitle(millis: Long): String =
        appContext.getString(R.string.data_default_document_title, Naming.localizedDateTime(millis))

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        loaded.await()
        block()
    }

    private suspend fun mutate(documentId: String, block: suspend (Document) -> Document): Document = io {
        lockFor(documentId).withLock { block(find(documentId)) }
    }

    private fun lockFor(documentId: String): Mutex = documentLocks.computeIfAbsent(documentId) { Mutex() }

    private fun find(documentId: String): Document =
        documentsState.value.firstOrNull { it.id == documentId }
            ?: throw NoSuchElementException("No document $documentId")

    private fun Document.page(pageId: String): Page =
        pages.firstOrNull { it.id == pageId } ?: throw NoSuchElementException("No page $pageId in document $id")

    private fun Document.withPage(page: Page): Document = copy(
        pages = pages.map { if (it.id == page.id) page else it },
        updatedAtMillis = System.currentTimeMillis(),
    )

    private fun save(document: Document): Document {
        Files.writeAtomically(layout.manifest(document.id), ManifestCodec.encode(document), durable = true)
        publish(document)
        return document
    }

    private fun publish(document: Document) {
        documentsState.update { list ->
            (list.filter { it.id != document.id } + document).sortedByDescending { it.updatedAtMillis }
        }
    }

    /** For tests: stops background work. Production keeps one instance for the life of the process. */
    internal fun close() {
        ocrQueue.close()
        scope.cancel()
    }

    private companion object {
        const val TAG = "DocumentRepository"
        const val PDF_MIME_TYPE = "application/pdf"
        const val BUFFER_BYTES = 64 * 1024
        const val MAX_OCR_ATTEMPTS = 3
        const val CACHE_FILE_MAX_AGE_MILLIS = 24L * 60 * 60 * 1000
    }
}
