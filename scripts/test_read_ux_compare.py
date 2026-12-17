import csv
import json
import tempfile
import unittest
from pathlib import Path

import qa_real_01_b as qa
import read_ux_00 as ux
import read_ux_compare as compare


class ReadUxCompareTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.baseline = self.manifest("a", (1000, 2000, 3000))
        self.candidate = self.manifest("b", (1800, 1700, 1400))
        self.quality = self.root / "quality.csv"
        self.write_quality()

    def manifest(self, version, lags):
        folder = self.root / version
        manifest = folder / "sessions.csv"
        qa.create_template(manifest)
        rows = qa.load_manifest(manifest)
        for n, row in enumerate(rows):
            session = row["session_id"]
            row.update(status="PASS", device_alias="test", clip_id="clip", layout="popup",
                       input_mode="video", source_language="en", source_sha=version * 40,
                       first_translation="YES", model_ready="YES", evidence_reference=version + session,
                       correction_behavior={"correction_off": "OFF", "correction_on": "ON_UNCHANGED",
                                            "focus_on": "FOCUS_SKIPPED"}[row["condition"]],
                       performance_csv=session + ".csv", caption_json=session + ".json")
            with (folder / row["performance_csv"]).open("w", newline="", encoding="utf-8") as file:
                writer = csv.writer(file)
                writer.writerow(("elapsed_s", "pss_kb", "cpu_percent", "battery_temp_c", "battery_level_percent"))
                for i in range(61):
                    writer.writerow((5 * i, 10_000 + ord(version) * 100 + n, 12, 33, 80))
            lag = lags[int(row["attempt"]) - 1]
            events = [dict(cue_id="C001", source_start_ms=100, source_end_ms=500, outcome="MATCHED",
                           first_visible_ms=500 + lag, settled_ms=None, hidden_ms=None,
                           display_chars=10, max_lines=1, revisions=0, duplicates=0)]
            report = ux.summarize(events, session_id=session, source_sha=version * 40, layout="popup")
            (folder / row["caption_json"]).write_text(json.dumps(report), encoding="utf-8")
        with manifest.open("w", encoding="utf-8", newline="") as file:
            writer = csv.DictWriter(file, fieldnames=qa.COLUMNS)
            writer.writeheader()
            writer.writerows(rows)
        return manifest

    def write_quality(self, candidate_errors=2, critical=0):
        with self.quality.open("w", encoding="utf-8", newline="") as file:
            writer = csv.writer(file)
            writer.writerow(compare.QUALITY_COLUMNS)
            for row in qa.load_manifest(self.baseline):
                writer.writerow((row["session_id"], 100, 2, candidate_errors, critical))

    def results(self):
        return compare.compare(self.baseline, self.candidate, self.quality, "SHORT_PAUSE", "auto")

    def test_median_of_each_runs_p95_is_compared_per_condition(self):
        result = self.results()
        self.assertEqual(set(result["conditions"]), set(qa.CONDITIONS))
        for item in result["conditions"].values():
            self.assertEqual(item["first_p95_reduction_percent"], 15)
            self.assertEqual(item["candidate"]["settled_p95_ms"], 1700)
            self.assertEqual(item["candidate"]["error_rate"], .02)
            self.assertEqual(item["flags"], [])
        self.assertEqual(result["error_metric"], "WER")
        self.assertFalse(result["release_approved"])
        self.assertFalse(result["actual_physical_device_proven"])

    def test_faster_captions_do_not_excuse_more_errors(self):
        self.write_quality(candidate_errors=4, critical=1)
        flags = self.results()["conditions"]["focus_on"]["flags"]
        self.assertIn("error_rate", flags)
        self.assertIn("new_critical_errors", flags)

    def test_reference_length_is_constant_for_one_clip(self):
        data = self.quality.read_text(encoding="utf-8")
        self.quality.write_text(data.replace(",100,", ",1000,", 1), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "reference"):
            self.results()

    def test_inconsistent_metrics_cannot_be_reported_as_improvements(self):
        path = self.candidate.parent / "correction_off-1.json"
        source = path.read_text(encoding="utf-8")
        for metric, key, value in (
                ("lag_source_end_to_first_visible_ms", "p95", 1),
                ("lag_source_end_to_settled_ms", "max", 1),
                ("lag_source_end_to_settled_ms", "count", True),
                ("lag_source_start_to_first_visible_ms", "count", 2),
                ("time_until_last_rewrite_ms", "count", 1),
                (None, "missing_rate_excluding_ambiguous", .5)):
            with self.subTest(metric=metric, key=key):
                report = json.loads(source)
                (report[metric] if metric else report)[key] = value
                path.write_text(json.dumps(report), encoding="utf-8")
                with self.assertRaises(ValueError):
                    self.results()

    def test_faster_first_display_does_not_hide_a_longer_rewrite(self):
        for n in (1, 2, 3):
            path = self.candidate.parent / f"correction_on-{n}.json"
            report = json.loads(path.read_text(encoding="utf-8"))
            report["counts"].update(revised_cues=1, total_revisions=1)
            report["time_until_last_rewrite_ms"] = ux.metric([100])
            report["lag_source_end_to_settled_ms"] = ux.metric([
                report["lag_source_end_to_first_visible_ms"]["p95"] + 100])
            path.write_text(json.dumps(report), encoding="utf-8")
        result = self.results()["conditions"]["correction_on"]
        self.assertEqual(result["candidate"]["rewrite_p95_ms"], 100)
        self.assertIn("rewrite_p95_ms", result["flags"])
        self.assertNotIn("settled_p95_ms", result["flags"])

    def test_equal_missing_rates_can_hide_different_matched_cues(self):
        for manifest in (self.baseline, self.candidate):
            for path in manifest.parent.glob("*.json"):
                report = json.loads(path.read_text(encoding="utf-8"))
                lag = report["lag_source_end_to_first_visible_ms"]["p95"]
                cues = [dict(cue_id=f"C00{n}", source_start_ms=100 + n * 500,
                             source_end_ms=500 + n * 500, outcome="MISSING") for n in (1, 2)]
                cue = cues[1 if manifest == self.candidate else 0]
                cue.update(outcome="MATCHED", first_visible_ms=cue["source_end_ms"] + lag,
                           settled_ms=None, hidden_ms=None, display_chars=10, max_lines=1, revisions=0, duplicates=0)
                changed = ux.summarize(cues, session_id=path.stem, source_sha=report["source_sha"], layout="popup")
                path.write_text(json.dumps(changed), encoding="utf-8")
        result = self.results()["conditions"]["focus_on"]
        self.assertEqual(result["candidate"]["missing_rate"], .5)
        self.assertIn("different_matched_cues", result["flags"])
        self.assertIsNone(result["first_p95_reduction_percent"])

    def test_timing_must_refer_to_the_same_utterances(self):
        path = self.candidate.parent / "correction_off-1.json"
        report = json.loads(path.read_text(encoding="utf-8"))
        report["source_cues_digest"] = "e" * 64
        path.write_text(json.dumps(report), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "cue"):
            self.results()

    def test_same_run_cannot_serve_as_both_versions(self):
        self.candidate = self.baseline
        with self.assertRaises(ValueError):
            self.results()

    def test_quality_is_required_and_cannot_contain_free_text(self):
        self.quality.write_text("session_id,notes\nanything,anything\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "quality"):
            self.results()
