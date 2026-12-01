from copy import deepcopy
import json
from pathlib import Path
import subprocess
import unittest


class LiquibaseJobTest(unittest.TestCase):
    gate = Path(__file__).resolve().parents[1] / "liquibase-job.jq"
    job = "snowman-liquibase"
    old_image = "example/snowman-liquibase@sha256:" + "1" * 64
    reviewed_image = "example/snowman-liquibase@sha256:" + "2" * 64

    def test_runbook_checks_job_idle_after_publication_before_image_update(self):
        readme = self.gate.with_name("README.md").read_text()
        gate = readme.split("#### Liquibase job drift gate", 1)[1].split(
            "#### Production Liquibase executor preflight", 1
        )[0]
        publication = gate.index("CI pushes the reviewed image")
        idle_check = gate.index("checks for unfinished executions")
        update = gate.index("gcloud run jobs update")
        self.assertLess(publication, idle_check)
        self.assertLess(idle_check, update)
        self.assertIn("Stop if the\n   job is not idle or the check fails", gate[idle_check:update])

    def configuration(self, job):
        return {
            "name": f"projects/example/locations/us-central1/jobs/{job}",
            "generation": "1",
            "template": {"taskCount": 1, "template": {
                "serviceAccount": "snowman-liquibase@example.iam.gserviceaccount.com",
                "timeout": "1080s",
                "containers": [{
                    "command": ["/liquibase/docker-entrypoint.sh"],
                    "args": ["update"] if job == self.job else ["status", "--verbose"],
                    "image": self.old_image,
                    "env": [{"name": "LIQUIBASE_SEARCH_PATH", "value": "/liquibase/changelog"}],
                }],
            }},
        }

    def check_gate(self, expected, baseline, live, *, job=None, image=""):
        result = subprocess.run(
            ["jq", "-es", "--arg", "job", job or self.job, "--arg", "image", image,
             "-f", str(self.gate)],
            input=json.dumps(baseline) + "\n" + json.dumps(live), text=True,
            capture_output=True, check=False,
        )
        self.assertEqual(result.returncode, 0 if expected else 1, result.stderr)

    def test_allows_only_reviewed_image_change_and_server_metadata(self):
        baseline = self.configuration(self.job)
        live = deepcopy(baseline)
        live.update(generation="2", etag="new", client="gcloud")
        live["template"]["template"]["containers"][0]["image"] = self.reviewed_image
        self.check_gate(True, baseline, live, image=self.reviewed_image)
        self.check_gate(False, baseline, live, image=self.old_image)

    def test_allows_gcloud_execution_template_nonce_with_reviewed_image(self):
        baseline = self.configuration(self.job)
        live = deepcopy(baseline)
        live["template"]["labels"] = {"client.knative.dev/nonce": "fresh_nonce_value"}
        live["template"]["template"]["containers"][0]["image"] = self.reviewed_image
        self.check_gate(True, baseline, live, image=self.reviewed_image)

    def test_blocks_extra_label_alongside_gcloud_nonce(self):
        baseline = self.configuration(self.job)
        live = deepcopy(baseline)
        live["template"]["labels"] = {
            "client.knative.dev/nonce": "fresh_nonce_value",
            "unreviewed": "label",
        }
        live["template"]["template"]["containers"][0]["image"] = self.reviewed_image
        self.check_gate(False, baseline, live, image=self.reviewed_image)

    def test_blocks_command_or_args_drift_even_if_snapshot_and_live_match(self):
        for field, value in (("command", []), ("args", ["status", "--verbose"])):
            with self.subTest(field=field):
                baseline = self.configuration(self.job)
                live = deepcopy(baseline)
                live["template"]["template"]["containers"][0][field] = value
                self.check_gate(False, baseline, live)
                self.check_gate(False, live, live)

    def test_blocks_other_stored_configuration_drift(self):
        baseline = self.configuration(self.job)
        for field, value in (("timeout", "999s"), ("serviceAccount", "other"), ("volumes", [{}])):
            with self.subTest(field=field):
                live = deepcopy(baseline)
                live["template"]["template"][field] = value
                self.check_gate(False, baseline, live)
        live = deepcopy(baseline)
        live["template"]["template"]["containers"][0]["env"][0]["value"] = "/other"
        self.check_gate(False, baseline, live)

    def test_status_cannot_run_update(self):
        job = "snowman-liquibase-status"
        baseline = self.configuration(job)
        self.check_gate(True, baseline, baseline, job=job, image=self.old_image)
        self.check_gate(False, baseline, baseline, job=job, image=self.reviewed_image)
        live = deepcopy(baseline)
        live["template"]["template"]["containers"][0]["args"] = ["update"]
        self.check_gate(False, baseline, live, job=job)

    def test_status_rejects_gcloud_execution_template_nonce(self):
        job = "snowman-liquibase-status"
        baseline = self.configuration(job)
        live = deepcopy(baseline)
        live["template"]["labels"] = {"client.knative.dev/nonce": "fresh_nonce_value"}
        self.check_gate(False, baseline, live, job=job, image=self.old_image)
