"""Compare two local QA-REAL-01-B manifests, each with 3 attempts per condition.

Run read_ux_00.py analyze for each recorded attempt before comparing. The separate
quality CSV uses one row per matching session ID. Enter the same reference word
count (English) or character count (Japanese) for the entire clip, the two edit counts
(substitutions + insertions + deletions) and newly introduced critical translation
errors from blind review. Never include raw captions, audio or recording URLs.
"""

import argparse
import csv
import json
import re
import statistics
from pathlib import Path

import qa_real_01_b as qa

QUALITY_COLUMNS = ("session_id", "reference_units", "baseline_errors", "candidate_errors", "new_critical_errors")
PROFILES = ("BASELINE", "SHORT_PAUSE", "FEWER_PREVIEWS")
LANGUAGE_MODES = ("fixed", "auto")
EXPECTED = {f"{condition}-{attempt}" for condition in qa.CONDITIONS for attempt in qa.ATTEMPTS}


def quality_rows(path: Path) -> dict:
    pairs = {}
    with path.open(encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        if tuple(reader.fieldnames or ()) != QUALITY_COLUMNS:
            raise ValueError("Unexpected quality columns. Use " + ",".join(QUALITY_COLUMNS))
        for row in reader:
            name = row["session_id"]
            if name not in EXPECTED or name in pairs or None in row or not all(
                    re.fullmatch(r"[0-9]{1,8}", row[key] or "") for key in QUALITY_COLUMNS[1:]):
                raise ValueError("Invalid quality session or counts")
            pairs[name] = {key: int(row[key]) for key in QUALITY_COLUMNS[1:]}
            if not pairs[name]["reference_units"]:
                raise ValueError("Missing reference units")
    if set(pairs) != EXPECTED:
        raise ValueError("Missing quality sessions")
    if len({pair["reference_units"] for pair in pairs.values()}) != 1:
        raise ValueError("The same clip must have a constant reference length")
    return pairs


def latency_p95(report: dict, key: str, count: int, minimum: int = 0) -> int:
    values = report.get(key)
    if (not isinstance(values, dict) or type(values.get("count")) is not int
            or values["count"] != count):
        raise ValueError(f"Inconsistent observation count for {key}")
    median, p95, maximum = (values.get(name) for name in ("median", "p95", "max"))
    if not count and median is None and p95 is None and maximum is None:
        return 0  # No caption was rewritten in this attempt.
    if (not count or type(median) not in (int, float) or type(p95) is not int
            or type(maximum) is not int or not minimum <= median <= p95 <= maximum <= 330_000
            or (count == 1 and median != maximum) or (count < 20 and p95 != maximum)):
        raise ValueError(f"Invalid latency distribution for {key}")
    return p95


def read_sessions(manifest: Path) -> dict:
    sessions = {}
    for row in qa.load_manifest(manifest):
        run = qa.verify_row(row, manifest.parent)
        name = run["session_id"]
        if run["status"] != "PASS" or name in sessions:
            raise ValueError("Each attempt requires a distinct, complete QA-REAL-01-B session")
        report = json.loads(Path(run["_caption_path"]).read_text(encoding="utf-8"))
        counts = report["counts"]
        for key in ("matched", "missing", "ambiguous", "total_duplicates", "revised_cues"):
            if type(counts.get(key)) is not int or counts[key] < 0:
                raise ValueError("Missing or invalid caption counts")
        if not counts["matched"] or counts["matched"] + counts["missing"] + counts["ambiguous"] != counts["annotated_cues"]:
            raise ValueError("Inconsistent caption counts")
        matched, revised = counts["matched"], counts["revised_cues"]
        if (revised > min(matched, counts["total_revisions"]) or
                bool(revised) != bool(counts["total_revisions"]) or
                run["missing_rate"] != round(counts["missing"] / (matched + counts["missing"]), 4)):
            raise ValueError("Inconsistent revisions or missing rate")
        started = latency_p95(report, "lag_source_start_to_first_visible_ms", matched)
        run["first"] = latency_p95(report, "lag_source_end_to_first_visible_ms", matched, -300_000)
        run["settled"] = latency_p95(report, "lag_source_end_to_settled_ms", matched, -300_000)
        run["rewrite"] = latency_p95(report, "time_until_last_rewrite_ms", revised)
        digest = report.get("source_cues_digest")
        matched_digest = report.get("matched_cues_digest")
        if (run["first"] > started or run["settled"] < run["first"]
                or (not revised and run["first"] != run["settled"])
                or any(not isinstance(d, str) or not re.fullmatch("[0-9a-f]{64}", d)
                       for d in (digest, matched_digest))):
            raise ValueError("Invalid cue alignment or settled latency")
        sessions[name] = dict(run, counts=counts, cues=digest, matched_cues=matched_digest)
    if set(sessions) != EXPECTED or len({run["source_sha"] for run in sessions.values()}) != 1:
        raise ValueError("A complete 9-session batch at a single commit is required")
    return sessions


def condition_stats(runs, quality, side):
    def total(key):
        return sum(run["counts"][key] for run in runs)

    matched = total("matched")
    missing = total("missing")
    units = sum(quality[run["session_id"]]["reference_units"] for run in runs)
    edits = sum(quality[run["session_id"]][f"{side}_errors"] for run in runs)
    return {
        "first_p95_ms": statistics.median(run["first"] for run in runs),
        "settled_p95_ms": statistics.median(run["settled"] for run in runs),
        "rewrite_p95_ms": statistics.median(run["rewrite"] for run in runs),
        "valid_cues": matched, "reference_units": units,
        "missing_rate": missing / (matched + missing),
        "duplicate_rate": total("total_duplicates") / matched,
        "error_rate": edits / units,
    }


def compare(baseline: Path, candidate: Path, quality: Path, profile: str, language_mode: str) -> dict:
    if profile not in PROFILES or language_mode not in LANGUAGE_MODES:
        raise ValueError("Unknown timing profile or source language mode")
    pairs = quality_rows(quality)
    old, new = read_sessions(baseline), read_sessions(candidate)
    runs = list(old.values()) + list(new.values())
    if qa.evidence_reuse_errors(runs):
        raise ValueError("Do not reuse sessions or evidence across measurements")
    for key in ("device_alias", "layout", "input_mode", "source_language", "clip_id", "cues"):
        if len({run[key] for run in runs}) != 1:
            raise ValueError(f"Mismatched {key} between sessions")
    first, last = runs[0], runs[-1]
    if first["source_sha"] == last["source_sha"] and profile == "BASELINE":
        raise ValueError("Use two different commits or select a debug experiment")
    conditions = {}
    for condition in qa.CONDITIONS:
        ids = [f"{condition}-{n}" for n in qa.ATTEMPTS]
        before = condition_stats([old[i] for i in ids], pairs, "baseline")
        after = condition_stats([new[i] for i in ids], pairs, "candidate")
        critical = sum(pairs[i]["new_critical_errors"] for i in ids)
        flags = [key for key in ("settled_p95_ms", "rewrite_p95_ms", "missing_rate", "duplicate_rate", "error_rate")
                 if after[key] > before[key]]
        if critical:
            flags.append("new_critical_errors")
        start = before["first_p95_ms"]
        delta = (start - after["first_p95_ms"]) * 100
        comparable = all(old[i]["matched_cues"] == new[i]["matched_cues"] for i in ids)
        if not comparable:
            flags.append("different_matched_cues")
        elif start <= 0:
            flags.append("nonpositive_baseline")
        elif delta < 15 * start:
            flags.append("under_15_percent")
        conditions[condition] = {
            "baseline": before, "candidate": after, "new_critical_errors": critical,
            "first_p95_reduction_percent": round(delta / start, 2) if comparable and start > 0 else None,
            "flags": flags,
        }
    return {
        "baseline_sha": first["source_sha"], "candidate_sha": last["source_sha"],
        "declared_candidate_profile": profile, "declared_language_mode": language_mode,
        "layout": first["layout"], "input_mode": first["input_mode"],
        "error_metric": "WER" if first["source_language"] == "en" else "CER",
        "conditions": conditions, "status": "MANUAL_REVIEW_REQUIRED",
        "actual_physical_device_proven": False, "release_approved": False,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, epilog="Quality CSV header: " + ",".join(QUALITY_COLUMNS))
    for name in ("baseline", "candidate", "quality", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--profile", choices=PROFILES, required=True)
    parser.add_argument("--language-mode", choices=LANGUAGE_MODES, required=True)
    args = parser.parse_args()
    try:
        report = compare(args.baseline, args.candidate, args.quality, args.profile, args.language_mode)
        with args.output.open("x", encoding="utf-8") as stream:
            json.dump(report, stream, indent=2, allow_nan=False)
            stream.write("\n")
    except (ValueError, OSError, TypeError, KeyError, csv.Error) as exc:
        parser.exit(2, f"Comparison unavailable: {exc}\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
