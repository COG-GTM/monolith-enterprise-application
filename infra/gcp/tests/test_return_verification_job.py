import json
import os
from pathlib import Path
import subprocess
import unittest


class ReturnVerificationJobTest(unittest.TestCase):
    revision = "snowman-00001-verified"
    tag_url = "https://return-check---snowman-example.run.app"
    service_url = "https://snowman-example.run.app"

    def check_gate(self, accepted, script=None, etag="checked-version", **overrides):
        gate = Path(__file__).resolve().parents[1] / "return-verification-job.jq"
        probe = gate.with_name("verify-return-revision.py")
        values = dict(EXPECTED_REVISION=self.revision, TAG_URL=self.tag_url, SERVICE_URL=self.service_url)
        values.update(overrides)
        env = [{"name": name, "value": value} for name, value in values.items() if value is not None]
        container = {"env": env, "command": ["python3"],
                     "args": ["-c", probe.read_text() if script is None else script]}
        config = {"template": {"template": {"containers": [container]}}}
        if etag is not None:
            config["etag"] = etag
        result = subprocess.run(
            ["jq", "-e", "--arg", "revision", self.revision, "--arg", "tag_url", self.tag_url,
             "--arg", "service_url", self.service_url, "--rawfile", "probe", str(probe), "-f", str(gate)],
            input=json.dumps(config), text=True, capture_output=True, check=False,
        )
        self.assertEqual(result.returncode, 0 if accepted else 1, result.stderr)
        if accepted:
            self.assertEqual(json.loads(result.stdout), {"etag": etag})

    def test_run_body_requires_the_checked_job_etag(self):
        self.check_gate(True, etag="reviewed-etag")
        self.check_gate(False, etag=None)
        self.check_gate(False, etag="")
        self.check_gate(False, etag=42)

    def test_run_response_names_only_the_expected_job_execution(self):
        parser = Path(__file__).resolve().parents[1] / "return-verification-execution.jq"
        suffix = "/locations/us-central1/jobs/snowman-return-verification/executions/snowman-01234"
        project_id = "snowman-test"
        project_number = "123456789012"
        named = f"projects/{project_id}{suffix}"
        numeric = f"projects/{project_number}{suffix}"
        cases = (
            ({"response": {"name": named}}, named),
            ({"metadata": {"name": numeric}}, numeric),
            ({"response": {"name": numeric}, "metadata": {"name": named}}, numeric),
            ({"metadata": {"name": f"projects/987654321000{suffix}"}}, None),
            ({"response": {"name": numeric.replace("us-central1", "us-east1")}}, None),
            ({"response": {"name": numeric.replace("snowman-return-verification", "other-job")}}, None),
            ({"metadata": {"name": numeric + "/tasks/0"}}, None),
            ({"error": {"code": 9}, "metadata": {"name": numeric}}, None),
            ({}, None),
        )
        for body, expected in cases:
            with self.subTest(body=body):
                result = subprocess.run(
                    ["jq", "-er", "--arg", "project_id", project_id,
                     "--arg", "project_number", project_number, "--arg", "region", "us-central1",
                     "-f", str(parser)],
                    input=json.dumps(body), text=True, capture_output=True, check=False,
                )
                if expected is None:
                    self.assertEqual(result.returncode, 4, result.stderr)
                    self.assertEqual(result.stdout, "")
                else:
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(result.stdout.strip(), expected)

    def test_runbook_captures_execution_names_from_jobs_run(self):
        root = Path(__file__).resolve().parents[1]
        readme = (root / "README.md").read_text()
        snippet = readme.split("After the gate passes:\n\n```sh\n", 1)[1].split("\n```", 1)[0]
        setup = """
PROJECT_ID=snowman-test
PROJECT_NUMBER=123456789012
REGION=us-central1
RUN_API=https://run.googleapis.com/v2
JOB_RESOURCE=projects/$PROJECT_ID/locations/$REGION/jobs/snowman-return-verification
RUN_BODY='{"etag":"checked-version"}'
run_api() {
  [[ "$1" == --json && "$2" == "$RUN_BODY" && "$3" == "$RUN_API/$JOB_RESOURCE:run" ]] || return 1
  printf '%s\\n' "$JOBS_RUN_RESPONSE"
}
"""
        for project, source in (("snowman-test", "response"), ("123456789012", "metadata")):
            with self.subTest(project=project, source=source):
                name = f"projects/{project}/locations/us-central1/jobs/snowman-return-verification/executions/snowman-01234"
                script = "set -e\n" + setup + snippet + '\nprintf "%s\\n" "$EXECUTION"\n'
                result = subprocess.run(
                    ["bash", "-c", script], cwd=root, text=True, capture_output=True,
                    env={**os.environ, "JOBS_RUN_RESPONSE": json.dumps({source: {"name": name}})}, check=False,
                )
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(result.stdout.strip(), name)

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
