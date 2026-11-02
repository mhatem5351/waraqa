#include <algorithm>
#include <cmath>

#include "imaging.h"
#include "parallel.h"
#include "quad_fit.h"

namespace wq {
namespace {

constexpr int kAnalysisLongSide = 640;
constexpr int kMinEdgeStrength = 64;  // Sobel units, about a 16-level step in blurred pixels
constexpr int kThetaBins = 180;       // 2 degrees each over the full circle, so polarity is kept
constexpr float kRhoStep = 2.f;
constexpr int kMaxLines = 28;
constexpr int kMaxCandidates = 200;
constexpr float kMinAreaFraction = 0.12f;
constexpr float kMaxAreaFraction = 0.985f;
constexpr float kMinSideSupport = 0.55f;
constexpr float kMinMeanSupport = 0.72f;
constexpr float kMinPaperShare = 0.35f;
constexpr float kPi = 3.14159265358979f;

struct EdgePixel {
    float x, y;
    int16_t gx, gy;
    int theta;
};

struct HoughLine {
    float nx, ny, c;  // signed unit normal along the gradient
    int votes;
};

struct Candidate {
    int line[4];  // top, right, bottom, left in clockwise cycle
    Pt corners[4];
    float fastScore;
};

bool cornerOf(const HoughLine& a, const HoughLine& b, Pt* out) {
    const float det = a.nx * b.ny - a.ny * b.nx;
    if (std::fabs(det) < 0.2f) return false;
    out->x = (a.c * b.ny - a.ny * b.c) / det;
    out->y = (a.nx * b.c - a.c * b.nx) / det;
    return true;
}

}  // namespace

Status detectQuadClassic(const Rgba& src, float quadOut[8]) {
    const int longSide = std::max(src.w, src.h);
    const int step = std::max(1, (longSide + kAnalysisLongSide - 1) / kAnalysisLongSide);
    const int w = src.w / step;
    const int h = src.h / step;
    if (w < 32 || h < 32) return kNotFound;
    const size_t n = static_cast<size_t>(w) * h;

    // Box reduce, keeping three channels: a white page on a beige desk can differ in chroma more than in luma.
    Buf<uint8_t> rgb(n * 3);
    Buf<uint8_t> blurred(n * 3);
    Buf<int16_t> gxPlane(n);
    Buf<int16_t> gyPlane(n);
    Buf<uint16_t> magnitude(n);
    if (!rgb.ok() || !blurred.ok() || !gxPlane.ok() || !gyPlane.ok() || !magnitude.ok()) return kOutOfMemory;

    parallelFor(h, 16, [&](int begin, int end) {
        const int area = step * step;
        for (int y = begin; y < end; y++) {
            uint8_t* out = rgb.get() + static_cast<size_t>(y) * w * 3;
            for (int x = 0; x < w; x++) {
                int sum[3] = {0, 0, 0};
                for (int yy = 0; yy < step; yy++) {
                    const uint8_t* p = src.row(y * step + yy) + x * step * 4;
                    for (int xx = 0; xx < step; xx++, p += 4) {
                        sum[0] += p[0];
                        sum[1] += p[1];
                        sum[2] += p[2];
                    }
                }
                for (int c = 0; c < 3; c++) out[x * 3 + c] = static_cast<uint8_t>(sum[c] / area);
            }
        }
    });

    // Two [1 2 1] passes soften paper texture and text before taking gradients.
    for (int y = 0; y < h; y++) {
        const uint8_t* a = rgb.get() + static_cast<size_t>(std::max(y - 1, 0)) * w * 3;
        const uint8_t* b = rgb.get() + static_cast<size_t>(y) * w * 3;
        const uint8_t* c = rgb.get() + static_cast<size_t>(std::min(y + 1, h - 1)) * w * 3;
        uint8_t* d = blurred.get() + static_cast<size_t>(y) * w * 3;
        for (int x = 0; x < w; x++) {
            const int xl = std::max(x - 1, 0) * 3;
            const int xm = x * 3;
            const int xr = std::min(x + 1, w - 1) * 3;
            for (int k = 0; k < 3; k++) {
                const int top = a[xl + k] + 2 * a[xm + k] + a[xr + k];
                const int mid = b[xl + k] + 2 * b[xm + k] + b[xr + k];
                const int bot = c[xl + k] + 2 * c[xm + k] + c[xr + k];
                d[xm + k] = static_cast<uint8_t>((top + 2 * mid + bot + 8) >> 4);
            }
        }
    }

    std::memset(magnitude.get(), 0, n * sizeof(uint16_t));
    std::memset(gxPlane.get(), 0, n * sizeof(int16_t));
    std::memset(gyPlane.get(), 0, n * sizeof(int16_t));
    for (int y = 1; y < h - 1; y++) {
        const uint8_t* a = blurred.get() + static_cast<size_t>(y - 1) * w * 3;
        const uint8_t* b = blurred.get() + static_cast<size_t>(y) * w * 3;
        const uint8_t* c = blurred.get() + static_cast<size_t>(y + 1) * w * 3;
        for (int x = 1; x < w - 1; x++) {
            int bestMag = 0, bestGx = 0, bestGy = 0;
            const int l = (x - 1) * 3, m = x * 3, r = (x + 1) * 3;
            // Each channel on its own, summed with its sign so that polarity is comparable along an edge.
            for (int k = 0; k < 3; k++) {
                const int gx = (a[r + k] + 2 * b[r + k] + c[r + k]) - (a[l + k] + 2 * b[l + k] + c[l + k]);
                const int gy = (c[l + k] + 2 * c[m + k] + c[r + k]) - (a[l + k] + 2 * a[m + k] + a[r + k]);
                const int mag = std::abs(gx) + std::abs(gy);
                if (mag > bestMag) {
                    bestMag = mag;
                    bestGx = gx;
                    bestGy = gy;
                }
            }
            const size_t i = static_cast<size_t>(y) * w + x;
            gxPlane[i] = static_cast<int16_t>(bestGx);
            gyPlane[i] = static_cast<int16_t>(bestGy);
            magnitude[i] = static_cast<uint16_t>(bestMag);
        }
    }

    // Non-maximum suppression along the gradient keeps edges one pixel thick.
    size_t edgeCount = 0;
    Buf<uint8_t> isEdge(n);
    if (!isEdge.ok()) return kOutOfMemory;
    std::memset(isEdge.get(), 0, n);
    for (int y = 1; y < h - 1; y++) {
        for (int x = 1; x < w - 1; x++) {
            const size_t i = static_cast<size_t>(y) * w + x;
            const int mag = magnitude[i];
            if (mag < kMinEdgeStrength) continue;
            const int gx = gxPlane[i];
            const int gy = gyPlane[i];
            const int ax = std::abs(gx);
            const int ay = std::abs(gy);
            int dx = 0, dy = 0;
            if (ax > 2 * ay) dx = 1;
            else if (ay > 2 * ax) dy = 1;
            else {
                dx = 1;
                dy = (gx > 0) == (gy > 0) ? 1 : -1;
            }
            if (mag < magnitude[i + static_cast<ptrdiff_t>(dy) * w + dx] ||
                mag < magnitude[i - static_cast<ptrdiff_t>(dy) * w - dx]) continue;
            isEdge[i] = 1;
            edgeCount++;
        }
    }
    if (edgeCount < 32) return kNotFound;

    Buf<EdgePixel> edges(edgeCount);
    if (!edges.ok()) return kOutOfMemory;
    int edgeTotal = 0;
    for (int y = 1; y < h - 1; y++) {
        for (int x = 1; x < w - 1; x++) {
            const size_t i = static_cast<size_t>(y) * w + x;
            if (!isEdge[i]) continue;
            float angle = std::atan2(static_cast<float>(gyPlane[i]), static_cast<float>(gxPlane[i]));
            if (angle < 0) angle += 2 * kPi;
            int theta = static_cast<int>(angle / (2 * kPi) * kThetaBins + 0.5f) % kThetaBins;
            edges[edgeTotal++] = EdgePixel{x + 0.5f, y + 0.5f, gxPlane[i], gyPlane[i], theta};
        }
    }

    // Signed Hough transform. Each pixel votes only near its own gradient direction, so text, whose strokes run
    // every way, spreads its votes thinly while a long straight edge piles them into one peak.
    float cosTable[kThetaBins];
    float sinTable[kThetaBins];
    for (int t = 0; t < kThetaBins; t++) {
        cosTable[t] = std::cos(2 * kPi * t / kThetaBins);
        sinTable[t] = std::sin(2 * kPi * t / kThetaBins);
    }
    const float diagonal = std::hypot(static_cast<float>(w), static_cast<float>(h));
    const int rhoBins = static_cast<int>(2 * diagonal / kRhoStep) + 2;
    Buf<int> accumulator(static_cast<size_t>(kThetaBins) * rhoBins);
    if (!accumulator.ok()) return kOutOfMemory;
    std::memset(accumulator.get(), 0, sizeof(int) * accumulator.size());
    for (int i = 0; i < edgeTotal; i++) {
        const EdgePixel& e = edges[i];
        for (int dt = -2; dt <= 2; dt++) {
            const int t = (e.theta + dt + kThetaBins) % kThetaBins;
            const float rho = e.x * cosTable[t] + e.y * sinTable[t];
            const int bin = static_cast<int>((rho + diagonal) / kRhoStep);
            if (bin >= 0 && bin < rhoBins) accumulator[static_cast<size_t>(t) * rhoBins + bin]++;
        }
    }

    const int minVotes = std::max(16, static_cast<int>(0.18f * std::min(w, h)));
    struct Peak {
        int votes, theta, rho;
    };
    Peak peaks[kMaxLines];
    int peakCount = 0;
    for (int t = 0; t < kThetaBins; t++) {
        for (int rb = 0; rb < rhoBins; rb++) {
            const int votes = accumulator[static_cast<size_t>(t) * rhoBins + rb];
            if (votes < minVotes) continue;
            bool isPeak = true;
            for (int dt = -3; dt <= 3 && isPeak; dt++) {
                const int tt = (t + dt + kThetaBins) % kThetaBins;
                for (int dr = -4; dr <= 4 && isPeak; dr++) {
                    const int rr = rb + dr;
                    if (rr < 0 || rr >= rhoBins || (dt == 0 && dr == 0)) continue;
                    const int other = accumulator[static_cast<size_t>(tt) * rhoBins + rr];
                    if (other > votes || (other == votes && (dt < 0 || (dt == 0 && dr < 0)))) isPeak = false;
                }
            }
            if (!isPeak) continue;
            if (peakCount < kMaxLines) {
                peaks[peakCount++] = Peak{votes, t, rb};
            } else {
                int weakest = 0;
                for (int k = 1; k < kMaxLines; k++) {
                    if (peaks[k].votes < peaks[weakest].votes) weakest = k;
                }
                if (peaks[weakest].votes < votes) peaks[weakest] = Peak{votes, t, rb};
            }
        }
    }
    if (peakCount < 4) return kNotFound;

    // Refit each peak to its supporting pixels for a sub-bin line.
    HoughLine lines[kMaxLines];
    for (int p = 0; p < peakCount; p++) {
        const float nx0 = cosTable[peaks[p].theta];
        const float ny0 = sinTable[peaks[p].theta];
        const float rho0 = (peaks[p].rho + 0.5f) * kRhoStep - diagonal;
        float nx = nx0, ny = ny0, c = rho0;
        for (int iteration = 0; iteration < 3; iteration++) {
            double sw = 0, sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
            for (int i = 0; i < edgeTotal; i++) {
                const EdgePixel& e = edges[i];
                const int dt = std::abs(e.theta - peaks[p].theta);
                if (std::min(dt, kThetaBins - dt) > 6) continue;
                const float d = nx * e.x + ny * e.y - c;
                if (std::fabs(d) > 3.f) continue;
                sw += 1;
                sx += e.x;
                sy += e.y;
                sxx += e.x * e.x;
                sxy += e.x * e.y;
                syy += e.y * e.y;
            }
            if (sw < 4) break;
            const double mx = sx / sw, my = sy / sw;
            const double cxx = sxx / sw - mx * mx, cxy = sxy / sw - mx * my, cyy = syy / sw - my * my;
            const double angle = 0.5 * std::atan2(2 * cxy, cxx - cyy);
            float fx = static_cast<float>(-std::sin(angle));
            float fy = static_cast<float>(std::cos(angle));
            if (fx * nx0 + fy * ny0 < 0) {
                fx = -fx;
                fy = -fy;
            }
            nx = fx;
            ny = fy;
            c = static_cast<float>(fx * mx + fy * my);
        }
        lines[p] = HoughLine{nx, ny, c, peaks[p].votes};
    }

    // Candidate quads. Opposite sides have roughly opposite signed normals, and the two pairs roughly cross.
    struct Pair {
        int a, b;
    };
    Pair pairs[kMaxLines * kMaxLines];
    int pairCount = 0;
    constexpr float kOppositeCos = -0.82f;  // 35 degrees of perspective convergence
    const float minSeparation = 0.15f * std::min(w, h);
    for (int a = 0; a < peakCount; a++) {
        for (int b = a + 1; b < peakCount; b++) {
            const float dotN = lines[a].nx * lines[b].nx + lines[a].ny * lines[b].ny;
            if (dotN > kOppositeCos) continue;
            // Distance along the first normal between the two lines at the frame's centre.
            const float cx = w * 0.5f, cy = h * 0.5f;
            const float da = lines[a].nx * cx + lines[a].ny * cy - lines[a].c;
            const float db = lines[b].nx * cx + lines[b].ny * cy - lines[b].c;
            if (std::fabs(da) + std::fabs(db) < minSeparation) continue;
            pairs[pairCount++] = Pair{a, b};
        }
    }

    Buf<Candidate> candidates(static_cast<size_t>(kMaxCandidates));
    if (!candidates.ok()) return kOutOfMemory;
    int candidateCount = 0;
    const float frame = static_cast<float>(w) * static_cast<float>(h);
    for (int i = 0; i < pairCount; i++) {
        for (int j = i + 1; j < pairCount; j++) {
            const Pair& pa = pairs[i];
            const Pair& pb = pairs[j];
            if (pa.a == pb.a || pa.a == pb.b || pa.b == pb.a || pa.b == pb.b) continue;
            const float cross = std::fabs(lines[pa.a].nx * lines[pb.a].nx + lines[pa.a].ny * lines[pb.a].ny);
            if (cross > 0.72f) continue;  // the pairs must be within 45 degrees of perpendicular

            // Walk around: pa.a, pb.a, pa.b, pb.b are the four sides in cycle order.
            const int order[4] = {pa.a, pb.a, pa.b, pb.b};
            Pt corners[4];
            bool valid = true;
            for (int k = 0; k < 4 && valid; k++) {
                valid = cornerOf(lines[order[k]], lines[order[(k + 1) % 4]], &corners[k]);
                if (valid) {
                    const float margin = 0.02f * diagonal;
                    valid = corners[k].x >= -margin && corners[k].x <= w + margin && corners[k].y >= -margin &&
                            corners[k].y <= h + margin;
                }
            }
            if (!valid) continue;
            float area = polygonArea(corners, 4);
            if (area < 0) {
                std::reverse(corners, corners + 4);
                area = -area;
            }
            if (area < kMinAreaFraction * frame || area > kMaxAreaFraction * frame) continue;
            if (!quadLooksLikePage(corners, diagonal)) continue;

            Candidate cand;
            cand.corners[0] = corners[0];
            cand.corners[1] = corners[1];
            cand.corners[2] = corners[2];
            cand.corners[3] = corners[3];
            for (int k = 0; k < 4; k++) cand.line[k] = order[k];
            cand.fastScore = area * static_cast<float>(lines[pa.a].votes + lines[pa.b].votes + lines[pb.a].votes +
                                                        lines[pb.b].votes);
            if (candidateCount < kMaxCandidates) {
                candidates[candidateCount++] = cand;
            } else {
                int weakest = 0;
                for (int k = 1; k < kMaxCandidates; k++) {
                    if (candidates[k].fastScore < candidates[weakest].fastScore) weakest = k;
                }
                if (candidates[weakest].fastScore < cand.fastScore) candidates[weakest] = cand;
            }
        }
    }
    if (candidateCount == 0) return kNotFound;

    // Full check: the outline must really be there. Every side needs edge pixels with one consistent polarity
    // relative to the quad's inside, all around, which printed rules and text blocks rarely give.
    float bestScore = 0;
    Pt best[4];
    bool found = false;
    for (int c = 0; c < candidateCount; c++) {
        const Candidate& cand = candidates[c];
        Pt centre{0, 0};
        for (int k = 0; k < 4; k++) {
            centre.x += cand.corners[k].x * 0.25f;
            centre.y += cand.corners[k].y * 0.25f;
        }
        float minSupport = 1;
        float sumSupport = 0;
        int polarity = 0;
        bool consistent = true;
        for (int k = 0; k < 4 && consistent; k++) {
            const Pt a = cand.corners[k];
            const Pt b = cand.corners[(k + 1) % 4];
            const float len = std::hypot(b.x - a.x, b.y - a.y);
            const int samples = std::max(8, static_cast<int>(len / 2.f));
            const float ex = b.x - a.x;
            const float ey = b.y - a.y;
            float nx = ey / len;
            float ny = -ex / len;
            // Inward normal.
            if (nx * (centre.x - a.x) + ny * (centre.y - a.y) < 0) {
                nx = -nx;
                ny = -ny;
            }
            int inward = 0;
            int outward = 0;
            for (int s = 0; s < samples; s++) {
                const float t = (s + 0.5f) / samples;
                const float px = a.x + ex * t;
                const float py = a.y + ey * t;
                bool foundIn = false;
                bool foundOut = false;
                for (int d = -3; d <= 3; d++) {
                    const int ix = static_cast<int>(px + nx * d);
                    const int iy = static_cast<int>(py + ny * d);
                    if (ix < 1 || iy < 1 || ix >= w - 1 || iy >= h - 1) continue;
                    const size_t i = static_cast<size_t>(iy) * w + ix;
                    if (!isEdge[i]) continue;
                    const float gx = gxPlane[i];
                    const float gy = gyPlane[i];
                    const float g = std::hypot(gx, gy);
                    const float along = (gx * nx + gy * ny) / std::max(1.f, g);
                    if (along > 0.8f) foundIn = true;
                    if (along < -0.8f) foundOut = true;
                }
                inward += foundIn;
                outward += foundOut;
            }
            const int sidePolarity = inward >= outward ? 1 : -1;
            if (polarity == 0) polarity = sidePolarity;
            else if (polarity != sidePolarity) consistent = false;
            const float support = static_cast<float>(std::max(inward, outward)) / samples;
            minSupport = std::min(minSupport, support);
            sumSupport += support;
        }
        if (!consistent || minSupport < kMinSideSupport || sumSupport * 0.25f < kMinMeanSupport) continue;
        const float area = std::fabs(polygonArea(cand.corners, 4));
        const float score = area * sumSupport * 0.25f;
        if (score > bestScore) {
            bestScore = score;
            std::copy(cand.corners, cand.corners + 4, best);
            found = true;
        }
    }
    if (!found) return kNotFound;

    // A page shows a dominant paper tone inside. A framed photo or a window usually doesn't, and returning
    // nothing is better than cropping the wrong thing.
    {
        int histogram[64] = {0};
        int total = 0;
        float minX = 1e9f, maxX = -1e9f, minY = 1e9f, maxY = -1e9f;
        for (int k = 0; k < 4; k++) {
            minX = std::min(minX, best[k].x);
            maxX = std::max(maxX, best[k].x);
            minY = std::min(minY, best[k].y);
            maxY = std::max(maxY, best[k].y);
        }
        for (int y = std::max(0, static_cast<int>(minY)); y < std::min(h, static_cast<int>(maxY)); y += 2) {
            const uint8_t* row = blurred.get() + static_cast<size_t>(y) * w * 3;
            for (int x = std::max(0, static_cast<int>(minX)); x < std::min(w, static_cast<int>(maxX)); x += 2) {
                bool inside = true;
                for (int k = 0; k < 4 && inside; k++) {
                    const Pt a = best[k];
                    const Pt b = best[(k + 1) % 4];
                    inside = (b.x - a.x) * (y + 0.5f - a.y) - (b.y - a.y) * (x + 0.5f - a.x) >= 0;
                }
                if (!inside) continue;
                const int l = luma8(row[x * 3], row[x * 3 + 1], row[x * 3 + 2]);
                histogram[l >> 2]++;
                total++;
            }
        }
        if (total == 0) return kNotFound;
        int bestBin = 0;
        for (int i = 0; i < 64; i++) {
            if (histogram[i] > histogram[bestBin]) bestBin = i;
        }
        int share = 0;
        for (int i = std::max(0, bestBin - 5); i <= std::min(63, bestBin + 5); i++) share += histogram[i];
        if (static_cast<float>(share) < kMinPaperShare * static_cast<float>(total)) return kNotFound;
    }

    orderFromTopLeft(best);
    const float scaleX = static_cast<float>(w * step) / static_cast<float>(src.w) / static_cast<float>(w);
    const float scaleY = static_cast<float>(h * step) / static_cast<float>(src.h) / static_cast<float>(h);
    for (int k = 0; k < 4; k++) {
        quadOut[2 * k] = clampTo(best[k].x * scaleX, 0.f, 1.f);
        quadOut[2 * k + 1] = clampTo(best[k].y * scaleY, 0.f, 1.f);
    }
    return kOk;
}

}  // namespace wq
