#include <arm_neon.h>

#include <algorithm>
#include <atomic>
#include <cmath>

#include "imaging.h"
#include "parallel.h"

namespace wq {
namespace {

constexpr int kTileW = 64;
constexpr int kTileH = 32;
constexpr int kMaxLevels = 5;
// Below this minification a single bilinear tap is sharp and alias-free enough.
constexpr float kMinifyStart = 1.1f;
constexpr float kMinifyFull = 1.5f;

struct Vec3 {
    double x, y, z;
};

double dot3(const Vec3& a, const Vec3& b) { return a.x * b.x + a.y * b.y + a.z * b.z; }
Vec3 cross3(const Vec3& a, const Vec3& b) {
    return {a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x};
}

bool quadCoordsValid(const float q[8]) {
    for (int i = 0; i < 8; i++) {
        if (!std::isfinite(q[i]) || q[i] < -1.f || q[i] > 2.f) return false;
    }
    return true;
}

// Strictly convex and clockwise on screen. Any other outline has no one-to-one mapping to a rectangle.
bool quadIsConvex(const double px[8]) {
    double minArea = 1e300;
    int positive = 0;
    for (int i = 0; i < 4; i++) {
        const int j = (i + 1) % 4;
        const int k = (i + 2) % 4;
        const double cross = (px[2 * j] - px[2 * i]) * (px[2 * k + 1] - px[2 * j + 1]) -
                             (px[2 * j + 1] - px[2 * i + 1]) * (px[2 * k] - px[2 * j]);
        if (cross > 0) positive++;
        minArea = std::min(minArea, std::fabs(cross));
    }
    return minArea > 1.0 && positive == 4;
}

// Width over height from the whiteboard-scanning derivation of Zhang and He (2004). The focal length comes
// from the page's two vanishing points when they determine it. With a parallel edge pair it doesn't, but
// the aspect is then insensitive to it, so a typical phone lens stands in.
double aspectFromPixels(const double p[8], int srcW, int srcH) {
    const double cx = srcW * 0.5;
    const double cy = srcH * 0.5;
    const double scale = std::max(srcW, srcH);
    const Vec3 m1{(p[0] - cx) / scale, (p[1] - cy) / scale, 1};  // top-left
    const Vec3 m2{(p[2] - cx) / scale, (p[3] - cy) / scale, 1};  // top-right
    const Vec3 m4{(p[4] - cx) / scale, (p[5] - cy) / scale, 1};  // bottom-right
    const Vec3 m3{(p[6] - cx) / scale, (p[7] - cy) / scale, 1};  // bottom-left

    const double top = std::hypot(p[2] - p[0], p[3] - p[1]);
    const double bottom = std::hypot(p[4] - p[6], p[5] - p[7]);
    const double left = std::hypot(p[6] - p[0], p[7] - p[1]);
    const double right = std::hypot(p[4] - p[2], p[5] - p[3]);
    const double naive = (top + bottom) / std::max(1e-9, left + right);

    const Vec3 m14 = cross3(m1, m4);
    const double k2den = dot3(cross3(m2, m4), m3);
    const double k3den = dot3(cross3(m3, m4), m2);
    if (std::fabs(k2den) < 1e-12 || std::fabs(k3den) < 1e-12) return naive;
    const double k2 = dot3(m14, m3) / k2den;
    const double k3 = dot3(m14, m2) / k3den;
    const Vec3 n2{k2 * m2.x - m1.x, k2 * m2.y - m1.y, k2 - 1};
    const Vec3 n3{k3 * m3.x - m1.x, k3 * m3.y - m1.y, k3 - 1};

    constexpr double kDefaultFocal = 0.75;  // in units of the long image side
    double f2 = kDefaultFocal * kDefaultFocal;
    const double zz = n2.z * n3.z;
    if (std::fabs(zz) > 1e-6) {
        const double estimate = -(n2.x * n3.x + n2.y * n3.y) / zz;
        if (estimate > 0.35 * 0.35 && estimate < 3.0 * 3.0) f2 = estimate;
    }
    const double num = (n2.x * n2.x + n2.y * n2.y) / f2 + n2.z * n2.z;
    const double den = (n3.x * n3.x + n3.y * n3.y) / f2 + n3.z * n3.z;
    if (!(den > 0) || !(num > 0)) return naive;
    const double ratio = std::sqrt(num / den);
    // A wild answer means the outline isn't really a perspective rectangle. Stay close to what was drawn.
    return clampTo(ratio, naive / 2.0, naive * 2.0);
}

void toPixels(const float q[8], int w, int h, double p[8]) {
    for (int i = 0; i < 4; i++) {
        p[2 * i] = static_cast<double>(q[2 * i]) * w;
        p[2 * i + 1] = static_cast<double>(q[2 * i + 1]) * h;
    }
}

// Unit square to quad, after Heckbert. Returns false for a degenerate quad.
bool unitSquareToQuad(const double p[8], double m[9]) {
    const double x0 = p[0], y0 = p[1], x1 = p[2], y1 = p[3], x2 = p[4], y2 = p[5], x3 = p[6], y3 = p[7];
    const double sx = x0 - x1 + x2 - x3;
    const double sy = y0 - y1 + y2 - y3;
    const double dx1 = x1 - x2, dx2 = x3 - x2, dy1 = y1 - y2, dy2 = y3 - y2;
    const double den = dx1 * dy2 - dx2 * dy1;
    if (std::fabs(den) < 1e-9) return false;
    const double g = (sx * dy2 - dx2 * sy) / den;
    const double h = (dx1 * sy - sx * dy1) / den;
    m[0] = x1 - x0 + g * x1;
    m[1] = x3 - x0 + h * x3;
    m[2] = x0;
    m[3] = y1 - y0 + g * y1;
    m[4] = y3 - y0 + h * y3;
    m[5] = y0;
    m[6] = g;
    m[7] = h;
    m[8] = 1;
    return true;
}

void multiply3(const double a[9], const double b[9], double out[9]) {
    for (int r = 0; r < 3; r++) {
        for (int c = 0; c < 3; c++) {
            out[r * 3 + c] = a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c];
        }
    }
}

// Output pixel coordinates to the unrotated unit square.
void rotationToUnit(int rotationDeg, int outW, int outH, double r[9]) {
    const double sx = 1.0 / outW;
    const double sy = 1.0 / outH;
    double values[9] = {sx, 0, 0, 0, sy, 0, 0, 0, 1};
    if (rotationDeg == 90) {
        const double v[9] = {0, sy, 0, -sx, 0, 1, 0, 0, 1};
        std::copy(v, v + 9, values);
    } else if (rotationDeg == 180) {
        const double v[9] = {-sx, 0, 1, 0, -sy, 1, 0, 0, 1};
        std::copy(v, v + 9, values);
    } else if (rotationDeg == 270) {
        const double v[9] = {0, -sy, 1, sx, 0, 0, 0, 0, 1};
        std::copy(v, v + 9, values);
    }
    std::copy(values, values + 9, r);
}

// Source pixels per output pixel along each output axis.
void footprint(const double m[9], double x, double y, double* jx, double* jy) {
    const double w = m[6] * x + m[7] * y + m[8];
    const double u = (m[0] * x + m[1] * y + m[2]) / w;
    const double v = (m[3] * x + m[4] * y + m[5]) / w;
    jx[0] = (m[0] - m[6] * u) / w;
    jx[1] = (m[3] - m[6] * v) / w;
    jy[0] = (m[1] - m[7] * u) / w;
    jy[1] = (m[4] - m[7] * v) / w;
}

struct Level {
    const uint8_t* px;
    int w;
    int h;
    int stride;
    float scaleX;  // level pixels per source pixel
    float scaleY;
};

// One output pixel per loop with both source rows loaded as vectors. Weights use 8 bits, so a coordinate
// that lands exactly on a pixel reproduces it exactly.
inline uint32x4_t bilinear(const Level& lv, float u, float v) {
    int iu = static_cast<int>(u);
    int iv = static_cast<int>(v);
    if (iu > lv.w - 2) iu = lv.w - 2;
    if (iv > lv.h - 2) iv = lv.h - 2;
    const uint16_t fx = static_cast<uint16_t>((u - iu) * 256.f + 0.5f);
    const uint16_t fy = static_cast<uint16_t>((v - iv) * 256.f + 0.5f);
    const uint8_t* p = lv.px + static_cast<ptrdiff_t>(iv) * lv.stride + iu * 4;
    const uint16x8_t r0 = vmovl_u8(vld1_u8(p));
    const uint16x8_t r1 = vmovl_u8(vld1_u8(p + lv.stride));
    const uint16_t gx = static_cast<uint16_t>(256 - fx);
    const uint16x4_t top = vmla_n_u16(vmul_n_u16(vget_low_u16(r0), gx), vget_high_u16(r0), fx);
    const uint16x4_t bot = vmla_n_u16(vmul_n_u16(vget_low_u16(r1), gx), vget_high_u16(r1), fx);
    return vmlal_n_u16(vmull_n_u16(top, static_cast<uint16_t>(256 - fy)), bot, fy);
}

inline void storePixel(uint32x4_t sum, int shift, uint8_t* out) {
    const uint32x4_t rounded = vshlq_u32(vaddq_u32(sum, vdupq_n_u32(1u << (shift - 1))), vdupq_n_s32(-shift));
    const uint8x8_t narrow = vmovn_u16(vcombine_u16(vmovn_u32(rounded), vmovn_u32(rounded)));
    vst1_lane_u32(reinterpret_cast<uint32_t*>(out), vreinterpret_u32_u8(narrow), 0);
}

struct WarpJob {
    double m[9];
    int outW;
    int outH;
    const Level* levels;
    int levelCount;
    Rgba* dst;
};

void renderTile(const WarpJob& job, int x0, int y0, int x1, int y1) {
    const double* m = job.m;
    double jx[2];
    double jy[2];
    footprint(m, 0.5 * (x0 + x1), 0.5 * (y0 + y1), jx, jy);
    const double lenX = std::hypot(jx[0], jx[1]);
    const double lenY = std::hypot(jy[0], jy[1]);

    int level = 0;
    double longest = std::max(lenX, lenY);
    while (longest > 2.0 && level + 1 < job.levelCount) {
        longest *= 0.5;
        level++;
    }
    const Level& lv = job.levels[level];
    const float maxU = static_cast<float>(lv.w - 1);
    const float maxV = static_cast<float>(lv.h - 1);

    // Tap offsets span the output pixel's footprint along each output axis, in level pixels. The ramp hides
    // the switch from one tap to two where neighbouring tiles disagree.
    const float levelLenX = static_cast<float>(lenX) * lv.scaleX;
    const float levelLenY = static_cast<float>(lenY) * lv.scaleY;
    const float rampX = clampTo((levelLenX - kMinifyStart) / (kMinifyFull - kMinifyStart), 0.f, 1.f);
    const float rampY = clampTo((levelLenY - kMinifyStart) / (kMinifyFull - kMinifyStart), 0.f, 1.f);
    const float ax = 0.25f * rampX;
    const float ay = 0.25f * rampY;
    float tapU[4];
    float tapV[4];
    int taps = 0;
    const int nx = rampX > 0 ? 2 : 1;
    const int ny = rampY > 0 ? 2 : 1;
    for (int b = 0; b < ny; b++) {
        for (int a = 0; a < nx; a++) {
            const float sa = nx == 2 ? (a ? ax : -ax) : 0.f;
            const float sb = ny == 2 ? (b ? ay : -ay) : 0.f;
            tapU[taps] = (sa * static_cast<float>(jx[0]) + sb * static_cast<float>(jy[0])) * lv.scaleX;
            tapV[taps] = (sa * static_cast<float>(jx[1]) + sb * static_cast<float>(jy[1])) * lv.scaleY;
            taps++;
        }
    }
    const int shift = 16 + (taps == 4 ? 2 : (taps == 2 ? 1 : 0));

    const int count = x1 - x0;
    float us[kTileW];
    float vs[kTileW];
    const float a0 = static_cast<float>(m[0]);
    const float a3 = static_cast<float>(m[3]);
    const float a6 = static_cast<float>(m[6]);
    const float sx = lv.scaleX;
    const float sy = lv.scaleY;
    for (int y = y0; y < y1; y++) {
        const double yc = y + 0.5;
        const double xc = x0 + 0.5;
        const float nu0 = static_cast<float>(m[0] * xc + m[1] * yc + m[2]);
        const float nv0 = static_cast<float>(m[3] * xc + m[4] * yc + m[5]);
        const float nw0 = static_cast<float>(m[6] * xc + m[7] * yc + m[8]);
        for (int i = 0; i < count; i++) {
            const float t = static_cast<float>(i);
            const float w = 1.f / (nw0 + a6 * t);
            us[i] = (nu0 + a0 * t) * w * sx - 0.5f;
            vs[i] = (nv0 + a3 * t) * w * sy - 0.5f;
        }
        uint8_t* out = job.dst->row(y) + x0 * 4;
        if (taps == 1) {
            for (int i = 0; i < count; i++) {
                const float u = clampTo(us[i], 0.f, maxU);
                const float v = clampTo(vs[i], 0.f, maxV);
                storePixel(bilinear(lv, u, v), 16, out + i * 4);
            }
        } else {
            for (int i = 0; i < count; i++) {
                uint32x4_t sum = vdupq_n_u32(0);
                for (int t = 0; t < taps; t++) {
                    const float u = clampTo(us[i] + tapU[t], 0.f, maxU);
                    const float v = clampTo(vs[i] + tapV[t], 0.f, maxV);
                    sum = vaddq_u32(sum, bilinear(lv, u, v));
                }
                storePixel(sum, shift, out + i * 4);
            }
        }
    }
}

// 2x2 box reduction. Used only when some part of the page is minified by more than 2.
void halve(const Level& from, uint8_t* to, int toW, int toH) {
    parallelFor(toH, 32, [&](int begin, int end) {
        for (int y = begin; y < end; y++) {
            const uint8_t* r0 = from.px + static_cast<ptrdiff_t>(2 * y) * from.stride;
            const uint8_t* r1 = r0 + from.stride;
            uint8_t* out = to + static_cast<ptrdiff_t>(y) * toW * 4;
            for (int x = 0; x < toW * 4; x += 4) {
                for (int c = 0; c < 4; c++) {
                    const int i = 2 * x + c;
                    out[x + c] = static_cast<uint8_t>((r0[i] + r0[i + 4] + r1[i] + r1[i + 4] + 2) >> 2);
                }
            }
        }
    });
}

}  // namespace

double quadAspectRatio(int srcW, int srcH, const float quad[8]) {
    double p[8];
    toPixels(quad, srcW, srcH, p);
    return aspectFromPixels(p, srcW, srcH);
}

Status warpOutputSize(int srcW, int srcH, const float quad[8], int rotationDeg, int maxPixels, int* outW, int* outH) {
    if (srcW < 2 || srcH < 2 || maxPixels < 1 || !quadCoordsValid(quad)) return kBadArgument;
    if (rotationDeg != 0 && rotationDeg != 90 && rotationDeg != 180 && rotationDeg != 270) return kBadArgument;
    double p[8];
    toPixels(quad, srcW, srcH, p);
    if (!quadIsConvex(p)) return kBadArgument;

    const double aspect = aspectFromPixels(p, srcW, srcH);
    const double area =
        0.5 * std::fabs((p[0] * p[3] - p[2] * p[1]) + (p[2] * p[5] - p[4] * p[3]) + (p[4] * p[7] - p[6] * p[5]) +
                        (p[6] * p[1] - p[0] * p[7]));

    // Keeping the quad's pixel count keeps the source's detail overall: the near end of a tilted page loses
    // what the far end could never show, and no extra resolution gets invented.
    double w = std::sqrt(area * aspect);
    double h = std::sqrt(area / aspect);
    const double maxW = std::max(std::hypot(p[2] - p[0], p[3] - p[1]), std::hypot(p[4] - p[6], p[5] - p[7]));
    const double maxH = std::max(std::hypot(p[6] - p[0], p[7] - p[1]), std::hypot(p[4] - p[2], p[5] - p[3]));
    double shrink = std::min(1.0, std::min(maxW / w, maxH / h));
    shrink = std::min(shrink, std::sqrt(static_cast<double>(maxPixels) / std::max(1.0, w * h * shrink * shrink)) * shrink);
    w *= shrink;
    h *= shrink;

    int iw = std::max(1, static_cast<int>(std::lround(w)));
    int ih = std::max(1, static_cast<int>(std::lround(h)));
    if (rotationDeg == 90 || rotationDeg == 270) std::swap(iw, ih);
    *outW = iw;
    *outH = ih;
    return kOk;
}

Status warp(const Rgba& src, Rgba& dst, const float quad[8], int rotationDeg) {
    if (src.w < 2 || src.h < 2 || dst.w < 1 || dst.h < 1 || !quadCoordsValid(quad)) return kBadArgument;
    double p[8];
    toPixels(quad, src.w, src.h, p);
    if (!quadIsConvex(p)) return kBadArgument;
    double unit[9];
    if (!unitSquareToQuad(p, unit)) return kBadArgument;

    // Rotation goes straight into the mapping, which saves a 48 MB intermediate. Tiles keep the source
    // reads cache friendly whichever way the output runs.
    double rot[9];
    rotationToUnit(rotationDeg, dst.w, dst.h, rot);

    WarpJob job;
    multiply3(unit, rot, job.m);
    job.outW = dst.w;
    job.outH = dst.h;
    job.dst = &dst;

    double maxFootprint = 0;
    for (int gy = 0; gy <= 4; gy++) {
        for (int gx = 0; gx <= 4; gx++) {
            double jx[2];
            double jy[2];
            footprint(job.m, dst.w * gx / 4.0, dst.h * gy / 4.0, jx, jy);
            maxFootprint = std::max({maxFootprint, std::hypot(jx[0], jx[1]), std::hypot(jy[0], jy[1])});
        }
    }

    Level levels[kMaxLevels];
    Buf<uint8_t> storage[kMaxLevels];
    levels[0] = Level{src.px, src.w, src.h, src.stride, 1.f, 1.f};
    int levelCount = 1;
    while (maxFootprint > 2.0 && levelCount < kMaxLevels) {
        const Level& prev = levels[levelCount - 1];
        const int lw = prev.w / 2;
        const int lh = prev.h / 2;
        if (lw < 2 || lh < 2) break;
        if (!storage[levelCount].alloc(static_cast<size_t>(lw) * lh * 4)) return kOutOfMemory;
        halve(prev, storage[levelCount].get(), lw, lh);
        levels[levelCount] = Level{storage[levelCount].get(), lw, lh, lw * 4, static_cast<float>(lw) / src.w,
                                   static_cast<float>(lh) / src.h};
        levelCount++;
        maxFootprint *= 0.5;
    }
    job.levels = levels;
    job.levelCount = levelCount;

    const int tilesX = (dst.w + kTileW - 1) / kTileW;
    const int tilesY = (dst.h + kTileH - 1) / kTileH;
    parallelFor(tilesX * tilesY, std::max(1, tilesX / 4), [&](int begin, int end) {
        for (int t = begin; t < end; t++) {
            const int tx = t % tilesX;
            const int ty = t / tilesX;
            renderTile(job, tx * kTileW, ty * kTileH, std::min(dst.w, (tx + 1) * kTileW),
                       std::min(dst.h, (ty + 1) * kTileH));
        }
    });
    return kOk;
}

}  // namespace wq
