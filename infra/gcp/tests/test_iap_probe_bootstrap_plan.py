import json
from pathlib import Path
import subprocess
import unittest


GATE = Path(__file__).resolve().parents[1] / "iap-probe-bootstrap-plan.jq"
PROBE = 'google_monitoring_alert_policy.iap_probe["read"]'
OTHER_POLICY = "google_monitoring_alert_policy.app_backend_5xx"


def change(address, *actions):
    return {
        "address": address,
        "type": address.split(".", 1)[0],
        "change": {"actions": list(actions)},
    }


class IapProbeBootstrapPlanTest(unittest.TestCase):
    def test_requires_new_probe_and_preserves_existing_policies(self):
        for actions, other_actions, bootstrap, expected in (
            (("create",), ("no-op",), True, True),
            (("update",), ("no-op",), True, False),
            (("delete", "create"), ("no-op",), True, False),
            (("no-op",), ("no-op",), True, False),
            (("create",), ("update",), True, False),
            (("create",), ("delete",), True, False),
            (("create",), ("no-op",), False, False),
        ):
            with self.subTest(actions=actions, other_actions=other_actions, bootstrap=bootstrap):
                plan = {
                    "variables": {"iap_synthetic_probe_bootstrap": {"value": bootstrap}},
                    "resource_changes": [change(PROBE, *actions), change(OTHER_POLICY, *other_actions)],
                }
                result = subprocess.run(
                    ["jq", "-e", "-f", str(GATE)],
                    input=json.dumps(plan), text=True, capture_output=True,
                )
                self.assertEqual(result.stdout.strip(), "true" if expected else "", result.stderr)
                self.assertEqual(result.returncode, 0 if expected else 5, result.stderr)
