"""英語スクリーンショット用に、雪山フォルダの画像を増やす (Issue #175)。

ストア掲載用のスクリーンショットでグリッドが空いて見えないよう、
同じ画風（空のグラデーション + 三角形の山並み）で枚数を増やす。
生成物は Git 管理しない（captures/ 配下）。
"""

import math
import pathlib
import random

from PIL import Image, ImageDraw

OUT = pathlib.Path("captures/sample-extra")
W, H = 900, 1200


def lerp(a: int, b: int, t: float) -> int:
    return int(a + (b - a) * t)


def draw_scene(seed: int) -> Image.Image:
    random.seed(seed)
    img = Image.new("RGB", (W, H))
    draw = ImageDraw.Draw(img)

    # 空のグラデーション（上ほど淡い青）
    top = (176, 214, 240)
    bottom = (120, 170, 214)
    for y in range(H):
        t = y / (H - 1)
        draw.line(
            [(0, y), (W, y)],
            fill=(lerp(top[0], bottom[0], t), lerp(top[1], bottom[1], t), lerp(top[2], bottom[2], t)),
        )

    # 遠景から近景へ、3 層の山並み
    layers = [
        ((122, 152, 194), 0.62, 150, 120),
        ((90, 122, 172), 0.74, 210, 90),
        ((70, 98, 148), 0.86, 260, 60),
    ]
    for color, base_ratio, peak, step in layers:
        base_y = int(H * base_ratio)
        points = [(0, H)]
        x = -step // 2
        while x < W + step:
            height = peak * (0.6 + 0.4 * random.random())
            points.append((x, int(base_y - height)))
            x += step
        points.append((W, H))
        draw.polygon(points, fill=color)

        # 雪の頂点
        for i in range(1, len(points) - 1):
            px, py = points[i]
            if py < base_y:
                size = max(10, int((base_y - py) * 0.16))
                draw.polygon(
                    [
                        (px, py),
                        (px - size, py + size),
                        (px + size, py + size),
                    ],
                    fill=(240, 246, 252),
                )

    # わずかな揺らぎで枚ごとの差を付ける
    for _ in range(3):
        cx = random.randint(0, W)
        cy = random.randint(int(H * 0.1), int(H * 0.45))
        r = random.randint(30, 70)
        draw.ellipse([cx - r, cy - r // 2, cx + r, cy + r // 2], fill=(226, 238, 248))

    return img


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    for i in range(8, 25):
        draw_scene(i * 7).save(OUT / f"mountain-{i:02d}.png")
    print(f"生成: {len(list(OUT.glob('*.png')))} 枚 -> {OUT}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
