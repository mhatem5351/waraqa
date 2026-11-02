package app.waraqa.capture

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import app.waraqa.core.Quad
import app.waraqa.detect.AutoCaptureConfig
import app.waraqa.detect.AutoCaptureStateMachine
import app.waraqa.detect.DocumentDetector
import app.waraqa.detect.FrameGeometry
import app.waraqa.detect.FrameSampler
import app.waraqa.detect.MonotonicClock
import app.waraqa.detect.QuadMath
import app.waraqa.detect.QuadTracker
import java.util.concurrent.Executor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the UI needs from the latest analysed frame. */
internal data class LiveState(
    val arming: Boolean = false,
    val progress: Float = 0f,
    val hint: CaptureHint? = null,
    /** The outline's edges don't match the picture, so it is only a guess. */
    val uncertain: Boolean = false,
)

/**
 * Runs on the analysis thread: frame to detection to tracked quad to auto-capture decision. Heavy
 * buffers live in the detector, and frames that arrive too soon are dropped at once, keeping battery
 * draw low. [analyzeFrame] closes the frame so CameraX can deliver the next.
 */
internal class LiveAnalyzer(
    private val context: Context,
    private val executor: Executor,
    private val telemetry: CameraTelemetry,
    private val clock: MonotonicClock,
    private val debugQuad: (() -> Quad?)? = null,
) : ImageAnalysis.Analyzer {
    private val _quad = MutableStateFlow<Quad?>(null)
    val quad: StateFlow<Quad?> = _quad

    private val _live = MutableStateFlow(LiveState())
    val live: StateFlow<LiveState> = _live

    /** Called on the analysis thread when auto-capture decides to shoot. */
    var onFire: (() -> Unit)? = null

    /** Called on the analysis thread with the next frame after [requestSnapshot]. */
    @Volatile private var snapshotRequest: ((Bitmap) -> Unit)? = null

    @Volatile var autoEnabled: Boolean = true
        set(value) {
            if (field != value) executor.execute { machine.reset() }
            field = value
        }

    /** While true, nothing fires: a sheet or dialog is covering the camera. */
    @Volatile var suspended: Boolean = false

    @Volatile var statsLogging: Boolean = false

    private val tracker = QuadTracker(clock)
    private val config = AutoCaptureConfig()
    private val machine = AutoCaptureStateMachine(clock, config)
    private val hints = HintPolicy(clock)
    private var detector: DocumentDetector? = null
    private var geometry: FrameGeometry? = null
    private var hasSignature = false
    private val lastSignature = FloatArray(FrameSampler.SIGNATURE_LENGTH)
    private var edgesVisible = true
    private var lastRunMillis = 0L
    private var closed = false

    private var lastLoggedPhase: AutoCaptureStateMachine.Phase? = null
    private var lastLoggedBlocker: AutoCaptureStateMachine.Blocker? = null
    private var statFrames = 0
    private var statNanos = 0L
    private var statWindowStart = 0L

    /** Loads the model on the analysis thread, so the camera can start before it is ready. */
    fun load() = executor.execute {
        if (closed) return@execute
        detector = try {
            val start = System.nanoTime()
            DocumentDetector.create(context).also {
                Log.i(TAG, "Model loaded in ${(System.nanoTime() - start) / 1_000_000} ms")
            }
        } catch (t: Throwable) {
            // The manual shutter keeps working without detection.
            Log.e(TAG, "Could not load the detection model", t)
            null
        }
    }

    fun close() = executor.execute {
        closed = true
        detector?.close()
        detector = null
    }

    /** Tells the duplicate guard about a shot taken by hand. */
    fun notifyManualCapture() = executor.execute {
        machine.onManualCapture(_quad.value, if (hasSignature) lastSignature else null)
    }

    /** Lets auto-capture shoot the page in view again, after the user deleted or chose to retake it. */
    fun forgetLastShot() = executor.execute { machine.reset() }

    fun requestSnapshot(onSnapshot: (Bitmap) -> Unit) {
        snapshotRequest = onSnapshot
    }

    override fun analyze(image: ImageProxy) {
        try {
            analyzeFrame(image)
        } catch (t: Throwable) {
            Log.e(TAG, "Frame analysis failed", t)
        } finally {
            image.close()
        }
    }

    private fun analyzeFrame(image: ImageProxy) {
        if (closed) return
        val now = clock.nowMillis()
        val pendingSnapshot = snapshotRequest
        if (pendingSnapshot == null && now - lastRunMillis < MIN_FRAME_INTERVAL_MILLIS) return
        lastRunMillis = now
        val start = System.nanoTime()

        val plane = image.planes[0]
        val g = geometryOf(image)
        val buffer = plane.buffer

        if (pendingSnapshot != null) {
            snapshotRequest = null
            pendingSnapshot(snapshot(image, g))
        }

        val detection = detector?.detect(buffer, plane.rowStride, g)
        val raw = if (debugQuad != null) debugQuad.invoke() else detection?.quad
        val confidence = if (debugQuad != null) 1f else detection?.confidence ?: 0f
        val tracked = tracker.update(raw, confidence)
        _quad.value = tracked

        hasSignature = tracked != null && debugQuad == null && detector?.signature(tracked, lastSignature) == true
        if (detection?.quad != null && debugQuad == null) {
            edgesVisible = detection.edgeEvidence >= MIN_EDGE_EVIDENCE
        } else if (tracked == null || debugQuad != null) {
            edgesVisible = true
        }

        val sharpness = detection?.sharpness ?: 1f
        val brightness = detection?.brightness ?: 255f
        val arming = runAutoCapture(tracked, sharpness)
        val lowLight = isLowLight(brightness)
        val shownHint = hints.update(if (suspended) null else wantedHint(tracked, lowLight))
        val next = LiveState(arming = arming, progress = machine.progress.takeIf { arming } ?: 0f, hint = shownHint, uncertain = !edgesVisible)
        if (next != _live.value) _live.value = next

        if (statsLogging) logStats(now, System.nanoTime() - start, g)
    }

    private fun runAutoCapture(tracked: Quad?, sharpness: Float): Boolean {
        if (!autoEnabled) return false
        if (suspended) {
            // Otherwise closing the sheet would fire at once, the page having "held" all that time.
            machine.restartHold()
            return false
        }
        val signature = if (hasSignature) lastSignature else null
        val phase = machine.update(tracked, sharpness, telemetry.focusSettled, signature, edgesVisible)
        if (statsLogging && (phase != lastLoggedPhase || machine.blocker != lastLoggedBlocker)) {
            lastLoggedPhase = phase
            lastLoggedBlocker = machine.blocker
            Log.i(TAG, "Phase $phase blocker=${machine.blocker} sharpness=$sharpness af=${telemetry.focusSettled} " +
                "content=${machine.contentDistanceFromShot} corner=${machine.cornerDistanceFromShot}")
        }
        if (statsLogging && phase == AutoCaptureStateMachine.Phase.WAITING_FOR_CHANGE) {
            Log.d(TAG, "Waiting content=${machine.contentDistanceFromShot} corner=${machine.cornerDistanceFromShot}")
        }
        if (phase == AutoCaptureStateMachine.Phase.FIRE) onFire?.invoke()
        return phase == AutoCaptureStateMachine.Phase.ARMING
    }

    private fun wantedHint(tracked: Quad?, lowLight: Boolean): CaptureHint? {
        if (lowLight) return CaptureHint.LOW_LIGHT
        if (tracked == null) return null
        if (!edgesVisible || !QuadMath.isInsideFrame(tracked, config.frameMargin)) return CaptureHint.FIT_PAGE
        if (QuadMath.area(tracked) < config.minCoverage) return CaptureHint.MOVE_CLOSER
        if (!autoEnabled) return null
        return when {
            machine.phase == AutoCaptureStateMachine.Phase.WAITING_FOR_CHANGE -> CaptureHint.NEXT_PAGE
            machine.blocker == AutoCaptureStateMachine.Blocker.MOVING -> CaptureHint.HOLD_STILL
            machine.blocker == AutoCaptureStateMachine.Blocker.NOT_SHARP -> CaptureHint.HOLD_STILL
            else -> null
        }
    }

    private fun isLowLight(brightness: Float): Boolean =
        brightness < DARK_FRAME_LEVEL || telemetry.iso >= LOW_LIGHT_ISO

    private fun geometryOf(image: ImageProxy): FrameGeometry {
        val crop = image.cropRect
        val rotation = image.imageInfo.rotationDegrees
        val cached = geometry
        if (cached != null && cached.bufferWidth == image.width && cached.bufferHeight == image.height &&
            cached.cropLeft == crop.left && cached.cropTop == crop.top &&
            cached.cropRight == crop.right && cached.cropBottom == crop.bottom &&
            cached.rotationDegrees == rotation
        ) return cached
        return FrameGeometry(image.width, image.height, crop.left, crop.top, crop.right, crop.bottom, rotation)
            .also {
                geometry = it
                Log.i(TAG, "Analysis frame ${image.width}x${image.height} crop=$crop rotation=$rotation")
            }
    }

    // The only allocation on this path that scales with the frame, and it happens once per shot.
    private fun snapshot(image: ImageProxy, g: FrameGeometry): Bitmap {
        val plane = image.planes[0]
        val scale = SNAPSHOT_LONG_SIDE.toFloat() / maxOf(g.uprightWidth, g.uprightHeight)
        val width = (g.uprightWidth * scale).toInt().coerceAtLeast(1)
        val height = (g.uprightHeight * scale).toInt().coerceAtLeast(1)
        val bytes = ByteArray(plane.buffer.remaining())
        plane.buffer.duplicate().get(bytes)
        val pixels = IntArray(width * height)
        FrameSampler.toUprightArgb(bytes, plane.rowStride, g, width, height, pixels)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun logStats(now: Long, nanos: Long, g: FrameGeometry) {
        if (statFrames == 0) statWindowStart = now
        statFrames++
        statNanos += nanos
        if (statFrames == STATS_EVERY_FRAMES) {
            val seconds = (now - statWindowStart).coerceAtLeast(1) / 1000f
            Log.i(
                TAG,
                "Analysis ${(statNanos / statFrames) / 1_000_000f} ms/frame, ${statFrames / seconds} fps, " +
                    "${g.bufferWidth}x${g.bufferHeight} iso=${telemetry.iso} afSettled=${telemetry.focusSettled}",
            )
            statFrames = 0
            statNanos = 0
        }
    }

    private companion object {
        const val TAG = "WaraqaLive"

        /** About 15 fps: above the 10 fps target without running the CPU flat out. */
        const val MIN_FRAME_INTERVAL_MILLIS = 62L
        const val SNAPSHOT_LONG_SIDE = 640
        const val DARK_FRAME_LEVEL = 45f
        const val LOW_LIGHT_ISO = 2000
        const val STATS_EVERY_FRAMES = 60
        const val MIN_EDGE_EVIDENCE = 0.4f
    }
}
