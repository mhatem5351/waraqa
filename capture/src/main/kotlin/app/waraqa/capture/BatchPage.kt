package app.waraqa.capture

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import app.waraqa.core.CapturedPage
import app.waraqa.core.Point
import app.waraqa.core.Quad

/** One page of the batch. It exists from the shutter press; [captured] arrives when the file is written. */
@Stable
internal class BatchPage(val id: Long, captured: CapturedPage? = null, thumb: ImageBitmap? = null) {
    var captured by mutableStateOf(captured)
    var thumb by mutableStateOf(thumb)
}

/** Text form of a saved page, so the batch survives activity recreation and process death. */
internal object CapturedPageCodec {
    private const val QUAD_VALUES = 8
    private const val NO_QUAD = "-"

    fun encode(page: CapturedPage): String {
        val q = page.detectedQuad?.corners()?.joinToString(",") { "${it.x},${it.y}" } ?: NO_QUAD
        // The path goes last and unsplit, so it may contain any character.
        return "${page.widthPx}|${page.heightPx}|$q|${page.imagePath}"
    }

    fun decode(text: String): CapturedPage? {
        val parts = text.split("|", limit = 4)
        if (parts.size != 4) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        val quad = if (parts[2] == NO_QUAD) null else decodeQuad(parts[2]) ?: return null
        return CapturedPage(parts[3], width, height, quad)
    }

    private fun decodeQuad(text: String): Quad? {
        val v = text.split(",").map { it.toFloatOrNull() ?: return null }
        if (v.size != QUAD_VALUES) return null
        return Quad(Point(v[0], v[1]), Point(v[2], v[3]), Point(v[4], v[5]), Point(v[6], v[7]))
    }
}
