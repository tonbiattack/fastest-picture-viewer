#!/usr/bin/env python3
"""`scripts/perf/scenario.py` のテスト (Issue #187)。

シナリオの再生計画は「座標の割合 → px」の変換と待ち時間の対応が肝。
ずれると違う場所をタップして計測が成立しないため、境界を固定する。

実行:

    python -m unittest discover -s scripts/perf -p "test_*.py"
"""

from __future__ import annotations

import unittest

import scenario


class ParseSizeTest(unittest.TestCase):
    def test_parses_common_formats(self):
        self.assertEqual((1080, 2400), scenario.parse_size("1080x2400"))
        self.assertEqual((1280, 2856), scenario.parse_size("1280X2856"))

    def test_rejects_bad_input(self):
        for value in ("1080", "1080x", "axb", "0x100"):
            with self.assertRaises(ValueError):
                scenario.parse_size(value)


class PlanTest(unittest.TestCase):
    def test_known_scenarios_produce_actions(self):
        for name in scenario.SCENARIOS:
            actions = scenario.plan(name, 1080, 2400)
            self.assertGreater(len(actions), 0, name)
            for action in actions:
                self.assertIn(action.kind, ("swipe", "tap", "key"))

    def test_unknown_scenario_raises(self):
        with self.assertRaises(KeyError):
            scenario.plan("no_such_scenario", 1080, 2400)

    def test_repeat_rejects_zero(self):
        with self.assertRaises(ValueError):
            scenario.plan("grid_fast_scroll", 1080, 2400, repeat=0)

    def test_repeat_multiplies_actions(self):
        single = scenario.plan("grid_fast_scroll", 1080, 2400)
        triple = scenario.plan("grid_fast_scroll", 1080, 2400, repeat=3)
        self.assertEqual(len(single) * 3, len(triple))

    def test_coordinates_stay_inside_screen(self):
        for name in scenario.SCENARIOS:
            for action in scenario.plan(name, 1080, 2400):
                if action.kind == "swipe":
                    x1, y1, x2, y2, _ = action.values
                    for x, y in ((x1, y1), (x2, y2)):
                        self.assertTrue(0 <= x < 1080, (name, x))
                        self.assertTrue(0 <= y < 2400, (name, y))
                elif action.kind == "tap":
                    x, y = action.values
                    self.assertTrue(0 <= x < 1080, (name, x))
                    self.assertTrue(0 <= y < 2400, (name, y))

    def test_scales_with_screen_size(self):
        small = scenario.plan("grid_fast_scroll", 720, 1600)[0]
        large = scenario.plan("grid_fast_scroll", 1440, 3200)[0]
        self.assertEqual(small.kind, "swipe")
        # ちょうど 2 倍になる（丸め誤差は 1px 以内）
        for a, b in zip(small.values[:4], large.values[:4]):
            self.assertLessEqual(abs(b - a * 2), 1)

    def test_dry_run_commands_are_shell_ready(self):
        actions = scenario.plan("viewer_sequential", 1080, 2400)
        commands = [a.to_adb() for a in actions]
        self.assertTrue(commands[0].startswith("input tap "))
        self.assertTrue(any(c.startswith("input swipe ") for c in commands))
        for command in commands:
            self.assertNotIn("None", command)

    def test_waits_align_with_actions(self):
        for name in scenario.SCENARIOS:
            waits = scenario.waits(name)
            actions = scenario.plan(name, 1080, 2400)
            # 待ちは操作の後に来る想定。待ちが操作より多いシナリオは作らない
            self.assertLessEqual(len(waits), len(actions), name)


class ScenarioCoverageTest(unittest.TestCase):
    """Issue #187 が求める操作パターンが揃っていること"""

    def test_required_scenarios_exist(self):
        required = {
            "folder_list_scroll",
            "grid_fast_scroll",
            "grid_roundtrip",
            "grid_slow_scroll",
            "viewer_sequential",
            "viewer_roundtrip",
            "viewer_random_jump",
            "folder_switch",
        }
        self.assertTrue(required.issubset(set(scenario.SCENARIOS)))

    def test_viewer_roundtrip_has_both_directions(self):
        actions = [a for a in scenario.plan("viewer_roundtrip", 1080, 2400) if a.kind == "swipe"]
        forward = [a for a in actions if a.values[0] > a.values[2]]
        backward = [a for a in actions if a.values[0] < a.values[2]]
        self.assertTrue(forward)
        self.assertTrue(backward)

    def test_fast_scroll_is_faster_than_slow_scroll(self):
        fast = [a.values[4] for a in scenario.plan("grid_fast_scroll", 1080, 2400) if a.kind == "swipe"]
        slow = [a.values[4] for a in scenario.plan("grid_slow_scroll", 1080, 2400) if a.kind == "swipe"]
        self.assertLess(max(fast), min(slow))


if __name__ == "__main__":
    unittest.main()

