#pragma once

#include "common.h"

namespace wq {

// Convex hull by monotone chain. Sorts pts in place. out holds n + 1 points. The result runs clockwise on
// screen (y pointing down). Returns the vertex count.
int convexHull(Pt* pts, int n, Pt* out);

// Reduces a clockwise convex polygon to four edges, each time dropping the edge whose removal adds the
// least area. The neighbouring edges extend to meet, so the result encloses the polygon.
bool reduceHullToQuad(Pt* hull, int n, Pt quad[4]);

// Refits each side to the boundary points around it, by consensus then total least squares, so a bump on the
// outline or a rounded corner doesn't bias the side. Corners become the lines' intersections.
void refineQuadSides(Pt quad[4], const Pt* boundary, int count, float inlierTolerance);

// Rotates the cycle so the first edge is the one closest to pointing right. Expects clockwise input.
void orderFromTopLeft(Pt quad[4]);

float polygonArea(const Pt* poly, int n);

// True for a strictly convex clockwise quad with sane angles and side lengths.
bool quadLooksLikePage(const Pt quad[4], float diagonal);

}  // namespace wq
