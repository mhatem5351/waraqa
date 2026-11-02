#include <algorithm>
#include <cmath>

#include "illumination.h"
#include "imaging.h"
#include "parallel.h"

namespace wq {
namespace {

constexpr int kAnalysisLongSide = 1024;

// Share of the page that must be clearly coloured, in clusters, to call for COLOR. A stamp or a logo is
// enough, while the chroma fringes that lenses and JPEG leave along black text are not.
constexpr int kSaturatedChroma = 42;
constexpr int kSaturatedMinValue = 45;
constexpr float kColourMinFraction = 0.0012f;

// A page is only text when it is mostly paper, has real dark ink and no solid non-paper areas.
constexpr float kPaperTone = 0.84f;
constexpr float kInkTone = 0.48f;
constexpr float kBwMinPaper = 0.60f;
constexpr float kBwMinInk = 0.004f;
constexpr float kBwMaxSolid = 0.008f;
constexpr int kSolidWindow = 3;  // cells either side that must all be non-paper

}  // namespace

int resolveAuto(const Rgba& src) {
    const int longSide = std::max(src.w, src.h);
    const int step = std::max(1, (longSide + kAnalysisLongSide - 1) / kAnalysisLongSide);
    const int lw = std::max(1, src.w / step);
    const int lh = std::max(1, src.h / step);
    const size_t n = static_cast<size_t>(lw) * lh;

    Buf<uint8_t> small(n * 4);
    if (!small.ok()) return -kOutOfMemory;
    parallelFor(lh, 16, [&](int begin, int end) {
        for (int y = begin; y < end; y++) {
            uint8_t* out = small.get() + static_cast<size_t>(y) * lw * 4;
            const int rows = std::min(step, src.h - y * step);
            for (int x = 0; x < lw; x++) {
                // A very narrow image can be thinner than one analysis cell.
                const int columns = std::min(step, src.w - x * step);
                const int area = rows * columns;
                int sumR = 0, sumG = 0, sumB = 0;
                for (int yy = 0; yy < rows; yy++) {
                    const uint8_t* p = src.row(y * step + yy) + x * step * 4;
                    for (int xx = 0; xx < columns; xx++, p += 4) {
                        sumR += p[0];
                        sumG += p[1];
                        sumB += p[2];
                    }
                }
                out[x * 4] = static_cast<uint8_t>(sumR / area);
                out[x * 4 + 1] = static_cast<uint8_t>(sumG / area);
                out[x * 4 + 2] = static_cast<uint8_t>(sumB / area);
                out[x * 4 + 3] = 255;
            }
        }
    });
    Rgba analysis{small.get(), lw, lh, lw * 4};

    Illumination il;
    const Status status = estimateIllumination(analysis, true, il);
    if (status != kOk) return -status;

    Buf<uint8_t> saturated(n);
    Buf<uint8_t> nonPaper(n);
    Buf<uint8_t> tmp(n);
    Buf<float> grid(il.gridW);
    Buf<float> gainR(lw), gainG(lw), gainB(lw), gainL(lw);
    if (!saturated.ok() || !nonPaper.ok() || !tmp.ok() || !grid.ok() || !gainR.ok() || !gainG.ok() || !gainB.ok() ||
        !gainL.ok()) {
        return -kOutOfMemory;
    }

    size_t paperCount = 0;
    size_t inkCount = 0;
    for (int y = 0; y < lh; y++) {
        gainRow(il.gainR.get(), il, y, lw, grid.get(), gainR.get());
        gainRow(il.gainG.get(), il, y, lw, grid.get(), gainG.get());
        gainRow(il.gainB.get(), il, y, lw, grid.get(), gainB.get());
        gainRow(il.gainL.get(), il, y, lw, grid.get(), gainL.get());
        const uint8_t* p = small.get() + static_cast<size_t>(y) * lw * 4;
        uint8_t* sat = saturated.get() + static_cast<size_t>(y) * lw;
        uint8_t* non = nonPaper.get() + static_cast<size_t>(y) * lw;
        for (int x = 0; x < lw; x++, p += 4) {
            const float r = std::min(255.f, p[0] * gainR[x] * 255.f);
            const float g = std::min(255.f, p[1] * gainG[x] * 255.f);
            const float b = std::min(255.f, p[2] * gainB[x] * 255.f);
            const float maxC = std::max({r, g, b});
            const float minC = std::min({r, g, b});
            sat[x] = (maxC - minC >= kSaturatedChroma && maxC >= kSaturatedMinValue) ? 1 : 0;
            const float tone = static_cast<float>(luma8(p[0], p[1], p[2])) * gainL[x];
            non[x] = tone < kPaperTone ? 1 : 0;
            paperCount += tone >= kPaperTone;
            inkCount += tone < kInkTone;
        }
    }

    // Colour counts only where a neighbour agrees, which ignores isolated fringe pixels.
    size_t clustered = 0;
    for (int y = 1; y + 1 < lh; y++) {
        const uint8_t* a = saturated.get() + static_cast<size_t>(y - 1) * lw;
        const uint8_t* b = a + lw;
        const uint8_t* c = b + lw;
        for (int x = 1; x + 1 < lw; x++) {
            if (b[x] && (a[x] + c[x] + b[x - 1] + b[x + 1]) >= 2) clustered++;
        }
    }
    const float nf = static_cast<float>(n);
    if (static_cast<float>(clustered) >= kColourMinFraction * nf) return kFilterColor;

    if (!il.hasPaper) return kFilterGrey;

    // Text strokes leave paper within any small window. Solid non-paper means a photo or a panel.
    size_t solid = 0;
    const int span = kSolidWindow;
    if (lw > 2 * span && lh > 2 * span) {
        std::memcpy(tmp.get(), nonPaper.get(), n);
        for (int k = 1; k <= span; k++) {
            for (int y = 0; y < lh; y++) {
                uint8_t* t = tmp.get() + static_cast<size_t>(y) * lw;
                const uint8_t* s = nonPaper.get() + static_cast<size_t>(y) * lw;
                for (int x = 0; x < lw - k; x++) t[x] &= s[x + k];
            }
        }
        for (int y = 0; y + span < lh; y++) {
            for (int x = 0; x < lw; x++) {
                bool all = true;
                for (int k = 0; k <= span && all; k++) all = tmp[static_cast<size_t>(y + k) * lw + x] != 0;
                solid += all;
            }
        }
    }

    const bool textOnly = static_cast<float>(paperCount) >= kBwMinPaper * nf &&
                          static_cast<float>(inkCount) >= kBwMinInk * nf &&
                          static_cast<float>(solid) <= kBwMaxSolid * nf;
    return textOnly ? kFilterBw : kFilterGrey;
}

}  // namespace wq
