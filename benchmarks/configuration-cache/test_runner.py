"""Checks for the driver; no JVM launches or network required."""

import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True

spec = importlib.util.spec_from_file_location("benchmark_runner", Path(__file__).with_name("run.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)
summary_spec = importlib.util.spec_from_file_location("benchmark_summary", Path(__file__).with_name("summarize.py"))
summary = importlib.util.module_from_spec(summary_spec)
summary_spec.loader.exec_module(summary)


class RunnerTest(unittest.TestCase):
    def test_sources_match_recorded_measurements(self):
        provenance = runner.verify_sources()
        self.assertEqual(provenance["variants"]["snapshot"]["sha256"],
                         "a124e36e4faca15c16bcb92499e3cfa6db58ee314885b21e5a7bbbd4f2820100")

    def test_archived_results_match_recorded_hashes(self):
        summary.verify_archived_results(runner.PACKAGE / "results/jdk17", runner.verify_sources())

    def test_modified_result_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "snapshot").mkdir()
            (root / "snapshot/warm.json").write_text("modified")
            with self.assertRaisesRegex(ValueError, "Archived result hash differs"):
                summary.verify_archived_results(root, {"historicalResults": {
                    "snapshot": {"warm": {"publicSha256": "wrong"}}}})

    def test_warm_uses_annotation_protocol(self):
        arguments = runner.jmh_arguments("warm", Path("warm.json"), False, Path("java"))
        self.assertNotIn("-f", arguments)
        self.assertIn("gc", arguments)
        self.assertIn("ClasspathConfigurationBenchmark", arguments[0])

    def test_shared_uses_four_threads_and_small_or_missing_files(self):
        arguments = runner.jmh_arguments("shared", Path("shared.json"), False, Path("java"))
        self.assertEqual(arguments[arguments.index("-t") + 1], "4")
        self.assertIn("lookup=sandbox-small,sandbox-missing", arguments)

    def test_cold_does_not_add_an_allocation_profiler(self):
        arguments = runner.jmh_arguments("cold", Path("cold.json"), False, Path("java"))
        self.assertNotIn("-prof", arguments)
        self.assertNotIn("-wi", arguments)

    def test_smoke_overrides_all_phases_and_fails_on_error(self):
        for phase in runner.PHASES:
            arguments = runner.jmh_arguments(phase, Path("result.json"), True, Path("java"))
            self.assertEqual(arguments[arguments.index("-f") + 1], "1")
            self.assertEqual(arguments[arguments.index("-wi") + 1], "0")
            self.assertEqual(arguments[arguments.index("-foe") + 1], "true")

    def test_failed_command_stops_and_preserves_its_log(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            log = path / "failure.log"
            records = []
            with self.assertRaisesRegex(RuntimeError, "Command failed"):
                runner.run_logged([sys.executable, "-c", "print('failure preserved'); raise SystemExit(7)"],
                                  path, log, records)
            self.assertEqual(records[0]["exitCode"], 7)
            self.assertIn("failure preserved", log.read_text())


if __name__ == "__main__":
    unittest.main()
