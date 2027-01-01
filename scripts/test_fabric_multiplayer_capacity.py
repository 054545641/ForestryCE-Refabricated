"""Check admission and reporting without installing or starting Minecraft."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import fabric_multiplayer_capacity as capacity


spec = importlib.util.spec_from_file_location("release", Path(__file__).with_name("test-fabric-release.py"))
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)
HOST = dict(cpus=12, idle_fraction=.75, desktop=True, memory_bytes=24 << 30, disk_bytes=10 << 30)


class CapacityTest(unittest.TestCase):
    def test_each_constraint_can_skip(self):
        for change in (dict(cpus=2), dict(idle_fraction=.1), dict(desktop=False),
                       dict(memory_bytes=4 << 30), dict(disk_bytes=1 << 30)):
            with self.subTest(change=change):
                self.assertTrue(capacity.assess(HOST | change, 2, 6)["reasons"])

    def test_exact_threshold(self):
        minimum = dict(cpus=12, idle_fraction=.5, desktop=True, memory_bytes=39 << 29,
                       disk_bytes=7 << 29)
        self.assertFalse(capacity.assess(minimum, 6, 6)["reasons"])
        minimum["memory_bytes"] -= 1
        self.assertTrue(capacity.assess(minimum, 6, 6)["reasons"])

    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.object(release, "ROOT", self.root))
        self.measure = self.enterContext(patch.object(capacity, "measure", return_value=HOST))
        self.inputs = self.enterContext(patch.object(release, "multiplayer_inputs", return_value=()))
        self.launch = self.enterContext(patch.object(release, "multiplayer_case"))
        self.output = self.enterContext(contextlib.redirect_stdout(io.StringIO()))

    def report(self):
        return json.loads(next(self.root.rglob("results.json")).read_text())

    def run_suite(self, scenario="all", limit=6, dry=False):
        release.multiplayer(SimpleNamespace(scenario=scenario, player_limit=limit, stress_rounds=5, preflight_only=dry))
        return self.report()

    def test_unavailable_host_skips_before_loading_inputs(self):
        self.measure.return_value = {"unavailable": "no display"}
        result = self.run_suite()
        self.assertEqual(result.keys(), release.MULTIPLAYER.keys())
        for name, summary in result.items():
            self.assertEqual(summary["status"], "skipped")
            self.assertIn(f"FORESTRY_MULTIPLAYER_SKIPPED {name} no display", self.output.getvalue())
        self.inputs.assert_not_called()
        self.launch.assert_not_called()

    def test_four_player_fallback_then_recheck_between_cases(self):
        self.measure.side_effect = [HOST | {"cpus": 8}, HOST | {"memory_bytes": 4 << 30}] + [HOST] * (len(release.MULTIPLAYER) - 2)
        result = self.run_suite()
        self.assertEqual(result["stress"]["players"], 4)
        self.assertEqual(result["concurrent"]["status"], "skipped")
        self.assertEqual(result["pair"]["status"], "passed")
        self.assertEqual(self.measure.call_count, len(result))
        self.assertEqual(self.launch.call_count, len(result) - 1)

    def test_feature_pair_exercises_reconnect_and_variable_delay(self):
        result = self.run_suite("features", limit=2)
        self.assertEqual(result["features"]["players"], 2)
        scenario = self.launch.call_args.args[1]
        self.assertTrue(scenario.features and scenario.rejoin)
        self.assertGreater(scenario.delay_ms, scenario.jitter_ms)
        self.assertGreater(scenario.jitter_ms, 0)
        self.assertFalse(release.MULTIPLAYER["rejoin"].features)

    def test_player_cap_never_forces_expensive_scenarios(self):
        result = self.run_suite(limit=2)
        self.assertEqual({k for k, v in result.items() if v["status"] == "skipped"}, {"concurrent", "stress"})
        self.assertTrue(all(call.args[2] == 2 for call in self.launch.call_args_list))

    def test_lower_cpu_budget_keeps_pair_cases(self):
        self.measure.return_value = HOST | {"cpus": 4}
        result = self.run_suite()
        for name, entry in result.items():
            self.assertEqual(entry["status"], "skipped" if name in {"concurrent", "stress"} else "passed")
        self.assertTrue(all(call.args[2] == 2 for call in self.launch.call_args_list))

    def test_preflight_does_not_start_processes_or_claim_success(self):
        result = self.run_suite("stress", dry=True)
        self.assertEqual(result["stress"]["players"], 6)
        self.assertEqual(result["stress"]["status"], "eligible")
        self.inputs.assert_not_called()
        self.launch.assert_not_called()

    def test_runtime_failure_cannot_become_a_skip(self):
        self.launch.side_effect = RuntimeError("inventory mismatch")
        with self.assertRaisesRegex(RuntimeError, "inventory mismatch"):
            self.run_suite("stress")
        self.assertEqual(self.report()["stress"]["status"], "failed")
        self.assertNotIn("SKIPPED", self.output.getvalue())


if __name__ == "__main__":
    unittest.main()
