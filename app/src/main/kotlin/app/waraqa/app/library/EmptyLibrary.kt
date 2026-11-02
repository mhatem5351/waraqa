package app.waraqa.app.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.designsystem.PaperSheet
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaTheme
import app.waraqa.designsystem.rememberReduceMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** A blank sheet, a line of copy, and a hand-drawn dashed line down to the seal: one obvious next step. */
@Composable
fun EmptyLibrary(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val extras = WaraqaTheme.extras
    val reduceMotion = rememberReduceMotion()
    val drop = remember { Animatable(if (reduceMotion) 0f else -36f) }
    val tilt = remember { Animatable(if (reduceMotion) -6f else -14f) }
    LaunchedEffect(Unit) {
        coroutineScope {
            launch { drop.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 180f)) }
            launch { tilt.animateTo(-6f, spring(dampingRatio = 0.5f, stiffness = 140f)) }
        }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val inkLine = colors.onSurfaceVariant
    Box(modifier) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Space.edge),
        ) {
            Box(
                Modifier
                    .padding(top = Space.xl, start = Space.lg)
                    .size(width = 124.dp, height = 164.dp)
                    .graphicsLayer {
                        translationY = drop.value * density
                        rotationZ = if (rtl) -tilt.value else tilt.value
                    },
            ) {
                PaperSheet(Modifier.size(width = 124.dp, height = 164.dp)) {
                    val rule = extras.sheetEdge
                    Canvas(Modifier.size(width = 124.dp, height = 164.dp)) {
                        val margin = 14.dp.toPx()
                        repeat(7) { index ->
                            val y = 26.dp.toPx() + index * 18.dp.toPx()
                            drawLine(rule, Offset(margin, y), Offset(size.width - margin, y), strokeWidth = 1.dp.toPx())
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.empty_title),
                style = MaterialTheme.typography.displaySmall,
                color = colors.onBackground,
                modifier = Modifier.padding(top = Space.xl),
            )
            Text(
                stringResource(R.string.empty_body),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onBackground,
                modifier = Modifier.padding(top = Space.sm),
            )
            Text(
                stringResource(R.string.empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = Space.sm),
            )
        }
        Canvas(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(72.dp),
        ) {
            val endX = size.width / 2f
            val startX = if (rtl) size.width * 0.72f else size.width * 0.28f
            val path = Path().apply {
                moveTo(startX, 0f)
                cubicTo(startX, size.height * 0.6f, endX, size.height * 0.2f, endX, size.height - 6.dp.toPx())
            }
            drawPath(
                path,
                color = inkLine,
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 6.dp.toPx())),
                ),
            )
            val tip = Offset(endX, size.height)
            val wing = 7.dp.toPx()
            drawLine(inkLine, tip, Offset(endX - wing, size.height - wing), 1.5.dp.toPx(), StrokeCap.Round)
            drawLine(inkLine, tip, Offset(endX + wing, size.height - wing), 1.5.dp.toPx(), StrokeCap.Round)
        }
    }
}
