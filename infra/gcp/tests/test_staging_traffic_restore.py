import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


class StagingTrafficRestoreTest(unittest.TestCase):
    def test_runbook_restores_the_saved_traffic_array_in_one_patch(self):
        root = Path(__file__).resolve().parents[1]
        readme = (root / "README.md").read_text()
        blocks = re.findall(r"^ *```bash\n(.*?)^ *```", readme, re.MULTILINE | re.DOTALL)
        restore = next(block for block in blocks if "TRAFFIC_BODY=" in block)
        traffic = [
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-a", "percent": 35},
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-b", "percent": 25, "tag": "beta"},
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_LATEST", "percent": 40, "tag": "latest"},
            {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-c", "tag": "preview"},
        ]
        setup = """
set -euo pipefail
STAGING_SERVICE_API=https://run.googleapis.com/v2/projects/snowman-test/locations/us-central1/services/snowman
PROJECT_ID=snowman-test
REGION=us-central1
STAGING_NORMAL_REVISION=snowman-normal
gcloud() {
  [[ "$*" == "run services describe snowman --project=snowman-test --region=us-central1 --format=json" ]]
  printf '%s\\n' "$SERVICE_STATUS"
}
staging_run_api() {
  [[ "$#" == 5 && "$1" == --request && "$2" == PATCH && "$3" == --json &&
     "$5" == "$STAGING_SERVICE_API?updateMask=traffic" ]]
  printf '%s\\n' "$4"
}
"""
        cases = {
            "mixed tagged and untagged shares": traffic,
            "100 percent named pin": [
                {"type": "TRAFFIC_TARGET_ALLOCATION_TYPE_REVISION", "revision": "snowman-a", "percent": 100},
            ],
            "implicit latest": [],
        }
        for scenario, expected in cases.items():
            with self.subTest(scenario=scenario), tempfile.TemporaryDirectory() as directory:
                record = Path(directory) / "staging-traffic.json"
                record.write_text(json.dumps(expected))
                for created, ready in (
                    ("snowman-normal", "snowman-normal"),
                    ("snowman-pending", "snowman-normal"),
                    ("snowman-normal", "snowman-old"),
                ):
                    with self.subTest(created=created, ready=ready):
                        status = {"status": {"latestCreatedRevisionName": created, "latestReadyRevisionName": ready}}
                        result = subprocess.run(
                            ["bash", "-c", setup + restore], cwd=root, text=True, capture_output=True,
                            env={**os.environ, "STAGING_TRAFFIC_RECORD": str(record),
                                 "SERVICE_STATUS": json.dumps(status)}, check=False,
                        )
                        if scenario == "100 percent named pin" or created == ready:
                            self.assertEqual(result.returncode, 0, result.stderr)
                            self.assertEqual(json.loads(result.stdout), {"traffic": expected})
                        else:
                            self.assertNotEqual(result.returncode, 0)
                            self.assertEqual(result.stdout, "")
        self.assertLess(readme.index("TRAFFIC_BODY="), readme.index("Resume staging CI and writers"))


class CutoverReaderProbeTest(unittest.TestCase):
    def test_fairness_limits_are_checked_on_the_named_revision_before_traffic(self):
        readme = (Path(__file__).resolve().parents[1] / "README.md").read_text()
        cutover = readme.split("5. After Quartz preflight succeeds", 1)[1]
        self.assertLess(
            cutover.index("exact writable `API_REVISION`"),
            cutover.index('--to-revisions="${API_REVISION}=100"'),
        )
        dc_return = readme.split("On success, keep the verifier job", 1)[1]
        self.assertLess(
            dc_return.index("writable `RETURN_REVISION`"),
            dc_return.index("cloud-run-promote-return.sh"),
        )

    def test_predns_verifier_negative_probes_block_the_freeze(self):
        readme = (Path(__file__).resolve().parents[1] / "README.md").read_text()
        preflight = readme.split("From an approved programmatic probe identity", 1)[1].split(
            "Before the same freeze", 1
        )[0]
        signed_get = preflight.index("HTTP 503")
        freeze_gate = preflight.index("Do not freeze writes if any negative probe fails.")
        for probe in ("bodyless POST", "a HEAD", "a GET on an\nunlisted numeric fixture path"):
            with self.subTest(probe=probe):
                self.assertLess(signed_get, preflight.index(probe))
                self.assertLess(preflight.index(probe), freeze_gate)

    def test_permanent_reader_denials_run_after_canary_closure_and_fence_removal(self):
        readme = (Path(__file__).resolve().parents[1] / "README.md").read_text()
        cutover = readme.split("#### First production Liquibase execution", 1)[1].split(
            "#### Isolated final-hostname writer canaries", 1
        )[0]
        closure = cutover.index("[close the isolated listener]")
        fence_removal = cutover.index("`cutover_api_read_only = false`")
        resume = cutover.index("Resume writes only through the")
        self.assertLess(closure, fence_removal)
        for probe in ("IAP denial for a signed disposable client write", "a Cloud Armor HTTP 403 for a signed non-GET/HEAD"):
            with self.subTest(probe=probe):
                self.assertLess(fence_removal, cutover.index(probe))
                self.assertLess(cutover.index(probe), resume)
        employee_probe = cutover.index("`DELETE /employee/{id}/delete`")
        self.assertLess(fence_removal, employee_probe)
        self.assertLess(employee_probe, resume)

    def test_dc_employee_delete_rehearsal_uses_a_scoped_reader_after_fence_removal(self):
        readme = (Path(__file__).resolve().parents[1] / "README.md").read_text()
        dc_checks = readme.split("`dc_failback.api_read_only = false`", 1)[1].split(
            "**Only after health and API traffic are on DC", 1
        )[0]
        self.assertIn("If `primary_reader_iap_members` is nonempty", dc_checks)
        self.assertIn("If migrating employee readers", dc_checks)
        self.assertIn("`DELETE /employee/{id}/delete`", dc_checks)
        self.assertIn("reader's exact allowed `/employee/{id}`", dc_checks)
        self.assertIn("IAP-generated HTTP 403", dc_checks)
