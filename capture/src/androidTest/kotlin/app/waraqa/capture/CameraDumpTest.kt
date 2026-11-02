package app.waraqa.capture

import android.Manifest
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics as CC
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.util.Log
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/** Prints what this phone really offers to apps. Filter logcat by WaraqaDump. */
@RunWith(AndroidJUnit4::class)
class CameraDumpTest {
    private fun line(text: String) = Log.i("WaraqaDump", text)

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    @Test
    fun dump() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        line("cameraIdList=${manager.cameraIdList.toList()}")
        for (id in manager.cameraIdList) dumpCamera(manager, id)

        val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
        val info = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        line("CameraX default back camera id=${Camera2CameraInfo.from(info).cameraId} " +
            "isZslSupported=${info.isZslSupported} intrinsicZoom=${info.intrinsicZoomRatio} " +
            "zoom=${info.zoomState.value?.minZoomRatio}..${info.zoomState.value?.maxZoomRatio} " +
            "flash=${info.hasFlashUnit()} lowLightBoost=${info.isLowLightBoostSupported}")
    }

    private fun dumpCamera(manager: CameraManager, id: String) {
        val c = manager.getCameraCharacteristics(id)
        val facing = when (c[CC.LENS_FACING]) {
            CameraMetadata.LENS_FACING_BACK -> "back"
            CameraMetadata.LENS_FACING_FRONT -> "front"
            else -> "external"
        }
        val level = when (c[CC.INFO_SUPPORTED_HARDWARE_LEVEL]) {
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            else -> "EXTERNAL"
        }
        val caps = c[CC.REQUEST_AVAILABLE_CAPABILITIES]?.toList().orEmpty()
        line("=== camera $id $facing level=$level")
        line("physicalIds=${c.physicalCameraIds} capabilities=$caps")
        line("reprocess: yuv=${CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING in caps} " +
            "private=${CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING in caps} " +
            "ultraHighRes=${CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR in caps}")
        line("focal=${c[CC.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.toList()} " +
            "aperture=${c[CC.LENS_INFO_AVAILABLE_APERTURES]?.toList()} " +
            "minFocusDiopters=${c[CC.LENS_INFO_MINIMUM_FOCUS_DISTANCE]} " +
            "ois=${c[CC.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION]?.toList()} " +
            "orientation=${c[CC.SENSOR_ORIENTATION]}")
        line("afModes=${c[CC.CONTROL_AF_AVAILABLE_MODES]?.toList()} " +
            "afRegions=${c[CC.CONTROL_MAX_REGIONS_AF]} " +
            "zoomRange=${c[CC.CONTROL_ZOOM_RATIO_RANGE]} " +
            "maxDigitalZoom=${c[CC.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]} " +
            "flash=${c[CC.FLASH_INFO_AVAILABLE]}")
        line("activeArray=${c[CC.SENSOR_INFO_ACTIVE_ARRAY_SIZE]} " +
            "pixelArray=${c[CC.SENSOR_INFO_PIXEL_ARRAY_SIZE]} " +
            "activeArrayMaxRes=${c[CC.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION]} " +
            "pixelArrayMaxRes=${c[CC.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION]} " +
            "binningFactor=${c[CC.SENSOR_INFO_BINNING_FACTOR]}")
        val map = c[CC.SCALER_STREAM_CONFIGURATION_MAP] ?: return
        line("JPEG=${map.getOutputSizes(ImageFormat.JPEG)?.toList()}")
        line("JPEG highRes=${map.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList()}")
        line("YUV=${map.getOutputSizes(ImageFormat.YUV_420_888)?.toList()}")
        line("YUV highRes=${map.getHighResolutionOutputSizes(ImageFormat.YUV_420_888)?.toList()}")
        line("RAW=${map.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList()}")
        line("formats=${map.outputFormats.toList()}")
        val maxRes = c[CC.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION]
        line("JPEG maxResMode=${maxRes?.getOutputSizes(ImageFormat.JPEG)?.toList()}")
    }
}
