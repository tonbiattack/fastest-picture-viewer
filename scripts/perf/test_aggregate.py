#!/usr/bin/env python3
"""`scripts/perf/aggregate.py` のテスト (Issue #187)。

集計の数字を間違えると「キャッシュが効いていない」と誤判断するため、
パース・率・パーセンタイル・端末集計との突き合わせを固定する。

実行:

    python -m unittest discover -s scripts/perf -p "test_*.py"
"""

from __future__ import annotations

import json
import tempfile
import unittest
from pathlib import Path

import aggregate


LOGCAT = """\
12-14 10:00:00.000  1000  1000 I FPV-Image: scenario_begin name=grid_scroll
12-14 10:00:00.100  1000  1000 I FPV-Image: img surface=grid result=mem total=8 wait=0 decode=0 bytes=100 id=1
12-14 10:00:00.200  1000  1000 I FPV-Image: img surface=grid result=mem total=12 wait=0 decode=0 bytes=300 id=2
12-14 10:00:00.300  1000  1000 I FPV-Image: img surface=grid result=disk total=40 wait=2 decode=35 bytes=200 id=3
12-14 10:00:00.400  1000  1000 I FPV-Image: img surface=grid result=source total=90 wait=10 decode=70 bytes=400 id=4
12-14 10:00:00.500  1000  1000 I FPV-Image: img surface=viewer_prefetch result=source total=60 wait=1 decode=50 bytes=1000 id=5
12-14 10:00:00.600  1000  1000 I FPV-Image: img surface=viewer_prefetch result=cancel total=15 wait=0 decode=0 bytes=1000 id=6
12-14 10:00:00.700  1000  1000 I FPV-Image: cache mem=1048576 mem_max=8388608 disk=2097152 disk_max=5033164
12-14 10:00:00.800  1000  1000 I FPV-Image: stats surface=grid req=4 mem=2 disk=1 src=1 cancel=0 err=0 mem_rate=50.0 disk_rate=25.0 byte_rate=60.0 p50=12 p95=90 p99=90 dec_p50=35 dec_p95=70 wait_p95=10 pf_done=0 pf_used=0 pf_rate=-1 pf_unused=0
12-14 10:00:00.900  1000  1000 I FPV-Image: stats surface=all req=5 mem=2 disk=1 src=2 cancel=1 err=0 mem_rate=40.0 disk_rate=20.0 byte_rate=30.0 p50=40 p95=90 p99=90 dec_p50=35 dec_p95=70 wait_p95=10 pf_done=1 pf_used=0 pf_rate=0.0 pf_unused=1
12-14 10:00:01.000  1000  1000 I FPV-Image: scenario_end name=grid_scroll ms=1000
12-14 10:00:01.100  1000  1000 I FPV-Image: control cmd=begin scenario=grid_scroll ok=true
"""

GFXINFO = """\
** Graphics info for pid 1234 [com.tonbiattack.fastestpictureviewer.perf] **

Total frames rendered: 1000
Janky frames: 35 (3.50%)
Janky frames (legacy): 35 (3.50%)
50th percentile: 9ms
90th percentile: 12ms
95th percentile: 18ms
99th percentile: 40ms
"""

MEMINFO = """\
** MEMINFO in pid 1234 [com.tonbiattack.fastestpictureviewer.perf] **
                   Pss  Private  Private  SwapPss      Heap     Heap     Heap
                 Total    Dirty    Clean    Dirty      Size    Alloc     Free
                ------   ------   ------   ------   ------   ------   ------
  Native Heap     1234     1200        0        0     8192     4096     4095
  Dalvik Heap     2345     2300       45        0     4096     3000     1096
        TOTAL    12345     11000     1200        0    16384     9000     7384

 TOTAL PSS:  12345            TOTAL RSS:   45678       TOTAL SWAP PSS:      0
"""


class ParseLogcatTest(unittest.TestCase):
    def test_parses_images_stats_cache_and_scenarios(self):
        run = aggregate.parse_logcat(LOGCAT, label="grid_warm")
        self.assertEqual(6, len(run.records))
        self.assertEqual(["grid_scroll"], run.scenarios)
        self.assertEqual(2, len(run.stats))
        self.assertEqual(8388608, run.cache["mem_max"])
        self.assertEqual("disk", run.records[2].result)
        self.assertEqual(35, run.records[2].decode_ms)

    def test_drops_personal_data_like_lines(self):
        text = (
            "12-14 10:00:00.000  1 1 I FPV-Image: img surface=grid result=mem total=1 wait=0 "
            "decode=0 bytes=1 id=1 file=content://media/external/images/1.jpg\n"
        )
        run = aggregate.parse_logcat(text)
        self.assertEqual([], run.records)
        self.assertTrue(run.warnings)

    def test_reports_failed_control_command(self):
        text = "12-14 10:00:00.000  1 1 I FPV-Image: control cmd=begin scenario=x ok=false reason=unknown_command\n"
        run = aggregate.parse_logcat(text)
        self.assertTrue(any("control command failed" in w for w in run.warnings))

    def test_ignores_unrelated_lines(self):
        text = "12-14 10:00:00.000  1 1 I OtherTag: img surface=grid result=mem total=1\n"
        self.assertEqual([], aggregate.parse_logcat(text).records)


class PercentileTest(unittest.TestCase):
    """Kotlin の BenchmarkStats.percentile と同じ結果になること"""

    def test_matches_kotlin_nearest_rank(self):
        values = list(range(10, 110, 10))  # 10..100
        self.assertEqual(50, aggregate.percentile(values, 50.0))
        self.assertEqual(100, aggregate.percentile(values, 95.0))
        self.assertEqual(100, aggregate.percentile(values, 99.0))

    def test_even_count_p50_takes_lower_middle(self):
        self.assertEqual(20, aggregate.percentile([10, 20, 30, 40], 50.0))

    def test_single_and_empty(self):
        self.assertEqual(7, aggregate.percentile([7], 99.0))
        self.assertIsNone(aggregate.percentile([], 50.0))


class SummarizeTest(unittest.TestCase):
    def setUp(self):
        self.run = aggregate.parse_logcat(LOGCAT, label="grid_warm")

    def test_rates_and_counts(self):
        summary = aggregate.summarize_by_surface(self.run)["grid"]
        self.assertEqual(4, summary["requests"])
        self.assertEqual(2, summary["memory_hits"])
        self.assertEqual(1, summary["disk_hits"])
        self.assertEqual(1, summary["source_loads"])
        self.assertEqual(50.0, summary["memory_hit_rate"])
        self.assertEqual(25.0, summary["disk_hit_rate"])
        # キャッシュから返った 600 バイト / 完了 1000 バイト
        self.assertEqual(60.0, summary["byte_hit_rate"])
        self.assertEqual(12, summary["latency_p50_ms"])
        self.assertEqual(90, summary["latency_p99_ms"])

    def test_cancelled_not_counted_as_completed(self):
        summary = aggregate.summarize_by_surface(self.run)["viewer_prefetch"]
        self.assertEqual(1, summary["requests"])
        self.assertEqual(1, summary["cancelled"])
        self.assertEqual(1, summary["prefetch_completed"])

    def test_all_bucket_comes_last_and_includes_everything(self):
        by_surface = aggregate.summarize_by_surface(self.run)
        self.assertEqual(["grid", "viewer_prefetch", "all"], list(by_surface.keys()))
        self.assertEqual(5, by_surface["all"]["requests"])

    def test_cross_check_matches_device_stats(self):
        local = aggregate.summarize_by_surface(self.run)
        self.assertEqual([], aggregate.cross_check(self.run, local))

    def test_cross_check_uses_last_stats_line_per_surface(self):
        # シナリオ終了時と dump 時の 2 回 stats が出る。最後の行だけを比べる
        text = (
            "12-14 10:00:00.000 1 1 I FPV-Image: img surface=grid result=mem total=1 wait=0 decode=0 bytes=1 id=1\n"
            "12-14 10:00:00.100 1 1 I FPV-Image: stats surface=grid req=0 mem=0 disk=0 src=0 cancel=0 err=0 "
            "mem_rate=0.0 disk_rate=0.0 byte_rate=0.0 p50=-1 p95=-1 p99=-1 dec_p50=-1 dec_p95=-1 wait_p95=-1 "
            "pf_done=0 pf_used=0 pf_rate=-1 pf_unused=0\n"
            "12-14 10:00:00.200 1 1 I FPV-Image: stats surface=grid req=1 mem=1 disk=0 src=0 cancel=0 err=0 "
            "mem_rate=100.0 disk_rate=0.0 byte_rate=100.0 p50=1 p95=1 p99=1 dec_p50=0 dec_p95=0 wait_p95=0 "
            "pf_done=0 pf_used=0 pf_rate=-1 pf_unused=0\n"
        )
        run = aggregate.parse_logcat(text)
        self.assertEqual([], aggregate.cross_check(run, aggregate.summarize_by_surface(run)))
    def test_cross_check_detects_mismatch(self):
        run = aggregate.parse_logcat(
            "12-14 10:00:00.000 1 1 I FPV-Image: stats surface=all req=99 mem=0 "
            "disk=0 src=0 cancel=0 err=0 mem_rate=0.0 disk_rate=0.0 byte_rate=0.0 "
            "p50=-1 p95=-1 p99=-1 dec_p50=-1 dec_p95=-1 wait_p95=-1 "
            "pf_done=0 pf_used=0 pf_rate=-1 pf_unused=0\n"
        )
        problems = aggregate.cross_check(run, aggregate.summarize_by_surface(run))
        self.assertTrue(any("req device=99" in p for p in problems))


class DeviceDumpTest(unittest.TestCase):
    def test_parses_gfxinfo(self):
        gfx = aggregate.parse_gfxinfo(GFXINFO)
        self.assertEqual(1000, gfx.total_frames)
        self.assertEqual(35, gfx.janky_frames)
        self.assertEqual(3.5, gfx.jank_rate)
        self.assertEqual(9, gfx.p50)
        self.assertEqual(40, gfx.p99)

    def test_parses_meminfo(self):
        self.assertEqual(12345, aggregate.parse_meminfo(MEMINFO))

    def test_missing_values_are_none(self):
        gfx = aggregate.parse_gfxinfo("nothing here")
        self.assertIsNone(gfx.total_frames)
        self.assertIsNone(aggregate.parse_meminfo("nothing here"))


class RunDirTest(unittest.TestCase):
    def test_loads_directory_and_warns_when_logcat_missing(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp) / "grid_warm"
            directory.mkdir()
            (directory / "gfxinfo.txt").write_text(GFXINFO, encoding="utf-8")
            (directory / "meminfo.txt").write_text(MEMINFO, encoding="utf-8")
            run = aggregate.load_run_dir(directory)
            self.assertEqual("grid_warm", run.label)
            self.assertEqual(3.5, run.gfx.jank_rate)
            self.assertEqual(12345, run.pss_kb)
            self.assertTrue(run.warnings)


class OutputTest(unittest.TestCase):
    def setUp(self):
        self.runs = [aggregate.parse_logcat(LOGCAT, label="grid_warm")]

    def test_markdown_contains_table_and_limits(self):
        markdown = aggregate.build_markdown(self.runs)
        self.assertIn("## grid_warm", markdown)
        self.assertIn("| 発生源 |", markdown)
        self.assertIn("| grid | 4 |", markdown)
        self.assertIn("## 限界", markdown)

    def test_json_and_csv_round_trip(self):
        with tempfile.TemporaryDirectory() as tmp:
            payload = aggregate.build_json(self.runs)
            text = json.dumps(payload, ensure_ascii=False)
            self.assertIn("memory_hit_rate", text)
            self.assertEqual(1, len(payload["runs"]))

            csv_path = Path(tmp) / "out.csv"
            aggregate.write_csv(self.runs, csv_path)
            lines = csv_path.read_text(encoding="utf-8").splitlines()
            self.assertEqual("run,surface,requests,", lines[0][: len("run,surface,requests,")])
            self.assertEqual(4, len(lines))  # ヘッダ + grid + viewer_prefetch + all

    def test_cli_writes_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            logcat = Path(tmp) / "perf.logcat"
            logcat.write_text(LOGCAT, encoding="utf-8")
            md = Path(tmp) / "report.md"
            js = Path(tmp) / "result.json"
            code = aggregate.main(
                ["--logcat", str(logcat), "--label", "cli_run", "--out", str(md), "--json", str(js)]
            )
            self.assertEqual(0, code)
            self.assertTrue(md.exists())
            self.assertTrue(js.exists())
            self.assertIn("cli_run", md.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()


