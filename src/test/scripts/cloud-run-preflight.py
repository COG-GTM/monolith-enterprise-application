import json
import os
from pathlib import Path
import subprocess
import textwrap
import unittest


class CloudRunPreflightTest(unittest.TestCase):
    def run_preflight(self, url, audience="/projects/1/global/backendServices/2", backend_id="2",
                      iap_enabled=True, project="snowman-test"):
        root = Path(__file__).resolve().parents[3]
        workflow = (root / ".github/workflows/cloud-run-deploy.yml").read_text()
        step = workflow.split("- name: Check Terraform-managed release settings\n", 1)[1]
        script = textwrap.dedent(step.split("run: |\n", 1)[1].split("\n      - name:", 1)[0])
        settings = [
            {"name": "CLIENT_SYSTEM_PROJECTS_URL", "value": "https://example.test/{clientId}"},
            {"name": "IAP_AUDIENCE", "value": audience},
            {"name": "JMS_BROKER_URL", "value": url},
        ]
        service = {"spec": {"template": {"spec": {"containers": [{"env": settings}]}}}}
        mock = """gcloud() {
          case "$1 $2 $3" in
            "run services describe") printf '%s\\n' "$MOCK_SERVICE" ;;
            "compute backend-services describe")
              [[ $# == 8 && "$4" == snowman && "$5" == --global &&
                "$6" == --project && "$7" == snowman-test && "$8" == '--format=json(id,iap.enabled)' ]] || return 1
              [[ -n "$MOCK_BACKEND" ]] && printf '%s\\n' "$MOCK_BACKEND" ;;
            "projects describe snowman-test")
              [[ $# == 4 && "$4" == '--format=value(projectNumber)' ]] && printf '1\\n' ;;
            *) return 1 ;;
          esac
        }
        """
        return subprocess.run(
            ["bash", "-eo", "pipefail", "-c", mock + script],
            env={**os.environ, "GCP_PROJECT_ID": project, "MOCK_SERVICE": json.dumps(service),
                 "MOCK_BACKEND": json.dumps({"id": backend_id, "iap": {"enabled": iap_enabled}}) if backend_id else ""},
            capture_output=True, text=True,
        )

    def test_broker_url(self):
        for url, error in [
            ("ssl://host:61617?jms.clientID=snowman@staging", None),
            ("failover:(ssl://host:61617,ssl://backup:61617)?reconnectSupported=false", None),
            ("ssl://user@host:61617", "Do not put credentials"),
            ("ssl://host:61617?jms.password=example", "Do not put credentials"),
            ("failover:(ssl://host:61617?%6ams.password=example)", "Do not put credentials"),
            ("failover:(ssl://host:61617,ssl://user@backup:61617)", "Do not put credentials"),
            ("//host:61617", "Invalid Terraform-managed JMS_BROKER_URL"),
            ("ssl:///path", "Invalid Terraform-managed JMS_BROKER_URL"),
            ("failover:(ssl://host:61617,ssl:///path)", "Invalid Terraform-managed JMS_BROKER_URL"),
            ("failover:()", "Invalid Terraform-managed JMS_BROKER_URL"),
        ]:
            with self.subTest(url=url):
                result = self.run_preflight(url)
                self.assertEqual(result.returncode, 0 if error is None else 1, result.stderr)
                if error is not None:
                    self.assertIn(error, result.stderr)

    def test_live_iap_backend(self):
        url = "ssl://host:61617"
        stale = self.run_preflight(url, backend_id="3")
        self.assertEqual(stale.returncode, 1)
        self.assertIn("current Snowman IAP project number and backend ID", stale.stderr)
        wrong_project = self.run_preflight(url, audience="/projects/9/global/backendServices/2")
        self.assertEqual(wrong_project.returncode, 1)
        self.assertIn("current Snowman IAP project number and backend ID", wrong_project.stderr)
        iap_disabled = self.run_preflight(url, iap_enabled=False)
        self.assertEqual(iap_disabled.returncode, 1)
        self.assertIn("Enable IAP on the public Snowman API backend", iap_disabled.stderr)
        unreadable = self.run_preflight(url, backend_id="")
        self.assertEqual(unreadable.returncode, 1)
        self.assertIn("compute.backendServices.get", unreadable.stderr)
        wrong_target = self.run_preflight(url, project="other-project")
        self.assertEqual(wrong_target.returncode, 1)
        self.assertIn("Cannot read the Snowman IAP backend", wrong_target.stderr)


if __name__ == "__main__":
    unittest.main()
