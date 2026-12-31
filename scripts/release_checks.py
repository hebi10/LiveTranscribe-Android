"""Shared constraints for manual release requests. Never dispatch or publish."""
from datetime import date
import json
import re
import subprocess
import sys

SCREENS = {
    "responsive-qa.yml": "Android responsive UI QA",
    "ui-gap-07-final.yml": "UI-GAP-07 final responsive matrix",
    "play-capture.yml": "Play current UI captures",
}


def valid_batch(value):
    if not re.fullmatch(r"20[0-9]{2}-[0-9]{2}-[0-9]{2}-[a-z0-9-]{2,48}", value):
        return False
    try:
        date.fromisoformat(value[:10])
    except ValueError:
        return False
    return True


def verify_screens(sha, runs):
    if not re.fullmatch("[a-f0-9]{40}", sha):
        raise ValueError("Invalid revision")
    for filename, name in SCREENS.items():
        candidates = [r for r in runs if r.get("name") == name
                      and r.get("path") == ".github/workflows/" + filename
                      and r.get("head_sha") == sha and r.get("head_branch") == "main"
                      and r.get("event") in ("push", "workflow_dispatch")]
        latest = max(candidates, key=lambda r: (r["run_number"], r["run_attempt"]), default={})
        if latest.get("status") != "completed" or latest.get("conclusion") != "success":
            raise ValueError("Missing or unsuccessful same-main screen QA: " + filename)


if __name__ == "__main__":
    sha = sys.argv[1]
    path = "repos/hebi10/LiveTranscribe-Android/actions/runs?head_sha=" + sha + "&branch=main&per_page=100"
    verify_screens(sha, json.loads(subprocess.check_output(["gh", "api", path], timeout=45))["workflow_runs"])
