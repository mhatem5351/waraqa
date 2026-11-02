package app.waraqa.capture

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Log
import android.util.Rational
import android.util.Size
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Live camera readings used to gate auto-capture and suggest the torch. Written on a camera thread. */
internal class CameraTelemetry {
    @Volatile var focusSettled: Boolean = true
    @Volatile var iso: Int = 0
    @Volatile var exposureNanos: Long = 0L
}

/**
 * Owns the three bound use cases. They share one [ViewPort], so CameraX gives each a crop of the same
 * sensor area and normalised coordinates mean the same thing in all of them.
 */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
internal class CameraSession(
    private val context: Context,
    private val analyzer: ImageAnalysis.Analyzer,
    private val analysisExecutor: Executor,
    private val telemetry: CameraTelemetry,
) {
    private val _surfaceRequest = MutableStateFlow<SurfaceRequest?>(null)
    val surfaceRequest: StateFlow<SurfaceRequest?> = _surfaceRequest

    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var imageCapture: ImageCapture? = null

    var camera: Camera? = null
        private set

    /** Binds to [owner]; the camera then opens and closes with that lifecycle. Throws if binding fails. */
    suspend fun bind(owner: LifecycleOwner, targetRotation: Int, portrait: Boolean) {
        val cameraProvider = ProcessCameraProvider.awaitInstance(context)
        provider = cameraProvider

        val previewBuilder = Preview.Builder()
            .setTargetRotation(targetRotation)
            .setResolutionSelector(selector(PREVIEW_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(telemetryCallback)
        val preview = previewBuilder.build().also { p ->
            p.setSurfaceProvider { request -> _surfaceRequest.value = request }
        }

        val analysisUseCase = ImageAnalysis.Builder()
            .setTargetRotation(targetRotation)
            .setResolutionSelector(selector(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysisUseCase.setAnalyzer(analysisExecutor, analyzer)
        analysis = analysisUseCase

        val still = ImageCapture.Builder()
            .setTargetRotation(targetRotation)
            .setCaptureMode(captureMode(cameraProvider))
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .setJpegQuality(STILL_JPEG_QUALITY)
            .setResolutionSelector(selector(STILL_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
            .build()
        imageCapture = still

        val aspect = if (portrait) Rational(FRAME_ASPECT_SHORT, FRAME_ASPECT_LONG) else Rational(FRAME_ASPECT_LONG, FRAME_ASPECT_SHORT)
        val group = UseCaseGroup.Builder()
            .setViewPort(ViewPort.Builder(aspect, targetRotation).build())
            .addUseCase(preview)
            .addUseCase(analysisUseCase)
            .addUseCase(still)
            .build()

        cameraProvider.unbindAll()
        camera = cameraProvider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, group)
        Log.i(
            TAG,
            "Bound preview=${preview.resolutionInfo} analysis=${analysisUseCase.resolutionInfo} still=${still.resolutionInfo}",
        )
    }

    // On the S24 Ultra zero shutter lag takes 244 ms from shutter to JPEG, against 616 ms otherwise.
    private fun captureMode(cameraProvider: ProcessCameraProvider): Int {
        val supported = cameraProvider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA).isZslSupported
        return if (supported) ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
    }

    fun unbind() {
        analysis?.clearAnalyzer()
        provider?.unbindAll()
        camera = null
        imageCapture = null
    }

    fun takePicture(executor: Executor, onResult: (ImageProxy?, ImageCaptureException?) -> Unit) {
        val still = imageCapture
        if (still == null) {
            onResult(null, null)
            return
        }
        still.takePicture(
            executor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) = onResult(image, null)
                override fun onError(exception: ImageCaptureException) = onResult(null, exception)
            },
        )
    }

    /** Focus and meter at a point in the surface coordinates of the current [surfaceRequest]. */
    fun focusAt(surfaceX: Float, surfaceY: Float) {
        val cam = camera ?: return
        val request = _surfaceRequest.value ?: return
        val factory = SurfaceOrientedMeteringPointFactory(
            request.resolution.width.toFloat(),
            request.resolution.height.toFloat(),
        )
        val action = FocusMeteringAction.Builder(factory.createPoint(surfaceX, surfaceY))
            .setAutoCancelDuration(FOCUS_HOLD_SECONDS, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    private val telemetryCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            val af = result.get(CaptureResult.CONTROL_AF_STATE)
            telemetry.focusSettled = af != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN &&
                af != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
            telemetry.iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            telemetry.exposureNanos = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
        }
    }

    private fun selector(size: Size, fallback: Int) = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(size, fallback))
        .build()

    companion object {
        private const val TAG = "WaraqaCamera"
        private const val STILL_JPEG_QUALITY = 98
        private const val FOCUS_HOLD_SECONDS = 4L
        private val PREVIEW_SIZE = Size(1920, 1440)
        private val ANALYSIS_SIZE = Size(640, 480)
        // The largest JPEG the S24 Ultra offers apps: the full sensor frame. 50 and 200 MP are not exposed.
        private val STILL_SIZE = Size(4080, 3060)
    }
}
