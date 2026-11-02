package app.waraqa.core

enum class PageFilter {
    /** Chooses Colour, Grey or B&W from the page's content. The stored value stays AUTO. */
    AUTO,

    /** Crop and rotation only, without tone changes. */
    ORIGINAL,

    /** Removes shadows and whitens paper, keeps colour. */
    COLOR,

    /** Removes shadows, greyscale. */
    GREY,

    /** High-contrast black and white, written to PDF as CCITT G4. */
    BW,
}

/** Clockwise rotation applied after the crop. */
enum class Rotation(val degrees: Int) {
    NONE(0), CW90(90), CW180(180), CW270(270);

    fun next(): Rotation = entries[(ordinal + 1) % entries.size]
}

/** A non-destructive edit: the original capture is never changed. */
data class PageEdit(
    val quad: Quad = Quad.FULL,
    val rotation: Rotation = Rotation.NONE,
    val filter: PageFilter = PageFilter.AUTO,
)

data class Page(
    val id: String,
    val widthPx: Int,
    val heightPx: Int,
    val edit: PageEdit,
)

data class Document(
    val id: String,
    val title: String,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val pages: List<Page>,
)

/** What the capture screen hands over for each shot. The file is an upright JPEG owned by the receiver. */
data class CapturedPage(
    val imagePath: String,
    val widthPx: Int,
    val heightPx: Int,
    val detectedQuad: Quad?,
)

/**
 * A 1-bit image with rows packed to byte boundaries, most significant bit first.
 * A set bit means a black pixel. Used to write B&W pages to PDF as CCITT G4.
 */
class BinaryImage(val width: Int, val height: Int, val bits: ByteArray) {
    val rowBytes: Int get() = (width + 7) / 8

    init {
        require(bits.size == rowBytes * height) { "Expected ${rowBytes * height} bytes, got ${bits.size}" }
    }
}
