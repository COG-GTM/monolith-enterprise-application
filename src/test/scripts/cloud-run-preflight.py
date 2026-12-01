import json
import os
from pathlib import Path
import subprocess
import textwrap
import unittest


class CloudRunPreflightTest(unittest.TestCase):
    def test_broker_url_credentials(self):
        root = Path(__file__).resolve().parents[3]
        workflow = (root / ".github/workflows/cloud-run-deploy.yml").read_text()
        step = workflow.split("- name: Check Terraform-managed release settings\n", 1)[1]
        script = textwrap.dedent(step.split("run: |\n", 1)[1].split("\n      - name:", 1)[0])
        for url, accepted in [
            ("ssl://host:61617?jms.clientID=snowman@staging", True),
            ("ssl://user@host:61617", False),
            ("ssl://host:61617?jms.password=example", False),
            ("failover:(ssl://host:61617?%6ams.password=example)", False),
            ("failover:(ssl://host:61617,ssl://user@backup:61617)", False),
        ]:
            with self.subTest(url=url):
                settings = [
                    {"name": "CLIENT_SYSTEM_PROJECTS_URL", "value": "https://example.test/{clientId}"},
                    {"name": "IAP_AUDIENCE", "value": "/projects/1/global/backendServices/2"},
                    {"name": "JMS_BROKER_URL", "value": url},
                ]
                service = {"spec": {"template": {"spec": {"containers": [{"env": settings}]}}}}
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", 'gcloud() { printf "%s\\n" "$MOCK_SERVICE"; }\n' + script],
                    env={**os.environ, "MOCK_SERVICE": json.dumps(service)}, capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 0 if accepted else 1, result.stderr)
                if not accepted:
                    self.assertIn("Do not put credentials", result.stderr)


if __name__ == "__main__":
    unittest.main()
