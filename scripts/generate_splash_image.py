#!/usr/bin/env python3
"""Generate the compressed full-screen in-app splash image.

Owner-provided vertical splash art (assets/splash-vertical-source.webp,
1728x2304) is centre-cropped to fill a 1080x2400 phone screen and saved as
JPEG into drawable-nodpi (splash_art_vertical.jpg). Used full-bleed by
MainActivity's launch-splash overlay and as the pre-API31 windowBackground
(via drawable/splash_banner.xml). The wide assets/splash.jpg remains the
README/Git-repo banner.

Run:  uv run --with pillow python scripts/generate_splash_image.py
"""
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "assets" / "splash-vertical-source.webp"
DST = ROOT / "app/src/main/res/drawable-nodpi/splash_art_vertical.jpg"
TARGET_W, TARGET_H = 1080, 2400
FOCAL_X = 0.50  # crop window centre, fraction of scaled width (face centre)
QUALITY = 80

im = Image.open(SRC).convert("RGB")
scale = max(TARGET_W / im.width, TARGET_H / im.height)
scaled = im.resize((round(im.width * scale), round(im.height * scale)), Image.LANCZOS)
left = int(scaled.width * FOCAL_X - TARGET_W / 2)
left = max(0, min(left, scaled.width - TARGET_W))
top = max(0, (scaled.height - TARGET_H) // 2)
out = scaled.crop((left, top, left + TARGET_W, top + TARGET_H))
DST.parent.mkdir(parents=True, exist_ok=True)
out.save(DST, "JPEG", quality=QUALITY, optimize=True, progressive=True)
print(f"{SRC.name} {im.size} -> {DST.relative_to(ROOT)} {out.size} "
      f"crop=({left},{top}) quality={QUALITY} bytes={DST.stat().st_size}")
