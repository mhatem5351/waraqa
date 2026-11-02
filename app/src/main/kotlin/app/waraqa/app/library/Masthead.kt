package app.waraqa.app.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.app.common.rememberTodayDateline
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.rememberReduceMotion

/**
 * A newspaper nameplate: the name set large in serif, its other-script twin beside it, a double
 * rule, and a dateline. The rule draws itself across the page on the first landing.
 */
@Composable
fun Masthead(
    documentCount: Int,
    ocrPending: Int,
    onSettings: () -> Unit,
    animateRule: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val reduceMotion = rememberReduceMotion()
    val ruleProgress = remember { Animatable(if (animateRule && !reduceMotion) 0f else 1f) }
    LaunchedEffect(Unit) { ruleProgress.animateTo(1f, tween(560, easing = FastOutSlowInEasing)) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val ink = colors.onBackground

    Column(modifier.fillMaxWidth().padding(top = Space.sm)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(
                stringResource(R.string.masthead),
                style = MaterialTheme.typography.displayLarge,
                color = ink,
                maxLines = 1,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(R.string.masthead_counterpart),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = Space.sm, top = Space.md),
            )
            Spacer(Modifier.weight(1f))
            RoundIconButton(WaraqaIcons.Settings, stringResource(R.string.action_settings), onSettings)
        }
        Box(
            Modifier
                // Clears the "q" descender, which hangs below the serif's line box.
                .padding(top = Space.sm)
                .fillMaxWidth()
                .height(7.dp)
                .drawBehind {
                    val w = size.width * ruleProgress.value
                    val x = if (rtl) size.width - w else 0f
                    drawRect(ink, topLeft = Offset(x, 0f), size = Size(w, 3.dp.toPx()))
                    drawRect(ink, topLeft = Offset(x, 5.dp.toPx()), size = Size(w, 1.dp.toPx()))
                },
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.md),
        ) {
            val separator = stringResource(R.string.dateline_separator)
            val dateline = rememberTodayDateline()
            val count = if (documentCount > 0) {
                separator + pluralStringResource(R.plurals.document_count, documentCount, documentCount)
            } else {
                ""
            }
            Text(
                dateline + count,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        OcrIndicator(ocrPending)
    }
}

/** Says text recognition is running without taking any attention or blocking anything. */
@Composable
private fun OcrIndicator(pending: Int) {
    AnimatedVisibility(pending > 0, enter = fadeIn(), exit = fadeOut()) {
        val reduceMotion = rememberReduceMotion()
        val pulse = rememberInfiniteTransition(label = "ocr")
        val alpha by pulse.animateFloat(
            initialValue = 1f,
            targetValue = if (reduceMotion) 1f else 0.25f,
            animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
            label = "ocr-dot",
        )
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Row(
            Modifier.padding(top = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .graphicsLayer { this.alpha = alpha }
                    .background(color, CircleShape),
            )
            Text(
                pluralStringResource(R.plurals.ocr_running, pending, pending),
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
        }
    }
}
