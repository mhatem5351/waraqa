package app.waraqa.designsystem

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import kotlin.random.Random

private const val TILE = 128

// One small tile repeated by the GPU, so the texture costs one draw call and no per-frame work.
private fun grainTile(argb: Int): ImageBitmap {
    val random = Random(7)
    val rgb = argb and 0x00FFFFFF
    val pixels = IntArray(TILE * TILE) { (random.nextInt(0, 14) shl 24) or rgb }
    return Bitmap.createBitmap(pixels, TILE, TILE, Bitmap.Config.ARGB_8888).asImageBitmap()
}

private val tiles = HashMap<Int, ImageBitmap>(2)

/** A barely visible paper tooth over a flat background. */
@Composable
fun Modifier.paperGrain(): Modifier {
    val argb = WaraqaTheme.extras.grain.toArgb()
    return drawWithCache {
        val tile = tiles.getOrPut(argb) { grainTile(argb) }
        val brush = ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
        onDrawBehind { drawRect(brush) }
    }
}
