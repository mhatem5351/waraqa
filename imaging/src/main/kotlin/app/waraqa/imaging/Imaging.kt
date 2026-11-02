package app.waraqa.imaging

import android.graphics.Bitmap
import android.graphics.ColorSpace
import app.waraqa.core.BinaryImage
import app.waraqa.core.PageFilter
import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.core.Rotation

/** A native operation failed, usually because memory ran out. Safe to catch and report. */
class ImagingException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Native image operations. All functions are thread-safe, blocking and must run off the main thread.
 *
 * Bitmaps must be ARGB_8888 and not recycled. Invalid arguments throw [IllegalArgumentException],
 * and failures such as running out of memory throw [ImagingException]. Native code never crashes the caller for these.
 */
object Imaging {
    /** Output cap for [warp] without an explicit limit: 192 MB as ARGB, and more detail than any page needs. */
    private const val DEFAULT_MAX_OUTPUT_PIXELS = 48_000_000

    /**
     * Perspective-corrects [quad] and applies [rotation]. Output is ARGB_8888 and its size comes from the quad's real proportions.
     *
     * @throws IllegalArgumentException if [quad] isn't a convex clockwise outline with coordinates near the image.
     */
    fun warp(source: Bitmap, quad: Quad, rotation: Rotation = Rotation.NONE): Bitmap =
        warp(source, quad, rotation, DEFAULT_MAX_OUTPUT_PIXELS)

    /** As [warp], downscaling with area averaging when the page would exceed [maxOutputPixels]. Useful for previews. */
    fun warp(source: Bitmap, quad: Quad, rotation: Rotation, maxOutputPixels: Int): Bitmap {
        checkBitmap(source, "source")
        require(maxOutputPixels > 0) { "maxOutputPixels must be positive" }
        val coords = quad.toFloatArray()
        val size = IntArray(2)
        throwIfFailed(
            NativeImaging.warpOutputSize(source.width, source.height, coords, rotation.degrees, maxOutputPixels, size),
            "warp size",
        )
        val output = allocate(size[0], size[1], source.hasAlpha(), source.colorSpace)
        return fillOrRecycle(output, "warp") { NativeImaging.warp(source, output, coords, rotation.degrees) }
    }

    /** Chooses the concrete filter AUTO stands for. Never returns AUTO. */
    fun resolveAutoFilter(page: Bitmap): PageFilter {
        checkBitmap(page, "page")
        val result = NativeImaging.resolveAuto(page)
        if (result < 0) throwIfFailed(-result, "auto filter")
        return when (result) {
            MODE_COLOR -> PageFilter.COLOR
            MODE_BW -> PageFilter.BW
            else -> PageFilter.GREY
        }
    }

    /** Applies a tone filter and returns a new ARGB_8888 bitmap. AUTO is resolved first. */
    fun applyFilter(page: Bitmap, filter: PageFilter): Bitmap {
        checkBitmap(page, "page")
        val concrete = if (filter == PageFilter.AUTO) resolveAutoFilter(page) else filter
        val mode = when (concrete) {
            PageFilter.COLOR -> MODE_COLOR
            PageFilter.GREY -> MODE_GREY
            PageFilter.BW -> MODE_BW
            else -> return copyOf(page)
        }
        val output = allocate(page.width, page.height, false, page.colorSpace)
        return fillOrRecycle(output, "filter") { NativeImaging.filter(page, output, mode) }
    }

    /** Adaptive binarisation for B&W pages. */
    fun binarize(page: Bitmap): BinaryImage {
        checkBitmap(page, "page")
        val rowBytes = (page.width + 7) / 8
        val bytes = rowBytes.toLong() * page.height
        require(bytes <= Int.MAX_VALUE) { "Bitmap too large" }
        val bits = try {
            ByteArray(bytes.toInt())
        } catch (e: OutOfMemoryError) {
            throw ImagingException("Not enough memory to binarize", e)
        }
        throwIfFailed(NativeImaging.binarize(page, bits), "binarize")
        return BinaryImage(page.width, page.height, bits)
    }

    /**
     * Finds the page outline in a segmentation mask. [mask] holds [width] x [height] values where 255 means document.
     * Returns null if no plausible page is present.
     */
    fun quadFromMask(mask: ByteArray, width: Int, height: Int): Quad? {
        require(width > 0 && height > 0) { "Mask size must be positive" }
        require(mask.size.toLong() == width.toLong() * height) { "Expected ${width.toLong() * height} mask values, got ${mask.size}" }
        val out = FloatArray(8)
        val status = NativeImaging.quadFromMask(mask, width, height, out)
        if (status == STATUS_NOT_FOUND) return null
        throwIfFailed(status, "quadFromMask")
        return out.toQuad()
    }

    /** Finds the page outline in a full image without any model. Used as a fallback and for gallery imports. */
    fun detectQuadClassic(image: Bitmap): Quad? {
        checkBitmap(image, "image")
        val out = FloatArray(8)
        val status = NativeImaging.detectQuadClassic(image, out)
        if (status == STATUS_NOT_FOUND) return null
        throwIfFailed(status, "detectQuadClassic")
        return out.toQuad()
    }

    private fun checkBitmap(bitmap: Bitmap, name: String) {
        require(!bitmap.isRecycled) { "$name is recycled" }
        require(bitmap.config == Bitmap.Config.ARGB_8888) { "$name must be ARGB_8888, was ${bitmap.config}" }
    }

    private fun throwIfFailed(status: Int, what: String) {
        when (status) {
            STATUS_OK -> Unit
            STATUS_OUT_OF_MEMORY -> throw ImagingException("Not enough memory for $what")
            STATUS_BAD_ARGUMENT -> throw IllegalArgumentException("Invalid arguments for $what")
            else -> throw ImagingException("$what failed with status $status")
        }
    }

    private inline fun fillOrRecycle(output: Bitmap, what: String, fill: () -> Int): Bitmap {
        val status = fill()
        if (status != STATUS_OK) {
            output.recycle()
            throwIfFailed(status, what)
        }
        return output
    }

    private fun allocate(width: Int, height: Int, hasAlpha: Boolean, colorSpace: ColorSpace?): Bitmap = try {
        val space = colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, hasAlpha, space)
    } catch (e: OutOfMemoryError) {
        throw ImagingException("Not enough memory for a ${width}x$height bitmap", e)
    }

    private fun copyOf(page: Bitmap): Bitmap = try {
        page.copy(Bitmap.Config.ARGB_8888, true)
            ?: throw ImagingException("Could not copy a ${page.width}x${page.height} bitmap")
    } catch (e: OutOfMemoryError) {
        throw ImagingException("Not enough memory to copy a ${page.width}x${page.height} bitmap", e)
    }

    private fun Quad.toFloatArray(): FloatArray = floatArrayOf(
        topLeft.x, topLeft.y, topRight.x, topRight.y, bottomRight.x, bottomRight.y, bottomLeft.x, bottomLeft.y,
    )

    private fun FloatArray.toQuad(): Quad = Quad(
        Point(this[0], this[1]), Point(this[2], this[3]), Point(this[4], this[5]), Point(this[6], this[7]),
    )

    // Mirrors FilterMode and Status in the native imaging.h and common.h.
    private const val MODE_COLOR = 0
    private const val MODE_GREY = 1
    private const val MODE_BW = 2
    private const val STATUS_OK = 0
    private const val STATUS_OUT_OF_MEMORY = 1
    private const val STATUS_BAD_ARGUMENT = 2
    private const val STATUS_NOT_FOUND = 3
}
