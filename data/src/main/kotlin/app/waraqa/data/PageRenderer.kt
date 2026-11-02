package app.waraqa.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.util.Log
import app.waraqa.core.BinaryImage
import app.waraqa.core.Page
import app.waraqa.core.PageEdit
import app.waraqa.core.PageFilter
import app.waraqa.core.Quad
import app.waraqa.imaging.Imaging
import app.waraqa.imaging.ImagingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** The image an export uses for a page. */
internal sealed interface ExportSource {
    class Jpeg(val file: File) : ExportSource
    class Binary(val file: File) : ExportSource
}

/**
 * Renders pages on demand and keeps the results while they're fresh.
 *
 * render/<id>.state holds a hash of the edit and the original, plus the filter AUTO resolved to. Every derived file for
 * a page is valid only under that hash: when it changes they are all deleted and rebuilt from the original.
 */
internal class PageRenderer(private val layout: Layout) {
    /** A 12 MP page peaks around 150 MB on its way through the pipeline, so only two run at a time. */
    private val renderSlots = Semaphore(MAX_CONCURRENT_RENDERS)

    /** Serialises work per page, so two callers asking for the same render get one render. */
    private val pageLocks = Array(32) { Mutex() }

    private class State(val key: String, val filter: PageFilter)

    fun invalidate(documentId: String, pageId: String) {
        Files.deleteAll(
            layout.renderState(documentId, pageId),
            layout.render(documentId, pageId),
            layout.renderHigh(documentId, pageId),
            layout.renderSmall(documentId, pageId),
            layout.renderBinary(documentId, pageId),
            layout.thumb(documentId, pageId),
        )
    }

    /** Returns the processed page, rendering it if missing or stale. */
    suspend fun rendered(documentId: String, page: Page): File = rendering {
        lockFor(documentId, page).withLock { ensureBase(documentId, page) }
        layout.render(documentId, page.id)
    }

    suspend fun thumbnail(documentId: String, page: Page): File = rendering {
        val file = layout.thumb(documentId, page.id)
        lockFor(documentId, page).withLock {
            ensureBase(documentId, page)
            if (!file.exists()) renderSlots.withPermit { writeThumbnail(documentId, page.id, file) }
        }
        file
    }

    /** Finds or builds the image for this quality. JPEGs that already fit are used as they are, not re-encoded. */
    suspend fun exportSource(documentId: String, page: Page, spec: ExportSpec): ExportSource = rendering {
        lockFor(documentId, page).withLock {
            val state = ensureBase(documentId, page)
            if (state.filter == PageFilter.BW) return@withLock ExportSource.Binary(layout.renderBinary(documentId, page.id))
            when (spec) {
                ExportSpec.BALANCED -> ExportSource.Jpeg(layout.render(documentId, page.id))
                ExportSpec.SMALL -> {
                    val file = layout.renderSmall(documentId, page.id)
                    if (!file.exists()) renderSlots.withPermit { writeSmall(documentId, page.id, file) }
                    ExportSource.Jpeg(file)
                }
                ExportSpec.HIGH -> {
                    val file = layout.renderHigh(documentId, page.id)
                    if (!file.exists()) renderSlots.withPermit { writeHigh(documentId, page, state.filter, file) }
                    ExportSource.Jpeg(file)
                }
            }
        }
    }

    /** Callers get one kind of failure for storage and native problems alike. */
    private suspend fun <T> rendering(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: ImagingException) {
            throw IOException("Can't process the page: ${e.message}", e)
        }
    }

    private fun lockFor(documentId: String, page: Page): Mutex =
        pageLocks[(documentId.hashCode() * 31 + page.id.hashCode() and Int.MAX_VALUE) % pageLocks.size]

    private suspend fun ensureBase(documentId: String, page: Page): State {
        val key = freshnessKey(documentId, page)
        val current = readState(documentId, page.id)
        if (current != null && current.key == key && layout.render(documentId, page.id).exists()) {
            if (current.filter != PageFilter.BW || layout.renderBinary(documentId, page.id).exists()) return current
        }
        invalidate(documentId, page.id)
        return renderSlots.withPermit { renderBase(documentId, page, key) }
    }

    /** Depends on the original too, because retaking a page keeps its id. */
    private fun freshnessKey(documentId: String, page: Page): String {
        val original = layout.original(documentId, page.id)
        val quad = page.edit.quad.corners().joinToString(",") { "${it.x.toRawBits()},${it.y.toRawBits()}" }
        return Hashing.hash("$PIPELINE_VERSION|${original.length()}|${original.lastModified()}|$quad|${page.edit.rotation}|${page.edit.filter}")
    }

    private fun readState(documentId: String, pageId: String): State? = try {
        val lines = layout.renderState(documentId, pageId).readLines()
        State(lines[0], PageFilter.valueOf(lines[1]))
    } catch (_: Exception) {
        null // Missing or partial, so the page is simply rendered again.
    }

    private fun renderBase(documentId: String, page: Page, key: String): State {
        val source = decodeOriginal(layout.original(documentId, page.id))
        val filter: PageFilter
        try {
            val balancedShortSide = ExportSpec.BALANCED.shortSidePx
            val warped = warp(source, page.edit, balancedShortSide)
            filter = try {
                val concrete = if (page.edit.filter == PageFilter.AUTO) Imaging.resolveAutoFilter(warped) else page.edit.filter
                writeFiltered(warped, concrete, balancedShortSide, ExportSpec.BALANCED.jpegQuality, layout.render(documentId, page.id))
                concrete
            } finally {
                warped.recycle()
            }
            if (filter == PageFilter.BW) {
                val forBinary = warp(source, page.edit, Sizing.BINARY_SHORT_SIDE_PX)
                try {
                    writeBinary(Imaging.binarize(forBinary), layout.renderBinary(documentId, page.id))
                } finally {
                    forBinary.recycle()
                }
            }
        } finally {
            source.recycle()
        }
        // Last, so a crash above leaves no state and the page renders again.
        Files.writeAtomically(layout.renderState(documentId, page.id), "$key\n${filter.name}\n")
        return State(key, filter)
    }

    private fun writeHigh(documentId: String, page: Page, filter: PageFilter, file: File) {
        val source = decodeOriginal(layout.original(documentId, page.id))
        val warped = try {
            warp(source, page.edit, ExportSpec.HIGH.shortSidePx)
        } finally {
            source.recycle()
        }
        try {
            writeFiltered(warped, filter, ExportSpec.HIGH.shortSidePx, ExportSpec.HIGH.jpegQuality, file)
        } finally {
            warped.recycle()
        }
    }

    private fun writeSmall(documentId: String, pageId: String, file: File) {
        val base = decodeJpeg(layout.render(documentId, pageId), sampleSize = 1)
        try {
            writeJpeg(fitWithin(base, ExportSpec.SMALL.shortSidePx), base, ExportSpec.SMALL.jpegQuality, file)
        } finally {
            base.recycle()
        }
    }

    private fun writeThumbnail(documentId: String, pageId: String, file: File) {
        val render = layout.render(documentId, pageId)
        val bounds = readBounds(render)
        val sample = Sizing.sampleSizeForLongSide(bounds.first, bounds.second, Sizing.THUMB_LONG_SIDE)
        val decoded = decodeJpeg(render, sample)
        try {
            val long = max(decoded.width, decoded.height)
            val scale = (Sizing.THUMB_LONG_SIDE.toFloat() / long).coerceAtMost(1f)
            val scaled = scaledBy(decoded, scale)
            writeJpeg(scaled, decoded, Sizing.THUMB_JPEG_QUALITY, file)
        } finally {
            decoded.recycle()
        }
    }

    /** A quad the warp refuses shouldn't make a page unusable, so it renders uncropped instead. */
    private fun warp(source: Bitmap, edit: PageEdit, shortSide: Int): Bitmap {
        val budget = Sizing.warpPixelBudget(edit.quad, source.width, source.height, shortSide)
        return try {
            Imaging.warp(source, edit.quad, edit.rotation, budget)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Bad crop, using the whole image", e)
            val fullBudget = Sizing.warpPixelBudget(Quad.FULL, source.width, source.height, shortSide)
            Imaging.warp(source, Quad.FULL, edit.rotation, fullBudget)
        }
    }

    private fun writeFiltered(warped: Bitmap, filter: PageFilter, shortSide: Int, quality: Int, file: File) {
        val toned = if (filter == PageFilter.ORIGINAL) warped else Imaging.applyFilter(warped, filter)
        try {
            writeJpeg(fitWithin(toned, shortSide), toned, quality, file)
        } finally {
            if (toned !== warped) toned.recycle()
        }
    }

    /** Returns [bitmap] itself when it already fits; the caller owns it either way. */
    private fun fitWithin(bitmap: Bitmap, shortSide: Int): Bitmap =
        scaledBy(bitmap, Sizing.scaleToShortSide(bitmap.width, bitmap.height, shortSide))

    private fun scaledBy(bitmap: Bitmap, scale: Float): Bitmap {
        if (scale >= 1f) return bitmap
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    /** Writes [bitmap], and recycles it unless it is [owner], which the caller recycles. */
    private fun writeJpeg(bitmap: Bitmap, owner: Bitmap, quality: Int, file: File) {
        try {
            Files.writeAtomically(file) { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)) {
                    throw IOException("JPEG encoder failed for $file")
                }
            }
        } finally {
            if (bitmap !== owner) bitmap.recycle()
        }
    }

    private fun readBounds(file: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("Not a readable image: $file")
        return options.outWidth to options.outHeight
    }

    /** Only images far beyond what a page needs get sub-sampled, as that loses detail for everything downstream. */
    private fun decodeOriginal(file: File): Bitmap {
        val (width, height) = readBounds(file)
        return decodeJpeg(file, Sizing.sampleSizeFor(width, height))
    }

    private fun decodeJpeg(file: File, sampleSize: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            inScaled = false
            inSampleSize = sampleSize
        }
        val bitmap = try {
            BitmapFactory.decodeFile(file.path, options)
        } catch (e: OutOfMemoryError) {
            throw IOException("Not enough memory to decode $file", e)
        }
        return bitmap ?: throw IOException("Can't decode $file")
    }

    private fun writeBinary(image: BinaryImage, file: File) {
        Files.writeAtomically(file) { stream ->
            val data = DataOutputStream(stream)
            data.writeInt(BINARY_MAGIC)
            data.writeInt(image.width)
            data.writeInt(image.height)
            data.flush()
            val deflater = Deflater(Deflater.BEST_SPEED)
            try {
                DeflaterOutputStream(stream, deflater, 64 * 1024).apply {
                    write(image.bits)
                    finish()
                    flush()
                }
            } finally {
                deflater.end()
            }
        }
    }

    fun readBinary(file: File): BinaryImage {
        DataInputStream(BufferedInputStream(file.inputStream(), 64 * 1024)).use { input ->
            if (input.readInt() != BINARY_MAGIC) throw IOException("Bad binary page: $file")
            val width = input.readInt()
            val height = input.readInt()
            if (width <= 0 || height <= 0) throw IOException("Bad binary page: $file")
            val bits = ByteArray(((width + 7) / 8) * height)
            val inflater = Inflater()
            try {
                DataInputStream(InflaterInputStream(input, inflater, 64 * 1024)).readFully(bits)
            } finally {
                inflater.end()
            }
            return BinaryImage(width, height, bits)
        }
    }

    private companion object {
        const val TAG = "PageRenderer"
        const val MAX_CONCURRENT_RENDERS = 2

        /** Bump when output changes for the same input, so existing renders are redone. */
        const val PIPELINE_VERSION = 1
        const val BINARY_MAGIC = 0x57524201
    }
}
