#include <android/bitmap.h>
#include <jni.h>

#include "imaging.h"
#include "parallel.h"

namespace {

using namespace wq;

// Locks a bitmap for the lifetime of the object so that no return path can leave it locked.
class LockedBitmap {
public:
    LockedBitmap(JNIEnv* env, jobject bitmap) : env_(env), bitmap_(bitmap) {
        AndroidBitmapInfo info{};
        if (bitmap == nullptr || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return;
        if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return;
        if (info.width == 0 || info.height == 0 || info.width > INT32_MAX || info.height > INT32_MAX) return;
        if (info.stride > INT32_MAX || info.stride < info.width * 4) return;
        void* pixels = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return;
        locked_ = true;
        if (pixels == nullptr) return;
        image_ = Rgba{static_cast<uint8_t*>(pixels), static_cast<int>(info.width), static_cast<int>(info.height),
                      static_cast<int>(info.stride)};
        valid_ = true;
    }

    ~LockedBitmap() {
        if (locked_) AndroidBitmap_unlockPixels(env_, bitmap_);
    }

    LockedBitmap(const LockedBitmap&) = delete;
    LockedBitmap& operator=(const LockedBitmap&) = delete;

    bool valid() const { return valid_; }
    Rgba& image() { return image_; }

private:
    JNIEnv* env_;
    jobject bitmap_;
    Rgba image_{};
    bool locked_ = false;
    bool valid_ = false;
};

bool readQuad(JNIEnv* env, jfloatArray array, float quad[8]) {
    if (array == nullptr || env->GetArrayLength(array) != 8) return false;
    env->GetFloatArrayRegion(array, 0, 8, quad);
    return !env->ExceptionCheck();
}

}  // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_warpOutputSize(
    JNIEnv* env, jobject, jint srcW, jint srcH, jfloatArray quadArray, jint rotation, jint maxPixels, jintArray out) {
    float quad[8];
    if (!readQuad(env, quadArray, quad) || out == nullptr || env->GetArrayLength(out) != 2) return kBadArgument;
    int w = 0;
    int h = 0;
    const Status status = warpOutputSize(srcW, srcH, quad, rotation, maxPixels, &w, &h);
    if (status != kOk) return status;
    const jint size[2] = {w, h};
    env->SetIntArrayRegion(out, 0, 2, size);
    return kOk;
}

JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_warp(
    JNIEnv* env, jobject, jobject source, jobject target, jfloatArray quadArray, jint rotation) {
    float quad[8];
    if (!readQuad(env, quadArray, quad)) return kBadArgument;
    LockedBitmap src(env, source);
    LockedBitmap dst(env, target);
    if (!src.valid() || !dst.valid()) return kBadArgument;
    return warp(src.image(), dst.image(), quad, rotation);
}

JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_filter(
    JNIEnv* env, jobject, jobject source, jobject target, jint mode) {
    if (mode != kFilterColor && mode != kFilterGrey && mode != kFilterBw) return kBadArgument;
    LockedBitmap src(env, source);
    LockedBitmap dst(env, target);
    if (!src.valid() || !dst.valid()) return kBadArgument;
    return applyToneFilter(src.image(), dst.image(), static_cast<FilterMode>(mode));
}

JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_binarize(
    JNIEnv* env, jobject, jobject source, jbyteArray bitsArray) {
    LockedBitmap src(env, source);
    if (!src.valid() || bitsArray == nullptr) return kBadArgument;
    const Rgba& image = src.image();
    const size_t rowBytes = (static_cast<size_t>(image.w) + 7) / 8;
    if (static_cast<size_t>(env->GetArrayLength(bitsArray)) != rowBytes * image.h) return kBadArgument;

    Buf<uint8_t> mask(static_cast<size_t>(image.w) * image.h);
    if (!mask.ok()) return kOutOfMemory;
    const Status status = binarizeToMask(image, mask.get());
    if (status != kOk) return status;

    const size_t total = rowBytes * image.h;
    Buf<uint8_t> packed(total);
    if (!packed.ok()) return kOutOfMemory;
    parallelFor(image.h, 64, [&](int begin, int end) {
        for (int y = begin; y < end; y++) {
            const uint8_t* row = mask.get() + static_cast<size_t>(y) * image.w;
            uint8_t* out = packed.get() + static_cast<size_t>(y) * rowBytes;
            int x = 0;
            // Mask bytes are 0 or 1. The multiply gathers eight of them into one byte, first pixel on top.
            for (; x + 8 <= image.w; x += 8) {
                uint64_t eight;
                std::memcpy(&eight, row + x, 8);
                out[x >> 3] = static_cast<uint8_t>((eight * 0x8040201008040201ull) >> 56);
            }
            if (x < image.w) {
                uint8_t last = 0;
                for (int i = x; i < image.w; i++) {
                    if (row[i]) last |= static_cast<uint8_t>(0x80u >> (i & 7));
                }
                out[x >> 3] = last;
            }
        }
    });
    env->SetByteArrayRegion(bitsArray, 0, static_cast<jsize>(total), reinterpret_cast<const jbyte*>(packed.get()));
    return kOk;
}

// Non-negative is a FilterMode, negative is -Status.
JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_resolveAuto(JNIEnv* env, jobject, jobject source) {
    LockedBitmap src(env, source);
    if (!src.valid()) return -kBadArgument;
    return resolveAuto(src.image());
}

JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_quadFromMask(
    JNIEnv* env, jobject, jbyteArray maskArray, jint w, jint h, jfloatArray out) {
    if (maskArray == nullptr || out == nullptr || env->GetArrayLength(out) != 8 || w <= 0 || h <= 0) return kBadArgument;
    const size_t count = static_cast<size_t>(w) * static_cast<size_t>(h);
    if (static_cast<size_t>(env->GetArrayLength(maskArray)) != count) return kBadArgument;
    Buf<uint8_t> mask(count);
    if (!mask.ok()) return kOutOfMemory;
    env->GetByteArrayRegion(maskArray, 0, static_cast<jsize>(count), reinterpret_cast<jbyte*>(mask.get()));
    float quad[8];
    const Status status = quadFromMask(mask.get(), w, h, quad);
    if (status == kOk) env->SetFloatArrayRegion(out, 0, 8, quad);
    return status;
}

JNIEXPORT jint JNICALL Java_app_waraqa_imaging_NativeImaging_detectQuadClassic(
    JNIEnv* env, jobject, jobject source, jfloatArray out) {
    if (out == nullptr || env->GetArrayLength(out) != 8) return kBadArgument;
    LockedBitmap src(env, source);
    if (!src.valid()) return kBadArgument;
    float quad[8];
    const Status status = detectQuadClassic(src.image(), quad);
    if (status == kOk) env->SetFloatArrayRegion(out, 0, 8, quad);
    return status;
}

}  // extern "C"
