package app.waraqa.app.review

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import app.waraqa.R
import app.waraqa.app.common.imageKey
import app.waraqa.app.common.outputAspect
import app.waraqa.app.documentBounds
import app.waraqa.core.Document
import app.waraqa.core.Page
import app.waraqa.core.PageFilter
import app.waraqa.data.DocumentRepository
import app.waraqa.designsystem.ImageLoader
import app.waraqa.designsystem.PaperSheet
import app.waraqa.designsystem.QuietButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcon
import app.waraqa.designsystem.WaraqaIcons
import kotlinx.coroutines.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Swiping follows the layout direction, so page 2 lies to the left in Arabic. The images themselves never mirror. */
@Composable
internal fun PagePager(
    state: PagerState,
    document: Document,
    pages: List<Page>,
    repository: DocumentRepository,
    preview: FilterPreview?,
    onPreviewConsumed: (pageId: String, filter: PageFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    HorizontalPager(
        state = state,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = Space.xl, vertical = Space.lg),
        pageSpacing = Space.lg,
        beyondViewportPageCount = 1,
        key = { index -> pages.getOrNull(index)?.id ?: index },
    ) { index ->
        val page = pages.getOrNull(index) ?: return@HorizontalPager
        val number = index + 1
        val description = stringResource(R.string.review_page_description, number)
        ReviewPage(
            document = document,
            page = page,
            repository = repository,
            isCurrent = index == state.settledPage,
            preview = preview?.takeIf { it.pageId == page.id }?.image,
            onFullLoaded = { onPreviewConsumed(page.id, page.edit.filter) },
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = description },
        )
    }
}

/** One image with the number of quarter turns already baked into it, so on-screen rotation stays continuous. */
private class ShownImage(val image: ImageBitmap, val turns: Int, val key: String)

@Composable
private fun ReviewPage(
    document: Document,
    page: Page,
    repository: DocumentRepository,
    isCurrent: Boolean,
    preview: ImageBitmap?,
    onFullLoaded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val key = page.imageKey(document.id)

    // Rotation only ever counts up, so the page always turns the way the icon says it will.
    var turns by remember(page.id) { mutableIntStateOf(page.edit.rotation.ordinal) }
    var seenRotation by remember(page.id) { mutableStateOf(page.edit.rotation) }
    if (seenRotation != page.edit.rotation) {
        turns += (page.edit.rotation.ordinal - seenRotation.ordinal + 4) % 4
        seenRotation = page.edit.rotation
    }
    val angle by animateFloatAsState(
        targetValue = turns * 90f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "page-turn",
    )

    var shown by remember(page.id) {
        mutableStateOf(ImageLoader.peek("f/$key")?.let { ShownImage(it, turns, key) })
    }
    var failed by remember(page.id) { mutableStateOf(false) }
    var attempt by remember(page.id) { mutableIntStateOf(0) }
    val currentTurns by rememberUpdatedState(turns)

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val targetPx = with(LocalDensity.current) { max(maxWidth, maxHeight).toPx().toInt() }

        LaunchedEffect(key, document.updatedAtMillis, attempt, targetPx) {
            failed = false
            try {
                if (shown?.key != key && preview == null) {
                    // The small render first, so the page never sits blank while the big one decodes.
                    val thumb = ImageLoader.load("t480/$key", repository.thumbnailFile(document.id, page.id), 480)
                    if (thumb != null && shown?.key != key) shown = ShownImage(thumb, currentTurns, key)
                }
                val full = ImageLoader.load("f/$key", repository.renderedFile(document.id, page.id), targetPx)
                if (full != null) {
                    shown = ShownImage(full, currentTurns, key)
                    onFullLoaded()
                } else if (shown == null) {
                    failed = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (shown == null) failed = true
            }
        }

        val current = shown
        val shownTurns = current?.turns ?: turns
        // Before any image: a blank sheet of the right shape, so nothing jumps when it arrives.
        val aspect = current?.image?.let { it.width.toFloat() / it.height } ?: page.outputAspect()
        val (w, h) = fit(maxWidth, maxHeight, aspect)
        val (turnedW, _) = fit(maxWidth, maxHeight, 1f / aspect)
        val turnedScale = if (h > 0.dp) turnedW / h else 1f

        PaperSheet(
            Modifier
                .then(if (isCurrent) Modifier.documentBounds(document.id) else Modifier)
                .size(w, h)
                .graphicsLayer {
                    val theta = angle - shownTurns * 90f
                    val sideways = abs(sin(theta * PI.toFloat() / 180f))
                    val scale = 1f + (turnedScale - 1f) * sideways
                    rotationZ = theta
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            val image = preview ?: current?.image
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds,
                    filterQuality = FilterQuality.Medium,
                )
            } else if (failed) {
                Column(Modifier.align(Alignment.Center).padding(Space.lg), horizontalAlignment = Alignment.CenterHorizontally) {
                    val ink = Color(0xFF17181C)
                    WaraqaIcon(WaraqaIcons.BrokenPage, null, size = 32.dp, tint = ink)
                    Text(
                        stringResource(R.string.error_load_page),
                        style = MaterialTheme.typography.bodyMedium,
                        color = ink,
                        modifier = Modifier.padding(vertical = Space.sm),
                    )
                    QuietButton(stringResource(R.string.action_retry), { attempt++ }, color = ink)
                }
            }
        }
    }
}

private fun fit(maxW: Dp, maxH: Dp, aspect: Float): Pair<Dp, Dp> {
    val width = min(maxW.value, maxH.value * aspect)
    return Dp(width) to Dp(width / aspect)
}
