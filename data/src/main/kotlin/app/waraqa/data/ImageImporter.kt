package app.waraqa.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import app.waraqa.core.CapturedPage
import app.waraqa.core.Quad
import app.waraqa.imaging.Imaging
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Turns a picked image into the same upright JPEG a capture produces. */
internal class ImageImporter(private val resolver: ContentResolver, private val layout: Layout) {
    /** @throws IllegalArgumentException if [uri] isn't a readable image */
    fun import(uri: Uri): CapturedPage {
        val decoded = decode(uri)
        val bitmap = opaque(decoded)
        try {
            if (!layout.importRoot.isDirectory && !layout.importRoot.mkdirs()) throw IOException("Can't create ${layout.importRoot}")
            val file = File(layout.importRoot, "${UUID.randomUUID()}.jpg")
            Files.writeAtomically(file) { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, IMPORT_JPEG_QUALITY, stream)) {
                    throw IOException("JPEG encoder failed for $file")
                }
            }
            return CapturedPage(file.path, bitmap.width, bitmap.height, detect(bitmap))
        } finally {
            bitmap.recycle()
        }
    }

    /** ImageDecoder applies EXIF orientation by itself and reads HEIF, WebP and PNG as well as JPEG. */
    private fun decode(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(resolver, uri)
        try {
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val pixels = info.size.width.toLong() * info.size.height
                if (pixels > MAX_IMPORT_PIXELS) {
                    val scale = sqrt(MAX_IMPORT_PIXELS.toDouble() / pixels)
                    decoder.setTargetSize(
                        (info.size.width * scale).roundToInt().coerceAtLeast(1),
                        (info.size.height * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        } catch (e: ImageDecoder.DecodeException) {
            throw IllegalArgumentException("Not a readable image: ${resolver.getType(uri) ?: uri}", e)
        }
    }

    /** JPEG can't hold transparency, and treats it as black unless the picture is laid on white first. */
    private fun opaque(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha() && bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        Canvas(output).apply {
            drawColor(Color.WHITE)
            drawBitmap(bitmap, 0f, 0f, null)
        }
        bitmap.recycle()
        return output
    }

    /** Failing to find an outline is normal for a picked image and must not fail the import. */
    private fun detect(bitmap: Bitmap): Quad? = try {
        Imaging.detectQuadClassic(bitmap)
    } catch (e: Exception) {
        Log.w(TAG, "Outline detection failed", e)
        null
    }

    /** Files nobody turned into a document, because the user backed out. */
    fun deleteAbandoned(olderThanMillis: Long) {
        layout.importRoot.listFiles()?.forEach { file ->
            if (file.lastModified() < olderThanMillis) file.delete()
        }
    }

    private companion object {
        const val TAG = "ImageImporter"
        const val MAX_IMPORT_PIXELS = 16_000_000L
        const val IMPORT_JPEG_QUALITY = 92
    }
}
