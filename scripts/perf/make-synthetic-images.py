#!/usr/bin/env python3
"""計測用の合成画像を作る (Issue #187)。

実機の写真を使わずに同じ条件を再現できるよう、決定的な擬似乱数で画像を作る。
ノイズ画像はデコードが重く、グラデーション画像は軽いので、両方を混ぜて
「デコード時間」と「スクロールのジャンク」の差を見られるようにする。

使い方:

    python scripts/perf/make-synthetic-images.py --out captures/perf/synthetic --count 240
    adb push captures/perf/synthetic/. /sdcard/Pictures/PerfSynthetic/
    adb shell cmd media scan /sdcard/Pictures/PerfSynthetic
"""

from __future__ import annotations

import argparse
import random
from pathlib import Path

from PIL import Image, ImageDraw

# 画像サイズ。端末の画面より大きくして、縮小デコードが走る条件にする
WIDTH = 1080
HEIGHT = 1440


def make_noise(seed: int) -> Image.Image:
    """細かいノイズ。JPEG でサイズが大きく、デコードが重い"""

    rng = random.Random(seed)
    image = Image.new("RGB", (WIDTH, HEIGHT))
    pixels = image.load()
    # 8x8 ブロック単位で塗ると、JPEG のブロックノイズでサイズが膨らむ
    for y in range(0, HEIGHT, 8):
        for x in range(0, WIDTH, 8):
            color = (rng.randrange(256), rng.randrange(256), rng.randrange(256))
            for dy in range(8):
                for dx in range(8):
                    if x + dx < WIDTH and y + dy < HEIGHT:
                        pixels[x + dx, y + dy] = color
    return image


def make_gradient(seed: int) -> Image.Image:
    """グラデーション＋図形。デコードは軽く、色の変化で見分けやすい"""

    rng = random.Random(seed)
    image = Image.new("RGB", (WIDTH, HEIGHT))
    draw = ImageDraw.Draw(image)
    start = (rng.randrange(256), rng.randrange(256), rng.randrange(256))
    end = (rng.randrange(256), rng.randrange(256), rng.randrange(256))
    for y in range(HEIGHT):
        ratio = y / HEIGHT
        color = tuple(int(start[i] + (end[i] - start[i]) * ratio) for i in range(3))
        draw.line([(0, y), (WIDTH, y)], fill=color)
    for _ in range(6):
        x1 = rng.randrange(WIDTH)
        y1 = rng.randrange(HEIGHT)
        x2 = min(WIDTH, x1 + rng.randrange(80, 600))
        y2 = min(HEIGHT, y1 + rng.randrange(80, 600))
        draw.ellipse(
            [x1, y1, x2, y2],
            fill=(rng.randrange(256), rng.randrange(256), rng.randrange(256)),
        )
    return image


def main() -> int:
    parser = argparse.ArgumentParser(description="計測用の合成画像を作る (Issue #187)")
    parser.add_argument("--out", required=True, help="出力ディレクトリ")
    parser.add_argument("--count", type=int, default=240, help="作る枚数（偶数推奨）")
    parser.add_argument("--seed", type=int, default=187, help="乱数の種（再現用）")
    args = parser.parse_args()

    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    for index in range(args.count):
        # 3 枚に 1 枚をノイズにして、重いデコードを混ぜる
        if index % 3 == 0:
            image = make_noise(args.seed + index)
        else:
            image = make_gradient(args.seed + index)
        image.save(out / f"perf_{index:04d}.jpg", quality=88)
        if (index + 1) % 40 == 0:
            print(f"{index + 1}/{args.count}")
    print(f"done: {args.count} images in {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
