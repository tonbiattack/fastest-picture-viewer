#!/usr/bin/env python3
"""Pictobi の画像読み込み計測ログを集計する (Issue #187)。

端末の logcat（タグ `FPV-Image`）、`dumpsys gfxinfo`、`dumpsys meminfo` を読み、
キャッシュの当たり方・表示までの時間・ジャンク率・PSS を JSON / CSV / Markdown に
まとめる。集計の実装は Kotlin 側 (`ImageLoadAggregator`) と独立させてあり、
両方の値が食い違えば判定のバグに気づける（`--cross-check` で差分を表示）。

使い方:

    # 1 回分のディレクトリ（logcat.txt / gfxinfo.txt / meminfo.txt を置く）
    python scripts/perf/aggregate.py --run-dir captures/perf/187/grid_warm \
        --out captures/perf/187/report.md --json captures/perf/187/result.json

    # 複数回をまとめて（ばらつきを見る）
    python scripts/perf/aggregate.py --run-dir captures/perf/187/* \
        --out captures/perf/187/report.md

    # logcat だけを直接渡す
    python scripts/perf/aggregate.py --logcat perf.logcat

個人情報は扱わない。ログには画像 ID・サイズ・所要時間しか出ていない前提で、
ファイル名や URI が混ざっていた場合は警告して捨てる。
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable, Sequence

TAG = "FPV-Image"

# logcat 1 行の例: `12-14 10:00:00.123  1234  5678 I FPV-Image: img surface=grid ...`
LOG_LINE = re.compile(r"FPV-Image\s*:\s*(?P<body>.*)$")

IMG_FIELDS = ("surface", "result", "total", "wait", "decode", "bytes", "id")
STATS_FIELDS = (
    "surface", "req", "mem", "disk", "src", "cancel", "err",
    "mem_rate", "disk_rate", "byte_rate",
    "p50", "p95", "p99", "dec_p50", "dec_p95", "wait_p95",
    "pf_done", "pf_used", "pf_rate", "pf_unused",
)
CACHE_FIELDS = ("mem", "mem_max", "disk", "disk_max")

# URI・ファイル名らしき文字列。ログに混ざっていたら捨てる
SUSPICIOUS = re.compile(r"(content://|file://|/storage/|\.jpg|\.jpeg|\.png|\.webp|\.heic|\.mp4)", re.I)


@dataclass
class ImageRecord:
    """1 件の読み込み。Kotlin 側の ImageLoadRecord に対応する"""

    surface: str
    result: str
    total_ms: int
    wait_ms: int
    decode_ms: int
    bytes_: int
    media_id: int


@dataclass
class StatsLine:
    """端末側が出力した集計行。ローカル集計との突き合わせに使う"""

    surface: str
    values: dict[str, float]


@dataclass
class GfxInfo:
    total_frames: int | None = None
    janky_frames: int | None = None
    jank_rate: float | None = None
    p50: int | None = None
    p90: int | None = None
    p95: int | None = None
    p99: int | None = None


@dataclass
class RunResult:
    """1 回の計測結果"""

    label: str
    records: list[ImageRecord] = field(default_factory=list)
    stats: list[StatsLine] = field(default_factory=list)
    cache: dict[str, int] = field(default_factory=dict)
    gfx: GfxInfo = field(default_factory=GfxInfo)
    pss_kb: int | None = None
    scenarios: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)


def _to_int(value: str, default: int = 0) -> int:
    try:
        return int(value)
    except (TypeError, ValueError):
        return default


def _to_float(value: str) -> float | None:
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _parse_key_values(body: str) -> dict[str, str]:
    return dict(re.findall(r"(\w+)=([^\s]+)", body))


def parse_logcat(text: str, label: str = "logcat") -> RunResult:
    """logcat のテキストを読み取る。個人情報らしき行は捨てて警告する"""

    run = RunResult(label=label)
    for line in text.splitlines():
        match = LOG_LINE.search(line)
        if not match:
            continue
        body = match.group("body").strip()
        if not body:
            continue
        if SUSPICIOUS.search(body):
            run.warnings.append("personal-data-like token in log line; dropped")
            continue
        if body.startswith("img "):
            fields = _parse_key_values(body)
            run.records.append(
                ImageRecord(
                    surface=fields.get("surface", "other"),
                    result=fields.get("result", "error"),
                    total_ms=_to_int(fields.get("total", "0")),
                    wait_ms=_to_int(fields.get("wait", "0")),
                    decode_ms=_to_int(fields.get("decode", "0")),
                    bytes_=_to_int(fields.get("bytes", "0")),
                    media_id=_to_int(fields.get("id", "-1"), -1),
                )
            )
        elif body.startswith("stats "):
            fields = _parse_key_values(body)
            run.stats.append(
                StatsLine(
                    surface=fields.get("surface", "all"),
                    values={k: v for k, v in fields.items() if k != "surface"},
                )
            )
        elif body.startswith("cache "):
            fields = _parse_key_values(body)
            run.cache = {k: _to_int(fields.get(k, "0")) for k in CACHE_FIELDS}
        elif body.startswith("scenario_begin "):
            name = _parse_key_values(body).get("name", "-")
            if name not in run.scenarios:
                run.scenarios.append(name)
        elif body.startswith("control ") and "ok=false" in body:
            run.warnings.append(f"control command failed: {body}")
    return run


def parse_gfxinfo(text: str) -> GfxInfo:
    """`dumpsys gfxinfo` の概要からジャンク率とパーセンタイルを取る"""

    info = GfxInfo()

    def grab(pattern: str) -> int | None:
        m = re.search(pattern, text)
        return int(m.group(1)) if m else None

    info.total_frames = grab(r"Total frames rendered:\s*(\d+)")
    info.janky_frames = grab(r"Janky frames:\s*(\d+)")
    rate = re.search(r"Janky frames:.*?\(([\d.]+)%\)", text)
    info.jank_rate = float(rate.group(1)) if rate else None
    info.p50 = grab(r"50th percentile:\s*(\d+)ms")
    info.p90 = grab(r"90th percentile:\s*(\d+)ms")
    info.p95 = grab(r"95th percentile:\s*(\d+)ms")
    info.p99 = grab(r"99th percentile:\s*(\d+)ms")
    return info


def parse_meminfo(text: str) -> int | None:
    """`dumpsys meminfo <pkg>` の TOTAL PSS (KB) を取る"""

    m = re.search(r"TOTAL PSS:\s*(\d+)", text)
    if m:
        return int(m.group(1))
    m = re.search(r"^\s*TOTAL\s+(\d+)", text, re.MULTILINE)
    return int(m.group(1)) if m else None


def percentile(values: Sequence[int], p: float) -> int | None:
    """最近法のパーセンタイル。Kotlin 側の BenchmarkStats.percentile と同じ定義

    位置は `ceil(p/100 * n) - 1`（0 始まり）。実測値に無い値を報告しないため補間しない。
    Kotlin 側と食い違うと、レポートと端末ログの数字が合わなくなる。
    """

    if not values:
        return None
    ordered = sorted(values)
    if len(ordered) == 1:
        return ordered[0]
    position = math.ceil(p / 100.0 * len(ordered))
    index = max(0, min(len(ordered) - 1, position - 1))
    return ordered[index]


def summarize(records: Iterable[ImageRecord]) -> dict[str, object]:
    """読み込み記録を集計する（Kotlin 側と独立した実装）"""

    items = list(records)
    completed = [r for r in items if r.result in ("mem", "disk", "source")]
    memory_hits = sum(1 for r in completed if r.result == "mem")
    disk_hits = sum(1 for r in completed if r.result == "disk")
    source_loads = sum(1 for r in completed if r.result == "source")
    cancelled = sum(1 for r in items if r.result == "cancel")
    errors = sum(1 for r in items if r.result == "error")
    cache_bytes = sum(r.bytes_ for r in completed if r.result in ("mem", "disk"))
    total_bytes = sum(r.bytes_ for r in completed)

    def rate(part: int, whole: int) -> float:
        return 0.0 if whole <= 0 else part * 100.0 / whole

    return {
        "requests": len(completed),
        "memory_hits": memory_hits,
        "disk_hits": disk_hits,
        "source_loads": source_loads,
        "cancelled": cancelled,
        "errors": errors,
        "memory_hit_rate": round(rate(memory_hits, len(completed)), 1),
        "disk_hit_rate": round(rate(disk_hits, len(completed)), 1),
        "byte_hit_rate": round(rate(cache_bytes, total_bytes), 1),
        "latency_p50_ms": percentile([r.total_ms for r in completed], 50),
        "latency_p95_ms": percentile([r.total_ms for r in completed], 95),
        "latency_p99_ms": percentile([r.total_ms for r in completed], 99),
        "decode_p50_ms": percentile([r.decode_ms for r in completed], 50),
        "decode_p95_ms": percentile([r.decode_ms for r in completed], 95),
        "wait_p95_ms": percentile([r.wait_ms for r in completed], 95),
        "prefetch_completed": sum(1 for r in completed if r.surface == "viewer_prefetch"),
    }


def summarize_by_surface(run: RunResult) -> dict[str, dict[str, object]]:
    """発生源ごと＋全体（all）の集計"""

    grouped: dict[str, list[ImageRecord]] = {}
    for record in run.records:
        grouped.setdefault(record.surface, []).append(record)
    result = {surface: summarize(records) for surface, records in sorted(grouped.items())}
    result["all"] = summarize(run.records)
    return result


def cross_check(run: RunResult, local: dict[str, dict[str, object]]) -> list[str]:
    """端末側の stats 行とローカル集計を突き合わせる。差が大きければ警告

    シナリオ終了時と dump 時の 2 回 stats が出るため、**発生源ごとに最後の行**
    だけを比べる（途中の行は読み込みが続いている最中の値で、比べても意味がない）。
    """

    problems: list[str] = []
    latest: dict[str, StatsLine] = {}
    for line in run.stats:
        latest[line.surface] = line
    for line in latest.values():
        target = local.get(line.surface)
        if target is None:
            continue
        device_req = _to_int(line.values.get("req", "-1"), -1)
        if device_req >= 0 and device_req != target["requests"]:
            problems.append(
                f"{line.surface}: req device={device_req} local={target['requests']}"
            )
        device_mem_rate = _to_float(line.values.get("mem_rate", ""))
        if device_mem_rate is not None and abs(device_mem_rate - float(target["memory_hit_rate"])) > 0.11:
            problems.append(
                f"{line.surface}: mem_rate device={device_mem_rate} local={target['memory_hit_rate']}"
            )
    return problems


def load_run_dir(path: Path) -> RunResult:
    """1 回分のディレクトリを読む。無いファイルは飛ばす"""

    logcat = path / "logcat.txt"
    text = logcat.read_text(encoding="utf-8", errors="replace") if logcat.exists() else ""
    run = parse_logcat(text, label=path.name)
    gfx = path / "gfxinfo.txt"
    if gfx.exists():
        run.gfx = parse_gfxinfo(gfx.read_text(encoding="utf-8", errors="replace"))
    mem = path / "meminfo.txt"
    if mem.exists():
        run.pss_kb = parse_meminfo(mem.read_text(encoding="utf-8", errors="replace"))
    if not logcat.exists():
        run.warnings.append("logcat.txt not found")
    return run


def _fmt(value: object, suffix: str = "") -> str:
    if value is None:
        return "-"
    if isinstance(value, float):
        return f"{value:.1f}{suffix}"
    return f"{value}{suffix}"


def build_markdown(runs: Sequence[RunResult]) -> str:
    """比較用の Markdown を組み立てる"""

    lines: list[str] = []
    lines.append("# 画像読み込みの計測結果 (Issue #187)")
    lines.append("")
    lines.append("`scripts/perf/aggregate.py` が logcat・gfxinfo・meminfo から生成した表。")
    lines.append("値の意味は `docs/benchmark.md` の「11. 画像読み込みの計測」を参照。")
    lines.append("")

    for run in runs:
        local = summarize_by_surface(run)
        lines.append(f"## {run.label}")
        lines.append("")
        if run.scenarios:
            lines.append(f"- シナリオ: {', '.join(run.scenarios)}")
        if run.gfx.total_frames is not None:
            lines.append(
                f"- ジャンク: {_fmt(run.gfx.janky_frames)} / {_fmt(run.gfx.total_frames)} フレーム"
                f"（{_fmt(run.gfx.jank_rate, '%')}）"
            )
        if run.pss_kb is not None:
            lines.append(f"- PSS: {run.pss_kb / 1024:.1f} MB")
        if run.cache:
            mem_max = run.cache.get("mem_max", 0)
            disk_max = run.cache.get("disk_max", 0)
            lines.append(
                f"- メモリキャッシュ: {run.cache.get('mem', 0) / 1048576:.1f} MB"
                f" / 上限 {mem_max / 1048576:.1f} MB"
            )
            lines.append(
                f"- ディスクキャッシュ: {run.cache.get('disk', 0) / 1048576:.1f} MB"
                f" / 上限 {disk_max / 1048576:.1f} MB"
            )
        for warning in run.warnings:
            lines.append(f"- **警告**: {warning}")
        lines.append("")
        lines.append(
            "| 発生源 | 件数 | メモリ | ディスク | 元データ | メモリ率 | バイト率 "
            "| P50 | P95 | P99 | デコードP50 | 先読み完了 |"
        )
        lines.append(
            "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"
        )
        for surface, summary in local.items():
            lines.append(
                "| {s} | {req} | {mem} | {disk} | {src} | {mem_rate} | {byte_rate} "
                "| {p50} | {p95} | {p99} | {dec} | {pf} |".format(
                    s=surface,
                    req=summary["requests"],
                    mem=summary["memory_hits"],
                    disk=summary["disk_hits"],
                    src=summary["source_loads"],
                    mem_rate=_fmt(summary["memory_hit_rate"], "%"),
                    byte_rate=_fmt(summary["byte_hit_rate"], "%"),
                    p50=_fmt(summary["latency_p50_ms"], "ms"),
                    p95=_fmt(summary["latency_p95_ms"], "ms"),
                    p99=_fmt(summary["latency_p99_ms"], "ms"),
                    dec=_fmt(summary["decode_p50_ms"], "ms"),
                    pf=summary["prefetch_completed"],
                )
            )
        lines.append("")

    lines.append("## 限界")
    lines.append("")
    lines.append("- メモリ/ディスクの判定は Coil のコールバックの組み合わせからの推定。")
    lines.append("- ディスクキャッシュの削除回数は Coil 2 が公開していないため取得できない。")
    lines.append("- バイトヒット率は元画像サイズで重み付けした推定値（キャッシュ実バイトではない）。")
    lines.append("- 未使用先読みは計測終了時点の残数で、あとで使われる可能性がある。")
    lines.append("")
    return "\n".join(lines)


def write_csv(runs: Sequence[RunResult], path: Path) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.writer(handle)
        writer.writerow(
            [
                "run", "surface", "requests", "memory_hits", "disk_hits", "source_loads",
                "cancelled", "errors", "memory_hit_rate", "disk_hit_rate", "byte_hit_rate",
                "latency_p50_ms", "latency_p95_ms", "latency_p99_ms",
                "decode_p50_ms", "decode_p95_ms", "wait_p95_ms",
                "prefetch_completed", "jank_rate", "pss_kb",
            ]
        )
        for run in runs:
            for surface, summary in summarize_by_surface(run).items():
                writer.writerow(
                    [
                        run.label, surface, summary["requests"], summary["memory_hits"],
                        summary["disk_hits"], summary["source_loads"], summary["cancelled"],
                        summary["errors"], summary["memory_hit_rate"], summary["disk_hit_rate"],
                        summary["byte_hit_rate"], summary["latency_p50_ms"],
                        summary["latency_p95_ms"], summary["latency_p99_ms"],
                        summary["decode_p50_ms"], summary["decode_p95_ms"],
                        summary["wait_p95_ms"], summary["prefetch_completed"],
                        run.gfx.jank_rate if run.gfx.jank_rate is not None else "",
                        run.pss_kb if run.pss_kb is not None else "",
                    ]
                )


def build_json(runs: Sequence[RunResult]) -> dict[str, object]:
    payload: dict[str, object] = {"tool": "scripts/perf/aggregate.py", "issue": 187, "runs": []}
    for run in runs:
        payload["runs"].append(
            {
                "label": run.label,
                "scenarios": run.scenarios,
                "surfaces": summarize_by_surface(run),
                "gfx": {
                    "total_frames": run.gfx.total_frames,
                    "janky_frames": run.gfx.janky_frames,
                    "jank_rate": run.gfx.jank_rate,
                    "p50": run.gfx.p50,
                    "p90": run.gfx.p90,
                    "p95": run.gfx.p95,
                    "p99": run.gfx.p99,
                },
                "pss_kb": run.pss_kb,
                "cache": run.cache,
                "device_stats": [
                    {"surface": line.surface, **line.values} for line in run.stats
                ],
                "warnings": run.warnings,
            }
        )
    return payload


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Pictobi 画像読み込み計測の集計 (Issue #187)")
    parser.add_argument("--run-dir", action="append", default=[], help="計測結果ディレクトリ（複数可）")
    parser.add_argument("--logcat", help="logcat ファイルを直接渡す（1 回分）")
    parser.add_argument("--label", default="run", help="--logcat のラベル")
    parser.add_argument("--out", help="Markdown の出力先")
    parser.add_argument("--json", dest="json_out", help="JSON の出力先")
    parser.add_argument("--csv", dest="csv_out", help="CSV の出力先")
    parser.add_argument("--cross-check", action="store_true", help="端末集計とローカル集計の差を表示")
    args = parser.parse_args(argv)

    runs: list[RunResult] = []
    for directory in args.run_dir:
        runs.append(load_run_dir(Path(directory)))
    if args.logcat:
        text = Path(args.logcat).read_text(encoding="utf-8", errors="replace")
        runs.append(parse_logcat(text, label=args.label))
    if not runs:
        parser.error("--run-dir か --logcat を指定してください")

    if args.cross_check:
        for run in runs:
            local = summarize_by_surface(run)
            for problem in cross_check(run, local):
                print(f"[cross-check] {run.label}: {problem}", file=sys.stderr)
            if not run.stats:
                print(f"[cross-check] {run.label}: device stats line not found", file=sys.stderr)

    markdown = build_markdown(runs)
    if args.out:
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(markdown, encoding="utf-8")
        print(f"wrote {out}")
    else:
        print(markdown)

    if args.json_out:
        out = Path(args.json_out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(build_json(runs), ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"wrote {out}")

    if args.csv_out:
        write_csv(runs, Path(args.csv_out))
        print(f"wrote {args.csv_out}")

    for run in runs:
        for warning in run.warnings:
            print(f"[warn] {run.label}: {warning}", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
