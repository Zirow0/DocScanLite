#!/usr/bin/env python3
"""
Synthetic Document Dataset Generator for DocScan Lite.

Generates realistic smartphone-scanned document datasets from PDF files (or page images)
with pixel-accurate ground truth for:
  - 4-corner & curved-boundary detection (4 Cubic Bezier edges + dense contour polygon)
  - Binary segmentation masks (IoU evaluation)
  - Clean reference pages (SSIM/PSNR after dewarping & filtering)
  - Ground-truth OCR text extracted from PDF text layers

Usage:
  python3 scripts/generate_dataset.py \
      --input ./pdfs \
      --output ./dataset \
      --variants 10 \
      --preset mixed \
      --seed 42
"""

from __future__ import annotations

import argparse
import json
import math
import random
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, List, Optional, Sequence, Tuple

import cv2
import pymupdf as fitz
import numpy as np


# ---------------------------------------------------------------------------
# Cubic Bezier & Coons Patch Geometry (Exact Forward + Newton-Raphson Inverse)
# ---------------------------------------------------------------------------

@dataclass
class CubicBezier:
    p0: np.ndarray  # shape (2,) float64
    p1: np.ndarray
    p2: np.ndarray
    p3: np.ndarray

    def eval(self, t: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
        u = 1.0 - t
        b0 = u * u * u
        b1 = 3.0 * u * u * t
        b2 = 3.0 * u * t * t
        b3 = t * t * t
        x = b0 * self.p0[0] + b1 * self.p1[0] + b2 * self.p2[0] + b3 * self.p3[0]
        y = b0 * self.p0[1] + b1 * self.p1[1] + b2 * self.p2[1] + b3 * self.p3[1]
        return x, y

    def deriv(self, t: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
        u = 1.0 - t
        d0 = 3.0 * u * u
        d1 = 6.0 * u * t
        d2 = 3.0 * t * t
        dx = d0 * (self.p1[0] - self.p0[0]) + d1 * (self.p2[0] - self.p1[0]) + d2 * (self.p3[0] - self.p2[0])
        dy = d0 * (self.p1[1] - self.p0[1]) + d1 * (self.p2[1] - self.p1[1]) + d2 * (self.p3[1] - self.p2[1])
        return dx, dy

    def reversed(self) -> "CubicBezier":
        return CubicBezier(self.p3.copy(), self.p2.copy(), self.p1.copy(), self.p0.copy())

    def to_list(self) -> List[List[float]]:
        return [
            [round(float(self.p0[0]), 2), round(float(self.p0[1]), 2)],
            [round(float(self.p1[0]), 2), round(float(self.p1[1]), 2)],
            [round(float(self.p2[0]), 2), round(float(self.p2[1]), 2)],
            [round(float(self.p3[0]), 2), round(float(self.p3[1]), 2)],
        ]


def make_curved_edge(
    a: np.ndarray,
    b: np.ndarray,
    sagitta1: float,
    sagitta2: float,
) -> CubicBezier:
    """Builds a Cubic Bezier from a to b with normal offsets sagitta1 (at 1/3) and sagitta2 (at 2/3)."""
    vec = b - a
    length = float(np.linalg.norm(vec))
    if length < 1e-6:
        return CubicBezier(a.copy(), a.copy(), b.copy(), b.copy())
    # Outward/perpendicular unit normal
    nx, ny = -vec[1] / length, vec[0] / length
    n = np.array([nx, ny], dtype=np.float64)
    p1 = a + vec * (1.0 / 3.0) + n * (sagitta1 * length)
    p2 = a + vec * (2.0 / 3.0) + n * (sagitta2 * length)
    return CubicBezier(a.copy(), p1, p2, b.copy())


def sample_coons_boundary(
    top: CubicBezier,
    right: CubicBezier,
    bottom_cw: CubicBezier,
    left_cw: CubicBezier,
    steps_per_side: int = 30,
) -> np.ndarray:
    """Returns dense clockwise boundary polygon (4 * steps_per_side, 2)."""
    t = np.linspace(0.0, 1.0, steps_per_side, endpoint=False)
    pts = []
    for edge in (top, right, bottom_cw, left_cw):
        ex, ey = edge.eval(t)
        pts.append(np.stack([ex, ey], axis=-1))
    return np.concatenate(pts, axis=0)


def warp_page_coons_patch(
    clean_bgr: np.ndarray,
    canvas_w: int,
    canvas_h: int,
    top: CubicBezier,
    right: CubicBezier,
    bottom_cw: CubicBezier,
    left_cw: CubicBezier,
    newton_iters: int = 5,
) -> Tuple[np.ndarray, np.ndarray]:
    """
    Physically warps clean_bgr onto a (canvas_h, canvas_w) image bounded by the 4 Cubic Bezier edges
    using vectorized Newton-Raphson inversion of the bilinear Coons Patch + cv2.remap.

    Returns:
      warped_bgr: (canvas_h, canvas_w, 3) uint8
      mask:       (canvas_h, canvas_w) uint8 in {0, 255}
    """
    bottom = bottom_cw.reversed()  # BL -> BR
    left = left_cw.reversed()      # TL -> BL

    tl = top.p0
    tr = top.p3
    br = bottom.p3
    bl = bottom.p0

    # Bounding box of dense boundary (+ small margin) to avoid iterating empty background pixels
    poly = sample_coons_boundary(top, right, bottom_cw, left_cw, steps_per_side=32)
    x0 = max(0, int(math.floor(float(poly[:, 0].min()))) - 4)
    y0 = max(0, int(math.floor(float(poly[:, 1].min()))) - 4)
    x1 = min(canvas_w, int(math.ceil(float(poly[:, 0].max()))) + 4)
    y1 = min(canvas_h, int(math.ceil(float(poly[:, 1].max()))) + 4)

    warped_bgr = np.zeros((canvas_h, canvas_w, 3), dtype=np.uint8)
    mask = np.zeros((canvas_h, canvas_w), dtype=np.uint8)
    if x1 <= x0 or y1 <= y0:
        return warped_bgr, mask

    # Initial guess (u, v) via inverse planar homography of the 4 corners
    dst_quad = np.array([tl, tr, br, bl], dtype=np.float32)
    unit_quad = np.array([[0.0, 0.0], [1.0, 0.0], [1.0, 1.0], [0.0, 1.0]], dtype=np.float32)
    h_inv = cv2.getPerspectiveTransform(dst_quad, unit_quad)

    gx, gy = np.meshgrid(
        np.arange(x0, x1, dtype=np.float64),
        np.arange(y0, y1, dtype=np.float64),
    )
    denom = h_inv[2, 0] * gx + h_inv[2, 1] * gy + h_inv[2, 2]
    denom = np.where(np.abs(denom) < 1e-8, 1e-8, denom)
    u = np.clip((h_inv[0, 0] * gx + h_inv[0, 1] * gy + h_inv[0, 2]) / denom, -0.25, 1.25)
    v = np.clip((h_inv[1, 0] * gx + h_inv[1, 1] * gy + h_inv[1, 2]) / denom, -0.25, 1.25)

    # Vectorized Newton-Raphson inversion of Coons Patch S(u, v) = (gx, gy)
    for _ in range(newton_iters):
        tx, ty = top.eval(u)
        bx, by = bottom.eval(u)
        lx, ly = left.eval(v)
        rx, ry = right.eval(v)

        dtx, dty = top.deriv(u)
        dbx, dby = bottom.deriv(u)
        dlx, dly = left.deriv(v)
        drx, dry = right.deriv(v)

        omu = 1.0 - u
        omv = 1.0 - v

        sx = (
            omv * tx + v * bx + omu * lx + u * rx
            - (omu * omv * tl[0] + u * omv * tr[0] + omu * v * bl[0] + u * v * br[0])
        )
        sy = (
            omv * ty + v * by + omu * ly + u * ry
            - (omu * omv * tl[1] + u * omv * tr[1] + omu * v * bl[1] + u * v * br[1])
        )

        # Analytical Jacobian J = [[dsx/du, dsx/dv], [dsy/du, dsy/dv]]
        j11 = omv * dtx + v * dbx + (rx - lx) - (omv * (tr[0] - tl[0]) + v * (br[0] - bl[0]))
        j12 = (bx - tx) + omu * dlx + u * drx - (omu * (bl[0] - tl[0]) + u * (br[0] - tr[0]))
        j21 = omv * dty + v * dby + (ry - ly) - (omv * (tr[1] - tl[1]) + v * (br[1] - bl[1]))
        j22 = (by - ty) + omu * dly + u * dry - (omu * (bl[1] - tl[1]) + u * (br[1] - tr[1]))

        err_x = gx - sx
        err_y = gy - sy
        det = j11 * j22 - j12 * j21
        safe_det = np.where(np.abs(det) < 1e-6, 1e-6, det)

        du = (j22 * err_x - j12 * err_y) / safe_det
        dv = (-j21 * err_x + j11 * err_y) / safe_det

        u = np.clip(u + np.clip(du, -0.35, 0.35), -0.25, 1.25)
        v = np.clip(v + np.clip(dv, -0.35, 0.35), -0.25, 1.25)

    inside = (u >= 0.0) & (u <= 1.0) & (v >= 0.0) & (v <= 1.0)
    src_h, src_w = clean_bgr.shape[:2]
    map_x = (u * (src_w - 1)).astype(np.float32)
    map_y = (v * (src_h - 1)).astype(np.float32)

    remapped = cv2.remap(
        clean_bgr,
        map_x,
        map_y,
        interpolation=cv2.INTER_LINEAR,
        borderMode=cv2.BORDER_REPLICATE,
    )

    warped_bgr[y0:y1, x0:x1] = np.where(inside[:, :, None], remapped, 0)
    mask[y0:y1, x0:x1] = (inside.astype(np.uint8) * 255)
    return warped_bgr, mask


# ---------------------------------------------------------------------------
# Procedural Backgrounds & Realistic Photometric Augmentations
# ---------------------------------------------------------------------------

def generate_background(
    w: int,
    h: int,
    rng: random.Random,
    np_rng: np.random.Generator,
    custom_bg_paths: Sequence[Path],
    hard_lighting: bool = False,
    forced_style: Optional[str] = None,
) -> Tuple[np.ndarray, str]:
    """Generates a realistic desk/table background (or loads a random custom background image)."""
    if not forced_style and custom_bg_paths and rng.random() < 0.7:
        bg_path = rng.choice(custom_bg_paths)
        loaded = cv2.imread(str(bg_path), cv2.IMREAD_COLOR)
        if loaded is not None:
            resized = cv2.resize(loaded, (w, h), interpolation=cv2.INTER_AREA)
            return resized, f"custom:{bg_path.name}"

    if forced_style:
        style = forced_style
    else:
        style = rng.choice([
            "dark_desk",
            "wood_desk",
            "fabric_slate",
            "light_desk",
            "sharp_lines_desk",
            "patterned_blanket",
            "overlapping_sheets",
        ])
        if hard_lighting and rng.random() < 0.35:
            style = rng.choice(["light_desk", "sharp_lines_desk", "overlapping_sheets"])

    yy = np.linspace(0.0, 1.0, h, dtype=np.float32)[:, None]
    xx = np.linspace(0.0, 1.0, w, dtype=np.float32)[None, :]

    if style == "dark_desk":
        c1 = np.array([rng.randint(28, 52), rng.randint(30, 54), rng.randint(34, 60)], dtype=np.float32)
        c2 = c1 * rng.uniform(0.55, 0.85)
        bg = c1[None, None, :] * (1.0 - yy[:, :, None]) + c2[None, None, :] * yy[:, :, None]
    elif style == "wood_desk":
        base = np.array([rng.randint(35, 60), rng.randint(58, 92), rng.randint(85, 130)], dtype=np.float32)  # BGR brown
        grain = np.sin(yy * rng.uniform(45.0, 110.0) + np.sin(xx * 6.0) * 1.5) * rng.uniform(6.0, 14.0)
        bg = base[None, None, :] + grain[:, :, None]
    elif style == "fabric_slate":
        base = np.array([rng.randint(55, 95), rng.randint(55, 90), rng.randint(50, 85)], dtype=np.float32)
        weave = (np.sin(xx * 180.0) * np.sin(yy * 180.0)) * 5.0
        bg = base[None, None, :] + weave[:, :, None]
    elif style == "sharp_lines_desk":
        # High-contrast straight table seams / tile joints / ruler edges crossing behind document corners
        val = rng.randint(65, 175)
        bg = np.full((h, w, 3), val, dtype=np.float32)
        bg[:, :, 0] += rng.uniform(-12, 12)
        bg[:, :, 2] += rng.uniform(-8, 16)
        bg_u8 = np.clip(bg, 0, 255).astype(np.uint8)
        num_lines = rng.randint(3, 8)
        for _ in range(num_lines):
            orientation = rng.choice(["h", "v", "diag"])
            thickness = rng.randint(2, 10)
            is_dark = rng.random() < 0.65
            color_v = rng.randint(10, 55) if is_dark else rng.randint(205, 248)
            color = (color_v, color_v + rng.randint(-6, 6), color_v + rng.randint(-6, 6))
            if orientation == "h":
                y_pos = rng.randint(int(h * 0.08), int(h * 0.92))
                cv2.line(bg_u8, (0, y_pos), (w, y_pos + rng.randint(-40, 40)), color, thickness, cv2.LINE_AA)
            elif orientation == "v":
                x_pos = rng.randint(int(w * 0.08), int(w * 0.92))
                cv2.line(bg_u8, (x_pos, 0), (x_pos + rng.randint(-40, 40), h), color, thickness, cv2.LINE_AA)
            else:
                cv2.line(
                    bg_u8,
                    (rng.randint(0, w), rng.randint(0, h // 3)),
                    (rng.randint(0, w), rng.randint(2 * h // 3, h)),
                    color,
                    thickness,
                    cv2.LINE_AA,
                )
        # Optional thick contrasting strip (like a clipboard edge or dark desk mat)
        if rng.random() < 0.5:
            y0 = rng.randint(int(h * 0.05), int(h * 0.75))
            strip_h = rng.randint(int(h * 0.08), int(h * 0.25))
            strip_c = rng.randint(20, 65)
            cv2.rectangle(bg_u8, (0, y0), (w, min(h, y0 + strip_h)), (strip_c, strip_c, strip_c + 5), -1)
        bg = bg_u8.astype(np.float32)
    elif style == "patterned_blanket":
        # High-contrast geometric blanket pattern (stripes + diamonds/crosses)
        dark_bgr = np.array([rng.randint(28, 65), rng.randint(38, 80), rng.randint(24, 58)], dtype=np.float32)
        light_bgr = np.array([rng.randint(160, 215), rng.randint(175, 222), rng.randint(175, 225)], dtype=np.float32)
        bg_u8 = np.full((h, w, 3), dark_bgr.astype(np.uint8), dtype=np.uint8)
        step = rng.randint(48, 88)
        color_l = tuple(int(v) for v in light_bgr)
        for cy in range(0, h + step, step):
            for cx in range(0, w + step, step):
                r = step // 3
                if (cx // step + cy // step) % 2 == 0:
                    pts = np.array([[cx, cy - r], [cx + r, cy], [cx, cy + r], [cx - r, cy]], dtype=np.int32)
                    cv2.fillConvexPoly(bg_u8, pts, color_l, cv2.LINE_AA)
                else:
                    cv2.line(bg_u8, (cx - r // 2, cy - r // 2), (cx + r // 2, cy + r // 2), color_l, 3, cv2.LINE_AA)
                    cv2.line(bg_u8, (cx + r // 2, cy - r // 2), (cx - r // 2, cy + r // 2), color_l, 3, cv2.LINE_AA)
        bg = bg_u8.astype(np.float32)
    elif style == "overlapping_sheets":
        # Dark/wood base + 1-2 tilted distractor white sheets peeking behind the target document
        base = np.array([rng.randint(35, 70), rng.randint(42, 78), rng.randint(48, 92)], dtype=np.float32)
        bg_u8 = np.clip(base[None, None, :] + yy[:, :, None] * 18.0, 0, 255).astype(np.uint8)
        for _ in range(rng.randint(1, 2)):
            cx = rng.randint(int(w * 0.15), int(w * 0.85))
            cy = rng.randint(int(h * 0.15), int(h * 0.85))
            rw = rng.randint(int(w * 0.35), int(w * 0.65))
            rh = rng.randint(int(h * 0.35), int(h * 0.65))
            ang = rng.uniform(-28.0, 28.0)
            rect_pts = cv2.boxPoints(((cx, cy), (rw, rh), ang)).astype(np.int32)
            sv = rng.randint(185, 222)
            cv2.fillConvexPoly(bg_u8, rect_pts, (sv, sv - 2, sv - 4), cv2.LINE_AA)
            cv2.polylines(bg_u8, [rect_pts], True, (115, 115, 115), 2, cv2.LINE_AA)
        bg = bg_u8.astype(np.float32)
    else:  # light_desk (low contrast challenge!)
        val = rng.randint(172, 204)
        c1 = np.array([val + rng.randint(-6, 6), val + rng.randint(-6, 6), val + rng.randint(-6, 6)], dtype=np.float32)
        c2 = c1 - rng.uniform(8.0, 22.0)
        bg = c1[None, None, :] * (1.0 - yy[:, :, None]) + c2[None, None, :] * yy[:, :, None]

    # Subtle surface noise
    noise = np_rng.normal(0.0, rng.uniform(2.0, 6.0), size=(h, w, 3)).astype(np.float32)
    bg = np.clip(bg + noise, 0, 255).astype(np.uint8)
    return bg, style


def composite_with_drop_shadow(
    bg: np.ndarray,
    doc_bgr: np.ndarray,
    mask: np.ndarray,
    rng: random.Random,
) -> np.ndarray:
    """Composites warped document over background with soft drop shadow and anti-aliased edge."""
    h, w = bg.shape[:2]
    dx = rng.randint(-14, 16)
    dy = rng.randint(8, 22)
    m_shift = np.float32([[1, 0, dx], [0, 1, dy]])
    shifted_mask = cv2.warpAffine(mask, m_shift, (w, h))
    blur_k = rng.choice([15, 21, 31])
    shadow_alpha = cv2.GaussianBlur(shifted_mask, (blur_k, blur_k), 0).astype(np.float32) / 255.0
    shadow_strength = rng.uniform(0.28, 0.55)

    out = bg.astype(np.float32) * (1.0 - shadow_alpha[:, :, None] * shadow_strength)

    # Anti-aliased document boundary alpha
    edge_alpha = cv2.GaussianBlur(mask, (3, 3), 0).astype(np.float32) / 255.0
    out = out * (1.0 - edge_alpha[:, :, None]) + doc_bgr.astype(np.float32) * edge_alpha[:, :, None]
    return np.clip(out, 0, 255).astype(np.uint8)


def apply_photometric_augmentations(
    img: np.ndarray,
    mask: np.ndarray,
    deformation: str,
    hard_lighting: bool,
    rng: random.Random,
    np_rng: np.random.Generator,
) -> Tuple[np.ndarray, Dict[str, Any]]:
    """Applies realistic smartphone camera lighting, shadows, glare, white balance, blur, and sensor noise."""
    h, w = img.shape[:2]
    out = img.astype(np.float32)
    meta: Dict[str, Any] = {}

    # 1. Book spine gutter shading for book_arch
    if deformation == "book_arch":
        ys, xs = np.where(mask > 127)
        if xs.size > 0:
            left_x = float(xs.min())
            span = max(40.0, (float(xs.max()) - left_x) * 0.22)
            xx = np.arange(w, dtype=np.float32)[None, :]
            gutter = np.clip((xx - left_x) / span, 0.0, 1.0)
            gutter_shade = 0.62 + 0.38 * gutter
            doc_f = (mask > 127).astype(np.float32)
            out *= (1.0 - doc_f[:, :, None]) + doc_f[:, :, None] * gutter_shade[:, :, None]
            meta["gutter_shadow"] = True

    # 2. Directional / diagonal shadow (hand/phone shadow)
    shadow_prob = 0.85 if hard_lighting else 0.45
    if rng.random() < shadow_prob:
        angle = rng.uniform(0.0, 2.0 * math.pi)
        yy = np.linspace(-1.0, 1.0, h, dtype=np.float32)[:, None]
        xx = np.linspace(-1.0, 1.0, w, dtype=np.float32)[None, :]
        proj = xx * math.cos(angle) + yy * math.sin(angle)
        offset = rng.uniform(-0.3, 0.3)
        softness = rng.uniform(0.35, 0.95)
        ramp = np.clip((proj - offset) / softness + 0.5, 0.0, 1.0)
        strength = rng.uniform(0.35, 0.62) if hard_lighting else rng.uniform(0.15, 0.38)
        out *= (1.0 - ramp[:, :, None] * strength)
        meta["shadow_strength"] = round(strength, 3)

    # 3. Specular glare spot
    glare_prob = 0.50 if hard_lighting else 0.20
    if rng.random() < glare_prob:
        gx = rng.randint(int(w * 0.08), int(w * 0.92))
        gy = rng.randint(int(h * 0.08), int(h * 0.92))
        rad = rng.uniform(min(w, h) * 0.06, min(w, h) * 0.16)
        yy, xx = np.ogrid[:h, :w]
        dist2 = ((xx - gx) ** 2 + (yy - gy) ** 2) / (2.0 * rad * rad)
        glare = np.exp(-dist2).astype(np.float32) * rng.uniform(55.0, 130.0)
        out += glare[:, :, None]
        meta["specular_glare"] = True

    # 4. White balance tint (warm indoor / cool daylight)
    b_gain = rng.uniform(0.90, 1.08)
    g_gain = rng.uniform(0.96, 1.04)
    r_gain = rng.uniform(0.92, 1.10)
    out[:, :, 0] *= b_gain
    out[:, :, 1] *= g_gain
    out[:, :, 2] *= r_gain
    meta["wb_bgr"] = [round(b_gain, 3), round(g_gain, 3), round(r_gain, 3)]

    out = np.clip(out, 0, 255).astype(np.uint8)

    # 5. Subtle camera defocus / Gaussian blur
    if rng.random() < 0.40:
        k = rng.choice([3, 5])
        sigma = rng.uniform(0.5, 1.2)
        out = cv2.GaussianBlur(out, (k, k), sigma)
        meta["blur_sigma"] = round(sigma, 2)

    # 6. Camera ISO sensor noise
    noise_sigma = rng.uniform(3.0, 10.0) if hard_lighting else rng.uniform(1.5, 5.5)
    sensor_noise = np_rng.normal(0.0, noise_sigma, size=out.shape).astype(np.float32)
    out = np.clip(out.astype(np.float32) + sensor_noise, 0, 255).astype(np.uint8)
    meta["noise_sigma"] = round(noise_sigma, 2)

    return out, meta


# ---------------------------------------------------------------------------
# Deformation Presets (Flat, Book Arch, Curled Receipt, Wavy S-Curve)
# ---------------------------------------------------------------------------

def sample_document_quad_and_curves(
    canvas_w: int,
    canvas_h: int,
    page_aspect: float,
    deformation: str,
    rng: random.Random,
) -> Tuple[CubicBezier, CubicBezier, CubicBezier, CubicBezier]:
    """Generates random document placement + 4 clockwise Cubic Bezier boundary edges."""
    scale = rng.uniform(0.60, 0.80)
    if page_aspect < canvas_w / canvas_h:
        doc_h = canvas_h * scale
        doc_w = doc_h * page_aspect
    else:
        doc_w = canvas_w * scale
        doc_h = doc_w / page_aspect

    cx = canvas_w * 0.5 + rng.uniform(-canvas_w * 0.05, canvas_w * 0.05)
    cy = canvas_h * 0.5 + rng.uniform(-canvas_h * 0.05, canvas_h * 0.05)

    angle_deg = rng.uniform(-22.0, 22.0) if deformation != "book_arch" else rng.uniform(-8.0, 8.0)
    rad = math.radians(angle_deg)
    cos_a, sin_a = math.cos(rad), math.sin(rad)

    hw, hh = doc_w * 0.5, doc_h * 0.5
    base_corners = [
        np.array([-hw, -hh], dtype=np.float64),
        np.array([+hw, -hh], dtype=np.float64),
        np.array([+hw, +hh], dtype=np.float64),
        np.array([-hw, +hh], dtype=np.float64),
    ]

    # Perspective jitter on corners
    jitter = min(doc_w, doc_h) * rng.uniform(0.02, 0.07)
    corners = []
    for pt in base_corners:
        jx = pt[0] + rng.uniform(-jitter, jitter)
        jy = pt[1] + rng.uniform(-jitter, jitter)
        rx = cx + jx * cos_a - jy * sin_a
        ry = cy + jx * sin_a + jy * cos_a
        rx = float(np.clip(rx, canvas_w * 0.06, canvas_w * 0.94))
        ry = float(np.clip(ry, canvas_h * 0.06, canvas_h * 0.94))
        corners.append(np.array([rx, ry], dtype=np.float64))

    tl, tr, br, bl = corners

    if deformation == "flat":
        top = make_curved_edge(tl, tr, 0.0, 0.0)
        right = make_curved_edge(tr, br, 0.0, 0.0)
        bottom_cw = make_curved_edge(br, bl, 0.0, 0.0)
        left_cw = make_curved_edge(bl, tl, 0.0, 0.0)
    elif deformation == "book_arch":
        arch = rng.uniform(0.07, 0.13)
        side_bend = rng.uniform(-0.025, 0.025)
        top = make_curved_edge(tl, tr, arch, arch * 0.85)
        right = make_curved_edge(tr, br, side_bend, side_bend)
        bottom_cw = make_curved_edge(br, bl, -arch * 0.85, -arch)
        left_cw = make_curved_edge(bl, tl, -side_bend, -side_bend)
    elif deformation == "curled_receipt":
        tb = rng.uniform(0.05, 0.10)
        lr = rng.uniform(0.04, 0.08)
        top = make_curved_edge(tl, tr, -tb, -tb)
        right = make_curved_edge(tr, br, lr, lr)
        bottom_cw = make_curved_edge(br, bl, -tb, -tb)
        left_cw = make_curved_edge(bl, tl, lr, lr)
    elif deformation == "wavy_s_curve":
        amp = rng.uniform(0.07, 0.13)
        sign = rng.choice([-1.0, 1.0])
        top = make_curved_edge(tl, tr, sign * amp, -sign * amp)
        right = make_curved_edge(tr, br, 0.02, -0.02)
        bottom_cw = make_curved_edge(br, bl, -sign * amp, sign * amp)
        left_cw = make_curved_edge(bl, tl, -0.02, 0.02)
    else:
        raise ValueError(f"Unknown deformation type: {deformation}")

    return top, right, bottom_cw, left_cw


# ---------------------------------------------------------------------------
# Input Loading (PDF pages via PyMuPDF + regular PNG/JPG page images)
# ---------------------------------------------------------------------------

@dataclass
class SourcePage:
    doc_stem: str
    page_index: int
    clean_bgr: np.ndarray
    ocr_text: str


def load_source_pages(input_path: Path, dpi: int) -> List[SourcePage]:
    files: List[Path] = []
    if input_path.is_file():
        files = [input_path]
    elif input_path.is_dir():
        for ext in ("*.pdf", "*.PDF", "*.png", "*.PNG", "*.jpg", "*.JPG", "*.jpeg", "*.JPEG"):
            files.extend(sorted(input_path.glob(ext)))
    else:
        raise FileNotFoundError(f"Input path does not exist: {input_path}")

    pages: List[SourcePage] = []
    zoom = dpi / 72.0
    mat = fitz.Matrix(zoom, zoom)

    for f in files:
        if f.suffix.lower() == ".pdf":
            with fitz.open(str(f)) as doc:
                for page_idx, page in enumerate(doc):
                    pix = page.get_pixmap(matrix=mat, alpha=False)
                    rgb = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.width, 3)
                    bgr = cv2.cvtColor(rgb, cv2.COLOR_RGB2BGR)
                    text = page.get_text("text").strip()
                    pages.append(SourcePage(f.stem, page_idx + 1, bgr, text))
        else:
            bgr = cv2.imread(str(f), cv2.IMREAD_COLOR)
            if bgr is not None:
                pages.append(SourcePage(f.stem, 1, bgr, ""))

    return pages


def choose_deformations_for_preset(preset: str) -> List[str]:
    if preset == "flat":
        return ["flat"]
    if preset == "curved":
        return ["book_arch", "curled_receipt", "wavy_s_curve"]
    if preset == "hard_lighting":
        return ["flat", "book_arch", "curled_receipt"]
    if preset == "mixed":
        return ["flat", "flat", "book_arch", "curled_receipt", "wavy_s_curve"]
    raise ValueError(f"Unsupported preset: {preset}")


def assign_split(index: int, total: int) -> str:
    if total < 5:
        return "train"
    ratio = index / float(total)
    if ratio < 0.70:
        return "train"
    if ratio < 0.85:
        return "val"
    return "test"


# ---------------------------------------------------------------------------
# Main CLI Pipeline
# ---------------------------------------------------------------------------

def main() -> None:
    parser = argparse.ArgumentParser(
        description="Generate a synthetic document dataset from PDFs / images with exact ground truth."
    )
    parser.add_argument("--input", required=True, type=Path, help="Input PDF file or folder of PDFs/images")
    parser.add_argument("--output", required=True, type=Path, help="Output dataset directory")
    parser.add_argument("--variants", type=int, default=6, help="Synthetic camera variants per source page")
    parser.add_argument(
        "--preset",
        choices=["flat", "curved", "hard_lighting", "mixed"],
        default="mixed",
        help="Deformation & lighting distribution preset",
    )
    parser.add_argument("--dpi", type=int, default=180, help="PDF render DPI (default: 180)")
    parser.add_argument("--width", type=int, default=900, help="Output camera image width (default: 900)")
    parser.add_argument("--height", type=int, default=1200, help="Output camera image height (default: 1200)")
    parser.add_argument("--backgrounds", type=Path, default=None, help="Optional folder of custom background photos")
    parser.add_argument(
        "--background-style",
        choices=[
            "random",
            "dark_desk",
            "wood_desk",
            "fabric_slate",
            "light_desk",
            "sharp_lines_desk",
            "patterned_blanket",
            "overlapping_sheets",
        ],
        default="random",
        help="Force a specific procedural background style (default: random)",
    )
    parser.add_argument("--jpeg-quality", type=int, default=88, help="Base JPEG quality (default: 88)")
    parser.add_argument("--seed", type=int, default=42, help="Random seed for reproducibility")
    parser.add_argument("--save-previews", action="store_true", help="Also save GT overlay debug previews")
    args = parser.parse_args()

    rng = random.Random(args.seed)
    np_rng = np.random.default_rng(args.seed)

    pages = load_source_pages(args.input, dpi=args.dpi)
    if not pages:
        raise SystemExit(f"No PDF or image pages found in: {args.input}")

    custom_bgs: List[Path] = []
    if args.backgrounds and args.backgrounds.is_dir():
        for ext in ("*.jpg", "*.jpeg", "*.png", "*.JPG", "*.PNG"):
            custom_bgs.extend(sorted(args.backgrounds.glob(ext)))

    images_dir = args.output / "images"
    clean_dir = args.output / "clean"
    masks_dir = args.output / "masks"
    ann_dir = args.output / "annotations"
    preview_dir = args.output / "previews"
    for d in (images_dir, clean_dir, masks_dir, ann_dir):
        d.mkdir(parents=True, exist_ok=True)
    if args.save_previews:
        preview_dir.mkdir(parents=True, exist_ok=True)

    deformations_pool = choose_deformations_for_preset(args.preset)
    total_samples = len(pages) * args.variants
    manifest_records: List[Dict[str, Any]] = []
    sample_idx = 0

    for page in pages:
        clean_name = f"{page.doc_stem}_p{page.page_index:03d}.png"
        clean_path = clean_dir / clean_name
        cv2.imwrite(str(clean_path), page.clean_bgr)

        src_h, src_w = page.clean_bgr.shape[:2]
        page_aspect = src_w / float(src_h)

        for v_idx in range(1, args.variants + 1):
            sample_id = f"{page.doc_stem}_p{page.page_index:03d}_v{v_idx:02d}"
            deformation = deformations_pool[(sample_idx) % len(deformations_pool)]
            hard_light = (args.preset == "hard_lighting") or (args.preset == "mixed" and rng.random() < 0.35)

            top, right, bottom_cw, left_cw = sample_document_quad_and_curves(
                args.width, args.height, page_aspect, deformation, rng
            )
            warped_doc, mask = warp_page_coons_patch(
                page.clean_bgr, args.width, args.height, top, right, bottom_cw, left_cw
            )
            forced_bg = None if args.background_style == "random" else args.background_style
            bg, bg_style = generate_background(
                args.width, args.height, rng, np_rng, custom_bgs, hard_lighting=hard_light, forced_style=forced_bg
            )
            composited = composite_with_drop_shadow(bg, warped_doc, mask, rng)
            final_img, photo_meta = apply_photometric_augmentations(
                composited, mask, deformation, hard_light, rng, np_rng
            )

            img_rel = f"images/{sample_id}.jpg"
            mask_rel = f"masks/{sample_id}.png"
            ann_rel = f"annotations/{sample_id}.json"
            clean_rel = f"clean/{clean_name}"

            jpg_q = max(65, min(96, args.jpeg_quality + rng.randint(-8, 6)))
            cv2.imwrite(str(args.output / img_rel), final_img, [int(cv2.IMWRITE_JPEG_QUALITY), jpg_q])
            cv2.imwrite(str(args.output / mask_rel), mask)

            dense_poly = sample_coons_boundary(top, right, bottom_cw, left_cw, steps_per_side=30)
            corners_4 = [
                [round(float(top.p0[0]), 2), round(float(top.p0[1]), 2)],
                [round(float(top.p3[0]), 2), round(float(top.p3[1]), 2)],
                [round(float(bottom_cw.p0[0]), 2), round(float(bottom_cw.p0[1]), 2)],
                [round(float(bottom_cw.p3[0]), 2), round(float(bottom_cw.p3[1]), 2)],
            ]

            corners_4_norm = [
                [round(float(cx) / float(args.width), 6), round(float(cy) / float(args.height), 6)]
                for cx, cy in corners_4
            ]

            split = assign_split(sample_idx, total_samples)
            annotation = {
                "sample_id": sample_id,
                "split": split,
                "image_path": img_rel,
                "clean_path": clean_rel,
                "mask_path": mask_rel,
                "width": args.width,
                "height": args.height,
                "deformation_type": deformation,
                "background_style": bg_style,
                "jpeg_quality": jpg_q,
                "augmentations": photo_meta,
                "corners_4": corners_4,
                "corners_4_norm": corners_4_norm,
                "presence": 1,
                "bezier_edges": {
                    "top": top.to_list(),
                    "right": right.to_list(),
                    "bottom": bottom_cw.to_list(),
                    "left": left_cw.to_list(),
                },
                "contour_polygon": [[round(float(p[0]), 2), round(float(p[1]), 2)] for p in dense_poly],
                "ocr_text": page.ocr_text,
            }
            (args.output / ann_rel).write_text(json.dumps(annotation, ensure_ascii=False, indent=2), encoding="utf-8")

            if args.save_previews:
                prev = final_img.copy()
                pts_i32 = dense_poly.astype(np.int32).reshape((-1, 1, 2))
                cv2.polylines(prev, [pts_i32], isClosed=True, color=(218, 198, 38), thickness=3, lineType=cv2.LINE_AA)
                for cx, cy in corners_4:
                    cv2.circle(prev, (int(round(cx)), int(round(cy))), 7, (218, 198, 38), -1, lineType=cv2.LINE_AA)
                cv2.putText(
                    prev,
                    f"{deformation} | {bg_style}",
                    (16, 34),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.85,
                    (255, 255, 255),
                    2,
                    cv2.LINE_AA,
                )
                cv2.imwrite(str(preview_dir / f"{sample_id}_gt.png"), prev)

            manifest_records.append(
                {
                    "sample_id": sample_id,
                    "split": split,
                    "deformation_type": deformation,
                    "background_style": bg_style,
                    "image_path": img_rel,
                    "mask_path": mask_rel,
                    "annotation_path": ann_rel,
                    "clean_path": clean_rel,
                    "corners_4_norm": corners_4_norm,
                    "presence": 1,
                }
            )
            sample_idx += 1

    manifest_path = args.output / "manifest.jsonl"
    manifest_path.write_text(
        "\n".join(json.dumps(r, ensure_ascii=False) for r in manifest_records) + "\n",
        encoding="utf-8",
    )

    # Export plug-and-play normalized 4-corner CSV tables for ML training (e.g. DocCornerNet / MobileNetV2-SimCC)
    csv_header = "image_path,x0,y0,x1,y1,x2,y2,x3,y3,presence,deformation_type,background_style\n"
    by_split: Dict[str, List[str]] = {"train": [], "val": [], "test": [], "all": []}
    for r in manifest_records:
        cn = r["corners_4_norm"]
        row = (
            f"{r['image_path']},"
            f"{cn[0][0]},{cn[0][1]},{cn[1][0]},{cn[1][1]},"
            f"{cn[2][0]},{cn[2][1]},{cn[3][0]},{cn[3][1]},"
            f"{r['presence']},{r['deformation_type']},{r['background_style']}\n"
        )
        by_split[r["split"]].append(row)
        by_split["all"].append(row)
    for split_name, rows_list in by_split.items():
        if rows_list:
            (args.output / f"corners_{split_name}.csv").write_text(
                csv_header + "".join(rows_list), encoding="utf-8"
            )

    print(f"Generated {len(manifest_records)} samples from {len(pages)} source page(s) -> {args.output}")


if __name__ == "__main__":
    main()
