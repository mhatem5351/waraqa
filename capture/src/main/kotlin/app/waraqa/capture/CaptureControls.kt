package app.waraqa.capture

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaColors

private val ShutterSize = 84.dp

@Composable
internal fun ShutterButton(progress: Float, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(if (pressed) 0.9f else 1f, tween(90), label = "shutterPress")
    val shownProgress by animateFloatAsState(progress, tween(if (progress == 0f) 160 else 90), label = "shutterProgress")
    val description = stringResource(R.string.capture_shutter)
    Box(
        modifier
            .size(ShutterSize)
            .clip(CircleShape)
            .clickable(interaction, ripple(bounded = true, color = Color.Black), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val ringWidth = 3.5.dp.toPx()
            val inset = ringWidth / 2f
            val arcSize = Size(size.width - ringWidth, size.height - ringWidth)
            drawCircle(Color.White, radius = size.minDimension / 2f - inset, style = Stroke(ringWidth))
            if (shownProgress > 0.005f) {
                drawArc(
                    WaraqaColors.OverlayLocked,
                    startAngle = -90f,
                    sweepAngle = 360f * shownProgress.coerceAtMost(1f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(ringWidth, cap = StrokeCap.Round),
                )
            }
        }
        Box(
            Modifier
                .size(66.dp)
                .scale(pressScale)
                .background(Color.White, CircleShape),
        )
    }
}

/** A clear text pill: filled while on, outlined while off. */
@Composable
internal fun AutoPill(enabled: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val description = stringResource(if (enabled) R.string.capture_auto_on_description else R.string.capture_auto_off_description)
    val shape = CircleShape
    Box(
        modifier
            .height(Space.touch)
            .clickable(role = Role.Switch, onClick = onToggle)
            .semantics(mergeDescendants = true) { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .height(34.dp)
                .clip(shape)
                .then(
                    if (enabled) Modifier.background(WaraqaColors.Moon, shape)
                    else Modifier.border(1.dp, WaraqaColors.MoonMuted, shape),
                )
                .padding(horizontal = Space.lg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stringResource(if (enabled) R.string.capture_auto_on else R.string.capture_auto_off),
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) WaraqaColors.Night else WaraqaColors.Moon,
            )
        }
    }
}

@Composable
internal fun ChromeIconButton(
    iconRes: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
) {
    Box(
        modifier
            .size(Space.touch)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(iconRes), contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
    }
}

/** The last shots as a little pile. Tapping opens the batch sheet. */
@Composable
internal fun ThumbnailStack(pages: List<BatchPage>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.capture_stack_description, pages.size, pages.size)
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .size(width = 64.dp, height = 76.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        // The cards behind fan out towards the page's trailing edge in either reading direction.
        val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
        for (depth in minOf(pages.size - 1, 2) downTo 1) {
            Box(
                Modifier
                    .size(width = 46.dp, height = 60.dp)
                    .graphicsLayer {
                        rotationZ = 4f * depth * direction
                        translationX = 2.dp.toPx() * depth * direction
                    }
                    .background(WaraqaColors.Paper.copy(alpha = 0.55f / depth), shape),
            )
        }
        // A brand new page has no picture for a moment; the previous one covers that gap.
        val top = pages.lastOrNull { it.thumb != null }?.thumb
        Box(
            Modifier
                .size(width = 46.dp, height = 60.dp)
                .clip(shape)
                .background(WaraqaColors.NightRaised, shape)
                .border(1.dp, Color.White.copy(alpha = 0.7f), shape),
        ) {
            if (top != null) {
                Image(
                    bitmap = top,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

/** The primary action, so it takes the accent colour. */
@Composable
internal fun DoneButton(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val description = pluralStringResource(R.plurals.capture_done_description, count, count)
    Row(
        modifier
            .height(44.dp)
            .clip(CircleShape)
            .background(WaraqaColors.Seal)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(start = 8.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .size(28.dp)
                .background(Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = WaraqaColors.Seal,
            )
        }
        Text(
            text = stringResource(R.string.capture_done),
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            modifier = Modifier.padding(start = 2.dp),
        )
        Icon(
            painterResource(R.drawable.ic_chevron_forward),
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** A short message over the viewfinder. Tappable only when [onClick] is given. */
@Composable
internal fun HintPill(text: String?, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    // The last text is kept while fading out; otherwise the pill would empty before it disappeared.
    val shown = remember { arrayOfNulls<String>(1) }
    if (text != null) shown[0] = text
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(160)),
        exit = fadeOut(tween(220)),
        modifier = modifier,
    ) {
        Box(
            Modifier
                .clip(CircleShape)
                .background(WaraqaColors.CameraScrim)
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .padding(horizontal = Space.lg, vertical = Space.sm),
        ) {
            Text(
                text = shown[0].orEmpty(),
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
            )
        }
    }
}

@Composable
internal fun FlatTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(Space.touch)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.lg),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = WaraqaColors.Moon)
    }
}

@Composable
internal fun PrimaryPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(52.dp)
            .clip(CircleShape)
            .background(WaraqaColors.Seal)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.xxl),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = Color.White)
    }
}
