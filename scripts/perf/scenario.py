#!/usr/bin/env python3
"""計測シナリオの再生計画を作る (Issue #187)。

シナリオは「画面サイズに対する割合」で定義し、実行時に px へ変換する。
端末を変えても同じ手順を再現できるようにするため、座標を直書きしない。

計画（adb コマンドの列）を作る部分と実行する部分を分けてあるので、
計画は adb 無しで単体テストできる（`test_scenario.py`）。

使い方:

    # 計画だけ表示（端末不要）
    python scripts/perf/scenario.py --scenario grid_fast_scroll --size 1080x2400 --dry-run

    # 実機で実行（計測用ビルドが前面に出ている前提）
    python scripts/perf/scenario.py --scenario grid_fast_scroll --serial 6ad7aa65 --execute
"""

from __future__ import annotations

import argparse
import random
import subprocess
import sys
import time
from dataclasses import dataclass
from typing import Sequence

# 画面サイズに対する割合で書いた操作。値は OPPO Reno13 A (1080x2400) で調整した
# もので、他の端末では見た目が変わりうる（docs/benchmark.md に明記）。
SCENARIOS: dict[str, list[dict]] = {
    # フォルダ一覧を上下に速くスクロールする
    "folder_list_scroll": [
        {"type": "swipe", "from": (0.5, 0.75), "to": (0.5, 0.25), "ms": 120},
        {"type": "wait", "ms": 250},
        {"type": "swipe", "from": (0.5, 0.25), "to": (0.5, 0.75), "ms": 120},
        {"type": "wait", "ms": 250},
    ],
    # グリッドを下方向へ速くスクロールする（ジャンクの主対象）
    "grid_fast_scroll": [
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 110},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 110},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 110},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 110},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 110},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 110},
        {"type": "wait", "ms": 400},
    ],
    # グリッドを下へスクロールしてから上へ戻す。
    # 1 度読んだ画像をもう一度読むので、メモリキャッシュのヒット率を測れる
    "grid_roundtrip": [
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 150},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 150},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.78), "to": (0.5, 0.22), "ms": 150},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.22), "to": (0.5, 0.78), "ms": 150},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.22), "to": (0.5, 0.78), "ms": 150},
        {"type": "wait", "ms": 400},
        {"type": "swipe", "from": (0.5, 0.22), "to": (0.5, 0.78), "ms": 150},
        {"type": "wait", "ms": 400},
    ],
    # グリッドをゆっくりスクロールする（デコードが間に合う条件）
    "grid_slow_scroll": [
        {"type": "swipe", "from": (0.5, 0.70), "to": (0.5, 0.30), "ms": 700},
        {"type": "wait", "ms": 500},
        {"type": "swipe", "from": (0.5, 0.70), "to": (0.5, 0.30), "ms": 700},
        {"type": "wait", "ms": 500},
    ],
    # ビューアを順方向にめくる（先読みが効く条件）
    "viewer_sequential": [
        {"type": "tap", "at": (0.17, 0.32)},
        {"type": "wait", "ms": 1200},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 900},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 900},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 900},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 900},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 900},
    ],
    # ビューアを往復する（メモリに残っている画像へ戻る）
    "viewer_roundtrip": [
        {"type": "tap", "at": (0.17, 0.32)},
        {"type": "wait", "ms": 1200},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 800},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 160},
        {"type": "wait", "ms": 800},
        {"type": "swipe", "from": (0.15, 0.5), "to": (0.85, 0.5), "ms": 160},
        {"type": "wait", "ms": 800},
        {"type": "swipe", "from": (0.15, 0.5), "to": (0.85, 0.5), "ms": 160},
        {"type": "wait", "ms": 800},
    ],
    # 離れた位置へ飛ぶ（先読みが届かない条件）
    "viewer_random_jump": [
        {"type": "tap", "at": (0.17, 0.32)},
        {"type": "wait", "ms": 1200},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 120},
        {"type": "wait", "ms": 300},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 120},
        {"type": "wait", "ms": 300},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 120},
        {"type": "wait", "ms": 300},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 120},
        {"type": "wait", "ms": 300},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 120},
        {"type": "wait", "ms": 300},
        {"type": "swipe", "from": (0.85, 0.5), "to": (0.15, 0.5), "ms": 120},
        {"type": "wait", "ms": 300},
    ],
    # フォルダを切り替える（フォルダ一覧のサムネイル＋グリッドの初回表示）
    "folder_switch": [
        {"type": "tap", "at": (0.25, 0.30)},
        {"type": "wait", "ms": 1500},
        {"type": "key", "key": 4},  # BACK
        {"type": "wait", "ms": 800},
        {"type": "tap", "at": (0.75, 0.30)},
        {"type": "wait", "ms": 1500},
        {"type": "key", "key": 4},
        {"type": "wait", "ms": 800},
    ],
}

# 長時間閲覧: 順次めくりを繰り返す
LONG_VIEW_LOOP = "viewer_sequential"


@dataclass(frozen=True)
class Action:
    """解決済みの操作。座標は px"""

    kind: str
    values: tuple[int, ...]

    def to_adb(self) -> str:
        if self.kind == "swipe":
            x1, y1, x2, y2, ms = self.values
            return f"input swipe {x1} {y1} {x2} {y2} {ms}"
        if self.kind == "tap":
            x, y = self.values
            return f"input tap {x} {y}"
        if self.kind == "key":
            return f"input keyevent {self.values[0]}"
        raise ValueError(f"unknown action kind: {self.kind}")


def parse_size(text: str) -> tuple[int, int]:
    """`1080x2400` を (1080, 2400) にする"""

    parts = text.lower().split("x")
    if len(parts) != 2:
        raise ValueError(f"size must be WIDTHxHEIGHT: {text}")
    width, height = int(parts[0]), int(parts[1])
    if width <= 0 or height <= 0:
        raise ValueError(f"size must be positive: {text}")
    return width, height


def _px(value: float, total: int) -> int:
    """割合を px にする。端は画面内に収める"""

    return max(0, min(total - 1, int(round(value * total))))


def plan(name: str, width: int, height: int, repeat: int = 1, seed: int = 187) -> list[Action]:
    """シナリオを px の操作列にする。

    [repeat] はシナリオ全体の繰り返し回数（長時間閲覧に使う）。
    乱数を使うシナリオは [seed] で再現できる。
    """

    if name not in SCENARIOS:
        raise KeyError(f"unknown scenario: {name} (known: {', '.join(sorted(SCENARIOS))})")
    if repeat < 1:
        raise ValueError("repeat must be >= 1")

    actions: list[Action] = []
    for _ in range(repeat):
        for step in SCENARIOS[name]:
            kind = step["type"]
            if kind == "swipe":
                x1, y1 = step["from"]
                x2, y2 = step["to"]
                actions.append(
                    Action(
                        "swipe",
                        (
                            _px(x1, width),
                            _px(y1, height),
                            _px(x2, width),
                            _px(y2, height),
                            int(step.get("ms", 150)),
                        ),
                    )
                )
            elif kind == "tap":
                x, y = step["at"]
                actions.append(Action("tap", (_px(x, width), _px(y, height))))
            elif kind == "key":
                actions.append(Action("key", (int(step["key"]),)))
            elif kind == "wait":
                # 待ちは呼び出し側が扱う。計画には残さない（コマンドではない）
                continue
            else:
                raise ValueError(f"unknown step type: {kind}")
    return actions


def waits(name: str, repeat: int = 1) -> list[int]:
    """シナリオの待ち時間（ms）を順に返す。実行側が sleep に使う"""

    if name not in SCENARIOS:
        raise KeyError(f"unknown scenario: {name}")
    values: list[int] = []
    for _ in range(repeat):
        for step in SCENARIOS[name]:
            if step["type"] == "wait":
                values.append(int(step["ms"]))
    return values


def run(serial: str, actions: Sequence[Action], waits_ms: Sequence[int], dry_run: bool) -> None:
    """adb で操作を再生する。待ちはコマンドの後に挟む"""

    wait_index = 0
    for action in actions:
        command = action.to_adb()
        if dry_run:
            print(f"adb -s {serial} shell {command}")
        else:
            subprocess.run(
                ["adb", "-s", serial, "shell", *command.split()],
                check=False,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
        # スワイプの直後だけ待つ（シナリオの wait はスワイプ/タップの後に来る想定）
        if wait_index < len(waits_ms):
            delay_ms = waits_ms[wait_index]
            if action.kind in ("swipe", "tap", "key"):
                wait_index += 1
                if not dry_run:
                    time.sleep(delay_ms / 1000.0)


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="計測シナリオの再生 (Issue #187)")
    parser.add_argument("--scenario", required=True, help="シナリオ名")
    parser.add_argument("--serial", default="", help="adb のシリアル（--execute で必要）")
    parser.add_argument("--size", help="画面サイズ WIDTHxHEIGHT（--dry-run で必要）")
    parser.add_argument("--repeat", type=int, default=1, help="シナリオの繰り返し回数")
    parser.add_argument("--dry-run", action="store_true", help="adb コマンドを表示するだけ")
    parser.add_argument("--execute", action="store_true", help="実機で再生する")
    args = parser.parse_args(argv)

    if args.scenario == "list":
        for name in sorted(SCENARIOS):
            print(name)
        return 0

    if args.execute:
        if not args.serial:
            parser.error("--execute には --serial が必要です")
        size_text = args.size
        if not size_text:
            result = subprocess.run(
                ["adb", "-s", args.serial, "shell", "wm", "size"],
                capture_output=True,
                text=True,
                check=False,
            )
            # 例: "Physical size: 1080x2400"
            size_text = result.stdout.strip().splitlines()[-1].split(":")[-1].strip()
        width, height = parse_size(size_text)
        actions = plan(args.scenario, width, height, repeat=args.repeat)
        waits_ms = waits(args.scenario, repeat=args.repeat)
        run(args.serial, actions, waits_ms, dry_run=False)
        print(f"played {args.scenario} ({len(actions)} actions) on {args.serial} {width}x{height}")
        return 0

    if not args.size:
        parser.error("--dry-run には --size が必要です")
    width, height = parse_size(args.size)
    actions = plan(args.scenario, width, height, repeat=args.repeat)
    waits_ms = waits(args.scenario, repeat=args.repeat)
    run(args.serial or "<serial>", actions, waits_ms, dry_run=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

