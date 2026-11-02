package app.waraqa.app.crop

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.waraqa.R
import app.waraqa.app.Route
import app.waraqa.app.WaraqaApp
import app.waraqa.core.Page
import app.waraqa.core.Point
import app.waraqa.core.Quad
import app.waraqa.data.DocumentRepository
import app.waraqa.designsystem.ActionTile
import app.waraqa.designsystem.ImageLoader
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.SealPillButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.WaraqaTheme
import app.waraqa.imaging.Imaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot

private const val DISPLAY_LONG_SIDE = 2048
private const val ANALYSIS_LONG_SIDE = 1024
private const val EDGE_MAP_LONG_SIDE = 320
private const val LOUPE_ZOOM = 2.6f
private const val SNAP_RADIUS = 0.018f

private val QuadSaver = listSaver<MutableState<Quad>, Float>(
    save = { state -> state.value.corners().flatMap { listOf(it.x, it.y) } },
    restore = { v ->
        mutableStateOf(Quad(Point(v[0], v[1]), Point(v[2], v[3]), Point(v[4], v[5]), Point(v[6], v[7])))
    },
)

private class CropImages(val display: ImageBitmap, val edges: EdgeMap?)

private suspend fun loadImages(repository: DocumentRepository, route: Route.Crop): CropImages? =
    withContext(Dispatchers.IO) {
        val file = repository.originalFile(route.documentId, route.pageId)
        val display = ImageLoader.decodeSampled(file, DISPLAY_LONG_SIDE) ?: return@withContext null
        val small = ImageLoader.decodeSampled(file, EDGE_MAP_LONG_SIDE, software = true)
        val edges = small?.let {
            try {
                EdgeMap.from(it)
            } finally {
                it.recycle()
            }
        }
        CropImages(display.asImageBitmap(), edges)
    }

/** A dark lightbox in either theme: the photo's own light should be the brightest thing on screen. */
@Composable
fun CropScreen(route: Route.Crop, app: WaraqaApp, onDone: () -> Unit) {
    val documents by app.repository.documents.collectAsStateWithLifecycle()
    val page = documents.firstOrNull { it.id == route.documentId }?.pages?.firstOrNull { it.id == route.pageId }
    WaraqaTheme(darkTheme = true) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            if (page == null) {
                // After process death the list can arrive a moment after we do. Only leave if it stays gone.
                LaunchedEffect(Unit) {
                    delay(1500)
                    onDone()
                }
                CircularProgressIndicator(
                    Modifier.align(Alignment.Center).size(28.dp),
                    color = MaterialTheme.colorScheme.onBackground,
                    strokeWidth = 2.dp,
                )
            } else {
                CropContent(route, app, page, onDone)
            }
        }
    }
}

@Composable
private fun CropContent(route: Route.Crop, app: WaraqaApp, page: Page, onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val controller = app.controller
    val scope = rememberCoroutineScope()
    var quad by rememberSaveable(saver = QuadSaver) { mutableStateOf(page.edit.quad) }
    var images by remember { mutableStateOf<CropImages?>(null) }
    var failed by remember { mutableStateOf(false) }
    var detecting by remember { mutableStateOf(false) }

    LaunchedEffect(route) {
        try {
            images = loadImages(app.repository, route)
            failed = images == null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }

    var animation by remember { mutableStateOf<Job?>(null) }
    var animationTarget by remember { mutableStateOf<Quad?>(null) }
    // Mid-animation what counts is the destination: the path to it can pass through odd shapes.
    val quadUsable by remember { derivedStateOf { (animationTarget ?: quad).isUsable() } }

    fun stopAnimation() {
        animation?.cancel()
        animationTarget = null
    }

    fun animateTo(target: Quad) {
        stopAnimation()
        animationTarget = target
        animation = scope.launch {
            val from = quad
            // Critically damped: an overshoot would carry the corners outside the image.
            animate(0f, 1f, animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)) { value, _ ->
                quad = from.lerpTo(target, value.coerceIn(0f, 1f))
            }
            quad = target
            animationTarget = null
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(WaraqaIcons.Back, stringResource(R.string.action_back), onDone)
            Text(
                stringResource(R.string.crop_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.onBackground,
                modifier = Modifier.padding(start = Space.xs),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val loaded = images
            when {
                loaded != null -> QuadEditor(
                    image = loaded.display,
                    edges = loaded.edges,
                    page = page,
                    quad = { quad },
                    onQuadChange = { quad = it },
                    onDragStart = ::stopAnimation,
                )
                failed -> Text(
                    stringResource(R.string.crop_load_failed),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onBackground,
                    modifier = Modifier.padding(Space.xl),
                )
                else -> CircularProgressIndicator(Modifier.size(28.dp), color = colors.onBackground, strokeWidth = 2.dp)
            }
            if (loaded != null && !quadUsable) {
                // Over the editor rather than in the layout: resizing it would move the handles mid-drag.
                Text(
                    stringResource(R.string.crop_invalid),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.error,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(Space.sm)
                        .background(colors.background, MaterialTheme.shapes.small)
                        .padding(horizontal = Space.md, vertical = Space.sm),
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = Space.md, vertical = Space.sm),
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ActionTile(
                WaraqaIcons.Auto,
                stringResource(R.string.crop_auto),
                onClick = {
                    if (detecting) return@ActionTile
                    detecting = true
                    scope.launch {
                        val found = try {
                            withContext(Dispatchers.Default) {
                                val file = app.repository.originalFile(route.documentId, route.pageId)
                                val bitmap = ImageLoader.decodeSampled(file, ANALYSIS_LONG_SIDE, software = true)
                                try {
                                    // Null means unsure. Either way the current crop stays as it is.
                                    bitmap?.let(Imaging::detectQuadClassic)?.takeIf { it.isUsable() }
                                } finally {
                                    bitmap?.recycle()
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        detecting = false
                        if (found != null) animateTo(found) else controller.message(R.string.crop_not_found)
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !detecting && images != null,
            )
            ActionTile(
                WaraqaIcons.NoCrop,
                stringResource(R.string.crop_none),
                onClick = { animateTo(Quad.FULL) },
                modifier = Modifier.weight(1f),
                enabled = images != null,
            )
            SealPillButton(
                text = stringResource(R.string.action_done),
                icon = WaraqaIcons.Check,
                onClick = {
                    // Mid-animation, the quad on screen is only on its way to what the user chose.
                    val result = animationTarget ?: quad
                    // Imaging.warp throws on anything else, so an unusable outline must never be stored.
                    if (result.isUsable()) {
                        controller.editPage(route.documentId, route.pageId) { it.copy(quad = result) }
                        onDone()
                    }
                },
                enabled = images != null && quadUsable,
                modifier = Modifier.weight(1.6f),
            )
        }
    }
}

@Composable
private fun QuadEditor(
    image: ImageBitmap,
    edges: EdgeMap?,
    page: Page,
    quad: () -> Quad,
    onQuadChange: (Quad) -> Unit,
    onDragStart: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val description = stringResource(R.string.crop_canvas_description)
    val latestQuad by rememberUpdatedState(quad)
    val latestChange by rememberUpdatedState(onQuadChange)
    val latestDragStart by rememberUpdatedState(onDragStart)

    var active by remember { mutableIntStateOf(-1) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    val scrimColor = Color(0xA6000000)
    val invalidColor = MaterialTheme.colorScheme.error

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val (insetPx, hitRadius, loupeRadius, loupeGap) = with(density) {
            listOf(28.dp.toPx(), 34.dp.toPx(), 58.dp.toPx(), 96.dp.toPx())
        }
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val geometry = remember(widthPx, heightPx, image, page.edit.rotation) {
            CropGeometry(widthPx, heightPx, image.width, image.height, page.edit.rotation, insetPx)
        }

        Canvas(
            Modifier
                .fillMaxSize()
                // Corners often sit by the screen edge, where a drag would otherwise trigger Back.
                .systemGestureExclusion()
                .semantics { contentDescription = description }
                .pointerInput(geometry, edges) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val handle = nearestHandle(latestQuad(), geometry, down.position, hitRadius)
                        if (handle < 0) return@awaitEachGesture
                        down.consume()
                        latestDragStart()
                        active = handle
                        finger = down.position
                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        // Keeps the grip offset, so a handle doesn't jump to the fingertip when grabbed.
                        val grip = if (Handles.isCorner(handle)) {
                            val at = geometry.toView(latestQuad().corner(handle))
                            Offset(at.x - down.position.x, at.y - down.position.y)
                        } else {
                            Offset.Zero
                        }
                        var snapped: Point? = null
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.positionChange()
                            change.consume()
                            finger = change.position
                            val current = latestQuad()
                            if (Handles.isCorner(handle)) {
                                val raw = geometry.toImage(finger.x + grip.x, finger.y + grip.y)
                                val snap = edges?.snapCorner(raw, SNAP_RADIUS)
                                if (snap != null && snapped == null) {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                                }
                                snapped = snap
                                // A snap the outline can't take must not stop the finger's own position counting.
                                val viaSnap = snap?.let { current.movingCorner(handle, it) }
                                latestChange(if (viaSnap != null && viaSnap !== current) viaSnap else current.movingCorner(handle, raw))
                            } else {
                                latestChange(current.movingEdge(handle, delta.x, delta.y, geometry))
                            }
                        }
                        active = -1
                    }
                },
        ) {
            val current = quad()
            val corners = current.corners().map { geometry.toView(it) }
            val outlineColor = if (current.isUsable()) Color.White else invalidColor
            drawScene(image, geometry, corners, scrimColor, lineWidth = 1.5.dp.toPx(), outlineColor)
            drawHandles(corners, active)
            if (active >= 0) {
                drawLoupe(image, geometry, corners, scrimColor, outlineColor, focusFor(active, corners), finger, loupeRadius, loupeGap)
            }
        }
    }
}

private fun nearestHandle(quad: Quad, geometry: CropGeometry, at: Offset, hitRadius: Float): Int {
    val corners = quad.corners().map { geometry.toView(it) }
    var best = -1
    var bestDistance = hitRadius
    corners.forEachIndexed { index, c ->
        val d = hypot(c.x - at.x, c.y - at.y)
        if (d < bestDistance) {
            bestDistance = d
            best = index
        }
    }
    // Corners win over edges: only look for an edge if no corner is within reach.
    if (best >= 0) return best
    for (edge in 0 until 4) {
        val a = corners[edge]
        val b = corners[(edge + 1) % 4]
        val d = hypot((a.x + b.x) / 2f - at.x, (a.y + b.y) / 2f - at.y)
        if (d < bestDistance) {
            bestDistance = d
            best = edge + 4
        }
    }
    return best
}

private fun focusFor(handle: Int, corners: List<Point>): Offset {
    if (Handles.isCorner(handle)) return Offset(corners[handle].x, corners[handle].y)
    val a = corners[Handles.edgeStart(handle)]
    val b = corners[Handles.edgeEnd(handle)]
    return Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
}

private fun DrawScope.drawPhoto(image: ImageBitmap, geometry: CropGeometry) {
    val w = (image.width * geometry.scale).toInt()
    val h = (image.height * geometry.scale).toInt()
    val center = Offset(geometry.left + geometry.width / 2f, geometry.top + geometry.height / 2f)
    rotate(geometry.rotation.degrees.toFloat(), pivot = center) {
        drawImage(
            image = image,
            dstOffset = IntOffset((center.x - w / 2f).toInt(), (center.y - h / 2f).toInt()),
            dstSize = IntSize(w, h),
            filterQuality = FilterQuality.Medium,
        )
    }
}

private fun DrawScope.drawScene(
    image: ImageBitmap,
    geometry: CropGeometry,
    corners: List<Point>,
    scrim: Color,
    lineWidth: Float,
    outlineColor: Color,
) {
    drawPhoto(image, geometry)
    val outline = Path().apply {
        moveTo(corners[0].x, corners[0].y)
        for (i in 1..3) lineTo(corners[i].x, corners[i].y)
        close()
    }
    val outside = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(Rect(Offset(geometry.left, geometry.top), Size(geometry.width, geometry.height)))
        addPath(outline)
    }
    drawPath(outside, scrim)
    // White with a dark underlay stays visible over any photo, light or dark.
    drawPath(outline, Color(0x66000000), style = Stroke(lineWidth * 2.2f, join = StrokeJoin.Round))
    drawPath(outline, outlineColor, style = Stroke(lineWidth, join = StrokeJoin.Round))
}

private fun DrawScope.drawHandles(corners: List<Point>, active: Int) {
    val shade = Color(0x80000000)
    val radius = 9.dp.toPx()
    corners.forEachIndexed { index, c ->
        val at = Offset(c.x, c.y)
        val r = if (active == index) radius * 1.3f else radius
        drawCircle(shade, r + 2.dp.toPx(), at)
        drawCircle(Color.White, r, at)
    }
    for (edge in 0 until 4) {
        val a = corners[edge]
        val b = corners[(edge + 1) % 4]
        val mid = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
        val length = hypot(b.x - a.x, b.y - a.y).coerceAtLeast(1f)
        val half = 11.dp.toPx()
        val ux = (b.x - a.x) / length * half
        val uy = (b.y - a.y) / length * half
        val thick = if (active == edge + 4) 7.dp.toPx() else 5.dp.toPx()
        drawLine(shade, Offset(mid.x - ux, mid.y - uy), Offset(mid.x + ux, mid.y + uy), thick + 3.dp.toPx(), StrokeCap.Round)
        drawLine(Color.White, Offset(mid.x - ux, mid.y - uy), Offset(mid.x + ux, mid.y + uy), thick, StrokeCap.Round)
    }
}

/** A circle showing the photo magnified around the handle, placed clear of the finger with a crosshair at its centre. */
private fun DrawScope.drawLoupe(
    image: ImageBitmap,
    geometry: CropGeometry,
    corners: List<Point>,
    scrim: Color,
    outlineColor: Color,
    focus: Offset,
    finger: Offset,
    radius: Float,
    gap: Float,
) {
    val margin = radius + 8.dp.toPx()
    // Above the finger; if there's no room above, to whichever side has more space.
    val center = if (finger.y - gap - radius >= 0f) {
        Offset(finger.x.coerceIn(margin, size.width - margin), finger.y - gap)
    } else {
        val sideways = if (finger.x > size.width / 2f) -gap else gap
        Offset((finger.x + sideways * 1.4f).coerceIn(margin, size.width - margin), (finger.y + radius).coerceIn(margin, size.height - margin))
    }
    val circle = Path().apply {
        addOval(Rect(center, radius))
    }
    drawCircle(Color(0xFF000000), radius, center)
    clipPath(circle, ClipOp.Intersect) {
        translate(center.x, center.y) {
            scale(LOUPE_ZOOM, LOUPE_ZOOM, pivot = Offset.Zero) {
                translate(-focus.x, -focus.y) {
                    drawScene(image, geometry, corners, scrim, lineWidth = 1.dp.toPx() / LOUPE_ZOOM, outlineColor)
                }
            }
        }
    }
    drawCircle(Color(0x80000000), radius + 1.5.dp.toPx(), center, style = Stroke(2.5.dp.toPx()))
    drawCircle(Color.White, radius, center, style = Stroke(1.5.dp.toPx()))
    val arm = 12.dp.toPx()
    val stroke = 1.dp.toPx()
    drawLine(Color(0x80000000), Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), stroke * 3f)
    drawLine(Color(0x80000000), Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), stroke * 3f)
    drawLine(Color.White, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), stroke)
    drawLine(Color.White, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), stroke)
}
