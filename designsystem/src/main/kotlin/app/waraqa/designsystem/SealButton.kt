package app.waraqa.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A disc with a slightly uneven rim, like a hand-cut seal. */
private object SealShape : Shape {
    private const val STEPS = 72

    // Summed sines rather than noise: it stays smooth and closes without a visible seam.
    private fun wobble(angle: Double): Double =
        0.005 * sin(3 * angle + 0.6) + 0.004 * sin(7 * angle + 2.1) + 0.003 * sin(13 * angle + 4.0)

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = min(size.width, size.height) / 2f
        val path = Path()
        for (i in 0 until STEPS) {
            val a = 2 * PI * i / STEPS
            val r = radius * (0.975 + wobble(a))
            val x = size.width / 2f + (r * cos(a)).toFloat()
            val y = size.height / 2f + (r * sin(a)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

/**
 * The app's signature: a vermilion seal, pressed like a stamp. It dips under the finger, rebounds
 * on release, and leaves a brief ink ring behind.
 */
@Composable
fun SealButton(
    label: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 92.dp,
    stampIn: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val reduceMotion = rememberReduceMotion()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.88f else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium),
        label = "seal-press",
    )
    // Entrance: the seal lands once on the page, heavy then settled.
    val landing = remember { Animatable(if (stampIn && !reduceMotion) 1.45f else 1f) }
    val landingAlpha = remember { Animatable(if (stampIn && !reduceMotion) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (landing.value != 1f) {
            coroutineScope {
                launch { landingAlpha.animateTo(1f, tween(120, delayMillis = 140)) }
                launch { landing.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 500f)) }
            }
        }
    }
    val ink = remember { Animatable(0f) }
    val ringColor = colors.primary
    Box(
        modifier = modifier.size(size + 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size + 14.dp)
                .graphicsLayer {
                    scaleX = pressScale * landing.value
                    scaleY = pressScale * landing.value
                    alpha = landingAlpha.value
                }
                .drawBehind {
                    // The stamp's outer ring, plus the ink ring that blooms from it on press.
                    drawCircle(ringColor, radius = this.size.minDimension / 2f - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()), alpha = 0.55f)
                    val bloom = ink.value
                    if (bloom > 0f) {
                        drawCircle(
                            ringColor,
                            radius = this.size.minDimension / 2f * (1f + 0.45f * bloom),
                            center = Offset(this.size.width / 2f, this.size.height / 2f),
                            style = Stroke(2.dp.toPx() * (1f - bloom) + 0.5.dp.toPx()),
                            alpha = (1f - bloom) * 0.7f,
                        )
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val scope = rememberCoroutineScope()
            Column(
                modifier = Modifier
                    .size(size)
                    .shadow(6.dp, SealShape, ambientColor = ringColor, spotColor = ringColor)
                    .clip(SealShape)
                    .background(colors.primary)
                    .clickable(
                        interactionSource = interaction,
                        indication = ripple(color = colors.onPrimary),
                        role = Role.Button,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                            if (!reduceMotion) {
                                scope.launch {
                                    ink.snapTo(0.01f)
                                    ink.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
                                    ink.snapTo(0f)
                                }
                            }
                            onClick()
                        },
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                WaraqaIcon(icon, null, size = 30.dp, tint = colors.onPrimary)
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = colors.onPrimary,
                    maxLines = 1,
                )
            }
        }
    }
}
