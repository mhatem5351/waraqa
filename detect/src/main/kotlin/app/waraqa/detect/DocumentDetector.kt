package app.waraqa.detect

import android.content.Context
import android.util.Log
import app.waraqa.core.Quad
import app.waraqa.imaging.Imaging
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * The result of analysing one frame. The detector reuses one instance, so it is valid only until the
 * next call to [DocumentDetector.detect].
 */
class Detection {
    /** The outline in normalised coordinates of the upright crop, or null if no page was found. */
    var quad: Quad? = null
        internal set

    /** 0 to 1: how decisive the network's scores are, and how well its mask fills the quad. */
    var confidence: Float = 0f
        internal set

    /** Laplacian variance over the page (or the frame centre). Only meaningful relative to itself. */
    var sharpness: Float = 0f
        internal set

    /** Mean green level of the same region, 0 to 255. */
    var brightness: Float = 0f
        internal set

    /** From [FrameSampler.edgeEvidence]: low means a side of the quad is not a real page edge. */
    var edgeEvidence: Float = 0f
        internal set
}

/**
 * Finds a document in camera frames. Buffers are reused, so only the model's output array and the
 * few small objects making up a Quad are allocated per frame. Not thread-safe.
 */
class DocumentDetector(
    private val model: SegmentationModel,
    private val quadFinder: (ByteArray, Int, Int) -> Quad? = Imaging::quadFromMask,
) : AutoCloseable {
    private val size = model.inputSize
    private val input = FloatArray(size * size * 3)
    private val mask = ByteArray(size * size)
    private val detection = Detection()
    private val regionBounds = FloatArray(4)
    private val metrics = FloatArray(2)
    private var frame = ByteArray(0)
    private var quadFinderFailed = false
    private var lastFrame: ByteArray? = null
    private var lastRowStride = 0
    private var lastGeometry: FrameGeometry? = null

    /** Analyses a frame held in a direct buffer, as delivered by CameraX. */
    fun detect(rgba: ByteBuffer, rowStride: Int, geometry: FrameGeometry): Detection {
        val length = rgba.remaining()
        if (frame.size < length) frame = ByteArray(length)
        rgba.duplicate().get(frame, 0, length)
        return detect(frame, rowStride, geometry)
    }

    /**
     * Content fingerprint of the last analysed frame for the duplicate guard. Pass the tracked quad:
     * the raw one jitters, and that would read as the content changing. Returns false if no frame yet.
     */
    fun signature(quad: Quad, out: FloatArray): Boolean {
        val rgba = lastFrame ?: return false
        val geometry = lastGeometry ?: return false
        FrameSampler.signature(rgba, lastRowStride, geometry, quad, out)
        return true
    }

    fun detect(rgba: ByteArray, rowStride: Int, geometry: FrameGeometry): Detection {
        lastFrame = rgba
        lastRowStride = rowStride
        lastGeometry = geometry
        FrameSampler.toModelInput(rgba, rowStride, geometry, size, input)
        val scores = model.run(input)

        // A graded mask rather than a hard one: the quad fit finds where it crosses 128 with sub-pixel
        // accuracy, which is much less jittery than edges snapped to a 256-pixel grid.
        var maskPixels = 0
        var certaintySum = 0f
        for (i in mask.indices) {
            val score = scores[i]
            val level = ((score - SCORE_THRESHOLD) * MASK_LEVELS_PER_SCORE).toInt() + MASK_CROSSING
            mask[i] = (if (level < 0) 0 else if (level > 255) 255 else level).toByte()
            if (score >= SCORE_THRESHOLD) {
                maskPixels++
                certaintySum += min(score, SCORE_CERTAIN) / SCORE_CERTAIN
            }
        }

        val quad = if (maskPixels < MIN_MASK_PIXELS) null else findQuad()
        detection.quad = quad
        if (quad == null) {
            detection.confidence = 0f
            detection.edgeEvidence = 0f
            regionBounds[0] = 0.2f
            regionBounds[1] = 0.2f
            regionBounds[2] = 0.8f
            regionBounds[3] = 0.8f
        } else {
            val maskFraction = maskPixels.toFloat() / mask.size
            val quadArea = QuadMath.area(quad)
            val fill = if (quadArea > 0f) min(maskFraction, quadArea) / max(maskFraction, quadArea) else 0f
            detection.confidence = certaintySum / maskPixels * fill
            detection.edgeEvidence = FrameSampler.edgeEvidence(rgba, rowStride, geometry, quad)
            // The inner part of the page: its edge against the background would dominate otherwise.
            QuadMath.bounds(quad, regionBounds)
            val insetX = (regionBounds[2] - regionBounds[0]) * 0.15f
            val insetY = (regionBounds[3] - regionBounds[1]) * 0.15f
            regionBounds[0] += insetX
            regionBounds[1] += insetY
            regionBounds[2] -= insetX
            regionBounds[3] -= insetY
        }
        FrameSampler.measure(rgba, rowStride, geometry, regionBounds, metrics)
        detection.sharpness = metrics[0]
        detection.brightness = metrics[1]
        return detection
    }

    // A native failure must degrade to "no page found" rather than take the camera screen down.
    private fun findQuad(): Quad? = try {
        quadFinder(mask, size, size)
    } catch (t: Throwable) {
        if (!quadFinderFailed) {
            quadFinderFailed = true
            Log.e(TAG, "quadFromMask failed", t)
        }
        null
    }

    override fun close() = model.close()

    companion object {
        private const val TAG = "WaraqaDetect"
        private const val SCORE_THRESHOLD = 0.5f // FairScan's threshold on this model's output.
        private const val SCORE_CERTAIN = 4f
        private const val MASK_CROSSING = 128
        private const val MASK_LEVELS_PER_SCORE = 21.25f // Full range across about 12 score units.
        private const val MIN_MASK_PIXELS = 64

        /** Loads the model. Slow, so call it off the main thread. */
        fun create(context: Context): DocumentDetector =
            DocumentDetector(LiteRtSegmentationModel(context.assets))
    }
}
