"""Only reuse the debug APK produced by this repository's successful main push."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

REPO = "hebi10/LiveTranscribe-Android"
APK = Path("app/build/outputs/apk/debug/app-debug.apk")
PROOF = "debug-ci.json"
ARTIFACT = "hebi-live-translate-TEST-ONLY-debug"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def inputs():
    sdk = Path(os.environ["ANDROID_HOME"])
    return {
        "sha": os.environ["GITHUB_SHA"],
        "image": os.environ["ImageVersion"],
        "java": digest(Path(os.environ["JAVA_HOME"]) / "release"),
        "sdk": digest(sdk / "platforms/android-36/source.properties"),
        "tools": digest(sdk / "build-tools/36.0.0/source.properties"),
        "relay": hashlib.sha256(os.environ.get("CAPTION_RELAY_ORIGIN", "").encode()).hexdigest(),
    }


def trusted(run, sha, run_id):
    return (run["id"] == int(run_id) and run["head_sha"] == sha
            and run["status"] == "completed" and run["conclusion"] == "success"
            and run["path"] == ".github/workflows/build.yml"
            and run["event"] == "push" and run["head_branch"] == "main"
            and run["head_repository"]["full_name"] == REPO
            and run["repository"]["full_name"] == REPO)


def verify(folder, run, expected):
    apk = folder / "app-debug.apk"
    record = json.loads((folder / PROOF).read_text())
    return (apk.is_file() and not apk.is_symlink() and apk.stat().st_size > 0
            and record == {"inputs": expected, "run": str(run["id"]),
                           "attempt": str(run["run_attempt"]), "apk": digest(apk)})


def restore(run_id):
    if not re.fullmatch("[1-9][0-9]*", run_id) or os.environ["GITHUB_REPOSITORY"] != REPO:
        return False
    try:
        run = json.loads(subprocess.check_output(
            ["gh", "api", f"repos/{REPO}/actions/runs/{run_id}"], timeout=25))
        expected = inputs()
        if not trusted(run, expected["sha"], run_id):
            return False
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["gh", "run", "download", run_id, "-R", REPO, "-n", ARTIFACT,
                            "-D", tmp], check=True, timeout=90)
            if not verify(Path(tmp), run, expected):
                return False
            APK.parent.mkdir(parents=True, exist_ok=True)
            shutil.move(str(Path(tmp) / APK.name), APK)
            return True
    except (KeyError, ValueError, TypeError, OSError, subprocess.SubprocessError):
        return False


if __name__ == "__main__":
    if sys.argv[1] == "record":
        record = {"inputs": inputs(), "run": os.environ["GITHUB_RUN_ID"],
                  "attempt": os.environ["GITHUB_RUN_ATTEMPT"], "apk": digest(APK)}
        (APK.parent / PROOF).write_text(json.dumps(record))
    elif sys.argv[1] == "restore":
        reused = restore(os.environ["VERIFY_RUN_ID"])
        print("Verified main debug APK" if reused else "No matching CI evidence; rebuilding debug APK")
        with open(os.environ["GITHUB_OUTPUT"], "a") as output:
            output.write(f"reused={str(reused).lower()}\n")
    else:
        raise SystemExit("Expected record or restore")
