#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Detects curved document boundaries (4 clockwise Cubic Bezier edges sharing 4 corners)
 * using a fast, zero-dependency GrabCut (3D RGB GMM + Graph Cut) pipeline.
 *
 * @param rgb        Interleaved RGB image bytes (size: width * height * 3)
 * @param width      Source image width
 * @param height     Source image height
 * @param maxDim     Working longest dimension for GrabCut (recommended: 220..260)
 * @param iterations Number of GrabCut EM + min-cut iterations (recommended: 3..4)
 * @param outBounds  Output array of 24 floats:
 *                   [TL, TR, BR, BL, top.p1, top.p2, right.p1, right.p2,
 *                    bottom.p1, bottom.p2, left.p1, left.p2] in source pixel coordinates
 * @param outConf    Optional output confidence score in [0..1]
 * @param outMask    Optional output binary mask (0 or 255) at working resolution
 * @param outMaskW   Optional output working mask width
 * @param outMaskH   Optional output working mask height
 * @return 0 on success, non-zero on error
 */
int docscan_detect_curved_rgb(
    const uint8_t* rgb,
    int width,
    int height,
    int maxDim,
    int iterations,
    float outBounds[24],
    float* outConf,
    uint8_t* outMask,
    int* outMaskW,
    int* outMaskH
);

#ifdef __cplusplus
}
#endif
