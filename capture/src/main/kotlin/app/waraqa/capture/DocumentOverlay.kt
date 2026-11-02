package app.waraqa.capture

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import app.waraqa.core.Quad
import app.waraqa.designsystem.WaraqaColors
import app.waraqa.detect.QuadMath
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Display-side easing on top of the One-Euro filter: detections arrive at 15 fps, the screen runs at 120. */
private const val CORNER_TIME_CONSTANT_MILLIS = 55f
private const val CONVERGED = 0.0004f

private const val UNCERTAIN_STRENGTH = 0.35f

/** How much larger than its target a newly found outline starts, so it settles onto the page. */
private const val APPEAR_SCALE = 1.05f

/**
 * Draws the page outline in the viewfinder. The canvas exactly covers the viewport, so normalised
 * coordinates only need scaling. Corners are held in an array and redrawn through a tick, which keeps
 * this in the draw phase with no recomposition or allocation per frame.
 */
@Composable
internal fun DocumentOverlay(
    quadFlow: StateFlow<Quad?>,
    armed: Boolean,
    uncertain: Boolean,
    flashCount: Int,
    modifier: Modifier = Modifier,
) {
    val corners = remember { FloatArray(8) }
    var tick by remember { mutableIntStateOf(0) }
    val visibility = remember { Animatable(0f) }
    val flash = remember { Animatable(0f) }
    val lock by animateFloatAsState(if (armed) 1f else 0f, tween(180), label = "lock")
    val strength by animateFloatAsState(if (uncertain) UNCERTAIN_STRENGTH else 1f, tween(200), label = "strength")

    LaunchedEffect(quadFlow) {
        quadFlow.collectLatest { target ->
            if (target == null) {
                visibility.animateTo(0f, tween(200))
                return@collectLatest
            }
            if (visibility.value < 0.02f) {
                writeExpanded(target, corners)
                tick++
            }
            // collectLatest cancels this block when the next detection arrives, and the corners
            // simply carry on from wherever they had got to, so a new target can never cause a jump.
            coroutineScope {
                if (visibility.value < 1f) {
                    launch { visibility.animateTo(1f, tween(160, easing = FastOutSlowInEasing)) }
                }
                easeCorners(target, corners) { tick++ }
            }
        }
    }

    LaunchedEffect(flashCount) {
        if (flashCount > 0) {
            flash.snapTo(0.85f)
            flash.animateTo(0f, tween(320))
        }
    }

    val path = remember { Path() }
    val strokeDp = 2.dp
    val radiusDp = 14.dp

    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val alpha = visibility.value
        // Reading the tick here is what re-runs this draw block when the corners change.
        check(tick >= 0)
        val flashAlpha = flash.value
        val hasOutline = alpha > 0.01f

        if (hasOutline) buildRoundedPath(path, corners, w, h, radiusDp.toPx())

        if (hasOutline) {
            val fillAlpha = 0.18f * lock * alpha
            if (fillAlpha > 0f) drawPath(path, WaraqaColors.OverlayLocked.copy(alpha = fillAlpha))
            drawPath(
                path,
                lerp(WaraqaColors.OverlaySearching, WaraqaColors.OverlayLocked, lock).copy(alpha = alpha * strength),
                style = Stroke(width = strokeDp.toPx() * (1f + 0.25f * lock), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        if (flashAlpha > 0f) {
            if (hasOutline) drawPath(path, Color.White.copy(alpha = flashAlpha))
            else drawRect(Color.White.copy(alpha = flashAlpha * 0.7f))
        }
    }
}

private fun writeExpanded(q: Quad, out: FloatArray) {
    val cx = (q.topLeft.x + q.topRight.x + q.bottomRight.x + q.bottomLeft.x) / 4f
    val cy = (q.topLeft.y + q.topRight.y + q.bottomRight.y + q.bottomLeft.y) / 4f
    val points = q.corners()
    for (i in 0..3) {
        out[i * 2] = cx + (points[i].x - cx) * APPEAR_SCALE
        out[i * 2 + 1] = cy + (points[i].y - cy) * APPEAR_SCALE
    }
}

private suspend fun easeCorners(target: Quad, corners: FloatArray, onFrame: () -> Unit) {
    val goal = floatArrayOf(
        target.topLeft.x, target.topLeft.y,
        target.topRight.x, target.topRight.y,
        target.bottomRight.x, target.bottomRight.y,
        target.bottomLeft.x, target.bottomLeft.y,
    )
    var last = withFrameNanos { it }
    while (true) {
        val now = withFrameNanos { it }
        val dtMillis = (now - last) / 1_000_000f
        last = now
        val k = 1f - exp(-dtMillis / CORNER_TIME_CONSTANT_MILLIS)
        var remaining = 0f
        for (i in corners.indices) {
            corners[i] += (goal[i] - corners[i]) * k
            remaining = maxOf(remaining, abs(goal[i] - corners[i]))
        }
        onFrame()
        if (remaining < CONVERGED) return
    }
}

/** A closed outline with softly rounded corners, reused between frames. */
private fun buildRoundedPath(path: Path, c: FloatArray, w: Float, h: Float, radius: Float) {
    path.rewind()
    for (i in 0..3) {
        val px = c[i * 2] * w
        val py = c[i * 2 + 1] * h
        val prev = (i + 3) % 4
        val next = (i + 1) % 4
        val toPrevX = c[prev * 2] * w - px
        val toPrevY = c[prev * 2 + 1] * h - py
        val toNextX = c[next * 2] * w - px
        val toNextY = c[next * 2 + 1] * h - py
        val prevLength = hypot(toPrevX, toPrevY).coerceAtLeast(1f)
        val nextLength = hypot(toNextX, toNextY).coerceAtLeast(1f)
        val r = min(radius, min(prevLength, nextLength) * 0.4f)
        val startX = px + toPrevX / prevLength * r
        val startY = py + toPrevY / prevLength * r
        if (i == 0) path.moveTo(startX, startY) else path.lineTo(startX, startY)
        path.quadraticTo(px, py, px + toNextX / nextLength * r, py + toNextY / nextLength * r)
    }
    path.close()
}

/** The quad's bounding box as fractions of the viewport, for the flying page animation. */
internal fun Quad.boundsFraction(): Pair<Offset, Offset> {
    val out = FloatArray(4)
    QuadMath.bounds(this, out)
    return Pair(Offset(out[0], out[1]), Offset(out[2], out[3]))
}
