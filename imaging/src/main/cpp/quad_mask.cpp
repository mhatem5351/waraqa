#include <algorithm>
#include <cmath>

#include "imaging.h"
#include "quad_fit.h"

namespace wq {
namespace {

constexpr int kThreshold = 128;
constexpr float kMinAreaFraction = 0.05f;
constexpr float kMaxAreaFraction = 0.985f;  // a mask that fills the frame shows no outline at all
constexpr float kMaxPerimeterRatio = 2.6f;  // against a square of the same area
constexpr float kMinSolidity = 0.72f;
constexpr float kMinOverlap = 0.78f;
constexpr float kSideInlierTolerance = 1.5f;  // mask pixels

struct Run {
    int x0;
    int x1;  // exclusive
    int y;
    int parent;
    int area;
};

inline int findRoot(Run* runs, int i) {
    while (runs[i].parent != i) {
        runs[i].parent = runs[runs[i].parent].parent;
        i = runs[i].parent;
    }
    return i;
}

// Where the mask crosses the threshold between two neighbouring samples, in pixels from the first pixel's
// centre. A soft model output gives real sub-pixel accuracy here, and a hard mask lands midway.
inline float crossing(int inside, int outside) {
    return static_cast<float>(inside - kThreshold) / static_cast<float>(std::max(1, inside - outside));
}

// Intersection over union between the component and the quad, by scanning rows.
float overlapWithQuad(const Run* runs, int count, int root, const Pt quad[4], int h, int componentArea) {
    int intersection = 0;
    int runIndex = 0;
    double quadArea = 0;
    for (int y = 0; y < h; y++) {
        const float yc = y + 0.5f;
        float left = 1e30f;
        float right = -1e30f;
        for (int i = 0; i < 4; i++) {
            const Pt a = quad[i];
            const Pt b = quad[(i + 1) % 4];
            if ((a.y <= yc && b.y > yc) || (b.y <= yc && a.y > yc)) {
                const float x = a.x + (yc - a.y) * (b.x - a.x) / (b.y - a.y);
                left = std::min(left, x);
                right = std::max(right, x);
            }
        }
        if (right > left) quadArea += right - left;
        while (runIndex < count && runs[runIndex].y < y) runIndex++;
        for (int r = runIndex; r < count && runs[r].y == y; r++) {
            if (runs[r].parent != root) continue;
            const float from = std::max(left, static_cast<float>(runs[r].x0));
            const float to = std::min(right, static_cast<float>(runs[r].x1));
            if (to > from) intersection += static_cast<int>(to - from + 0.5f);
        }
    }
    const double unionArea = quadArea + componentArea - intersection;
    return unionArea > 0 ? static_cast<float>(intersection / unionArea) : 0.f;
}

}  // namespace

Status quadFromMask(const uint8_t* mask, int w, int h, float quadOut[8]) {
    if (mask == nullptr || w < 8 || h < 8) return kNotFound;

    size_t runCount = 0;
    for (int y = 0; y < h; y++) {
        const uint8_t* row = mask + static_cast<size_t>(y) * w;
        bool prev = false;
        for (int x = 0; x < w; x++) {
            const bool on = row[x] >= kThreshold;
            runCount += on && !prev;
            prev = on;
        }
    }
    if (runCount == 0) return kNotFound;

    Buf<Run> runs(runCount);
    if (!runs.ok()) return kOutOfMemory;

    // Run-based labelling, 4-connected so that a diagonal chain of noise doesn't merge into one region.
    int count = 0;
    int prevStart = 0;
    int prevEnd = 0;
    for (int y = 0; y < h; y++) {
        const uint8_t* row = mask + static_cast<size_t>(y) * w;
        const int start = count;
        int x = 0;
        while (x < w) {
            while (x < w && row[x] < kThreshold) x++;
            if (x >= w) break;
            const int x0 = x;
            while (x < w && row[x] >= kThreshold) x++;
            runs[count] = Run{x0, x, y, count, x - x0};
            count++;
        }
        int p = prevStart;
        for (int i = start; i < count; i++) {
            while (p < prevEnd && runs[p].x1 <= runs[i].x0) p++;
            for (int q = p; q < prevEnd && runs[q].x0 < runs[i].x1; q++) {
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

    int root = -1;
    int area = 0;
    for (int i = 0; i < count; i++) {
        const int r = findRoot(runs.get(), i);
        runs[i].parent = r;
        if (runs[r].area > area) {
            area = runs[r].area;
            root = r;
        }
    }
    const float frame = static_cast<float>(w) * static_cast<float>(h);
    if (root < 0 || area < kMinAreaFraction * frame || area > kMaxAreaFraction * frame) return kNotFound;

    // Horizontal transitions from the runs, vertical from comparing rows. Noise has far more boundary than
    // any solid shape of the same area.
    int perimeter = 0;
    Buf<int> first(static_cast<size_t>(w));
    Buf<int> last(static_cast<size_t>(w));
    Buf<int> rowFirst(static_cast<size_t>(h));
    Buf<int> rowLast(static_cast<size_t>(h));
    if (!first.ok() || !last.ok() || !rowFirst.ok() || !rowLast.ok()) return kOutOfMemory;
    for (int x = 0; x < w; x++) {
        first[x] = -1;
        last[x] = -1;
    }
    for (int y = 0; y < h; y++) {
        rowFirst[y] = -1;
        rowLast[y] = -1;
    }
    // Vertical transitions are approximated by how much each row's total differs from the row above. A
    // component's rows are contiguous, so the top and bottom edges are that difference against an empty row.
    int currentY = -1;
    int rowTotal = 0;
    int previousTotal = 0;
    for (int i = 0; i < count; i++) {
        const Run& run = runs[i];
        if (run.parent != root) continue;
        perimeter += 2;
        if (run.y != currentY) {
            perimeter += std::abs(rowTotal - previousTotal);
            previousTotal = rowTotal;
            rowTotal = 0;
            currentY = run.y;
        }
        rowTotal += run.x1 - run.x0;
        if (rowFirst[run.y] < 0) rowFirst[run.y] = run.x0;
        rowLast[run.y] = run.x1 - 1;
        for (int x = run.x0; x < run.x1; x++) {
            if (first[x] < 0) first[x] = run.y;
            last[x] = run.y;
        }
    }
    perimeter += std::abs(rowTotal - previousTotal) + rowTotal;
    const float perimeterRatio = static_cast<float>(perimeter) / (4.f * std::sqrt(static_cast<float>(area)));
    if (perimeterRatio > kMaxPerimeterRatio) return kNotFound;

    // Extreme boundary points per row and per column, at sub-pixel precision.
    Buf<Pt> points(static_cast<size_t>(2 * (w + h)));
    Buf<Pt> sorted(static_cast<size_t>(2 * (w + h)));
    Buf<Pt> hull(static_cast<size_t>(2 * (w + h) + 2));
    if (!points.ok() || !sorted.ok() || !hull.ok()) return kOutOfMemory;
    int pointCount = 0;
    for (int y = 0; y < h; y++) {
        if (rowFirst[y] < 0) continue;
        const uint8_t* row = mask + static_cast<size_t>(y) * w;
        const int a = rowFirst[y];
        const int b = rowLast[y];
        const float xa = a > 0 ? a + 0.5f - crossing(row[a], row[a - 1]) : 0.f;
        const float xb = b < w - 1 ? b + 0.5f + crossing(row[b], row[b + 1]) : static_cast<float>(w);
        points[pointCount++] = Pt{xa, y + 0.5f};
        points[pointCount++] = Pt{xb, y + 0.5f};
    }
    for (int x = 0; x < w; x++) {
        if (first[x] < 0) continue;
        const int a = first[x];
        const int b = last[x];
        const uint8_t* colA = mask + static_cast<size_t>(a) * w + x;
        const uint8_t* colB = mask + static_cast<size_t>(b) * w + x;
        const float ya = a > 0 ? a + 0.5f - crossing(colA[0], colA[-w]) : 0.f;
        const float yb = b < h - 1 ? b + 0.5f + crossing(colB[0], colB[w]) : static_cast<float>(h);
        points[pointCount++] = Pt{x + 0.5f, ya};
        points[pointCount++] = Pt{x + 0.5f, yb};
    }
    if (pointCount < 8) return kNotFound;

    std::memcpy(sorted.get(), points.get(), sizeof(Pt) * pointCount);
    const int hullCount = convexHull(sorted.get(), pointCount, hull.get());
    if (hullCount < 4) return kNotFound;
    const float hullArea = std::fabs(polygonArea(hull.get(), hullCount));
    if (hullArea <= 0 || static_cast<float>(area) / hullArea < kMinSolidity) return kNotFound;

    Pt quad[4];
    if (!reduceHullToQuad(hull.get(), hullCount, quad)) return kNotFound;

    const float diagonal = std::hypot(static_cast<float>(w), static_cast<float>(h));
    refineQuadSides(quad, points.get(), pointCount, kSideInlierTolerance);
    orderFromTopLeft(quad);

    for (int i = 0; i < 4; i++) {
        quad[i].x = clampTo(quad[i].x, 0.f, static_cast<float>(w));
        quad[i].y = clampTo(quad[i].y, 0.f, static_cast<float>(h));
    }
    if (!quadLooksLikePage(quad, diagonal)) return kNotFound;
    if (std::fabs(polygonArea(quad, 4)) < kMinAreaFraction * frame) return kNotFound;
    if (overlapWithQuad(runs.get(), count, root, quad, h, area) < kMinOverlap) return kNotFound;

    for (int i = 0; i < 4; i++) {
        quadOut[2 * i] = quad[i].x / static_cast<float>(w);
        quadOut[2 * i + 1] = quad[i].y / static_cast<float>(h);
    }
    return kOk;
}

}  // namespace wq
