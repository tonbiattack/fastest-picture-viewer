"""画像をタップしてから描画が落ち着くまでの時間を比較計測する.

サムネイルをタップしたあと、`dumpsys gfxinfo` の "Total frames rendered" が
増えなくなるまでの時間を「描画終了」として測る。

Google フォトのようにサムネイルの位置が固定でないアプリは、
uiautomator dump から写真要素の座標を拾ってタップする。

使い方:
  python compare_open.py --serial <serial> --app pictobi --runs 3
"""
from __future__ import annotations

import argparse
import re
import statistics
import subprocess
import time

APPS = {
    # (package, activity, 起動後ウォームアップ秒, IMAGE_TAP の座標)
    "pictobi": ("com.tonbiattack.fastestpictureviewer",
                "com.tonbiattack.fastestpictureviewer/.MainActivity", 6.0, (170, 482)),
    "gphotos": ("com.google.android.apps.photos",
                "com.google.android.apps.photos/.home.HomeActivity", 8.0, None),
    "oppo": ("com.coloros.gallery3d", "com.coloros.gallery3d/.app.MainActivity", 13.0, (107, 575)),
}


def adb(serial: str, *args: str, timeout: float = 60.0) -> str:
    return subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True,
                          timeout=timeout).stdout


def frames(serial: str, pkg: str) -> int | None:
    out = adb(serial, "shell", f"dumpsys gfxinfo {pkg}")
    m = re.search(r"Total frames rendered:\s*(\d+)", out)
    return int(m.group(1)) if m else None


def dismiss_storage_dialog(serial: str) -> None:
    """Google フォトが出す「空き容量不足」ダイアログを「後で」で閉じる."""
    adb(serial, "shell", "uiautomator dump /data/local/tmp/bench.xml")
    out = adb(serial, "shell", "cat /data/local/tmp/bench.xml")
    m = re.search(r'text="後で"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', out)
    if m:
        x1, y1, x2, y2 = (int(v) for v in m.groups())
        adb(serial, "shell", f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
        time.sleep(1.5)


def find_thumb(serial: str) -> tuple[int, int] | None:
    """Google フォトのグリッドから写真サムネイルの中心座標を1つ返す.

    上部は「思い出」の横スクロールなので避け、画面上部以外の要素を選ぶ。
    """
    adb(serial, "shell", "uiautomator dump /data/local/tmp/bench.xml")
    out = adb(serial, "shell", "cat /data/local/tmp/bench.xml")
    pat = r'content-desc="[^"]*に撮影した写真"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
    for m in re.finditer(pat, out):
        x1, y1, x2, y2 = (int(v) for v in m.groups())
        if y1 >= 900:
            return ((x1 + x2) // 2, (y1 + y2) // 2)
    return None


def run_once(serial: str, app: str) -> dict:
    pkg, act, warmup, tap = APPS[app]
    adb(serial, "shell", f"am force-stop {pkg}")
    time.sleep(2)
    adb(serial, "shell", f"am start -n {act}")
    time.sleep(warmup)
    adb(serial, "shell", f"dumpsys gfxinfo {pkg} reset")
    time.sleep(0.3)

    base = frames(serial, pkg)
    if tap is None:
        dismiss_storage_dialog(serial)
        tap = find_thumb(serial)
        if tap is None:
            raise RuntimeError("写真サムネイルの座標が取得できませんでした")
        print(f"  タップ座標: {tap}")
    x, y = tap

    t0 = time.time()
    adb(serial, "shell", f"input tap {x} {y}")
    latest = base
    last_change = None
    first_change = None
    while time.time() - t0 < 8.0:
        n = frames(serial, pkg)
        t = time.time() - t0
        if n is not None and latest is not None and n > latest:
            if first_change is None:
                first_change = t
            last_change = t
            latest = n
        time.sleep(0.05)
    return {"first_frame": first_change, "settle": last_change}


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--serial", required=True)
    ap.add_argument("--app", required=True, choices=sorted(APPS))
    ap.add_argument("--runs", type=int, default=3)
    args = ap.parse_args()

    rows = []
    for run in range(1, args.runs + 1):
        r = run_once(args.serial, args.app)
        rows.append(r)
        print(f"run {run}: 最初の描画={None if r['first_frame'] is None else round(r['first_frame'], 2)} s  "
              f"描画終了={None if r['settle'] is None else round(r['settle'], 2)} s")
        time.sleep(1.0)

    def med(key: str) -> str:
        vals = [r[key] for r in rows if r[key] is not None]
        return f"{statistics.median(vals):.2f}" if vals else "n/a"

    print()
    print(f"{args.app} 画像オープン 中央値: 最初の描画={med('first_frame')} s  "
          f"描画終了={med('settle')} s")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
