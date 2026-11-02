#pragma once

#include "common.h"

namespace wq {

// A slowly varying description of how the page is lit, on a coarse grid. Multiplying a pixel by the
// interpolated gain gives its tone relative to the paper, where 1.0 is paper.
struct Illumination {
    int gridW = 0;
    int gridH = 0;
    int cell = 1;  // source pixels per grid cell

    // Gains per channel, reciprocal of the paper tone in 0..255. Luma gain is always present.
    Buf<float> gainR, gainG, gainB, gainL;

    // 1 where the tone curve applies fully, 0 over photos and other non-paper regions.
    Buf<float> toneWeight;
    bool anyProtected = false;

    bool hasPaper = false;
    float paperFraction = 0;
};

// wantColor also fills gainR, gainG and gainB, which only the colour filter needs.
Status estimateIllumination(const Rgba& src, bool wantColor, Illumination& out);

// Interpolates one grid field to a full pixel row. scratch holds field.gridW floats.
void gainRow(const float* field, const Illumination& il, int y, int width, float* scratch, float* out);

}  // namespace wq
