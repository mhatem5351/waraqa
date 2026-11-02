package app.waraqa.capture

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaActionSound
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.viewfinder.compose.MutableCoordinateTransformer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.waraqa.core.CapturedPage
import app.waraqa.core.Quad
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaColors
import app.waraqa.designsystem.WaraqaTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Full-screen batch scanner. Handles its own camera permission request.
 *
 * @param workDir directory for captured JPEGs. The receiver of [onFinished] takes ownership of the files.
 * @param singleShot return right after one capture, as used by Retake.
 * @param onFinished called with pages in capture order. Never called with an empty list.
 * @param onCancel called when the user leaves without keeping any page.
 */
@Composable
fun CaptureScreen(
    workDir: java.io.File,
    onFinished: (List<CapturedPage>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    singleShot: Boolean = false,
) {
    CaptureScreenContent(workDir, onFinished, onCancel, modifier, singleShot, debugQuad = null, statsLogging = false)
}

/** Camera chrome stays dark in both app themes. [debugQuad] replaces detection, for debug builds only. */
@Composable
internal fun CaptureScreenContent(
    workDir: java.io.File,
    onFinished: (List<CapturedPage>) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier,
    singleShot: Boolean,
    debugQuad: (() -> Quad?)?,
    statsLogging: Boolean,
) {
    WaraqaTheme(darkTheme = true) {
        Box(modifier.fillMaxSize().background(WaraqaColors.NightSunken)) {
            CameraPermissionGate(onCancel) {
                Scanner(workDir, onFinished, onCancel, singleShot, debugQuad, statsLogging)
            }
        }
    }
}

private val PagesSaver: Saver<SnapshotStateList<BatchPage>, ArrayList<String>> = Saver(
    save = { list -> ArrayList(list.mapNotNull { page -> page.captured?.let(CapturedPageCodec::encode) }) },
    restore = { saved ->
        val pages = saved.mapNotNull(CapturedPageCodec::decode)
        mutableStateListOf<BatchPage>().apply {
            pages.forEachIndexed { index, page -> add(BatchPage(index + 1L, page)) }
        }
    },
)

@Composable
private fun Scanner(
    workDir: java.io.File,
    onFinished: (List<CapturedPage>) -> Unit,
    onCancel: () -> Unit,
    singleShot: Boolean,
    debugQuad: (() -> Quad?)?,
    statsLogging: Boolean,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val pages = rememberSaveable(saver = PagesSaver) { mutableStateListOf<BatchPage>() }
    val shutterSound = remember { if (MediaActionSound.mustPlayShutterSound()) MediaActionSound() else null }

    val controller = remember {
        ScanController(
            context = context,
            workDir = workDir,
            pages = pages,
            singleShot = singleShot,
            onSingleShotSaved = { page -> currentOnFinished(listOf(page)) },
            onShutterFeedback = {
                view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                shutterSound?.play(MediaActionSound.SHUTTER_CLICK)
            },
            debugQuad = debugQuad,
            statsLogging = statsLogging,
        )
    }
    // Set before any frame arrives: the analyzer otherwise starts with auto-capture on.
    val prefs = remember { CapturePrefs(context).also { controller.analyzer.autoEnabled = it.autoCapture } }
    var autoEnabled by remember { mutableStateOf(prefs.autoCapture) }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    var retryCount by remember { mutableIntStateOf(0) }

    // The sheet is the only way to edit; once the last page is gone it has nothing to show.
    LaunchedEffect(pages.size) { if (pages.isEmpty()) sheetOpen = false }

    LaunchedEffect(autoEnabled, sheetOpen, confirmLeave) {
        controller.analyzer.autoEnabled = autoEnabled
        controller.analyzer.suspended = sheetOpen || confirmLeave
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraOwner = remember(lifecycleOwner) { PauseBoundLifecycleOwner(lifecycleOwner) }
    DisposableEffect(cameraOwner) { onDispose { cameraOwner.release() } }
    DisposableEffect(controller) {
        onDispose {
            controller.dispose()
            shutterSound?.release()
        }
    }

    KeepScreenAwakeWithDarkBars()
    LockPortraitWhileOpen()
    TrackDeviceOrientation(controller)

    val configuration = LocalConfiguration.current
    val portrait = configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    val displayRotation = view.display?.rotation ?: Surface.ROTATION_0
    controller.displayRotationDegrees = displayRotation.toDegrees()

    LaunchedEffect(cameraOwner, displayRotation, portrait, retryCount) {
        controller.cameraFailed = false
        try {
            controller.bind(cameraOwner, displayRotation, portrait)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e("WaraqaScan", "Could not start the camera", t)
            controller.cameraFailed = true
        }
    }

    val leave = {
        when {
            sheetOpen -> sheetOpen = false
            controller.retakeTargetId != null -> controller.retakeTargetId = null
            pages.isNotEmpty() && !singleShot -> confirmLeave = true
            else -> currentOnCancel()
        }
    }
    BackHandler(onBack = leave)

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            // Key handlers must sit outside the focus target to see its events.
            .onPreviewKeyEvent { event ->
                val isVolume = event.key == Key.VolumeUp || event.key == Key.VolumeDown
                if (!isVolume || sheetOpen || confirmLeave) return@onPreviewKeyEvent false
                // Consuming both directions keeps the system volume panel away.
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                    controller.shutter(ShutterSource.VOLUME_KEY)
                }
                true
            }
            .focusRequester(focusRequester)
            .focusable(),
    ) {
        val density = LocalDensity.current
        val insets = WindowInsets.safeDrawing
        val topInset = insets.getTop(density)
        val bottomInset = insets.getBottom(density)
        val frame = remember(constraints.maxWidth, constraints.maxHeight, topInset, bottomInset) {
            viewfinderFrame(
                screenWidth = constraints.maxWidth,
                screenHeight = constraints.maxHeight,
                topControls = topInset + with(density) { TopBarHeight.roundToPx() },
                bottomControls = bottomInset + with(density) { MinBottomBarHeight.roundToPx() },
            )
        }
        val frameBounds = remember(frame) {
            Rect(frame.left.toFloat(), frame.top.toFloat(), (frame.left + frame.width).toFloat(), (frame.top + frame.height).toFloat())
        }
        var stackBounds by remember { mutableStateOf<Rect?>(null) }
        var rootOffset by remember { mutableStateOf(Offset.Zero) }

        val live by controller.analyzer.live.collectAsStateWithLifecycle()

        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { rootOffset = it.boundsInRoot().topLeft },
        ) {
            ViewfinderArea(
                controller = controller,
                // Past the first instant, so a hold that restarts straight away doesn't flash the colour.
                armed = live.arming && live.progress > ARMED_COLOUR_FROM,
                uncertain = live.uncertain,
                frame = frame,
                gesturesEnabled = !sheetOpen,
                onRetry = { retryCount++ },
            )

            val hintText = live.hint?.let { stringResource(it.textRes()) }
            val failureText = stringResource(R.string.capture_save_failed)
            val transient = rememberTransientMessage(controller.saveFailures, failureText)
            HintPill(
                text = transient ?: hintText,
                onClick = if (live.hint == CaptureHint.LOW_LIGHT && controller.hasTorch && !controller.torchOn) {
                    { controller.toggleTorch() }
                } else null,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .absoluteOffset { IntOffset(0, frame.top + frame.height - with(density) { 64.dp.roundToPx() }) },
            )

            val retakeId = controller.retakeTargetId
            if (retakeId != null) {
                val number = pages.indexOfFirst { it.id == retakeId } + 1
                RetakeBanner(
                    number = number,
                    onCancel = { controller.retakeTargetId = null },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .absoluteOffset { IntOffset(0, frame.top + with(density) { Space.md.roundToPx() }) },
                )
            }

            TopBar(
                autoEnabled = autoEnabled,
                onToggleAuto = {
                    autoEnabled = !autoEnabled
                    prefs.autoCapture = autoEnabled
                },
                controller = controller,
                onClose = leave,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            )

            BottomBar(
                frame = frame,
                progress = if (autoEnabled) live.progress else 0f,
                pages = pages,
                singleShot = singleShot,
                onShutter = { controller.shutter(ShutterSource.BUTTON) },
                onOpenSheet = { sheetOpen = true },
                onDone = { controller.finish(currentOnFinished, currentOnCancel) },
                onStackPositioned = { stackBounds = it },
            )

            for (flight in controller.flights) {
                FlyingPage(
                    flight = flight,
                    frameBounds = frameBounds,
                    targetBounds = stackBounds,
                    rootOffset = rootOffset,
                    onFinished = { controller.endFlight(flight) },
                )
            }

            BatchSheet(
                visible = sheetOpen,
                pages = pages,
                onDismiss = { sheetOpen = false },
                onDelete = { controller.delete(it) },
                onRetake = {
                    controller.beginRetake(it)
                    sheetOpen = false
                },
                onNeedThumbnail = { controller.ensureThumbnail(it) },
            )
        }

        if (confirmLeave) {
            LeaveDialog(
                count = pages.size,
                onKeep = {
                    confirmLeave = false
                    controller.finish(currentOnFinished, currentOnCancel)
                },
                onDiscard = {
                    confirmLeave = false
                    controller.discardAll(currentOnCancel)
                },
                onDismiss = { confirmLeave = false },
            )
        }
    }
}

private const val ARMED_COLOUR_FROM = 0.12f
private val TopBarHeight = 56.dp
private val MinBottomBarHeight = 148.dp

@Composable
private fun rememberTransientMessage(trigger: Int, message: String): String? {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(trigger) {
        if (trigger > 0) {
            visible = true
            delay(2_500)
            visible = false
        }
    }
    return if (visible) message else null
}

@Composable
private fun ViewfinderArea(
    controller: ScanController,
    armed: Boolean,
    uncertain: Boolean,
    frame: FrameRect,
    gesturesEnabled: Boolean,
    onRetry: () -> Unit,
) {
    val density = LocalDensity.current
    val surfaceRequest by controller.session.surfaceRequest.collectAsStateWithLifecycle()
    val transformer = remember { MutableCoordinateTransformer() }
    var focusTap by remember { mutableStateOf<FocusTap?>(null) }
    val widthDp = with(density) { frame.width.toDp() }
    val heightDp = with(density) { frame.height.toDp() }

    // The picture and its outline are physical, so they must never mirror in a right-to-left layout.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .absoluteOffset { IntOffset(frame.left, frame.top) }
                .size(widthDp, heightDp)
                .background(Color.Black)
                .pointerInput(gesturesEnabled) {
                    if (!gesturesEnabled) return@pointerInput
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) controller.zoomBy(zoom)
                    }
                }
                .pointerInput(gesturesEnabled) {
                    if (!gesturesEnabled) return@pointerInput
                    detectTapGestures { tap ->
                        focusTap = FocusTap(tap, System.nanoTime())
                        with(transformer) {
                            val surface = tap.transform()
                            controller.session.focusAt(surface.x, surface.y)
                        }
                    }
                },
        ) {
            surfaceRequest?.let { request ->
                CameraXViewfinder(
                    surfaceRequest = request,
                    modifier = Modifier.fillMaxSize(),
                    coordinateTransformer = transformer,
                    contentScale = ContentScale.Crop,
                )
            }
            DocumentOverlay(
                quadFlow = controller.analyzer.quad,
                armed = armed,
                uncertain = uncertain,
                flashCount = controller.flashCount,
                modifier = Modifier.fillMaxSize(),
            )
            focusTap?.let { FocusRing(it) }
            if (rememberPersistent(controller.cameraFailed)) {
                CameraErrorPanel(
                    onRetry = onRetry,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            ZoomBadge(controller.zoomRatio, Modifier.align(Alignment.BottomCenter).padding(bottom = 112.dp))
        }
    }
}

/** True once [value] has stayed true for a moment, so brief errors during camera start stay invisible. */
@Composable
private fun rememberPersistent(value: Boolean): Boolean {
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(value) {
        if (value) delay(800)
        settled = value
    }
    return settled
}

private data class FocusTap(val position: Offset, val stamp: Long)

@Composable
private fun FocusRing(tap: FocusTap) {
    val scale = remember(tap) { Animatable(1.3f) }
    val alpha = remember(tap) { Animatable(1f) }
    LaunchedEffect(tap) {
        scale.animateTo(1f, tween(180, easing = FastOutSlowInEasing))
        delay(500)
        alpha.animateTo(0f, tween(250))
    }
    val sizeDp = 64.dp
    val half = with(LocalDensity.current) { (sizeDp / 2).roundToPx() }
    Box(
        Modifier
            .absoluteOffset { IntOffset(tap.position.x.toInt() - half, tap.position.y.toInt() - half) }
            .size(sizeDp)
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                this.alpha = alpha.value
            }
            .border(1.5.dp, Color.White, CircleShape),
    )
}

@Composable
private fun ZoomBadge(ratio: Float, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(ratio) {
        if (ratio == 1f && !visible) return@LaunchedEffect
        visible = true
        delay(1_200)
        visible = false
    }
    HintPill(if (visible) stringResource(R.string.capture_zoom_value, ratio) else null, modifier)
}

@Composable
private fun TopBar(
    autoEnabled: Boolean,
    onToggleAuto: () -> Unit,
    controller: ScanController,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .height(TopBarHeight)
            .padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChromeIconButton(R.drawable.ic_close, stringResource(R.string.capture_close), onClose)
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            AutoPill(autoEnabled, onToggleAuto)
        }
        if (controller.hasTorch) {
            ChromeIconButton(
                iconRes = if (controller.torchOn) R.drawable.ic_torch_on else R.drawable.ic_torch_off,
                description = stringResource(if (controller.torchOn) R.string.capture_torch_on else R.string.capture_torch_off),
                onClick = { controller.toggleTorch() },
                tint = if (controller.torchOn) WaraqaColors.OverlayLocked else Color.White,
            )
        } else {
            Box(Modifier.size(Space.touch))
        }
    }
}

@Composable
private fun BottomBar(
    frame: FrameRect,
    progress: Float,
    pages: List<BatchPage>,
    singleShot: Boolean,
    onShutter: () -> Unit,
    onOpenSheet: () -> Unit,
    onDone: () -> Unit,
    onStackPositioned: (Rect) -> Unit,
) {
    val density = LocalDensity.current
    val zoneTop = frame.top + frame.height
    val zoneTopDp = with(density) { zoneTop.toDp() }
    Row(
        Modifier
            .fillMaxSize()
            .padding(top = zoneTopDp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (!singleShot && pages.isNotEmpty()) {
                ThumbnailStack(
                    pages = pages,
                    onClick = onOpenSheet,
                    modifier = Modifier.onGloballyPositioned { onStackPositioned(it.boundsInRoot()) },
                )
            }
        }
        ShutterButton(progress, onShutter)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (!singleShot && pages.isNotEmpty()) {
                DoneButton(pages.size, onDone)
            }
        }
    }
}

@Composable
private fun RetakeBanner(number: Int, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(CircleShape)
            .background(WaraqaColors.CameraScrim)
            .padding(start = Space.lg, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Text(
            stringResource(R.string.capture_retaking, number),
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
        )
        FlatTextButton(stringResource(R.string.capture_retake_cancel), onCancel)
    }
}

/** The fresh page shrinking from where it lies on the desk into the stack. */
@Composable
private fun FlyingPage(
    flight: Flight,
    frameBounds: Rect,
    targetBounds: Rect?,
    rootOffset: Offset,
    onFinished: () -> Unit,
) {
    val progress = remember(flight.id) { Animatable(0f) }
    LaunchedEffect(flight.id) {
        progress.animateTo(1f, tween(340, easing = FastOutSlowInEasing))
        onFinished()
    }
    val to = targetBounds?.translate(-rootOffset) ?: return
    val from = remember(flight.id, frameBounds) { flight.startRect(frameBounds) }
    val density = LocalDensity.current
    val widthDp = with(density) { from.width.toDp() }
    val heightDp = with(density) { from.height.toDp() }
    val shape = RoundedCornerShape(10.dp)
    Image(
        bitmap = flight.image,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = Modifier
            .size(widthDp, heightDp)
            .graphicsLayer {
                val t = progress.value
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = from.left + (to.left - from.left) * t
                translationY = from.top + (to.top - from.top) * t
                scaleX = 1f + (to.width / from.width - 1f) * t
                scaleY = 1f + (to.height / from.height - 1f) * t
                alpha = if (t > 0.92f) (1f - t) / 0.08f else 1f
                this.shape = shape
                clip = true
                shadowElevation = 12.dp.toPx() * (1f - t)
            },
    )
}

private fun Flight.startRect(frame: Rect): Rect {
    val quad = fromQuad ?: return frame
    val (topLeft, bottomRight) = quad.boundsFraction()
    return Rect(
        frame.left + topLeft.x.coerceIn(0f, 1f) * frame.width,
        frame.top + topLeft.y.coerceIn(0f, 1f) * frame.height,
        frame.left + bottomRight.x.coerceIn(0f, 1f) * frame.width,
        frame.top + bottomRight.y.coerceIn(0f, 1f) * frame.height,
    )
}

@Composable
private fun LeaveDialog(count: Int, onKeep: () -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = WaraqaColors.NightRaised,
        titleContentColor = WaraqaColors.Moon,
        textContentColor = WaraqaColors.MoonMuted,
        title = { Text(pluralStringResource(R.plurals.leave_title, count, count)) },
        text = { Text(stringResource(R.string.leave_body)) },
        confirmButton = {
            TextButton(onClick = onKeep) {
                Text(stringResource(R.string.leave_keep), color = WaraqaColors.OverlayLocked)
            }
        },
        dismissButton = {
            TextButton(onClick = onDiscard) {
                Text(stringResource(R.string.leave_discard), color = WaraqaColors.Moon)
            }
        },
    )
}

@Composable
private fun KeepScreenAwakeWithDarkBars() {
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        val window = context.findActivity()?.window
        val controller = window?.let { WindowInsetsControllerCompat(it, view) }
        val lightStatus = controller?.isAppearanceLightStatusBars
        val lightNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            view.keepScreenOn = false
            lightStatus?.let { controller.isAppearanceLightStatusBars = it }
            lightNav?.let { controller.isAppearanceLightNavigationBars = it }
        }
    }
}

/**
 * Keeps the viewfinder from rotating under a phone held nearly flat. Large screens may ignore the
 * request (Android 16 and later), which is why every layout here also works in landscape.
 */
@Composable
private fun LockPortraitWhileOpen() {
    val context = LocalContext.current
    DisposableEffect(context) {
        val activity = context.findActivity()
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose {
            if (previous != null) activity.requestedOrientation = previous
        }
    }
}

@Composable
private fun TrackDeviceOrientation(controller: ScanController) {
    val context = LocalContext.current
    LifecycleResumeEffect(controller) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val raw = orientationFromGravity(event.values[0], event.values[1], event.values[2])
                controller.deviceOrientation = snapOrientation(controller.deviceOrientation, raw)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI)
        }
        onPauseOrDispose { sensors.unregisterListener(listener) }
    }
}

private fun Int.toDegrees(): Int = when (this) {
    Surface.ROTATION_90 -> 90
    Surface.ROTATION_180 -> 180
    Surface.ROTATION_270 -> 270
    else -> 0
}

private fun CaptureHint.textRes(): Int = when (this) {
    CaptureHint.LOW_LIGHT -> R.string.capture_hint_low_light
    CaptureHint.FIT_PAGE -> R.string.capture_hint_fit_page
    CaptureHint.MOVE_CLOSER -> R.string.capture_hint_move_closer
    CaptureHint.HOLD_STILL -> R.string.capture_hint_hold_still
    CaptureHint.NEXT_PAGE -> R.string.capture_hint_next_page
}
