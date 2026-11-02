package app.waraqa.app.review

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.waraqa.R
import app.waraqa.app.common.PageThumbnail
import app.waraqa.core.Document
import app.waraqa.core.Page
import app.waraqa.data.DocumentRepository
import app.waraqa.designsystem.PaperSheet
import app.waraqa.designsystem.Space

// The visible sheet is smaller than this; the rest is touch target.
private val ThumbWidth = 48.dp
private val ThumbHeight = 62.dp
private val ThumbGap = 4.dp

/**
 * Tap a page to jump to it; press and hold to lift it and drag it to a new position. Gestures live
 * on the row rather than on each item: an item moves under the finger as it reorders, which would
 * corrupt the positions an item-level gesture detector sees.
 */
@Composable
fun ThumbnailStrip(
    document: Document,
    pages: List<Page>,
    currentPageId: String,
    repository: DocumentRepository,
    onSelect: (index: Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val edgeZone = with(density) { 40.dp.toPx() }
    val maxAutoScroll = with(density) { 6.dp.toPx() }

    // The working order during a drag. It's committed once on drop, then follows the document again.
    val order = remember { mutableStateListOf<Page>().apply { addAll(pages) } }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragStartIndex by remember { mutableIntStateOf(-1) }
    var dragStartOffset by remember { mutableIntStateOf(0) }
    var dragTotal by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(pages) {
        if (draggingId == null) {
            order.clear()
            order.addAll(pages)
        }
    }
    val latestOnMove by rememberUpdatedState(onMove)
    val latestPages by rememberUpdatedState(pages)

    fun draggedInfo(): LazyListItemInfo? = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == draggingId }

    fun displacement(): Float {
        val info = draggedInfo() ?: return dragTotal
        return dragStartOffset + dragTotal - info.offset
    }

    fun updateTarget() {
        val info = draggedInfo() ?: return
        // Layout info lags the list until the next frame. Acting on it again would swap straight back.
        if (order.indexOfFirst { it.id == draggingId } != info.index) return
        val center = dragStartOffset + dragTotal + info.size / 2f
        val others = listState.layoutInfo.visibleItemsInfo
            .filter { it.key != draggingId }
            .map { it.index to (it.offset + it.size / 2f) }
        val target = reorderTarget(info.index, center, others)
        if (target != info.index) {
            // A lazy list anchors its scroll to the first visible item's key, so moving that item
            // would drag the whole row along unless the position is pinned.
            val firstIndex = listState.firstVisibleItemIndex
            val firstOffset = listState.firstVisibleItemScrollOffset
            order.moveItem(info.index, target)
            if (info.index == firstIndex || target == firstIndex) listState.requestScrollToItem(firstIndex, firstOffset)
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
    }

    // Follows the current page, and scrolls while a lifted page is held near either edge.
    LaunchedEffect(currentPageId) {
        val index = pages.indexOfFirst { it.id == currentPageId }
        if (index >= 0 && draggingId == null) listState.animateScrollToItem(index, scrollOffset = -listState.layoutInfo.viewportSize.width / 3)
    }
    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        while (true) {
            withFrameNanos { }
            val info = draggedInfo() ?: continue
            val layout = listState.layoutInfo
            val start = dragStartOffset + dragTotal
            val end = start + info.size
            val speed = when {
                start < layout.viewportStartOffset + edgeZone ->
                    -((layout.viewportStartOffset + edgeZone - start) / edgeZone).coerceAtMost(1f)
                end > layout.viewportEndOffset - edgeZone ->
                    ((end - layout.viewportEndOffset + edgeZone) / edgeZone).coerceAtMost(1f)
                else -> 0f
            }
            // Only when moving toward that edge, so that lifting a page already near it stays still.
            if (speed * dragTotal > 0f) {
                // The lifted item stays under the finger: displacement() absorbs the scroll.
                listState.scrollBy(speed * maxAutoScroll)
                updateTarget()
            }
        }
    }

    val moveEarlier = stringResource(R.string.move_earlier)
    val moveLater = stringResource(R.string.move_later)
    val ink = MaterialTheme.colorScheme.onBackground

    LazyRow(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(rtl) {
                val touchSlop = viewConfiguration.touchSlop
                val holdMillis = viewConfiguration.longPressTimeoutMillis
                awaitEachGesture {
                    // The Initial pass sees the touch before the items' clickable consumes it. Nothing is
                    // consumed until the hold completes, so taps and scrolling still work as usual.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val interrupted = withTimeoutOrNull(holdMillis) {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            if (change == null || !change.pressed) break
                            if ((change.position - down.position).getDistance() > touchSlop) break
                        }
                        true
                    }
                    if (interrupted == true) return@awaitEachGesture

                    val layout = listState.layoutInfo
                    // Item offsets count from the list's start edge and from past the leading padding.
                    val along = (if (rtl) size.width - down.position.x else down.position.x) + layout.viewportStartOffset
                    val hit = layout.visibleItemsInfo.firstOrNull { along >= it.offset && along < it.offset + it.size }
                        ?: return@awaitEachGesture
                    draggingId = hit.key as? String
                    dragStartIndex = hit.index
                    dragStartOffset = hit.offset
                    dragTotal = 0f
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)

                    var dropped = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // Consuming takes the gesture from the item's click and the row's scroll.
                            event.changes.forEach { it.consume() }
                            if (!change.pressed) {
                                dropped = true
                                break
                            }
                            val moved = change.position.x - change.previousPosition.x
                            dragTotal += if (rtl) -moved else moved
                            updateTarget()
                        }
                    } finally {
                        val id = draggingId
                        val to = order.indexOfFirst { it.id == id }
                        draggingId = null
                        if (dropped && to >= 0 && to != dragStartIndex) {
                            latestOnMove(dragStartIndex, to)
                        } else if (!dropped) {
                            order.clear()
                            order.addAll(latestPages)
                        }
                    }
                }
            },
        contentPadding = PaddingValues(horizontal = Space.lg, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(ThumbGap),
    ) {
        itemsIndexed(order, key = { _, page -> page.id }, contentType = { _, _ -> "page" }) { index, page ->
            val isDragged = page.id == draggingId
            val lift by animateFloatAsState(
                targetValue = if (isDragged) 1.14f else 1f,
                animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium),
                label = "thumb-lift",
            )
            val current = page.id == currentPageId
            val number = index + 1
            val description = stringResource(R.string.review_page_description, number)
            Box(
                Modifier
                    .then(if (isDragged) Modifier.zIndex(1f) else Modifier.animateItem())
                    .graphicsLayer {
                        if (isDragged) {
                            val shift = displacement()
                            translationX = if (rtl) -shift else shift
                        }
                        scaleX = lift
                        scaleY = lift
                    }
                    .size(ThumbWidth, ThumbHeight)
                    .then(if (current) Modifier.border(2.dp, ink) else Modifier)
                    .clickable { onSelect(index) }
                    .semantics {
                        contentDescription = description
                        selected = current
                        val moves = buildList {
                            if (index > 0) {
                                add(
                                    CustomAccessibilityAction(moveEarlier) {
                                        latestOnMove(index, index - 1)
                                        true
                                    },
                                )
                            }
                            if (index < order.lastIndex) {
                                add(
                                    CustomAccessibilityAction(moveLater) {
                                        latestOnMove(index, index + 1)
                                        true
                                    },
                                )
                            }
                        }
                        customActions = moves
                    },
                contentAlignment = Alignment.Center,
            ) {
                PaperSheet(Modifier.size(ThumbWidth - 4.dp, ThumbHeight - 4.dp).clipToBounds()) {
                    PageThumbnail(repository, document.id, page, document.updatedAtMillis, targetPx = 180)
                    Text(
                        "$number",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .background(Color(0x99000000))
                            .padding(horizontal = 3.dp),
                    )
                }
            }
        }
    }
}
