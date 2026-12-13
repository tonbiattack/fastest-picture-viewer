"""起動後に描画が落ち着くまでの時間を測る.

`am start -W` の TotalTime は「最初のフレームが出るまで」しか表さない。
一覧の中身が揃うまでの時間は別に測る必要がある。

`screencap` は Wi-Fi ADB では 1 枚数秒かかるため時系列解析に使えない。
そこで軽量な `dumpsys gfxinfo` の "Total frames rendered" を 50ms 間隔で読み、
フレーム数が最後に増えた時刻を「描画が落ち着いた時刻」とみなす。

使い方:
  python compare_frames.py --serial <serial> --app pictobi --runs 3
"""
from __future__ import annotations

import argparse
import re
import statistics
import subprocess
import threading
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


def total_frames(serial: str, pkg: str) -> int | None:
    out = adb(serial, "shell", f"dumpsys gfxinfo {pkg}")
    m = re.search(r"Total frames rendered:\s*(\d+)", out)
    return int(m.group(1)) if m else None


def run_once(serial: str, pkg: str, act: str, mode: str, duration: float) -> dict:
    adb(serial, "shell", "input keyevent KEYCODE_HOME")
    time.sleep(1.0)
    if mode == "cold":
        adb(serial, "shell", f"am force-stop {pkg}")
        time.sleep(3.0)
    adb(serial, "shell", f"dumpsys gfxinfo {pkg} reset")

    start_out: dict[str, str] = {}

    def start_app() -> None:
        start_out["text"] = adb(serial, "shell", f"am start -W -n {act}")

    t0 = time.time()
    # 起動コマンドはブロックするので別スレッドで投げ、その間フレーム数を読む
    th = threading.Thread(target=start_app)
    th.start()

    samples: list[tuple[float, int]] = []
    while time.time() - t0 < duration:
        n = total_frames(serial, pkg)
        t = time.time() - t0
        if n is not None:
            samples.append((t, n))
        time.sleep(0.05)
    th.join(timeout=10)

    total_ms = None
    m = re.search(r"TotalTime:\s*(\d+)", start_out.get("text", ""))
    if m:
        total_ms = int(m.group(1))

    # フレーム数が最後に増えた時刻 = 描画が止まった時刻
    last_increase = None
    for i in range(1, len(samples)):
        if samples[i][1] > samples[i - 1][1]:
            last_increase = samples[i][0]

    # 起動直後の fps（最初の 2 秒間）
    fps = None
    early = [(t, n) for t, n in samples if t <= 2.0]
    if len(early) >= 2 and early[-1][1] > early[0][1]:
        fps = (early[-1][1] - early[0][1]) / (early[-1][0] - early[0][0])

    return {"total_ms": total_ms, "settle": last_increase, "fps_2s": fps,
            "frames_total": samples[-1][1] if samples else None}


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--serial", required=True)
    ap.add_argument("--app", required=True, choices=sorted(APPS))
    ap.add_argument("--mode", default="cold", choices=["cold", "warm"])
    ap.add_argument("--runs", type=int, default=3)
    ap.add_argument("--duration", type=float, default=10.0)
    args = ap.parse_args()

    pkg, act = APPS[args.app]
    results = []
    for run in range(1, args.runs + 1):
        r = run_once(args.serial, pkg, act, args.mode, args.duration)
        results.append(r)
        print(f"run {run}: firstFrame(TotalTime)={r['total_ms']} ms  "
              f"描画終了={None if r['settle'] is None else round(r['settle'], 2)} s  "
              f"fps(2s)={None if r['fps_2s'] is None else round(r['fps_2s'], 1)}  "
              f"frames={r['frames_total']}")
        time.sleep(1.5)

    def med(key: str) -> str:
        vals = [r[key] for r in results if r[key] is not None]
        return f"{statistics.median(vals):.2f}" if vals else "n/a"

    print()
    print(f"{args.app} ({args.mode}) 中央値: 初回フレーム={med('total_ms')} ms  "
          f"描画終了={med('settle')} s  fps={med('fps_2s')}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
