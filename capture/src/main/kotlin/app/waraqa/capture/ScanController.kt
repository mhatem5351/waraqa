package app.waraqa.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CameraState
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.LifecycleOwner
import app.waraqa.core.CapturedPage
import app.waraqa.core.Quad
import app.waraqa.detect.MonotonicClock
import app.waraqa.detect.QuadMath
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A captured page on its way into the stack. */
internal class Flight(val id: Long, val image: ImageBitmap, val fromQuad: Quad?)

/** What asked for a shot. Logged, so an unexpected capture can be traced to its cause. */
internal enum class ShutterSource { BUTTON, VOLUME_KEY, AUTO }

/**
 * The capture flow: shutter, background save, batch and camera controls. Lives as long as the screen.
 * Main-thread state, except where noted. Nothing here blocks the main thread: a new shot can start
 * while earlier ones are still being written.
 */
@Stable
internal class ScanController(
    context: Context,
    private val workDir: File,
    val pages: SnapshotStateList<BatchPage>,
    private val singleShot: Boolean,
    private val onSingleShotSaved: (CapturedPage) -> Unit,
    private val onShutterFeedback: () -> Unit,
    debugQuad: (() -> Quad?)?,
    statsLogging: Boolean,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val encodeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val analysisExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "waraqa-analysis") }
    private val captureExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "waraqa-capture") }
    private val telemetry = CameraTelemetry()
    private val clock = MonotonicClock { SystemClock.elapsedRealtime() }

    val analyzer = LiveAnalyzer(appContext, analysisExecutor, telemetry, clock, debugQuad).also {
        it.statsLogging = statsLogging
        // Re-checked here because the toggle or a sheet can change between the analysis frame and this callback.
        it.onFire = { scope.launch { if (it.autoEnabled && !it.suspended) shutter(ShutterSource.AUTO) } }
        it.load()
    }
    val session = CameraSession(appContext, analyzer, analysisExecutor, telemetry)

    private val saves = HashSet<Job>()
    private var nextPageId = (pages.maxOfOrNull { it.id } ?: 0L) + 1
    private var lastShutterMillis = 0L
    private var inFlight = 0

    /** Increments on every shot; the overlay flashes when it changes. */
    var flashCount by mutableIntStateOf(0)
        private set
    val flights = mutableStateListOf<Flight>()
    var retakeTargetId by mutableStateOf<Long?>(null)

    /** Increments when a save fails, so the UI can say so. */
    var saveFailures by mutableIntStateOf(0)
        private set
    var torchOn by mutableStateOf(false)
        private set
    var hasTorch by mutableStateOf(false)
        private set
    var zoomRatio by mutableFloatStateOf(1f)
        private set
    var cameraFailed by mutableStateOf(false)
    private var observedCamera: Camera? = null

    /** The phone's physical orientation and the display's, in degrees. */
    var deviceOrientation = 0
    var displayRotationDegrees = 0

    suspend fun bind(owner: LifecycleOwner, targetRotation: Int, portrait: Boolean) {
        session.bind(owner, targetRotation, portrait)
        val camera = session.camera ?: return
        hasTorch = camera.cameraInfo.hasFlashUnit()
        if (observedCamera !== camera) {
            observedCamera?.cameraInfo?.cameraState?.removeObservers(owner)
            observedCamera = camera
            camera.cameraInfo.cameraState.observe(owner) { state -> onCameraState(state) }
        }
    }

    // Torch and zoom reset whenever the device closes, so reapply what the user chose.
    private fun onCameraState(state: CameraState) {
        val camera = session.camera ?: return
        if (state.type == CameraState.Type.OPEN) {
            if (torchOn) camera.cameraControl.enableTorch(true)
            if (zoomRatio != 1f) camera.cameraControl.setZoomRatio(zoomRatio)
        }
        // Recoverable errors count too: while another app holds the camera the view would just be black.
        val error = state.error
        if (error != null) Log.w(TAG, "Camera state ${state.type} error ${error.code}")
        cameraFailed = error != null
    }

    fun toggleTorch() {
        val camera = session.camera ?: return
        torchOn = !torchOn
        camera.cameraControl.enableTorch(torchOn)
    }

    fun zoomBy(factor: Float) {
        val camera = session.camera ?: return
        val state = camera.cameraInfo.zoomState.value ?: return
        // Staying at 1x or above keeps the main lens; the ultrawide is softer and more distorted.
        val minimum = maxOf(1f, state.minZoomRatio)
        val maximum = minOf(MAX_ZOOM, state.maxZoomRatio)
        val next = (zoomRatio * factor).coerceIn(minimum, maximum)
        if (next == zoomRatio) return
        zoomRatio = next
        camera.cameraControl.setZoomRatio(next)
    }

    /** Takes a shot immediately. Everything slow happens later, off the main thread. */
    fun shutter(source: ShutterSource) {
        val fromAuto = source == ShutterSource.AUTO
        val now = clock.nowMillis()
        if (now - lastShutterMillis < MIN_SHOT_INTERVAL_MILLIS || inFlight >= MAX_SHOTS_IN_FLIGHT) return
        if (session.camera == null) return
        lastShutterMillis = now
        Log.i(TAG, "Shutter from $source")
        inFlight++

        val quadAtShutter = analyzer.quad.value
        val extraRotation = uprightExtraRotation(deviceOrientation, displayRotationDegrees)
        val savedQuad = quadAtShutter?.let { QuadMath.rotateCw(it, extraRotation) }
        if (!fromAuto) analyzer.notifyManualCapture()

        flashCount++
        onShutterFeedback()

        val page = BatchPage(nextPageId++)
        val replaced = retakeTargetId?.let { id -> pages.firstOrNull { it.id == id } }
        val replacedIndex = replaced?.let { pages.indexOf(it) } ?: -1
        retakeTargetId = null
        if (replacedIndex >= 0) pages[replacedIndex] = page else pages.add(page)

        if (!singleShot) {
            analyzer.requestSnapshot { snapshot -> launchFlight(page, snapshot, quadAtShutter) }
        }

        val startNanos = System.nanoTime()
        session.takePicture(captureExecutor) { image, error ->
            // Runs on the capture thread. The buffer is copied out so the camera gets its image back at once.
            val still = image?.let { toRawStill(it, extraRotation) }
            scope.launch {
                inFlight--
                if (still == null) {
                    Log.w(TAG, "Capture failed", error)
                    fail(page, replaced)
                } else {
                    Log.i(TAG, "Shutter to JPEG ${(System.nanoTime() - startNanos) / 1_000_000} ms, " +
                        "${still.bufferWidth}x${still.bufferHeight} crop=${still.crop} rotation=${still.rotationDegrees} " +
                        "${still.jpeg.size / 1024} KB")
                    processStill(still, savedQuad, page, replaced, startNanos)
                }
            }
        }
    }

    private fun toRawStill(image: ImageProxy, extraRotation: Int): RawStill? = try {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        RawStill(
            jpeg = bytes,
            bufferWidth = image.width,
            bufferHeight = image.height,
            crop = Rect(image.cropRect),
            cameraRotationDegrees = image.imageInfo.rotationDegrees,
            extraRotationDegrees = extraRotation,
        )
    } catch (t: Throwable) {
        Log.e(TAG, "Could not read the captured image", t)
        null
    } finally {
        image.close()
    }

    private fun processStill(still: RawStill, quad: Quad?, page: BatchPage, replaced: BatchPage?, startNanos: Long) {
        scope.launch {
            val thumb = withContext(Dispatchers.Default) {
                try {
                    StillProcessor.thumbnail(still, quad, THUMB_LONG_SIDE).asImageBitmap()
                } catch (t: Throwable) {
                    Log.w(TAG, "Thumbnail failed", t)
                    null
                }
            }
            if (thumb != null) page.thumb = thumb
            Log.i(TAG, "Shutter to thumbnail ${(System.nanoTime() - startNanos) / 1_000_000} ms")
        }
        lateinit var job: Job
        job = scope.launch {
            val file = File(workDir, "page_${System.currentTimeMillis()}_${page.id}.jpg")
            val saved = withContext(encodeDispatcher) {
                try {
                    StillProcessor.save(still, file)
                } catch (t: Throwable) {
                    Log.e(TAG, "Saving a page failed", t)
                    null
                }
            }
            saves.remove(job)
            if (saved == null) {
                fail(page, replaced)
                return@launch
            }
            Log.i(TAG, "Shutter to saved ${(System.nanoTime() - startNanos) / 1_000_000} ms ${saved.widthPx}x${saved.heightPx} ${file.name} quad=$quad")
            val captured = CapturedPage(file.absolutePath, saved.widthPx, saved.heightPx, quad)
            page.captured = captured
            replaced?.let { deleteFiles(listOf(it)) }
            if (singleShot) onSingleShotSaved(captured)
        }
        saves.add(job)
    }

    private fun fail(page: BatchPage, replaced: BatchPage?) {
        val index = pages.indexOf(page)
        if (index >= 0) {
            if (replaced != null) pages[index] = replaced else pages.removeAt(index)
        }
        flights.removeAll { it.id == page.id }
        saveFailures++
    }

    private fun launchFlight(page: BatchPage, snapshot: Bitmap, quad: Quad?) {
        scope.launch {
            val image = withContext(Dispatchers.Default) {
                StillProcessor.rectify(snapshot, quad).asImageBitmap()
            }
            if (page.thumb == null) page.thumb = image
            if (pages.contains(page)) flights.add(Flight(page.id, image, quad))
        }
    }

    fun endFlight(flight: Flight) {
        flights.remove(flight)
    }

    /** Loads a thumbnail for a page restored after recreation. */
    fun ensureThumbnail(page: BatchPage) {
        val captured = page.captured ?: return
        if (page.thumb != null) return
        scope.launch {
            page.thumb = withContext(Dispatchers.IO) {
                try {
                    val bytes = File(captured.imagePath).readBytes()
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    val still = RawStill(bytes, options.outWidth, options.outHeight, Rect(0, 0, options.outWidth, options.outHeight), 0)
                    StillProcessor.thumbnail(still, captured.detectedQuad, THUMB_LONG_SIDE).asImageBitmap()
                } catch (t: Throwable) {
                    Log.w(TAG, "Could not load a thumbnail", t)
                    null
                }
            }
        }
    }

    fun delete(page: BatchPage) {
        pages.remove(page)
        if (retakeTargetId == page.id) retakeTargetId = null
        deleteFiles(listOf(page))
        analyzer.forgetLastShot()
    }

    fun beginRetake(page: BatchPage) {
        retakeTargetId = page.id
        analyzer.forgetLastShot()
    }

    /** Waits for writes in progress, then hands over the finished pages. */
    fun finish(onFinished: (List<CapturedPage>) -> Unit, onEmpty: () -> Unit) {
        scope.launch {
            saves.toList().joinAll()
            val finished = pages.mapNotNull { it.captured }
            if (finished.isEmpty()) onEmpty() else onFinished(finished)
        }
    }

    fun discardAll(onDiscarded: () -> Unit) {
        scope.launch {
            saves.toList().joinAll()
            val all = pages.toList()
            pages.clear()
            deleteFiles(all)
            onDiscarded()
        }
    }

    private fun deleteFiles(deleted: List<BatchPage>) {
        val paths = deleted.mapNotNull { it.captured?.imagePath }
        if (paths.isEmpty()) return
        // Not tied to this screen's scope: it must finish even if the screen is leaving.
        Thread { paths.forEach { File(it).delete() } }.start()
    }

    fun dispose() {
        session.unbind()
        analyzer.close()
        analysisExecutor.shutdown()
        captureExecutor.shutdown()
        scope.cancel()
    }

    private companion object {
        const val TAG = "WaraqaScan"
        const val MIN_SHOT_INTERVAL_MILLIS = 150L
        const val MAX_SHOTS_IN_FLIGHT = 3
        const val THUMB_LONG_SIDE = 320
        const val MAX_ZOOM = 4f
    }
}
