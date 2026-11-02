package app.waraqa.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.min

/**
 * A physical sheet: square-ish corners, a hairline edge and a crisp contact shadow. The shadow is
 * two offset rectangles rather than a blur, so a grid of these stays cheap to draw.
 */
@Composable
fun PaperSheet(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val extras = WaraqaTheme.extras
    Box(
        modifier = modifier
            .drawBehind {
                val near = 1.5.dp.toPx()
                val far = 4.dp.toPx()
                drawRect(extras.sheetShadow, topLeft = Offset(far * 0.4f, far), size = Size(size.width, size.height), alpha = 0.35f)
                drawRect(extras.sheetShadow, topLeft = Offset(near * 0.4f, near), size = Size(size.width, size.height))
            }
            .background(extras.sheet)
            .clipToBounds()
            .border(0.5.dp, extras.sheetEdge),
        content = content,
    )
}

private const val MAX_SHEETS = 3

private fun sheetTilt(seed: Int, depth: Int): Float {
    // A stable hand-squared look: the same document always sits the same way on the desk.
    val mixed = (seed * 31 + depth * 17) and 0xFF
    val magnitude = 1.8f + (mixed % 16) / 10f
    val direction = if ((seed + depth) % 2 == 0) 1f else -1f
    return magnitude * direction
}

/**
 * A pile of up to three sheets showing the first pages of a document. Underlying sheets are turned
 * slightly, so page count reads at a glance before any text does.
 *
 * @param sheet draws one sheet's content; 0 is the top page.
 */
@Composable
fun PaperStack(
    pageCount: Int,
    aspectRatio: Float,
    seed: Int,
    modifier: Modifier = Modifier,
    topSheetModifier: Modifier = Modifier,
    sheet: @Composable BoxScope.(index: Int) -> Unit,
) {
    val shown = min(pageCount, MAX_SHEETS)
    Box(modifier.padding(horizontal = 6.dp, vertical = 8.dp).aspectRatio(aspectRatio)) {
        for (depth in shown - 1 downTo 1) {
            val tilt = sheetTilt(seed, depth)
            PaperSheet(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        rotationZ = tilt
                        translationY = depth * 1.5f * density
                    },
            ) { sheet(depth) }
        }
        PaperSheet(Modifier.matchParentSize().then(topSheetModifier)) { sheet(0) }
    }
}
