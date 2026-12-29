#!/usr/bin/env python3
"""Generate Murrscribe logo/icon assets from the owner-provided source logo.

Pipeline (owner spec 2026-12-29: vectorise, remove the text, black
background, that becomes the app icon):
  1. Load assets/murrscribe-logo-source.webp (owner-provided source logo;
     the original is deliberately NOT committed — see .gitignore — drop
     your local copy there to regenerate).
  2. Keep only the symbol band (rows above the text band — detected as the
     first contiguous band of red pixels), which drops all lettering.
  3. Trace the symbol's red mask to smooth SVG paths with VTracer.
  4. Emit:
       assets/murrscribe-icon.svg         black-square icon master (symbol
                                          at 64% of frame width, centred)
       app/.../res/drawable/ic_launcher_foreground.xml
                                          Android vector for the adaptive
                                          icon (scaled to the adaptive-icon
                                          safe circle so ear/mic tips survive
                                          every launcher mask)
       app/.../res/mipmap-*/ic_launcher{,_round}.png
                                          legacy densities (approved 64%
                                          full-bleed composition)

Run:  uv run --with pillow --with numpy --with vtracer \
          python scripts/generate_logo_assets.py
"""
import re
import shutil
import sys
import tempfile
from collections import Counter
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "assets" / "murrscribe-logo-source.webp"
RED_HEX_FALLBACK = "#F51224"  # dominant red sampled from the source
PAD = 12  # px of breathing room kept around the traced symbol

DENSITIES = [  # (folder, px size) for legacy launcher icons
    ("mipmap-mdpi", 48),
    ("mipmap-hdpi", 72),
    ("mipmap-xhdpi", 96),
    ("mipmap-xxhdpi", 144),
    ("mipmap-xxxhdpi", 192),
]


def red_mask(arr: np.ndarray) -> np.ndarray:
    return (arr[:, :, 0] > 150) & (arr[:, :, 0] - arr[:, :, 1] > 60) & (arr[:, :, 0] - arr[:, :, 2] > 60)


def dominant_red(arr: np.ndarray, mask: np.ndarray) -> str:
    px = arr[mask]
    common = Counter(map(tuple, px[::7].tolist()))
    (r, g, b), _ = common.most_common(1)[0]
    return f"#{r:02X}{g:02X}{b:02X}"


def first_band(rows_with_red: np.ndarray) -> tuple[int, int]:
    bands, start = [], None
    for i, v in enumerate(rows_with_red):
        if v and start is None:
            start = i
        if not v and start is not None:
            bands.append((start, i - 1))
            start = None
    if start is not None:
        bands.append((start, len(rows_with_red) - 1))
    if not bands:
        raise SystemExit("no red pixels found in source logo")
    return bands[0]  # symbol band; the text band follows after a clear gap


def main() -> int:
    try:
        import vtracer
    except ImportError:
        print("vtracer missing — run via: uv run --with pillow --with numpy "
              "--with vtracer python scripts/generate_logo_assets.py", file=sys.stderr)
        return 1

    im = Image.open(SRC).convert("RGB")
    arr = np.array(im).astype(int)
    mask = red_mask(arr)
    red_hex = dominant_red(arr, mask) or RED_HEX_FALLBACK

    y0, y1 = first_band(mask.any(axis=1))
    band = mask.copy()
    band[y1 + 1:, :] = False
    ys, xs = np.where(band)
    x0, x1 = int(xs.min()), int(xs.max())
    y0s, y1s = int(ys.min()), int(ys.max())
    sym_w, sym_h = x1 - x0 + 1, y1s - y0s + 1
    print(f"source {im.size}, symbol bbox x{x0}-{x1} y{y0s}-{y1s} "
          f"({sym_w}x{sym_h}), dominant red {red_hex}")

    # --- trace the padded symbol crop -------------------------------------
    crop_box = (max(0, x0 - PAD), max(0, y0s - PAD),
                min(im.width, x1 + PAD + 1), min(im.height, y1s + PAD + 1))
    crop = im.crop(crop_box)
    ca = np.array(crop).astype(int)
    bin_img = np.where(red_mask(ca)[:, :, None], 0, 255).astype(np.uint8)
    bin_img = np.repeat(bin_img, 3, axis=2)

    with tempfile.TemporaryDirectory() as td:
        bin_path = Path(td) / "symbol-binary.png"
        svg_path = Path(td) / "symbol.svg"
        Image.fromarray(bin_img).save(bin_path)
        cfg = vtracer.Config(clustering="binary", hierarchical="stacked",
                             mode="spline", filter_speckle=4, path_precision=3)
        vtracer.convert_file(str(bin_path), str(svg_path), cfg)
        traced = svg_path.read_text(encoding="utf-8")
    paths = [p.replace("#000000", red_hex)
             for p in re.findall(r"<path[^>]*/>", traced)]
    # normalise every path to exactly the traced shape with our fill
    paths = [re.sub(r'fill="[^"]*"', f'fill="{red_hex}"', p) for p in paths]
    print(f"traced {len(paths)} paths ({crop.size[0]}x{crop.size[1]} crop)")

    # --- assets/murrscribe-icon.svg (black square, symbol at 64%) ----------
    scale = (1024 * 0.64) / crop.size[0]
    tx = (1024 - crop.size[0] * scale) / 2
    ty = (1024 - crop.size[1] * scale) / 2
    icon_svg = (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" '
        'width="1024" height="1024">\n'
        "<!-- Murrscribe app icon master: traced symbol on black "
        "(scripts/generate_logo_assets.py). -->\n"
        '<rect width="1024" height="1024" fill="#000000"/>\n'
        f'<g transform="translate({tx:.2f},{ty:.2f}) scale({scale:.5f})">\n'
        + "\n".join(paths) + "\n</g>\n</svg>\n"
    )
    (ROOT / "assets" / "murrscribe-icon.svg").write_text(icon_svg, encoding="utf-8")

    # --- Android adaptive-icon foreground vector --------------------------
    # Fit the symbol's extreme points (ear tips, mic tip) inside the
    # adaptive-icon safe circle (r = 32dp inside the 108dp canvas) so no
    # launcher mask can clip them. Centre of symbol in crop coords:
    cx = (x0 + x1) / 2 - crop_box[0]
    cy = (y0s + y1s) / 2 - crop_box[1]
    dx = xs - (x0 + x1) / 2
    dy = ys - (y0s + y1s) / 2
    r_max = float(np.hypot(dx, dy).max())
    s = 32.0 / r_max  # dp per source px
    gx, gy = 54 - cx * s, 54 - cy * s
    android_paths = []
    for p in paths:
        d = re.search(r'd="([^"]*)"', p).group(1)
        android_paths.append(
            f'        <path android:pathData="{d}"\n'
            f'              android:fillColor="{red_hex}"\n'
            f'              android:fillType="evenOdd"/>')
    foreground = (
        '<?xml version="1.0" encoding="utf-8"?>\n'
        "<!-- Murrscribe adaptive-icon foreground: traced cat-in-headphones\n"
        "     symbol (scripts/generate_logo_assets.py), scaled into the\n"
        "     adaptive safe circle on a transparent 108dp canvas. -->\n"
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        '        android:width="108dp" android:height="108dp"\n'
        '        android:viewportWidth="108" android:viewportHeight="108">\n'
        f'    <group android:translateX="{gx:.3f}" android:translateY="{gy:.3f}"\n'
        f'           android:scaleX="{s:.5f}" android:scaleY="{s:.5f}">\n'
        + "\n".join(android_paths) + "\n    </group>\n</vector>\n"
    )
    fg_path = ROOT / "app/src/main/res/drawable/ic_launcher_foreground.xml"
    fg_path.parent.mkdir(parents=True, exist_ok=True)
    fg_path.write_text(foreground, encoding="utf-8")
    print(f"adaptive foreground: scale={s:.5f} translate=({gx:.2f},{gy:.2f}) "
          f"max-radius={r_max:.1f}px -> 32dp")

    # --- legacy mipmap PNGs (approved 64% full-bleed composition) ----------
    tight_mask = Image.fromarray(
        (band[y0s:y1s + 1, x0:x1 + 1] * 255).astype(np.uint8), "L")
    red_rgb = tuple(int(red_hex[i:i + 2], 16) for i in (1, 3, 5))
    res_root = ROOT / "app/src/main/res"
    for folder, size in DENSITIES:
        canvas = Image.new("RGB", (size, size), (0, 0, 0))
        w = int(size * 0.64)
        h = int(sym_h * w / sym_w)
        sym = Image.new("RGB", (w, h), red_rgb)
        m = tight_mask.resize((w, h), Image.LANCZOS)
        canvas.paste(sym, ((size - w) // 2, (size - h) // 2), m)
        out_dir = res_root / folder
        out_dir.mkdir(parents=True, exist_ok=True)
        out = out_dir / "ic_launcher.png"
        canvas.save(out)
        shutil.copyfile(out, out_dir / "ic_launcher_round.png")
    print(f"legacy icons written to mipmap-*/ ({len(DENSITIES)} densities)")
    print("done")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
