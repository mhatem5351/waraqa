package app.waraqa.data

import app.waraqa.core.Page
import app.waraqa.core.PageFilter
import kotlin.math.hypot
import kotlin.math.min

internal const val PDF_OVERHEAD_BYTES = 4_000L

/**
 * Exact where the export's file already exists. Otherwise it scales the Balanced render, which is
 * nearly always there because viewing or recognising a page creates it, by typical size ratios
 * measured on real scans. A page with no render at all falls back to a rate per megapixel.
 */
internal fun estimatePageBytes(layout: Layout, documentId: String, page: Page, spec: ExportSpec): Long {
    val binary = layout.renderBinary(documentId, page.id)
    // The stored bitmap is deflated, and G4 in the PDF comes out at roughly half of that on text pages.
    if (binary.exists()) return (binary.length() * BINARY_TO_G4).toLong()
    val exact = when (spec) {
        ExportSpec.SMALL -> layout.renderSmall(documentId, page.id)
        ExportSpec.BALANCED -> layout.render(documentId, page.id)
        ExportSpec.HIGH -> layout.renderHigh(documentId, page.id)
    }
    if (exact.exists()) return exact.length()
    val balanced = layout.render(documentId, page.id)
    if (balanced.exists()) return (balanced.length() * spec.sizeRelativeToBalanced).toLong()
    return estimateFromGeometry(page, spec)
}

private val ExportSpec.sizeRelativeToBalanced: Double
    get() = when (this) {
        ExportSpec.SMALL -> SMALL_TO_BALANCED
        ExportSpec.BALANCED -> 1.0
        ExportSpec.HIGH -> HIGH_TO_BALANCED
    }

private fun estimateFromGeometry(page: Page, spec: ExportSpec): Long {
    val w = page.widthPx.toFloat().coerceAtLeast(1f)
    val h = page.heightPx.toFloat().coerceAtLeast(1f)
    val quad = page.edit.quad
    val across = hypot((quad.topRight.x - quad.topLeft.x) * w, (quad.topRight.y - quad.topLeft.y) * h)
    val down = hypot((quad.bottomLeft.x - quad.topLeft.x) * w, (quad.bottomLeft.y - quad.topLeft.y) * h)
    val shortSide = if (page.edit.filter == PageFilter.BW) Sizing.BINARY_SHORT_SIDE_PX else spec.shortSidePx
    val scale = min(1f, shortSide / min(across, down).coerceAtLeast(1f))
    val megapixels = across * down * scale * scale / 1_000_000f
    val rate = when (page.edit.filter) {
        PageFilter.BW -> BW_BYTES_PER_MP
        else -> BALANCED_BYTES_PER_MP * spec.sizeRelativeToBalanced * (spec.shortSidePx.toDouble() / ExportSpec.BALANCED.shortSidePx).let { 1.0 / (it * it) }
    }
    return (megapixels * rate).toLong()
}

private const val BINARY_TO_G4 = 0.45
private const val SMALL_TO_BALANCED = 0.55
private const val HIGH_TO_BALANCED = 2.0
private const val BALANCED_BYTES_PER_MP = 130_000.0
private const val BW_BYTES_PER_MP = 15_000.0
