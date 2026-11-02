#pragma once

#include "common.h"

// Internal API shared by the JNI bridge and the implementation files. Nothing here depends on Android.
namespace wq {

enum FilterMode : int {
    kFilterColor = 0,
    kFilterGrey = 1,
    kFilterBw = 2,
};

// Clockwise rotation in quarter turns, applied after the perspective correction.
// outW/outH are the final bitmap size including rotation.
Status warpOutputSize(int srcW, int srcH, const float quad[8], int rotationDeg, int maxPixels, int* outW, int* outH);
Status warp(const Rgba& src, Rgba& dst, const float quad[8], int rotationDeg);

// Width over height of the rectangle whose perspective image is the quad, in source pixels.
double quadAspectRatio(int srcW, int srcH, const float quad[8]);

Status applyToneFilter(const Rgba& src, Rgba& dst, FilterMode mode);

// mask receives src.w x src.h bytes where 1 means black.
Status binarizeToMask(const Rgba& src, uint8_t* mask);

// Returns kFilterColor, kFilterGrey or kFilterBw, or a negative Status on failure.
int resolveAuto(const Rgba& src);

// quadOut holds x,y pairs in clockwise order from the page's top-left, normalised to [0,1].
Status quadFromMask(const uint8_t* mask, int w, int h, float quadOut[8]);
Status detectQuadClassic(const Rgba& src, float quadOut[8]);

}  // namespace wq
