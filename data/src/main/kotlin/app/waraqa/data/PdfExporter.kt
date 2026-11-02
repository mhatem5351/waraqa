package app.waraqa.data

import android.util.Log
import app.waraqa.core.Document
import app.waraqa.core.OcrPage
import app.waraqa.core.Page
import app.waraqa.pdf.JpegHeader
import app.waraqa.pdf.PdfImage
import app.waraqa.pdf.PdfMetadata
import app.waraqa.pdf.PdfPage
import app.waraqa.pdf.PdfWriter
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.OutputStream

/** Writes a document as a PDF, one page in memory at a time. Pages without OCR yet simply get no text layer. */
internal class PdfExporter(
    private val renderer: PageRenderer,
    private val readOcr: (Document, Page) -> OcrPage?,
) {
    suspend fun export(document: Document, quality: PdfQuality, output: OutputStream) {
        val spec = ExportSpec.of(quality)
        // Missing renders are built ahead of time. The renderer's own limit keeps this to two at a time.
        coroutineScope {
            document.pages.map { page -> async { renderer.exportSource(document.id, page, spec) } }.awaitAll()
        }
        PdfWriter(output, PdfMetadata(document.title, document.createdAtMillis)).use { writer ->
            for (page in document.pages) {
                currentCoroutineContext().ensureActive()
                val image = loadImage(document, page, spec)
                val (width, height) = when (image) {
                    is PdfImage.Jpeg -> Sizing.pageSizePoints(image.widthPx, image.heightPx)
                    is PdfImage.Binary -> Sizing.pageSizePoints(image.image.width, image.image.height)
                }
                writer.addPage(PdfPage(image, width, height, readOcr(document, page)))
            }
        }
    }

    /** Render files are disposable, so one that turns out to be damaged is rebuilt once before giving up. */
    private suspend fun loadImage(document: Document, page: Page, spec: ExportSpec): PdfImage {
        try {
            return read(renderer.exportSource(document.id, page, spec))
        } catch (e: IOException) {
            Log.w(TAG, "Re-rendering page ${page.id}", e)
        }
        renderer.invalidate(document.id, page.id)
        return read(renderer.exportSource(document.id, page, spec))
    }

    private fun read(source: ExportSource): PdfImage = when (source) {
        is ExportSource.Binary -> PdfImage.Binary(renderer.readBinary(source.file))
        is ExportSource.Jpeg -> {
            val bytes = source.file.readBytes()
            val header = JpegHeader.parse(bytes) ?: throw IOException("Damaged JPEG: ${source.file}")
            PdfImage.Jpeg(bytes, header.widthPx, header.heightPx, header.components == 1)
        }
    }

    private companion object {
        const val TAG = "PdfExporter"
    }
}
