#include <algorithm>
#include <atomic>
#include <cmath>

#include "illumination.h"
#include "imaging.h"
#include "parallel.h"

namespace wq {
namespace {

// Sauvola's k sets where between ink and paper the threshold falls. 0.34 keeps strokes true on strong ink but
// erodes faded print, so k follows the page's ink tone between these limits.
constexpr float kMaxSauvolaK = 0.34f;
constexpr float kMinSauvolaK = 0.14f;
constexpr int kInkCandidateTone = 215;  // normalised tones below this may be ink
constexpr float kSauvolaR = 128.f;
constexpr int kWindowDivisor = 40;  // window side as a fraction of the page's long side
constexpr int kMinWindow = 15;
constexpr int kMaxWindow = 151;
constexpr int kAlwaysBlack = 60;   // anything this dark is ink whatever its neighbourhood looks like
constexpr int kAlwaysWhite = 238;  // paper-relative tone that can't be ink
constexpr float kPaperLevel = 250.f;
constexpr int kSmoothMinLongSide = 1600;
// Over photos and dark slides a local threshold traces ragged outlines around every region. One fixed level
// gives a plain two-tone rendering instead.
constexpr int kNonPaperThreshold = 118;

// Paper-normalised luma, paper near kPaperLevel.
Status normalisedLuma(const Rgba& src, const Illumination& il, uint8_t* out) {
    std::atomic<bool> failed{false};
    parallelFor(src.h, 32, [&](int begin, int end) {
        Buf<float> grid(il.gridW);
        Buf<float> gain(src.w);
        if (!grid.ok() || !gain.ok()) {
            failed.store(true, std::memory_order_relaxed);
            return;
        }
        for (int y = begin; y < end; y++) {
            const uint8_t* in = src.row(y);
            uint8_t* row = out + static_cast<size_t>(y) * src.w;
            gainRow(il.gainL.get(), il, y, src.w, grid.get(), gain.get());
            float* g = gain.get();
            for (int x = 0; x < src.w; x++) {
                const int l = luma8(in[x * 4], in[x * 4 + 1], in[x * 4 + 2]);
                const float v = static_cast<float>(l) * g[x] * kPaperLevel;
                row[x] = static_cast<uint8_t>(v < 255.f ? v : 255.f);
            }
        }
    });
    return failed.load() ? kOutOfMemory : kOk;
}

// [1 2 1] squared, which takes noise down before thresholding without moving edges. Only at resolutions
// where a stroke is several pixels wide, so it can't dissolve a fine dot.
void smooth3(const uint8_t* src, uint8_t* dst, int w, int h) {
    parallelFor(h, 32, [&](int begin, int end) {
        for (int y = begin; y < end; y++) {
            const uint8_t* a = src + static_cast<size_t>(std::max(y - 1, 0)) * w;
            const uint8_t* b = src + static_cast<size_t>(y) * w;
            const uint8_t* c = src + static_cast<size_t>(std::min(y + 1, h - 1)) * w;
            uint8_t* d = dst + static_cast<size_t>(y) * w;
            d[0] = b[0];
            d[w - 1] = b[w - 1];
            for (int x = 1; x < w - 1; x++) {
                const int top = a[x - 1] + 2 * a[x] + a[x + 1];
                const int mid = b[x - 1] + 2 * b[x] + b[x + 1];
                const int bot = c[x - 1] + 2 * c[x] + c[x + 1];
                d[x] = static_cast<uint8_t>((top + 2 * mid + bot + 8) >> 4);
            }
        }
    });
}

// Sauvola thresholding. The local mean and deviation match an integral-image evaluation exactly, but rolling
// column sums need O(width) memory per strip instead of 96 MB of 64-bit squares on a 12 MP page, and run faster.
void sauvolaStrip(const uint8_t* img, int w, int h, int win, int begin, int end, uint8_t* mask, int32_t* colSum,
                  int32_t* colSq, int32_t* rowSum, int32_t* rowSq, float* inverseWidth, float k,
                  const Illumination& il, float* gridScratch, float* toneWeight) {
    const int r = win / 2;
    std::memset(colSum, 0, sizeof(int32_t) * w);
    std::memset(colSq, 0, sizeof(int32_t) * w);
    const int top0 = std::max(begin - r, 0);
    const int bottom0 = std::min(begin + r, h - 1);
    for (int y = top0; y <= bottom0; y++) {
        const uint8_t* row = img + static_cast<size_t>(y) * w;
        for (int x = 0; x < w; x++) {
            colSum[x] += row[x];
            colSq[x] += row[x] * row[x];
        }
    }
    for (int x = 0; x < w; x++) {
        const int left = std::max(x - r, 0);
        const int right = std::min(x + r, w - 1);
        inverseWidth[x] = 1.f / static_cast<float>(right - left + 1);
    }

    for (int y = begin; y < end; y++) {
        const int top = std::max(y - r, 0);
        const int bottom = std::min(y + r, h - 1);
        const float inverseHeight = 1.f / static_cast<float>(bottom - top + 1);

        int32_t sum = 0;
        int32_t sq = 0;
        for (int k = 0; k <= std::min(r, w - 1); k++) {
            sum += colSum[k];
            sq += colSq[k];
        }
        for (int x = 0; x < w; x++) {
            rowSum[x] = sum;
            rowSq[x] = sq;
            if (x + r + 1 < w) {
                sum += colSum[x + r + 1];
                sq += colSq[x + r + 1];
            }
            if (x - r >= 0) {
                sum -= colSum[x - r];
                sq -= colSq[x - r];
            }
        }

        const uint8_t* row = img + static_cast<size_t>(y) * w;
        uint8_t* out = mask + static_cast<size_t>(y) * w;
        for (int x = 0; x < w; x++) {
            const float inv = inverseWidth[x] * inverseHeight;
            const float m = static_cast<float>(rowSum[x]) * inv;
            const float variance = static_cast<float>(rowSq[x]) * inv - m * m;
            const float s = std::sqrt(variance > 0.f ? variance : 0.f);
            const float t = m * (1.f + k * (s / kSauvolaR - 1.f));
            const int p = row[x];
            const bool black = (static_cast<float>(p) < t && p < kAlwaysWhite) || p < kAlwaysBlack;
            out[x] = black ? 1 : 0;
        }
        if (il.anyProtected) {
            gainRow(il.toneWeight.get(), il, y, w, gridScratch, toneWeight);
            for (int x = 0; x < w; x++) {
                if (toneWeight[x] < 0.5f) out[x] = row[x] < kNonPaperThreshold ? 1 : 0;
            }
        }

        if (y + 1 < end) {
            if (y + r + 1 < h) {
                const uint8_t* add = img + static_cast<size_t>(y + r + 1) * w;
                for (int x = 0; x < w; x++) {
                    colSum[x] += add[x];
                    colSq[x] += add[x] * add[x];
                }
            }
            if (y - r >= 0) {
                const uint8_t* sub = img + static_cast<size_t>(y - r) * w;
                for (int x = 0; x < w; x++) {
                    colSum[x] -= sub[x];
                    colSq[x] -= sub[x] * sub[x];
                }
            }
        }
    }
}

// Aims the threshold midway between the page's typical ink and paper, for a typical window over text.
float sauvolaKForPage(const uint8_t* img, int w, int h) {
    constexpr float kTextWindowMean = 235.f;
    constexpr float kTextWindowDeviation = 40.f;
    int histogram[256] = {0};
    const int step = std::max(1, std::max(w, h) / 1000);
    for (int y = 0; y < h; y += step) {
        const uint8_t* row = img + static_cast<size_t>(y) * w;
        for (int x = 0; x < w; x += step) histogram[row[x]]++;
    }
    int candidates = 0;
    for (int v = 0; v < kInkCandidateTone; v++) candidates += histogram[v];
    if (candidates == 0) return kMaxSauvolaK;
    // Low percentile, because stroke edges are lighter than the ink they belong to.
    const int target = candidates / 5;
    int seen = 0;
    int ink = 0;
    for (int v = 0; v < kInkCandidateTone; v++) {
        seen += histogram[v];
        if (seen > target) {
            ink = v;
            break;
        }
    }
    const float midpoint = 0.5f * (static_cast<float>(ink) + kPaperLevel);
    const float k = (1.f - midpoint / kTextWindowMean) / (1.f - kTextWindowDeviation / kSauvolaR);
    return clampTo(k, kMinSauvolaK, kMaxSauvolaK);
}

struct Run {
    int x0;
    int x1;  // exclusive
    int y;
    int parent;
    int area;
    int verdict;  // on the root: 0 undecided, 1 keep, 2 remove
};

inline int findRoot(Run* runs, int i) {
    while (runs[i].parent != i) {
        runs[i].parent = runs[runs[i].parent].parent;
        i = runs[i].parent;
    }
    return i;
}

// Removes specks by connected component. Components that sit alone may be slightly larger than components
// near other ink, because a small mark next to a letter is likely a dot or a diacritic, which must survive.
Status despeckle(uint8_t* mask, int w, int h) {
    const float scale = static_cast<float>(std::max(w, h)) / 4000.f;
    const int alwaysRemove = static_cast<int>(2.f * scale * scale);
    const int isolatedRemove = std::max(1, static_cast<int>(12.f * scale * scale));
    const int cell = std::max(8, std::max(w, h) / 128);

    size_t runCount = 0;
    for (int y = 0; y < h; y++) {
        const uint8_t* row = mask + static_cast<size_t>(y) * w;
        int prev = 0;
        for (int x = 0; x < w; x++) {
            runCount += row[x] && !prev;
            prev = row[x];
        }
    }
    if (runCount == 0) return kOk;
    if (runCount > static_cast<size_t>(INT32_MAX) / 2) return kOk;

    Buf<Run> runs(runCount);
    if (!runs.ok()) return kOutOfMemory;
    const int gridW = w / cell + 1;
    const int gridH = h / cell + 1;
    Buf<int> occupancy(static_cast<size_t>(gridW) * gridH);
    if (!occupancy.ok()) return kOutOfMemory;
    std::memset(occupancy.get(), 0, sizeof(int) * occupancy.size());

    int count = 0;
    int prevStart = 0;
    int prevEnd = 0;
    for (int y = 0; y < h; y++) {
        const uint8_t* row = mask + static_cast<size_t>(y) * w;
        const int start = count;
        int x = 0;
        while (x < w) {
            while (x < w && !row[x]) x++;
            if (x >= w) break;
            const int x0 = x;
            while (x < w && row[x]) x++;
            runs[count] = Run{x0, x, y, count, x - x0, 0};
            count++;
        }
        int p = prevStart;
        for (int i = start; i < count; i++) {
            while (p < prevEnd && runs[p].x1 < runs[i].x0) p++;  // 8-connected
            for (int q = p; q < prevEnd && runs[q].x0 <= runs[i].x1; q++) {
                const int a = findRoot(runs.get(), i);
                const int b = findRoot(runs.get(), q);
                if (a != b) {
                    runs[b].parent = a;
                    runs[a].area += runs[b].area;
                }
            }
        }
        prevStart = start;
        prevEnd = count;
    }

    for (int i = 0; i < count; i++) {
        const Run& run = runs[i];
        const int gy = run.y / cell;
        for (int gx = run.x0 / cell; gx <= (run.x1 - 1) / cell; gx++) {
            const int from = std::max(run.x0, gx * cell);
            const int to = std::min(run.x1, (gx + 1) * cell);
            occupancy[static_cast<size_t>(gy) * gridW + gx] += to - from;
        }
    }

    for (int i = 0; i < count; i++) {
        const int root = findRoot(runs.get(), i);
        Run& component = runs[root];
        if (component.verdict == 0) {
            const int area = component.area;
            bool remove = area <= alwaysRemove;
            if (!remove && area <= isolatedRemove) {
                const int gx = runs[i].x0 / cell;
                const int gy = runs[i].y / cell;
                int around = 0;
                for (int yy = std::max(gy - 1, 0); yy <= std::min(gy + 1, gridH - 1); yy++) {
                    for (int xx = std::max(gx - 1, 0); xx <= std::min(gx + 1, gridW - 1); xx++) {
                        around += occupancy[static_cast<size_t>(yy) * gridW + xx];
                    }
                }
                remove = around <= area;
            }
            component.verdict = remove ? 2 : 1;
        }
        if (component.verdict == 2) {
            std::memset(mask + static_cast<size_t>(runs[i].y) * w + runs[i].x0, 0, runs[i].x1 - runs[i].x0);
        }
    }
    return kOk;
}

}  // namespace

Status binarizeToMask(const Rgba& src, uint8_t* mask) {
    Illumination il;
    Status status = estimateIllumination(src, false, il);
    if (status != kOk) return status;

    const size_t n = static_cast<size_t>(src.w) * src.h;
    Buf<uint8_t> luma(n);
    if (!luma.ok()) return kOutOfMemory;
    status = normalisedLuma(src, il, luma.get());
    if (status != kOk) return status;

    const int longSide = std::max(src.w, src.h);
    if (longSide >= kSmoothMinLongSide && src.w >= 3) {
        // The mask buffer doubles as the smoothing target, and the result then moves into luma.
        smooth3(luma.get(), mask, src.w, src.h);
        std::memcpy(luma.get(), mask, n);
    }

    const int win = clampTo(longSide / kWindowDivisor | 1, kMinWindow, kMaxWindow);
    const float k = sauvolaKForPage(luma.get(), src.w, src.h);
    std::atomic<bool> failed{false};
    const int grain = std::max(48, src.h / 16);
    parallelFor(src.h, grain, [&](int begin, int end) {
        Buf<int32_t> columnSum(src.w);
        Buf<int32_t> columnSq(src.w);
        Buf<int32_t> rowSum(src.w);
        Buf<int32_t> rowSq(src.w);
        Buf<float> inverseWidth(src.w);
        Buf<float> gridScratch(il.gridW);
        Buf<float> toneWeight(src.w);
        if (!columnSum.ok() || !columnSq.ok() || !rowSum.ok() || !rowSq.ok() || !inverseWidth.ok() ||
            !gridScratch.ok() || !toneWeight.ok()) {
            failed.store(true, std::memory_order_relaxed);
            return;
        }
        sauvolaStrip(luma.get(), src.w, src.h, win, begin, end, mask, columnSum.get(), columnSq.get(), rowSum.get(),
                     rowSq.get(), inverseWidth.get(), k, il, gridScratch.get(), toneWeight.get());
    });
    if (failed.load()) return kOutOfMemory;
    return despeckle(mask, src.w, src.h);
}

}  // namespace wq
