package app.waraqa.capture

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.waraqa.capture.debug.CameraProbeActivity
import app.waraqa.detect.FrameGeometry
import app.waraqa.detect.FrameSampler
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real camera, real viewport. Whatever the phone is looking at, the analysis frame and the still must
 * show the same picture at the same place, which is the property the overlay and captured quad rest on.
 * Filter logcat by WaraqaCam.
 */
@RunWith(AndroidJUnit4::class)
class CameraSessionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private fun line(text: String) = Log.i("WaraqaCam", text)
    private val FRAME_W = 120
    private val FRAME_H = 160

    private class Frame(val width: Int, val height: Int, val pixels: IntArray)

    private fun analysisToFrame(image: ImageProxy, w: Int, h: Int): Frame {
        val plane = image.planes[0]
        val bytes = ByteArray(plane.buffer.remaining())
        plane.buffer.duplicate().get(bytes)
        val crop = image.cropRect
        val g = FrameGeometry(image.width, image.height, crop.left, crop.top, crop.right, crop.bottom, image.imageInfo.rotationDegrees)
        val out = IntArray(w * h)
        FrameSampler.toUprightArgb(bytes, plane.rowStride, g, w, h, out)
        return Frame(w, h, out)
    }

    private fun luma(p: Int) = ((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8

    /** Normalised cross-correlation of the two frames, with [b] shifted by (dx, dy). */
    private fun ncc(a: Frame, b: Frame, dx: Int, dy: Int): Double {
        val margin = 12 // Larger than any searched shift, so every sum stays inside both frames.
        var sa = 0.0; var sb = 0.0; var n = 0
        for (y in margin until a.height - margin) for (x in margin until a.width - margin) {
            sa += luma(a.pixels[y * a.width + x]); sb += luma(b.pixels[(y + dy) * a.width + x + dx]); n++
        }
        val ma = sa / n; val mb = sb / n
        var num = 0.0; var da = 0.0; var db = 0.0
        for (y in margin until a.height - margin) for (x in margin until a.width - margin) {
            val pa = luma(a.pixels[y * a.width + x]) - ma
            val pb = luma(b.pixels[(y + dy) * a.width + x + dx]) - mb
            num += pa * pb; da += pa * pa; db += pb * pb
        }
        return if (da == 0.0 || db == 0.0) 0.0 else num / sqrt(da * db)
    }

    private fun std(f: Frame): Double {
        var s = 0.0; var q = 0.0
        for (p in f.pixels) { val l = luma(p).toDouble(); s += l; q += l * l }
        val n = f.pixels.size
        return sqrt((q - s * s / n) / n)
    }

    private fun bindAndShoot(mode: Int, modeName: String, stillSize: Size, shots: Int) {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val intent = Intent(context, CameraProbeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as CameraProbeActivity
        val executor = Executors.newSingleThreadExecutor()
        val surfaceTexture = SurfaceTexture(0).apply { setDefaultBufferSize(1920, 1440) }
        val surface = Surface(surfaceTexture)
        val latest = AtomicReference<Frame?>(null)
        var analysisInfo = ""
        try {
            val provider = runBlocking { ProcessCameraProvider.awaitInstance(context) }
            val fourThree = { size: Size, rule: Int ->
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(size, rule))
                    .build()
            }
            val preview = Preview.Builder()
                .setResolutionSelector(fourThree(Size(1920, 1440), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(fourThree(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(executor) { image ->
                analysisInfo = "${image.width}x${image.height} crop=${image.cropRect} rot=${image.imageInfo.rotationDegrees}"
                latest.set(analysisToFrame(image, FRAME_W, FRAME_H))
                image.close()
            }
            val still = ImageCapture.Builder()
                .setCaptureMode(mode)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .setJpegQuality(98)
                .setResolutionSelector(fourThree(stillSize, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build()
            val group = UseCaseGroup.Builder()
                .setViewPort(ViewPort.Builder(Rational(3, 4), Surface.ROTATION_0).build())
                .addUseCase(preview).addUseCase(analysis).addUseCase(still)
                .build()

            val bindStart = SystemClock.elapsedRealtime()
            val mainDone = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>(null)
            instrumentation.runOnMainSync {
                try {
                    preview.setSurfaceProvider(executor) { request ->
                        request.provideSurface(surface, executor) { }
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, group)
                } catch (t: Throwable) {
                    failure.set(t)
                } finally {
                    mainDone.countDown()
                }
            }
            mainDone.await()
            failure.get()?.let { throw it }

            val waitLimit = SystemClock.elapsedRealtime() + 8_000
            while (latest.get() == null && SystemClock.elapsedRealtime() < waitLimit) Thread.sleep(10)
            assertNotNull("No analysis frame arrived", latest.get())
            line("[$modeName] first analysis frame after ${SystemClock.elapsedRealtime() - bindStart} ms")
            line("[$modeName] preview=${preview.resolutionInfo} analysis=${analysis.resolutionInfo} still=${still.resolutionInfo} frame=$analysisInfo")
            Thread.sleep(1_500) // Let exposure and focus settle.

            val latencies = ArrayList<Long>()
            val offsets = ArrayList<Alignment>()
            for (shot in 0 until shots) {
                val before = latest.get()!!
                val done = CountDownLatch(1)
                val result = AtomicReference<RawStill?>(null)
                val start = SystemClock.elapsedRealtime()
                still.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        latencies.add(SystemClock.elapsedRealtime() - start)
                        val b = image.planes[0].buffer
                        val bytes = ByteArray(b.remaining()); b.get(bytes)
                        result.set(RawStill(bytes, image.width, image.height, Rect(image.cropRect), image.imageInfo.rotationDegrees))
                        image.close()
                        done.countDown()
                    }
                    override fun onError(exception: androidx.camera.core.ImageCaptureException) {
                        line("[$modeName] capture error ${exception.imageCaptureError}: ${exception.message}")
                        done.countDown()
                    }
                })
                assertTrue("Capture timed out", done.await(15, TimeUnit.SECONDS))
                val raw = result.get()
                assertNotNull("Capture failed", raw)
                raw!!
                val after = latest.get()!!
                if (shot == 0) {
                    line("[$modeName] still buffer=${raw.bufferWidth}x${raw.bufferHeight} crop=${raw.crop} rotation=${raw.rotationDegrees} jpeg=${raw.jpeg.size / 1024} KB")
                    measureSave(raw, modeName)
                }
                offsets.add(align(raw, before, after).also { line("[$modeName] shot $shot: $it") })
                Thread.sleep(250)
            }
            val sorted = latencies.sorted()
            line("[$modeName] shutter to JPEG ms: all=$latencies median=${sorted[sorted.size / 2]} max=${sorted.last()}")

            // Only shots with the phone still say anything about the mapping.
            val usable = offsets.filter { it.texture > 8.0 && it.motionControl > 0.97 }
            line("[$modeName] ${usable.size} of ${offsets.size} shots usable")
            assumeTrue("Phone moving or scene flat: alignment not measured", usable.isNotEmpty())
            val good = usable.count { abs(it.dx) <= 1 && abs(it.dy) <= 1 && abs(it.scale - 1f) <= 0.02f && it.score > 0.8 }
            assertTrue("Still does not line up with analysis: $usable", good * 2 > usable.size)
        } finally {
            instrumentation.runOnMainSync {
                runBlocking { ProcessCameraProvider.awaitInstance(context) }.unbindAll()
            }
            activity.finish()
            executor.shutdown()
            surface.release()
            surfaceTexture.release()
        }
    }

    private data class Alignment(
        val texture: Double,
        val motionControl: Double,
        val centeredScore: Double,
        val score: Double,
        val dx: Int,
        val dy: Int,
        val scale: Float,
    )

    private fun measureSave(raw: RawStill, modeName: String) {
        val target = File(context.cacheDir, "camera-session-test.jpg")
        val saveStart = SystemClock.elapsedRealtime()
        val saved = StillProcessor.save(raw, target)
        val saveMillis = SystemClock.elapsedRealtime() - saveStart
        val thumbStart = SystemClock.elapsedRealtime()
        StillProcessor.thumbnail(raw, null, 320).recycle()
        val thumbMillis = SystemClock.elapsedRealtime() - thumbStart
        line("[$modeName] saved ${saved.widthPx}x${saved.heightPx} ${target.length() / 1024} KB in $saveMillis ms, thumbnail $thumbMillis ms")
        assertEquals(3f / 4f, saved.widthPx.toFloat() / saved.heightPx, 0.01f)
        target.delete()
    }

    /** Searches shift, then scale, for the best match between the analysis frame and the upright still. */
    private fun align(raw: RawStill, before: Frame, after: Frame): Alignment {
        val thumb = StillProcessor.thumbnail(raw, null, FRAME_H * 2)
        var bestScore = -2.0; var bestDx = 0; var bestDy = 0; var bestScale = 1f
        val unscaled = scaledAboutCenter(thumb, 1f)
        for (dy in -10..10) for (dx in -10..10) {
            val score = ncc(before, unscaled, dx, dy)
            if (score > bestScore) { bestScore = score; bestDx = dx; bestDy = dy }
        }
        for (scale in floatArrayOf(0.90f, 0.92f, 0.94f, 0.96f, 0.98f, 1.02f, 1.04f, 1.06f, 1.08f, 1.10f)) {
            val frame = scaledAboutCenter(thumb, scale)
            for (dy in -3..3) for (dx in -3..3) {
                val score = ncc(before, frame, dx, dy)
                if (score > bestScore) { bestScore = score; bestDx = dx; bestDy = dy; bestScale = scale }
            }
        }
        thumb.recycle()
        return Alignment(std(before), ncc(before, after, 0, 0), ncc(before, unscaled, 0, 0), bestScore, bestDx, bestDy, bestScale)
    }

    private fun scaledAboutCenter(b: Bitmap, scale: Float): Frame {
        val out = Bitmap.createBitmap(FRAME_W, FRAME_H, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val m = android.graphics.Matrix()
        m.postScale(FRAME_W.toFloat() / b.width, FRAME_H.toFloat() / b.height)
        m.postScale(scale, scale, FRAME_W / 2f, FRAME_H / 2f)
        canvas.drawBitmap(b, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(FRAME_W * FRAME_H)
        out.getPixels(pixels, 0, FRAME_W, 0, 0, FRAME_W, FRAME_H)
        out.recycle()
        return Frame(FRAME_W, FRAME_H, pixels)
    }

    @Test
    fun minimizeLatencyAt12Mp() = bindAndShoot(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY, "min-latency", Size(4080, 3060), 8)

    @Test
    fun zeroShutterLagAt12Mp() = bindAndShoot(ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG, "zsl", Size(4080, 3060), 8)

    @Test
    fun maximizeQualityAt12Mp() = bindAndShoot(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY, "max-quality", Size(4080, 3060), 3)
}
