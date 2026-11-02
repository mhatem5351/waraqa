package app.waraqa.imaging

import android.graphics.Bitmap

/** JNI entry points. Each returns a status code, which [Imaging] turns into exceptions. */
internal object NativeImaging {
    init {
        System.loadLibrary("waraqa_imaging")
    }

    @JvmStatic external fun warpOutputSize(
        srcWidth: Int,
        srcHeight: Int,
        quad: FloatArray,
        rotationDegrees: Int,
        maxPixels: Int,
        out: IntArray,
    ): Int

    @JvmStatic external fun warp(source: Bitmap, target: Bitmap, quad: FloatArray, rotationDegrees: Int): Int

    @JvmStatic external fun filter(source: Bitmap, target: Bitmap, mode: Int): Int

    @JvmStatic external fun binarize(source: Bitmap, bits: ByteArray): Int

    @JvmStatic external fun resolveAuto(source: Bitmap): Int

    @JvmStatic external fun quadFromMask(mask: ByteArray, width: Int, height: Int, out: FloatArray): Int

    @JvmStatic external fun detectQuadClassic(source: Bitmap, out: FloatArray): Int
}
