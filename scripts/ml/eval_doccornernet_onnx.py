#!/usr/bin/env python3
"""
Benchmarks an exported DocCornerNet-CoordClass ONNX model (output [1, 9]:
normalized TL, TR, BR, BL corners + presence probability) on any folder of images.

Works directly with `onnxruntime` (CPU / XNNPACK / CUDA).

Usage:
  python3 scripts/ml/eval_doccornernet_onnx.py \
      --model ./doccornernet_mobilenetv2_224.onnx \
      --images /path/to/raw_photos \
      --output ./onnx_eval
"""

from __future__ import annotations

import argparse
import time
from pathlib import Path
from typing import List, Tuple

import cv2
import numpy as np
import onnxruntime as ort


def preprocess(bgr: np.ndarray, img_size: int, layout: str = "nhwc") -> np.ndarray:
    rgb = cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB)
    resized = cv2.resize(rgb, (img_size, img_size), interpolation=cv2.INTER_AREA)
    x = resized.astype(np.float32) / 255.0
    if layout == "nchw":
        x = np.transpose(x, (2, 0, 1))
    return np.expand_dims(x, axis=0)


def decode_output(out: np.ndarray, orig_w: int, orig_h: int) -> Tuple[np.ndarray, float]:
    vec = out.reshape(-1)
    coords_norm = np.clip(vec[:8], 0.0, 1.0).reshape(4, 2)
    presence = float(vec[8]) if vec.size >= 9 else 1.0
    corners_px = np.zeros_like(coords_norm)
    corners_px[:, 0] = coords_norm[:, 0] * float(orig_w)
    corners_px[:, 1] = coords_norm[:, 1] * float(orig_h)
    return corners_px, presence


def main() -> None:
    parser = argparse.ArgumentParser(description="Evaluate DocCornerNet ONNX model on real photos.")
    parser.add_argument("--model", required=True, type=Path, help="Path to exported .onnx model")
    parser.add_argument("--images", required=True, type=Path, help="Folder of images to evaluate")
    parser.add_argument("--output", required=True, type=Path, help="Directory for overlay grid & report")
    parser.add_argument("--img-size", type=int, default=224, help="Input resolution (default: 224)")
    args = parser.parse_args()

    args.output.mkdir(parents=True, exist_ok=True)
    sess = ort.InferenceSession(str(args.model), providers=["CPUExecutionProvider"])
    inp = sess.get_inputs()[0]
    inp_shape = inp.shape
    layout = "nchw" if (len(inp_shape) == 4 and inp_shape[1] == 3) else "nhwc"
    print(f"Loaded {args.model.name} | input={inp.name} shape={inp_shape} layout={layout}")

    files = sorted(
        p for p in args.images.iterdir()
        if p.is_file() and p.suffix.lower() in {".jpg", ".jpeg", ".png"}
    )
    if not files:
        raise SystemExit(f"No images found in {args.images}")

    cols = 5
    rows = (len(files) + cols - 1) // cols
    tw, th = 290, 500
    grid = np.full((rows * th, cols * tw, 3), 20, dtype=np.uint8)
    times_ms: List[float] = []
    report_lines = [
        f"Model: {args.model}",
        f"Images: {len(files)} | Input: {args.img_size}x{args.img_size} ({layout})",
        "-" * 72,
    ]

    for idx, fpath in enumerate(files):
        bgr = cv2.imread(str(fpath), cv2.IMREAD_COLOR)
        if bgr is None:
            continue
        h, w = bgr.shape[:2]
        x = preprocess(bgr, args.img_size, layout=layout)

        t0 = time.perf_counter()
        raw_out = sess.run(None, {inp.name: x})[0]
        ms = (time.perf_counter() - t0) * 1000.0
        times_ms.append(ms)

        corners, pres = decode_output(raw_out, w, h)
        area_r = cv2.contourArea(corners.reshape(-1, 1, 2).astype(np.float32)) / float(w * h)
        line = f"{fpath.stem:24s} | area={area_r:.2f} | pres={pres:.2f} | {ms:5.1f} ms"
        print(line)
        report_lines.append(line)

        vis = bgr.copy()
        cv2.polylines(vis, [corners.astype(np.int32).reshape(-1, 1, 2)], True, (0, 229, 255), 5, cv2.LINE_AA)
        for p in corners:
            cv2.circle(vis, (int(p[0]), int(p[1])), 10, (80, 230, 120), -1, cv2.LINE_AA)
        fit = min((tw - 6) / vis.shape[1], (th - 34) / vis.shape[0])
        nw, nh = int(vis.shape[1] * fit), int(vis.shape[0] * fit)
        r_idx, c_idx = divmod(idx, cols)
        ox = c_idx * tw + (tw - nw) // 2
        oy = r_idx * th + 30 + (th - 34 - nh) // 2
        grid[oy:oy + nh, ox:ox + nw] = cv2.resize(vis, (nw, nh), interpolation=cv2.INTER_AREA)
        cv2.putText(
            grid,
            f"{fpath.stem[-14:]} p={pres:.2f} {ms:.1f}ms",
            (c_idx * tw + 6, r_idx * th + 20),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.44,
            (255, 255, 255),
            1,
            cv2.LINE_AA,
        )

    avg_ms = sum(times_ms) / max(1, len(times_ms))
    summary = f"AVERAGE LATENCY: {avg_ms:.2f} ms | min={min(times_ms):.2f} ms | max={max(times_ms):.2f} ms"
    print("-" * 72)
    print(summary)
    report_lines.append("-" * 72)
    report_lines.append(summary)

    cv2.imwrite(str(args.output / "onnx_eval_grid.png"), grid)
    (args.output / "onnx_eval_report.txt").write_text("\n".join(report_lines) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
