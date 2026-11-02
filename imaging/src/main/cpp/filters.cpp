#include <algorithm>
#include <atomic>
#include <cmath>

#include "illumination.h"
#include "imaging.h"
#include "parallel.h"

namespace wq {
namespace {

constexpr int kToneSteps = 4096;
constexpr float kWhitePoint = 0.92f;
constexpr float kBlackPoint = 0.02f;
constexpr float kGamma = 1.12f;

void buildToneCurve(uint8_t* lut) {
    for (int i = 0; i < kToneSteps; i++) {
        const float v = static_cast<float>(i) / (kToneSteps - 1);
        const float t = clampTo((v - kBlackPoint) / (kWhitePoint - kBlackPoint), 0.f, 1.f);
        lut[i] = static_cast<uint8_t>(std::lround(255.f * std::pow(t, kGamma)));
    }
}

// Paper-relative tone in 0..4095 from a byte plane and a per-pixel gain.
inline void toIndices(const uint8_t* plane, const float* gain, int w, uint16_t* idx) {
    const float top = static_cast<float>(kToneSteps - 1);
    for (int x = 0; x < w; x++) {
        const float v = static_cast<float>(plane[x]) * gain[x] * top;
        idx[x] = static_cast<uint16_t>(v < top ? v : top);
    }
}

inline void applyCurve(const uint16_t* idx, const uint8_t* lut, const float* weight, int w, uint8_t* out) {
    if (weight == nullptr) {
        for (int x = 0; x < w; x++) out[x] = lut[idx[x]];
        return;
    }
    for (int x = 0; x < w; x++) {
        const float curved = lut[idx[x]];
        const float plain = static_cast<float>(idx[x]) * (255.f / (kToneSteps - 1));
        out[x] = static_cast<uint8_t>(plain + (curved - plain) * weight[x] + 0.5f);
    }
}

struct RowScratch {
    Buf<float> grid;
    Buf<float> gain;
    Buf<float> weight;
    Buf<uint16_t> idx;
    Buf<uint8_t> planes;
    bool alloc(int gridW, int w) {
        return grid.alloc(gridW) && gain.alloc(w) && weight.alloc(w) && idx.alloc(w) && planes.alloc(size_t(w) * 3);
    }
};

Status colourFilter(const Rgba& src, Rgba& dst) {
    Illumination il;
    Status status = estimateIllumination(src, true, il);
    if (status != kOk) return status;
    uint8_t lut[kToneSteps];
    buildToneCurve(lut);

    std::atomic<bool> failed{false};
    parallelFor(src.h, 32, [&](int begin, int end) {
        RowScratch s;
        if (!s.alloc(il.gridW, src.w)) {
            failed.store(true, std::memory_order_relaxed);
            return;
        }
        uint8_t* pr = s.planes.get();
        uint8_t* pg = pr + src.w;
        uint8_t* pb = pg + src.w;
        for (int y = begin; y < end; y++) {
            const uint8_t* in = src.row(y);
            uint8_t* out = dst.row(y);
            for (int x = 0; x < src.w; x++) {
                pr[x] = in[x * 4];
                pg[x] = in[x * 4 + 1];
                pb[x] = in[x * 4 + 2];
            }
            const float* weight = nullptr;
            if (il.anyProtected) {
                gainRow(il.toneWeight.get(), il, y, src.w, s.grid.get(), s.weight.get());
                weight = s.weight.get();
            }
            gainRow(il.gainR.get(), il, y, src.w, s.grid.get(), s.gain.get());
            toIndices(pr, s.gain.get(), src.w, s.idx.get());
            applyCurve(s.idx.get(), lut, weight, src.w, pr);
            gainRow(il.gainG.get(), il, y, src.w, s.grid.get(), s.gain.get());
            toIndices(pg, s.gain.get(), src.w, s.idx.get());
            applyCurve(s.idx.get(), lut, weight, src.w, pg);
            gainRow(il.gainB.get(), il, y, src.w, s.grid.get(), s.gain.get());
            toIndices(pb, s.gain.get(), src.w, s.idx.get());
            applyCurve(s.idx.get(), lut, weight, src.w, pb);
            for (int x = 0; x < src.w; x++) {
                out[x * 4] = pr[x];
                out[x * 4 + 1] = pg[x];
                out[x * 4 + 2] = pb[x];
                out[x * 4 + 3] = 255;
            }
        }
    });
    return failed.load() ? kOutOfMemory : kOk;
}

Status greyFilter(const Rgba& src, Rgba& dst) {
    Illumination il;
    Status status = estimateIllumination(src, false, il);
    if (status != kOk) return status;
    uint8_t lut[kToneSteps];
    buildToneCurve(lut);

    std::atomic<bool> failed{false};
    parallelFor(src.h, 32, [&](int begin, int end) {
        RowScratch s;
        if (!s.alloc(il.gridW, src.w)) {
            failed.store(true, std::memory_order_relaxed);
            return;
        }
        uint8_t* luma = s.planes.get();
        for (int y = begin; y < end; y++) {
            const uint8_t* in = src.row(y);
            uint8_t* out = dst.row(y);
            for (int x = 0; x < src.w; x++) {
                luma[x] = static_cast<uint8_t>(luma8(in[x * 4], in[x * 4 + 1], in[x * 4 + 2]));
            }
            const float* weight = nullptr;
            if (il.anyProtected) {
                gainRow(il.toneWeight.get(), il, y, src.w, s.grid.get(), s.weight.get());
                weight = s.weight.get();
            }
            gainRow(il.gainL.get(), il, y, src.w, s.grid.get(), s.gain.get());
            toIndices(luma, s.gain.get(), src.w, s.idx.get());
            applyCurve(s.idx.get(), lut, weight, src.w, luma);
            for (int x = 0; x < src.w; x++) {
                out[x * 4] = luma[x];
                out[x * 4 + 1] = luma[x];
                out[x * 4 + 2] = luma[x];
                out[x * 4 + 3] = 255;
            }
        }
    });
    return failed.load() ? kOutOfMemory : kOk;
}

Status bwFilter(const Rgba& src, Rgba& dst) {
    Buf<uint8_t> mask(static_cast<size_t>(src.w) * src.h);
    if (!mask.ok()) return kOutOfMemory;
    const Status status = binarizeToMask(src, mask.get());
    if (status != kOk) return status;
    parallelFor(src.h, 64, [&](int begin, int end) {
        for (int y = begin; y < end; y++) {
            const uint8_t* m = mask.get() + static_cast<size_t>(y) * src.w;
            uint32_t* out = reinterpret_cast<uint32_t*>(dst.row(y));
            for (int x = 0; x < src.w; x++) out[x] = m[x] ? 0xff000000u : 0xffffffffu;
        }
    });
    return kOk;
}

}  // namespace

Status applyToneFilter(const Rgba& src, Rgba& dst, FilterMode mode) {
    if (src.w != dst.w || src.h != dst.h || src.w < 1 || src.h < 1) return kBadArgument;
    switch (mode) {
        case kFilterColor:
            return colourFilter(src, dst);
        case kFilterGrey:
            return greyFilter(src, dst);
        case kFilterBw:
            return bwFilter(src, dst);
    }
    return kBadArgument;
}

}  // namespace wq
