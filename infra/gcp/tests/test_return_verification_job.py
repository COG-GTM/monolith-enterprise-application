import json
from pathlib import Path
import subprocess
import unittest


class ReturnVerificationJobTest(unittest.TestCase):
    revision = "snowman-00001-verified"
    tag_url = "https://return-check---snowman-example.run.app"
    service_url = "https://snowman-example.run.app"

    def check_gate(self, accepted, script=None, **overrides):
        gate = Path(__file__).resolve().parents[1] / "return-verification-job.jq"
        probe = gate.with_name("verify-return-revision.py")
        values = dict(EXPECTED_REVISION=self.revision, TAG_URL=self.tag_url, SERVICE_URL=self.service_url)
        values.update(overrides)
        env = [{"name": name, "value": value} for name, value in values.items() if value is not None]
        container = {"env": env, "command": ["python3"],
                     "args": ["-c", probe.read_text() if script is None else script]}
        config = {"template": {"template": {"containers": [container]}}}
        result = subprocess.run(
            ["jq", "-e", "--arg", "revision", self.revision, "--arg", "tag_url", self.tag_url,
             "--arg", "service_url", self.service_url, "--rawfile", "probe", str(probe), "-f", str(gate)],
            input=json.dumps(config), text=True, capture_output=True, check=False,
        )
        self.assertEqual(result.returncode, 0 if accepted else 1, result.stderr)

    def test_stored_revision_must_match_intended_tagged_revision(self):
        self.check_gate(True)
        self.check_gate(False, EXPECTED_REVISION="snowman-00002-stale")
        self.check_gate(False, EXPECTED_REVISION=None)

    def test_stored_urls_must_match_live_urls_even_when_revision_matches(self):
        self.check_gate(False, TAG_URL="https://return-check---other.run.app")
        self.check_gate(False, SERVICE_URL="https://other.run.app")
        self.check_gate(False, TAG_URL=None)
        self.check_gate(False, SERVICE_URL=None)

    def test_stored_script_must_match_the_fixed_probe(self):
        probe = Path(__file__).resolve().parents[1] / "verify-return-revision.py"
        status_only = probe.read_text().replace(' or health.get("revision") != revision', "")
        self.check_gate(False, script=status_only)
