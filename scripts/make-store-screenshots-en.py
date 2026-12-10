"""英語版スクリーンショットをストア提出用の 1200x1920 に整える (Issue #175)。

Play のスクリーンショットは 16:9〜9:16 の範囲である必要がある。
エミュレータの実画面は 720x1440（1:2）なので、
高さを 1920 に合わせ、左右の余白を背景色で埋めて 1200x1920 にする。
上下を切るとツールバーや操作バーが欠けるため、切らずに余白で整える。
"""

import pathlib

from PIL import Image

TARGET_W, TARGET_H = 1200, 1920

SOURCES = {
    "en-01-folders.png": "01-folder-list.png",
    "en-02-grid.png": "02-image-grid.png",
    "en-03-viewer.png": "03-viewer.png",
    "en-04-slideshow.png": "04-slideshow.png",
}


def convert(src: pathlib.Path, dst: pathlib.Path) -> None:
    img = Image.open(src).convert("RGB")
    # 高さを 1920 に合わせ、比率を保ったまま左右をアプリの背景色で埋める。
    # 上下を切り落とすとツールバーや操作バーが欠けてしまうため、切らずに余白で整える。
    scale = TARGET_H / img.height
    resized = img.resize((round(img.width * scale), TARGET_H), Image.LANCZOS)

    canvas = Image.new("RGB", (TARGET_W, TARGET_H), (18, 18, 20))
    canvas.paste(resized, ((TARGET_W - resized.width) // 2, 0))
    canvas.save(dst, format="PNG", optimize=True)
    print(f"{src.name} -> {dst.name} {canvas.size}")


def main() -> int:
    root = pathlib.Path(__file__).resolve().parents[1]
    out_dir = root / "store" / "screenshots-en"
    out_dir.mkdir(parents=True, exist_ok=True)
    for src_name, dst_name in SOURCES.items():
        src = root / "captures" / src_name
        if not src.exists():
            raise SystemExit(f"元画像が無い: {src}")
        convert(src, out_dir / dst_name)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
