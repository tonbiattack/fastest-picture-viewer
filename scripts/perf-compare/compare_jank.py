"""スクロール中のジャンク統計（dumpsys gfxinfo）を比較計測する.

`dumpsys gfxinfo` をリセットしてから一定回数スワイプし、その間のフレーム時間を集計する。
ジャンク率は「1 フレームの描画が 2 フレーム分（約 16ms）を超えた割合」として
`Janky frames / Total frames rendered` から計算する。

使い方:
  # 一覧をそのままスクロールする
  python compare_jank.py --serial <serial> --app oppo --swipes 10

  # 起動後にフォルダを開いてからスクロールする
  python compare_jank.py --serial <serial> --app pictobi --tap 516,940 --after-tap 6
"""
from __future__ import annotations

import argparse
import re
import subprocess
import time

APPS = {
    "pictobi": ("com.tonbiattack.fastestpictureviewer",
                "com.tonbiattack.fastestpictureviewer/.MainActivity"),
    "gphotos": ("com.google.android.apps.photos",
                "com.google.android.apps.photos/.home.HomeActivity"),
    "oppo": ("com.coloros.gallery3d", "com.coloros.gallery3d/.app.MainActivity"),
}


def adb(serial: str, *args: str, timeout: float = 30.0) -> str:
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True,
                          timeout=timeout).stdout


def parse(out: str) -> dict[str, float]:
    """gfxinfo の出力から必要な数値だけを取り出す."""
    res: dict[str, float] = {}
    for key, pat in (("total", r"Total frames rendered:\s*(\d+)"),
                     ("janky", r"Janky frames:\s*(\d+)"),
                     ("p50", r"50th percentile:\s*(\d+)ms"),
                     ("p90", r"90th percentile:\s*(\d+)ms"),
                     ("p95", r"95th percentile:\s*(\d+)ms"),
                     ("p99", r"99th percentile:\s*(\d+)ms"),
                     ("slow_ui", r"Number Slow UI thread:\s*(\d+)"),
                     ("slow_bitmap", r"Number Slow bitmap uploads:\s*(\d+)"),
                     ("slow_draw", r"Number Slow issue draw commands:\s*(\d+)")):
        m = re.search(pat, out)
        if m:
            res[key] = float(m.group(1))
    return res


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--serial", required=True)
    ap.add_argument("--app", required=True, choices=sorted(APPS))
    ap.add_argument("--swipes", type=int, default=10)
    ap.add_argument("--warmup", type=float, default=8.0, help="起動後に待つ秒数")
    ap.add_argument("--gesture", default="up", choices=["up", "down"])
    ap.add_argument("--tap", default=None, help="起動後にタップする座標 x,y（フォルダを開く等）")
    ap.add_argument("--pre-scroll", type=int, default=0,
                    help="タップ前にフォルダ一覧をスクロールする回数（大きいフォルダを開くため）")
    ap.add_argument("--after-tap", type=float, default=5.0, help="タップ後に待つ秒数")
    args = ap.parse_args()

    pkg, act = APPS[args.app]
    adb(args.serial, "shell", f"am force-stop {pkg}")
    time.sleep(2)
    adb(args.serial, "shell", f"am start -n {act}")
    time.sleep(args.warmup)
    for _ in range(args.pre_scroll):
        adb(args.serial, "shell", "input swipe 540 1800 540 600 250")
        time.sleep(0.4)
    if args.tap:
        x, y = args.tap.split(",")
        adb(args.serial, "shell", f"input tap {x} {y}")
        time.sleep(args.after_tap)
    adb(args.serial, "shell", f"dumpsys gfxinfo {pkg} reset")
    time.sleep(0.5)

    y0, y1 = (1900, 600) if args.gesture == "up" else (600, 1900)
    for _ in range(args.swipes):
        adb(args.serial, "shell", f"input swipe 540 {y0} 540 {y1} 120")
        time.sleep(0.45)
    time.sleep(1.0)

    stats = parse(adb(args.serial, "shell", f"dumpsys gfxinfo {pkg}"))
    total = stats.get("total", 0.0)
    janky = stats.get("janky", 0.0)
    # 「Janky frames (x%)」の表記は OS によって揺れるので、件数から計算する
    pct = (janky / total * 100.0) if total else 0.0

    print(f"{args.app} scroll ({args.gesture}, {args.swipes} swipes)")
    print(f"  総フレーム {total:.0f} / ジャンク {janky:.0f} ({pct:.1f}%)")
    print(f"  p50 {stats.get('p50', 0):.0f}ms  p90 {stats.get('p90', 0):.0f}ms  "
          f"p95 {stats.get('p95', 0):.0f}ms  p99 {stats.get('p99', 0):.0f}ms")
    print(f"  slowUI {stats.get('slow_ui', 0):.0f}  slowBitmap {stats.get('slow_bitmap', 0):.0f}  "
          f"slowDraw {stats.get('slow_draw', 0):.0f}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

