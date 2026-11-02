package app.waraqa.capture

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The batch at a glance, over the live camera. Drawn in the camera's own window rather than a dialog,
 * so the camera flow never pauses and dismissing it is instant.
 */
@Composable
internal fun BatchSheet(
    visible: Boolean,
    pages: List<BatchPage>,
    onDismiss: () -> Unit,
    onDelete: (BatchPage) -> Unit,
    onRetake: (BatchPage) -> Unit,
    onNeedThumbnail: (BatchPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    var backProgress by remember { mutableFloatStateOf(0f) }
    val dragOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    PredictiveBackHandler(enabled = visible) { progress ->
        try {
            progress.collect { backProgress = it.progress }
            onDismiss()
        } catch (e: CancellationException) {
            throw e
        } finally {
            backProgress = 0f
        }
    }

    LaunchedEffect(visible) {
        if (visible) dragOffset.snapTo(0f)
    }

    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(tween(180)), exit = fadeOut(tween(180))) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f))
                    .clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss),
            )
        }
        AnimatedVisibility(
            visible,
            enter = slideInVertically(tween(240)) { it },
            exit = slideOutVertically(tween(200)) { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = dragOffset.value + 80.dp.toPx() * backProgress
                        alpha = 1f - 0.2f * backProgress
                    }
                    .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                    .background(WaraqaColors.NightRaised)
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            scope.launch { dragOffset.snapTo((dragOffset.value + delta).coerceAtLeast(0f)) }
                        },
                        onDragStopped = { velocity ->
                            if (dragOffset.value > 120f || velocity > 800f) onDismiss()
                            else scope.launch { dragOffset.animateTo(0f, tween(160)) }
                        },
                    )
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                    .padding(bottom = Space.lg),
            ) {
                Box(Modifier.fillMaxWidth().padding(top = Space.md), contentAlignment = Alignment.Center) {
                    Box(
                        Modifier
                            .size(width = 36.dp, height = 4.dp)
                            .background(WaraqaColors.MoonMuted, RoundedCornerShape(2.dp)),
                    )
                }
                Text(
                    stringResource(R.string.batch_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = WaraqaColors.Moon,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.md),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = Space.lg),
                    horizontalArrangement = Arrangement.spacedBy(Space.md),
                ) {
                    items(pages, key = { it.id }) { page ->
                        val number = pages.indexOf(page) + 1
                        LaunchedEffect(page) { onNeedThumbnail(page) }
                        BatchTile(page, number, onDelete, onRetake)
                    }
                }
            }
        }
    }
}

@Composable
private fun BatchTile(page: BatchPage, number: Int, onDelete: (BatchPage) -> Unit, onRetake: (BatchPage) -> Unit) {
    val thumb = page.thumb
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.width(124.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 124.dp, height = 164.dp)
                .clip(shape)
                .background(WaraqaColors.NightSunken, shape),
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb,
                    contentDescription = stringResource(R.string.batch_page_number, number),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            ChromeIconButton(
                iconRes = R.drawable.ic_retake,
                description = stringResource(R.string.batch_retake, number),
                onClick = { onRetake(page) },
            )
            Text(
                number.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = WaraqaColors.MoonMuted,
            )
            ChromeIconButton(
                iconRes = R.drawable.ic_delete,
                description = stringResource(R.string.batch_delete, number),
                onClick = { onDelete(page) },
            )
        }
    }
}
