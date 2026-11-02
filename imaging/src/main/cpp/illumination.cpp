#include "illumination.h"

#include <algorithm>
#include <atomic>
#include <cmath>

#include "parallel.h"

namespace wq {
namespace {

constexpr int kGridLongSide = 256;
constexpr int kClosingRadius = 3;
// Taking the darker neighbour moves the paper estimate off a hard shadow's edge by more than any cell
// straddling it can blur, so no dark band survives just inside the shadow. On gentle lighting it barely matters.
constexpr int kEdgeErosionRadius = 2;
constexpr float kSmoothSpatial = 5.f;  // cells
constexpr float kSmoothRange = 0.07f;  // relative jump treated as an edge by the smoothing

// Neighbouring grid cells further apart than this are separated by a printed edge, not by lighting.
constexpr float kBarrierRatio = 0.09f;
constexpr int kBarrierFloor = 4;

// A disconnected smooth region this large can be paper under a hard shadow.
constexpr float kShadowRegionMinArea = 0.08f;
constexpr float kShadowRegionMinTone = 0.42f;
constexpr float kShadowMinFrameContact = 0.04f;  // of the frame's perimeter; shadows fall in from outside
constexpr float kShadowMaxEdgeJump = 0.60f;      // mean step per cell along its outline; print is sharper
constexpr float kPaperMaxChromaDiff = 0.12f;
constexpr float kMinPaperFraction = 0.10f;
constexpr float kMinPaperTone = 62.f;

// Non-paper regions at least this large and this much darker than the paper count as photos and graphics.
constexpr float kProtectMinArea = 0.004f;
constexpr float kProtectMaxTone = 0.90f;

template <typename T>
void dilateOrErode(const T* src, T* dst, T* tmp, int w, int h, int r, bool dilate) {
    // Separable square element, written so the compiler vectorises the inner min/max.
    for (int y = 0; y < h; y++) {
        const T* s = src + y * w;
        T* t = tmp + y * w;
        std::memcpy(t, s, sizeof(T) * w);
        for (int k = 1; k <= r && k < w; k++) {
            if (dilate) {
                for (int x = 0; x < w - k; x++) t[x] = std::max(t[x], s[x + k]);
                for (int x = k; x < w; x++) t[x] = std::max(t[x], s[x - k]);
            } else {
                for (int x = 0; x < w - k; x++) t[x] = std::min(t[x], s[x + k]);
                for (int x = k; x < w; x++) t[x] = std::min(t[x], s[x - k]);
            }
        }
    }
    std::memcpy(dst, tmp, sizeof(T) * static_cast<size_t>(w) * h);
    for (int k = 1; k <= r && k < h; k++) {
        for (int y = 0; y < h; y++) {
            T* d = dst + y * w;
            if (y + k < h) {
                const T* n = tmp + (y + k) * w;
                if (dilate) for (int x = 0; x < w; x++) d[x] = std::max(d[x], n[x]);
                else for (int x = 0; x < w; x++) d[x] = std::min(d[x], n[x]);
            }
            if (y - k >= 0) {
                const T* n = tmp + (y - k) * w;
                if (dilate) for (int x = 0; x < w; x++) d[x] = std::max(d[x], n[x]);
                else for (int x = 0; x < w; x++) d[x] = std::min(d[x], n[x]);
            }
        }
    }
}

void closing(uint8_t* plane, uint8_t* a, uint8_t* b, int w, int h, int r) {
    dilateOrErode<uint8_t>(plane, a, b, w, h, r, true);
    dilateOrErode<uint8_t>(a, plane, b, w, h, r, false);
}

// Domain-transform recursive filter (Gastal and Oliveira 2011). It smooths like a wide Gaussian along the
// page but doesn't cross a step in the guide, which keeps the estimate tight to a hard shadow's edge.
class EdgeAwareSmoother {
public:
    bool init(const float* guide, int w, int h) {
        w_ = w;
        h_ = h;
        const size_t n = static_cast<size_t>(w) * h;
        if (!stepX_.alloc(n) || !stepY_.alloc(n)) return false;
        for (int y = 0; y < h; y++) {
            const float* g = guide + static_cast<size_t>(y) * w;
            for (int x = 0; x < w; x++) {
                stepX_[static_cast<size_t>(y) * w + x] = x > 0 ? quantisedJump(g[x], g[x - 1]) : 0;
                stepY_[static_cast<size_t>(y) * w + x] = y > 0 ? quantisedJump(g[x], g[x - w]) : 0;
            }
        }
        return true;
    }

    void run(float* field) const {
        constexpr int kIterations = 2;
        const float variance = 3.f * kSmoothSpatial * kSmoothSpatial;
        for (int it = 0; it < kIterations; it++) {
            // Each iteration halves the filter's spread, so the total matches kSmoothSpatial.
            const float sigma = std::sqrt(variance) * std::pow(2.f, static_cast<float>(kIterations - it - 1)) /
                                std::sqrt(std::pow(4.f, static_cast<float>(kIterations)) - 1.f);
            const float a = std::exp(-std::sqrt(2.f) / sigma);
            float table[256];
            for (int i = 0; i < 256; i++) {
                table[i] = std::pow(a, 1.f + (kSmoothSpatial / kSmoothRange) * (static_cast<float>(i) / 255.f));
            }
            for (int y = 0; y < h_; y++) {
                float* f = field + static_cast<size_t>(y) * w_;
                const uint8_t* step = stepX_.get() + static_cast<size_t>(y) * w_;
                for (int x = 1; x < w_; x++) f[x] += table[step[x]] * (f[x - 1] - f[x]);
                for (int x = w_ - 2; x >= 0; x--) f[x] += table[step[x + 1]] * (f[x + 1] - f[x]);
            }
            for (int y = 1; y < h_; y++) {
                float* f = field + static_cast<size_t>(y) * w_;
                const float* up = f - w_;
                const uint8_t* step = stepY_.get() + static_cast<size_t>(y) * w_;
                for (int x = 0; x < w_; x++) f[x] += table[step[x]] * (up[x] - f[x]);
            }
            for (int y = h_ - 2; y >= 0; y--) {
                float* f = field + static_cast<size_t>(y) * w_;
                const float* down = f + w_;
                const uint8_t* step = stepY_.get() + static_cast<size_t>(y + 1) * w_;
                for (int x = 0; x < w_; x++) f[x] += table[step[x]] * (down[x] - f[x]);
            }
        }
    }

private:
    static uint8_t quantisedJump(float a, float b) {
        const float jump = std::fabs(a - b) / std::max(1.f, std::max(a, b));
        return static_cast<uint8_t>(jump * 255.f + 0.5f);
    }

    Buf<uint8_t> stepX_;
    Buf<uint8_t> stepY_;
    int w_ = 0;
    int h_ = 0;
};

void boxBlurH(const float* src, float* dst, int w, int h, int r) {
    const float norm = 1.f / (2 * r + 1);
    for (int y = 0; y < h; y++) {
        const float* s = src + y * w;
        float* d = dst + y * w;
        float sum = 0;
        for (int k = -r; k <= r; k++) sum += s[clampTo(k, 0, w - 1)];
        for (int x = 0; x < w; x++) {
            d[x] = sum * norm;
            sum += s[std::min(x + r + 1, w - 1)] - s[std::max(x - r, 0)];
        }
    }
}

void boxBlurV(const float* src, float* dst, float* sums, int w, int h, int r) {
    const float norm = 1.f / (2 * r + 1);
    for (int x = 0; x < w; x++) sums[x] = 0;
    for (int k = -r; k <= r; k++) {
        const float* s = src + clampTo(k, 0, h - 1) * w;
        for (int x = 0; x < w; x++) sums[x] += s[x];
    }
    for (int y = 0; y < h; y++) {
        float* d = dst + y * w;
        for (int x = 0; x < w; x++) d[x] = sums[x] * norm;
        const float* add = src + std::min(y + r + 1, h - 1) * w;
        const float* sub = src + std::max(y - r, 0) * w;
        for (int x = 0; x < w; x++) sums[x] += add[x] - sub[x];
    }
}

// Fills cells with weight 0 from their surroundings, without letting them bleed into cells with weight 1.
// Weighted pull towards coarse levels, then push back down.
class PushPull {
public:
    bool init(int w, int h) {
        size_t total = 0;
        levels_ = 0;
        int lw = w;
        int lh = h;
        while (levels_ < kMaxLevels) {
            sizes_[levels_][0] = lw;
            sizes_[levels_][1] = lh;
            total += static_cast<size_t>(lw) * lh;
            levels_++;
            if (lw == 1 && lh == 1) break;
            lw = std::max(1, (lw + 1) / 2);
            lh = std::max(1, (lh + 1) / 2);
        }
        return values_.alloc(total) && weights_.alloc(total);
    }

    void run(const uint8_t* plane, const uint8_t* isPaper, float* out) {
        const int w = sizes_[0][0];
        const int h = sizes_[0][1];
        for (int i = 0; i < w * h; i++) {
            values_[i] = plane[i];
            weights_[i] = isPaper[i] ? 1.f : 0.f;
        }
        size_t offset = 0;
        size_t offsets[kMaxLevels] = {0};
        for (int l = 0; l + 1 < levels_; l++) {
            offsets[l] = offset;
            offset += static_cast<size_t>(sizes_[l][0]) * sizes_[l][1];
            offsets[l + 1] = offset;
            pull(l, offsets[l], offsets[l + 1]);
        }
        for (int l = levels_ - 2; l >= 0; l--) push(l, offsets[l], offsets[l + 1]);
        std::memcpy(out, values_.get(), static_cast<size_t>(w) * h * sizeof(float));
    }

private:
    static constexpr int kMaxLevels = 12;

    void pull(int l, size_t from, size_t to) {
        const int fw = sizes_[l][0];
        const int fh = sizes_[l][1];
        const int tw = sizes_[l + 1][0];
        const int th = sizes_[l + 1][1];
        for (int y = 0; y < th; y++) {
            for (int x = 0; x < tw; x++) {
                float sumV = 0;
                float sumW = 0;
                for (int sy = 2 * y; sy < std::min(2 * y + 2, fh); sy++) {
                    for (int sx = 2 * x; sx < std::min(2 * x + 2, fw); sx++) {
                        const size_t i = from + static_cast<size_t>(sy) * fw + sx;
                        sumV += values_[i] * weights_[i];
                        sumW += weights_[i];
                    }
                }
                const size_t o = to + static_cast<size_t>(y) * tw + x;
                values_[o] = sumW > 0 ? sumV / sumW : 0;
                weights_[o] = std::min(1.f, sumW);
            }
        }
    }

    void push(int l, size_t at, size_t coarse) {
        const int fw = sizes_[l][0];
        const int fh = sizes_[l][1];
        const int cw = sizes_[l + 1][0];
        const int ch = sizes_[l + 1][1];
        for (int y = 0; y < fh; y++) {
            const float cy = clampTo((y + 0.5f) * 0.5f - 0.5f, 0.f, static_cast<float>(ch - 1));
            const int y0 = static_cast<int>(cy);
            const int y1 = std::min(y0 + 1, ch - 1);
            const float wy = cy - y0;
            for (int x = 0; x < fw; x++) {
                const size_t i = at + static_cast<size_t>(y) * fw + x;
                const float w = weights_[i];
                if (w >= 1.f) continue;
                const float cx = clampTo((x + 0.5f) * 0.5f - 0.5f, 0.f, static_cast<float>(cw - 1));
                const int x0 = static_cast<int>(cx);
                const int x1 = std::min(x0 + 1, cw - 1);
                const float wx = cx - x0;
                const float* c = values_.get() + coarse;
                const float top = c[y0 * cw + x0] * (1 - wx) + c[y0 * cw + x1] * wx;
                const float bottom = c[y1 * cw + x0] * (1 - wx) + c[y1 * cw + x1] * wx;
                values_[i] = values_[i] * w + (top * (1 - wy) + bottom * wy) * (1 - w);
                weights_[i] = 1.f;
            }
        }
    }

    Buf<float> values_;
    Buf<float> weights_;
    int sizes_[kMaxLevels][2];
    int levels_ = 0;
};

// Each grid cell keeps the brightest of its sub-cells. That sees the paper between strokes of text where a
// plain average would not, and sub-cell averaging stops a single noisy pixel from winning.
void reduceToGrid(const Rgba& src, int cell, int gridW, int gridH, uint8_t* r, uint8_t* g, uint8_t* b) {
    const int sub = std::max(1, cell / 4);
    parallelFor(gridH, 8, [&](int begin, int end) {
        for (int gy = begin; gy < end; gy++) {
            const int y0 = gy * cell;
            const int y1 = std::min(src.h, y0 + cell);
            for (int gx = 0; gx < gridW; gx++) {
                const int x0 = gx * cell;
                const int x1 = std::min(src.w, x0 + cell);
                int64_t bestL = -1;
                int bestR = 0, bestG = 0, bestB = 0;
                for (int sy = y0; sy < y1; sy += sub) {
                    const int sy1 = std::min(y1, sy + sub);
                    for (int sx = x0; sx < x1; sx += sub) {
                        const int sx1 = std::min(x1, sx + sub);
                        int sumR = 0, sumG = 0, sumB = 0;
                        for (int yy = sy; yy < sy1; yy++) {
                            const uint8_t* p = src.row(yy) + sx * 4;
                            for (int xx = sx; xx < sx1; xx++, p += 4) {
                                sumR += p[0];
                                sumG += p[1];
                                sumB += p[2];
                            }
                        }
                        const int n = (sy1 - sy) * (sx1 - sx);
                        const int64_t l = int64_t{77} * sumR + int64_t{150} * sumG + int64_t{29} * sumB;
                        if (l > bestL * n) {
                            bestL = l / n;
                            bestR = sumR / n;
                            bestG = sumG / n;
                            bestB = sumB / n;
                        }
                    }
                }
                const size_t i = static_cast<size_t>(gy) * gridW + gx;
                r[i] = static_cast<uint8_t>(bestR);
                g[i] = static_cast<uint8_t>(bestG);
                b[i] = static_cast<uint8_t>(bestB);
            }
        }
    });
}

struct Region {
    int area = 0;
    int frameContact = 0;
    int outlineCount = 0;
    float outlineJump = 0;
    int64_t sumL = 0, sumR = 0, sumG = 0, sumB = 0;
    float meanL() const { return static_cast<float>(sumL) / area; }
    float meanR() const { return static_cast<float>(sumR) / area; }
    float meanG() const { return static_cast<float>(sumG) / area; }
    float meanB() const { return static_cast<float>(sumB) / area; }
    float chromaR() const { return meanR() / std::max(1.f, meanL()); }
    float chromaB() const { return meanB() / std::max(1.f, meanL()); }
};

inline bool sameSurface(int a, int b) {
    const int limit = std::max(kBarrierFloor, static_cast<int>(kBarrierRatio * std::max(a, b)));
    return std::abs(a - b) <= limit;
}

}  // namespace

void gainRow(const float* field, const Illumination& il, int y, int width, float* scratch, float* out) {
    const int gw = il.gridW;
    const int gh = il.gridH;
    const float cell = static_cast<float>(il.cell);
    const float gy = clampTo((y + 0.5f) / cell - 0.5f, 0.f, static_cast<float>(gh - 1));
    const int y0 = static_cast<int>(gy);
    const int y1 = std::min(y0 + 1, gh - 1);
    const float wy = gy - y0;
    const float* a = field + static_cast<size_t>(y0) * gw;
    const float* b = field + static_cast<size_t>(y1) * gw;
    for (int i = 0; i < gw; i++) scratch[i] = a[i] + (b[i] - a[i]) * wy;

    // Piecewise linear between cell centres. The tight per-segment loop vectorises.
    const int halfCell = il.cell / 2;
    int x = 0;
    const int firstEnd = std::min(width, halfCell);
    for (; x < firstEnd; x++) out[x] = scratch[0];
    for (int i = 0; i + 1 < gw && x < width; i++) {
        const int segmentEnd = std::min(width, (i + 1) * il.cell + halfCell);
        const float slope = (scratch[i + 1] - scratch[i]) / cell;
        const float start = scratch[i] + (static_cast<float>(x) + 0.5f - (i + 0.5f) * cell) * slope;
        const int count = segmentEnd - x;
        float* dst = out + x;
        for (int k = 0; k < count; k++) dst[k] = start + static_cast<float>(k) * slope;
        x = segmentEnd;
    }
    for (; x < width; x++) out[x] = scratch[gw - 1];
}

Status estimateIllumination(const Rgba& src, bool wantColor, Illumination& out) {
    const int longSide = std::max(src.w, src.h);
    const int cell = std::max(1, longSide / kGridLongSide);
    const int gw = (src.w + cell - 1) / cell;
    const int gh = (src.h + cell - 1) / cell;
    const size_t n = static_cast<size_t>(gw) * gh;

    Buf<uint8_t> planes(n * 8);
    Buf<float> fieldTmp(n);
    Buf<float> sums(gw);
    Buf<int> labels(n);
    Buf<int> stack(n);
    Buf<uint8_t> isPaper(n);
    PushPull pushPull;
    if (!planes.ok() || !fieldTmp.ok() || !sums.ok() || !labels.ok() || !stack.ok() || !isPaper.ok() ||
        !pushPull.init(gw, gh) || !out.gainL.alloc(n) || !out.toneWeight.alloc(n)) {
        return kOutOfMemory;
    }
    if (wantColor && (!out.gainR.alloc(n) || !out.gainG.alloc(n) || !out.gainB.alloc(n))) return kOutOfMemory;

    uint8_t* r = planes.get();
    uint8_t* g = r + n;
    uint8_t* b = g + n;
    uint8_t* l = b + n;
    uint8_t* morphA = l + n;
    uint8_t* morphB = morphA + n;
    uint8_t* region = morphB + n;
    uint8_t* regionTmp = region + n;

    reduceToGrid(src, cell, gw, gh, r, g, b);

    closing(r, morphA, morphB, gw, gh, kClosingRadius);
    closing(g, morphA, morphB, gw, gh, kClosingRadius);
    closing(b, morphA, morphB, gw, gh, kClosingRadius);
    for (size_t i = 0; i < n; i++) l[i] = static_cast<uint8_t>(luma8(r[i], g[i], b[i]));

    // Split the grid into smooth regions. Lighting varies gently, so one flood fill follows it, while the
    // outline of a photo, a dark panel or a shaded table cell stops it.
    // The last slot collects the fragments of a very busy page and never counts as paper.
    constexpr int kMaxRegions = 4096;
    constexpr int kOverflowRegion = kMaxRegions - 1;
    Buf<Region> regions(kMaxRegions);
    if (!regions.ok()) return kOutOfMemory;
    for (int i = 0; i < kMaxRegions; i++) regions[i] = Region{};
    std::memset(labels.get(), 0xff, n * sizeof(int));
    int regionCount = 0;
    for (size_t seed = 0; seed < n; seed++) {
        if (labels[seed] >= 0) continue;
        const int id = regionCount < kOverflowRegion ? regionCount++ : kOverflowRegion;
        int top = 0;
        stack[top++] = static_cast<int>(seed);
        labels[seed] = id;
        Region& reg = regions[id];
        while (top > 0) {
            const int i = stack[--top];
            reg.area++;
            reg.sumL += l[i];
            reg.sumR += r[i];
            reg.sumG += g[i];
            reg.sumB += b[i];
            const int x = i % gw;
            const int y = i / gw;
            const int neighbours[4] = {x > 0 ? i - 1 : -1, x + 1 < gw ? i + 1 : -1, y > 0 ? i - gw : -1,
                                       y + 1 < gh ? i + gw : -1};
            if (x == 0 || y == 0 || x + 1 == gw || y + 1 == gh) reg.frameContact++;
            for (int nb : neighbours) {
                if (nb < 0 || labels[nb] >= 0) continue;
                if (!sameSurface(l[i], l[nb]) || !sameSurface(r[i], r[nb]) || !sameSurface(b[i], b[nb])) continue;
                labels[nb] = id;
                stack[top++] = nb;
            }
        }
    }

    // How sharply each region meets its neighbours, in one pass after all labels are known.
    for (int y = 0; y < gh; y++) {
        for (int x = 0; x < gw; x++) {
            const int i = y * gw + x;
            const int right = x + 1 < gw ? i + 1 : -1;
            const int below = y + 1 < gh ? i + gw : -1;
            for (int nb : {right, below}) {
                if (nb < 0 || labels[nb] == labels[i]) continue;
                const float jump = static_cast<float>(std::abs(l[i] - l[nb])) / std::max<float>(1.f, std::max(l[i], l[nb]));
                regions[labels[i]].outlineJump += jump;
                regions[labels[i]].outlineCount++;
                regions[labels[nb]].outlineJump += jump;
                regions[labels[nb]].outlineCount++;
            }
        }
    }

    // The paper reference is the largest region that isn't dark relative to the page's bright end.
    int histogram[256] = {0};
    for (size_t i = 0; i < n; i++) histogram[l[i]]++;
    int p95 = 255;
    {
        size_t seen = 0;
        for (int v = 255; v >= 0; v--) {
            seen += histogram[v];
            if (seen >= n / 20) {
                p95 = v;
                break;
            }
        }
    }
    int reference = -1;
    for (int i = 0; i < regionCount; i++) {
        if (regions[i].meanL() < 0.5f * p95) continue;
        if (reference < 0 || regions[i].area > regions[reference].area) reference = i;
    }

    uint8_t paperFlags[kMaxRegions];
    std::memset(paperFlags, 0, sizeof(paperFlags));
    int paperCells = 0;
    if (reference >= 0) {
        const Region& ref = regions[reference];
        for (int i = 0; i < regionCount; i++) {
            const Region& reg = regions[i];
            bool paper = i == reference;
            if (!paper) {
                const bool bigEnough = reg.area >= kShadowRegionMinArea * static_cast<float>(n);
                const bool toneOk = reg.meanL() >= kShadowRegionMinTone * ref.meanL();
                const bool chromaOk = std::fabs(reg.chromaR() - ref.chromaR()) <= kPaperMaxChromaDiff &&
                                      std::fabs(reg.chromaB() - ref.chromaB()) <= kPaperMaxChromaDiff;
                const bool entersFromOutside = reg.frameContact >= kShadowMinFrameContact * 2 * static_cast<float>(gw + gh);
                const bool softEdge = reg.outlineCount == 0 || reg.outlineJump / reg.outlineCount <= kShadowMaxEdgeJump;
                paper = bigEnough && toneOk && chromaOk && entersFromOutside && softEdge;
            }
            if (paper) {
                paperFlags[i] = 1;
                paperCells += reg.area;
            }
        }
    }
    out.paperFraction = static_cast<float>(paperCells) / static_cast<float>(n);
    out.hasPaper = reference >= 0 && out.paperFraction >= kMinPaperFraction &&
                   regions[reference].meanL() >= kMinPaperTone;

    out.gridW = gw;
    out.gridH = gh;
    out.cell = cell;
    out.anyProtected = false;

    if (!out.hasPaper) {
        // Nothing here behaves like paper: a full-page photo or a dark slide. Leave tones alone.
        for (size_t i = 0; i < n; i++) {
            out.gainL[i] = 1.f / 255.f;
            out.toneWeight[i] = 0.f;
        }
        if (wantColor) {
            for (size_t i = 0; i < n; i++) out.gainR[i] = out.gainG[i] = out.gainB[i] = 1.f / 255.f;
        }
        out.anyProtected = true;
        return kOk;
    }

    for (size_t i = 0; i < n; i++) isPaper[i] = paperFlags[labels[i]];

    // Fill photos and panels from the surrounding paper. Leaving them out is what prevents halos: nothing
    // dark can pull the estimate down near an edge, and a photo keeps its tones relative to the paper.
    Buf<float> fieldL(n);
    if (!fieldL.ok()) return kOutOfMemory;
    Buf<float> erodeTmp(n);
    if (!erodeTmp.ok()) return kOutOfMemory;
    auto settle = [&](float* field, const uint8_t* plane) {
        pushPull.run(plane, isPaper.get(), field);
        dilateOrErode<float>(field, fieldTmp.get(), erodeTmp.get(), gw, gh, kEdgeErosionRadius, false);
        std::memcpy(field, fieldTmp.get(), n * sizeof(float));
    };
    settle(fieldL.get(), l);
    EdgeAwareSmoother smoother;
    if (!smoother.init(fieldL.get(), gw, gh)) return kOutOfMemory;
    smoother.run(fieldL.get());

    // Regions that should keep their own tones free of white clipping. The overflow slot is a busy texture,
    // which is the most photo-like thing there is.
    Buf<float> toneSum(kMaxRegions);
    if (!toneSum.ok()) return kOutOfMemory;
    uint8_t protectFlags[kMaxRegions];
    std::memset(protectFlags, 0, sizeof(protectFlags));
    for (int i = 0; i < kMaxRegions; i++) toneSum[i] = 0;
    for (size_t i = 0; i < n; i++) toneSum[labels[i]] += l[i] / std::max(1.f, fieldL[i]);
    {
        const Region& ref = regions[reference];
        for (int i = 0; i < kMaxRegions; i++) {
            const Region& reg = regions[i];
            if (reg.area == 0 || paperFlags[i]) continue;
            if (reg.area < kProtectMinArea * static_cast<float>(n)) continue;
            const bool dark = toneSum[i] / reg.area < kProtectMaxTone;
            const bool colourful = std::fabs(reg.chromaR() - ref.chromaR()) > kPaperMaxChromaDiff ||
                                   std::fabs(reg.chromaB() - ref.chromaB()) > kPaperMaxChromaDiff;
            if (dark || colourful) protectFlags[i] = 1;
        }
    }
    // A bright patch inside a photo, such as sky or a highlight, looks like paper by tone alone. What it borders
    // tells them apart, and without this it would clip to white.
    {
        Buf<int> besideProtected(kMaxRegions);
        Buf<int> besidePaper(kMaxRegions);
        if (!besideProtected.ok() || !besidePaper.ok()) return kOutOfMemory;
        std::memset(besideProtected.get(), 0, sizeof(int) * kMaxRegions);
        std::memset(besidePaper.get(), 0, sizeof(int) * kMaxRegions);
        auto note = [&](int from, int to) {
            if (protectFlags[to]) besideProtected[from]++;
            else if (paperFlags[to]) besidePaper[from]++;
        };
        for (int y = 0; y < gh; y++) {
            for (int x = 0; x < gw; x++) {
                const int i = y * gw + x;
                const int right = x + 1 < gw ? i + 1 : -1;
                const int below = y + 1 < gh ? i + gw : -1;
                for (int nb : {right, below}) {
                    if (nb < 0 || labels[nb] == labels[i]) continue;
                    note(labels[i], labels[nb]);
                    note(labels[nb], labels[i]);
                }
            }
        }
        for (int i = 0; i < kMaxRegions; i++) {
            if (!paperFlags[i] && besideProtected[i] > besidePaper[i]) protectFlags[i] = 1;
        }
    }
    for (size_t i = 0; i < n; i++) {
        region[i] = protectFlags[labels[i]] ? 255 : 0;
        if (region[i]) out.anyProtected = true;
    }
    if (out.anyProtected) {
        // Small regions inside a photo aren't their own surface, so close the gaps before softening the edge.
        closing(region, morphA, regionTmp, gw, gh, 2);
        for (size_t i = 0; i < n; i++) out.toneWeight[i] = 1.f - region[i] / 255.f;
        boxBlurH(out.toneWeight.get(), fieldTmp.get(), gw, gh, 1);
        boxBlurV(fieldTmp.get(), out.toneWeight.get(), sums.get(), gw, gh, 1);
    } else {
        for (size_t i = 0; i < n; i++) out.toneWeight[i] = 1.f;
    }

    for (size_t i = 0; i < n; i++) out.gainL[i] = 1.f / std::max(8.f, fieldL[i]);

    if (wantColor) {
        Buf<float> fieldR(n);
        Buf<float> fieldG(n);
        Buf<float> fieldB(n);
        if (!fieldR.ok() || !fieldG.ok() || !fieldB.ok()) return kOutOfMemory;
        settle(fieldR.get(), r);
        settle(fieldG.get(), g);
        settle(fieldB.get(), b);
        smoother.run(fieldR.get());
        smoother.run(fieldG.get());
        smoother.run(fieldB.get());

        // A cream or grey cast is removed by dividing per channel. Paper that is plainly coloured stays that
        // colour, since turning a pink form white would be a colour shift rather than a clean-up.
        const Region& ref = regions[reference];
        const float maxC = std::max({ref.meanR(), ref.meanG(), ref.meanB(), 1.f});
        const float minC = std::min({ref.meanR(), ref.meanG(), ref.meanB()});
        const float chroma = (maxC - minC) / maxC;
        const float keep = clampTo((chroma - 0.18f) / 0.22f, 0.f, 1.f);
        const float tintR = 1.f - keep + keep * ref.meanR() / maxC;
        const float tintG = 1.f - keep + keep * ref.meanG() / maxC;
        const float tintB = 1.f - keep + keep * ref.meanB() / maxC;
        for (size_t i = 0; i < n; i++) {
            out.gainR[i] = tintR / std::max(8.f, fieldR[i]);
            out.gainG[i] = tintG / std::max(8.f, fieldG[i]);
            out.gainB[i] = tintB / std::max(8.f, fieldB[i]);
        }
    }
    return kOk;
}

}  // namespace wq
