import json
from pathlib import Path
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[1]


class PitrHealthPlanTest(unittest.TestCase):
    def test_health_reroute_only_updates_url_map(self):
        result = subprocess.run(
            ["terraform", "test", "-filter=tests/pitr_health.tftest.hcl", "-json", "-verbose"],
            cwd=ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        events = [json.loads(line) for line in result.stdout.splitlines()]
        diagnostics = [
            event["@message"] for event in events if event["type"] == "diagnostic"
        ]
        self.assertEqual(result.returncode, 0, "\n".join([result.stderr, *diagnostics]))
        plans = [
            event["test_plan"]
            for event in events
            if event["type"] == "test_plan"
            and event["@testrun"] == "return_health_to_cloud_run_before_enabling_cloud_run_only_pitr"
        ]
        self.assertEqual(len(plans), 1)
        changes = {
            resource["address"]: resource["change"]["actions"]
            for resource in plans[0]["resource_changes"]
        }
        self.assertEqual(changes.get("google_cloud_run_v2_service.app"), ["no-op"])
        self.assertEqual(
            {address: actions for address, actions in changes.items() if actions != ["no-op"]},
            {"google_compute_url_map.app": ["update"]},
        )
