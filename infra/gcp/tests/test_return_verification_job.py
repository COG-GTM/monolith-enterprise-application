import json
from pathlib import Path
import subprocess
import unittest


class ReturnVerificationJobTest(unittest.TestCase):
    def test_stored_revision_must_match_intended_tagged_revision(self):
        revision = "snowman-00001-verified"
        gate = Path(__file__).resolve().parents[1] / "return-verification-job.jq"
        for stored, accepted in [(revision, True), ("snowman-00002-stale", False), (None, False)]:
            with self.subTest(stored=stored):
                env = [{"name": "EXPECTED_REVISION", "value": stored}] if stored else []
                config = {"template": {"template": {"containers": [{"env": env}]}}}
                result = subprocess.run(
                    ["jq", "-e", "--arg", "revision", revision, "-f", str(gate)],
                    input=json.dumps(config), text=True, capture_output=True, check=False,
                )
                self.assertEqual(result.returncode, 0 if accepted else 1, result.stderr)
