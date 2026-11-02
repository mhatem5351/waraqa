#include "quad_fit.h"

#include <algorithm>
#include <cmath>

namespace wq {
namespace {

constexpr int kMinSidePoints = 6;
constexpr float kFinalTolerance = 1.0f;

inline float cross(Pt o, Pt a, Pt b) { return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x); }

struct Line {
    float nx, ny, c;  // nx*x + ny*y = c, with a unit normal
    float dist(Pt p) const { return nx * p.x + ny * p.y - c; }
};

bool intersect(const Line& a, const Line& b, Pt* out) {
    const float det = a.nx * b.ny - a.ny * b.nx;
    if (std::fabs(det) < 1e-4f) return false;
    out->x = (a.c * b.ny - a.ny * b.c) / det;
    out->y = (a.nx * b.c - a.c * b.nx) / det;
    return true;
}

}  // namespace

int convexHull(Pt* pts, int n, Pt* out) {
    std::sort(pts, pts + n, [](Pt a, Pt b) { return a.x < b.x || (a.x == b.x && a.y < b.y); });
    int k = 0;
    for (int i = 0; i < n; i++) {
        while (k >= 2 && cross(out[k - 2], out[k - 1], pts[i]) <= 0) k--;
        out[k++] = pts[i];
    }
    const int lower = k + 1;
    for (int i = n - 2; i >= 0; i--) {
        while (k >= lower && cross(out[k - 2], out[k - 1], pts[i]) <= 0) k--;
        out[k++] = pts[i];
    }
    return k > 1 ? k - 1 : k;
}

bool reduceHullToQuad(Pt* hull, int n, Pt quad[4]) {
    if (n < 4) return false;
    while (n > 4) {
        int best = -1;
        float bestArea = 1e30f;
        Pt bestPoint{0, 0};
        for (int i = 0; i < n; i++) {
            const Pt a = hull[(i + n - 1) % n];
            const Pt b = hull[i];
            const Pt c = hull[(i + 1) % n];
            const Pt d = hull[(i + 2) % n];
            // Edge b-c goes. Rays a->b and d->c must meet beyond it, on the outside.
            const float ux = b.x - a.x, uy = b.y - a.y;
            const float vx = c.x - d.x, vy = c.y - d.y;
            const float det = ux * vy - uy * vx;
            if (std::fabs(det) < 1e-5f) continue;
            const float t = ((c.x - b.x) * vy - (c.y - b.y) * vx) / det;
            const float s = ((c.x - b.x) * uy - (c.y - b.y) * ux) / det;
            if (t <= 0 || s <= 0) continue;
            const Pt x{b.x + t * ux, b.y + t * uy};
            const float area = 0.5f * std::fabs((c.x - b.x) * (x.y - b.y) - (c.y - b.y) * (x.x - b.x));
            if (area < bestArea) {
                bestArea = area;
                best = i;
                bestPoint = x;
            }
        }
        if (best < 0) return false;
        // Replace b and c with their meeting point.
        const int next = (best + 1) % n;
        hull[best] = bestPoint;
        for (int i = next; i < n - 1; i++) hull[i] = hull[i + 1];
        n--;
    }
    std::copy(hull, hull + 4, quad);
    return true;
}

void refineQuadSides(Pt quad[4], const Pt* boundary, int count, float inlierTolerance) {
    Pt centre{0, 0};
    for (int i = 0; i < 4; i++) {
        centre.x += quad[i].x * 0.25f;
        centre.y += quad[i].y * 0.25f;
    }

    // A hull corner can sit far out when something protrudes from the page, so the first-pass sides can't be
    // trusted as a starting line. Consensus over the points in each side's sector finds the edge most of the
    // outline agrees on, whatever the hull did.
    Line fitted[4];
    bool valid[4];
    Buf<Pt> sector(static_cast<size_t>(count));
    if (!sector.ok()) return;
    for (int side = 0; side < 4; side++) {
        valid[side] = false;
        const Pt a = quad[side];
        const Pt b = quad[(side + 1) % 4];
        const float dx = b.x - a.x;
        const float dy = b.y - a.y;
        const float len2 = dx * dx + dy * dy;
        if (len2 < 1e-3f) return;
        int inSector = 0;
        const float ax = a.x - centre.x, ay = a.y - centre.y;
        const float bx = b.x - centre.x, by = b.y - centre.y;
        for (int i = 0; i < count; i++) {
            const float px = boundary[i].x - centre.x;
            const float py = boundary[i].y - centre.y;
            if (ax * py - ay * px >= 0 && px * by - py * bx >= 0) sector[inSector++] = boundary[i];
        }
        if (inSector < kMinSidePoints) continue;

        constexpr int kPairs = 48;
        const int stride = std::max(1, inSector / (2 * kPairs));
        int bestInliers = 0;
        Line best{0, 0, 0};
        for (int k = 0; k < kPairs; k++) {
            // Deterministic pairs at a long baseline: a stable result matters for a live overlay.
            const int i = (k * stride) % inSector;
            const int j = (i + inSector / 2 + k * 3) % inSector;
            const Pt p = sector[i];
            const Pt q = sector[j];
            const float ex = q.x - p.x;
            const float ey = q.y - p.y;
            const float elen = std::hypot(ex, ey);
            if (elen < 1.f) continue;
            const Line line{ey / elen, -ex / elen, (ey * p.x - ex * p.y) / elen};
            int inliers = 0;
            for (int m = 0; m < inSector; m++) inliers += std::fabs(line.dist(sector[m])) < inlierTolerance;
            if (inliers > bestInliers) {
                bestInliers = inliers;
                best = line;
            }
        }
        if (bestInliers < kMinSidePoints) continue;

        // Total least squares on the inliers, away from corners where rounding bends the outline.
        Line line = best;
        for (int iteration = 0; iteration < 3; iteration++) {
            double sw = 0, sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
            const float tolerance = iteration == 0 ? inlierTolerance : std::max(kFinalTolerance, inlierTolerance * 0.6f);
            for (int m = 0; m < inSector; m++) {
                const Pt p = sector[m];
                const float d = std::fabs(line.dist(p));
                if (d >= tolerance) continue;
                const float u = d / tolerance;
                const float w = (1 - u * u) * (1 - u * u);
                sw += w;
                sx += w * p.x;
                sy += w * p.y;
                sxx += w * p.x * p.x;
                sxy += w * p.x * p.y;
                syy += w * p.y * p.y;
            }
            if (sw <= 0) break;
            const double mx = sx / sw;
            const double my = sy / sw;
            const double cxx = sxx / sw - mx * mx;
            const double cxy = sxy / sw - mx * my;
            const double cyy = syy / sw - my * my;
            // Normal is the eigenvector for the smaller eigenvalue of the scatter matrix.
            const double angle = 0.5 * std::atan2(2 * cxy, cxx - cyy);
            const float nx = static_cast<float>(-std::sin(angle));
            const float ny = static_cast<float>(std::cos(angle));
            line = Line{nx, ny, static_cast<float>(nx * mx + ny * my)};
        }
        fitted[side] = line;
        valid[side] = true;
    }

    Pt refined[4];
    for (int i = 0; i < 4; i++) {
        const int previous = (i + 3) % 4;
        if (!valid[previous] || !valid[i] || !intersect(fitted[previous], fitted[i], &refined[i])) {
            refined[i] = quad[i];
        }
    }
    std::copy(refined, refined + 4, quad);
}

void orderFromTopLeft(Pt quad[4]) {
    int best = 0;
    float bestScore = -2;
    for (int i = 0; i < 4; i++) {
        const Pt a = quad[i];
        const Pt b = quad[(i + 1) % 4];
        const float len = std::hypot(b.x - a.x, b.y - a.y);
        const float score = len > 0 ? (b.x - a.x) / len : -2;
        if (score > bestScore) {
            bestScore = score;
            best = i;
        }
    }
    Pt copy[4];
    std::copy(quad, quad + 4, copy);
    for (int i = 0; i < 4; i++) quad[i] = copy[(best + i) % 4];
}

float polygonArea(const Pt* poly, int n) {
    float sum = 0;
    for (int i = 0; i < n; i++) {
        const Pt a = poly[i];
        const Pt b = poly[(i + 1) % n];
        sum += a.x * b.y - b.x * a.y;
    }
    return 0.5f * sum;
}

bool quadLooksLikePage(const Pt quad[4], float diagonal) {
    constexpr float kMinCos = -0.8f;  // interior angles between about 37 and 143 degrees
    float minSide = 1e30f;
    float maxSide = 0;
    for (int i = 0; i < 4; i++) {
        const Pt a = quad[(i + 3) % 4];
        const Pt b = quad[i];
        const Pt c = quad[(i + 1) % 4];
        const float abx = a.x - b.x, aby = a.y - b.y;
        const float cbx = c.x - b.x, cby = c.y - b.y;
        const float la = std::hypot(abx, aby);
        const float lc = std::hypot(cbx, cby);
        if (la < 1e-3f || lc < 1e-3f) return false;
        minSide = std::min(minSide, lc);
        maxSide = std::max(maxSide, lc);
        const float cosine = (abx * cbx + aby * cby) / (la * lc);
        if (cosine < kMinCos || cosine > -kMinCos) return false;
        if (cross(a, b, c) <= 0) return false;
    }
    return minSide >= 0.05f * diagonal && maxSide <= 7.f * minSide;
}

}  // namespace wq
