import json
from pathlib import Path
import subprocess
import unittest


GATE = Path(__file__).resolve().parents[1] / "return-tag-inherited-invokers.jq"
PROJECT = "123456789012"


def grant(role, domain, project=PROJECT):
    return {
        "role": role,
        "member": f"serviceAccount:service-{project}@{domain}.iam.gserviceaccount.com",
        "scope": f"projects/{PROJECT}",
    }


class ReturnTagInheritedInvokersTest(unittest.TestCase):
    def check_gate(self, grants, expected):
        result = subprocess.run(
            ["jq", "-e", "--arg", "project_number", PROJECT, "-f", str(GATE)],
            input=json.dumps(grants),
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode, 0 if expected else 1, result.stderr)
        self.assertEqual(result.stdout.strip(), "true" if expected else "false")

    def test_expected_google_service_agents(self):
        self.check_gate([
            grant("roles/cloudfunctions.serviceAgent", "gcf-admin-robot"),
            grant("roles/run.serviceAgent", "serverless-robot-prod"),
            grant("roles/monitoring.notificationServiceAgent", "gcp-sa-monitoring-notification"),
        ], True)
        self.check_gate([], True)

    def test_reject_unexpected_inherited_access(self):
        functions = grant("roles/cloudfunctions.serviceAgent", "gcf-admin-robot")
        for unexpected in (
            {**functions, "member": "user:other@example.org"},
            {**functions, "scope": "folders/987654321"},
            {**functions, "role": "roles/run.invoker"},
            grant("roles/cloudfunctions.serviceAgent", "gcf-admin-robot", "123456789013"),
        ):
            with self.subTest(unexpected=unexpected):
                self.check_gate([functions, unexpected], False)
