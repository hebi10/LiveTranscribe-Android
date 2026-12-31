import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import debug_evidence as evidence


class EvidenceTests(unittest.TestCase):
    def setUp(self):
        self.run_info = dict(id=42, run_attempt=1, head_sha="a"*40, event="push", head_branch="main",
                             path=".github/workflows/build.yml", status="completed", conclusion="success",
                             head_repository={"full_name": evidence.REPO}, repository={"full_name": evidence.REPO})

    def test_only_trusted_push(self):
        self.assertTrue(evidence.trusted(self.run_info, "a"*40, "42"))
        for key, value in dict(id=43, event="pull_request", head_sha="b"*40, head_branch="feature",
                               status="queued", conclusion="failure", path="another.yml",
                               head_repository={"full_name": "fork/repo"}).items():
            self.assertFalse(evidence.trusted({**self.run_info, key: value}, "a"*40, "42"))

    def test_proof_requires_same_inputs_and_bytes(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            apk = folder / "app-debug.apk"
            apk.write_bytes(b"fixture")
            expected = {"sha": "a"*40, "relay": "config"}
            record = dict(inputs=expected, apk=evidence.digest(apk), run="42", attempt="1")
            (folder / evidence.PROOF).write_text(json.dumps(record))
            self.assertTrue(evidence.verify(folder, self.run_info, expected))
            self.assertFalse(evidence.verify(folder, self.run_info, dict(expected, relay="other")))
            self.assertFalse(evidence.verify(folder, dict(self.run_info, run_attempt=2), expected))
            apk.write_bytes(b"changed")
            self.assertFalse(evidence.verify(folder, self.run_info, expected))

    def test_missing_evidence_rebuilds(self):
        with patch.dict("os.environ", GITHUB_REPOSITORY=evidence.REPO), \
                patch("subprocess.check_output", side_effect=OSError):
            self.assertFalse(evidence.restore("42"))
            self.assertFalse(evidence.restore(""))
