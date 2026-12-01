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
    def run_gate(self, plan, *args):
        return subprocess.run(
            ["jq", "-e", *args, "-f", str(GATE)],
            input=json.dumps(plan), text=True, capture_output=True,
        )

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
                result = self.run_gate(plan)
                self.assertEqual(result.stdout.strip(), "true" if expected else "", result.stderr)
                self.assertEqual(result.returncode, 0 if expected else 5, result.stderr)

    def test_existing_policy_updates_must_preserve_paging_and_all_nonmetadata_fields(self):
        before = {
            "notification_channels": ["projects/snowman-test/notificationChannels/123"],
            "enabled": True,
            "display_name": "Snowman public HTTPS health check",
            "conditions": [{"display_name": "Uptime check failing"}],
            "documentation": [],
            "user_labels": {},
        }
        metadata = {
            "documentation": [{"content": "Updated runbook", "mime_type": "text/markdown"}],
            "display_name": "Snowman HTTPS health",
            "user_labels": {"team": "platform"},
        }
        for updates, unknowns, expected in (
            ({"documentation": metadata["documentation"]}, {"conditions": [{}]}, True),
            (metadata, {}, True),
            ({**metadata, "notification_channels": []}, {}, False),
            ({**metadata, "enabled": False}, {}, False),
            ({**metadata, "conditions": []}, {}, False),
            (metadata, {"notification_channels": True}, False),
            (metadata, {"enabled": True}, False),
            (metadata, {"conditions": [{"name": True}]}, False),
        ):
            with self.subTest(updates=updates, unknowns=unknowns):
                health = change("google_monitoring_alert_policy.health_uptime", "update")
                health["change"].update(before=before, after={**before, **updates}, after_unknown=unknowns)
                result = self.run_gate({
                    "variables": {"iap_synthetic_probe_bootstrap": {"value": True}},
                    "resource_changes": [change(PROBE, "create"), health],
                })
                self.assertEqual(result.returncode, 0 if expected else 5, result.stderr)
                result = self.run_gate({
                    "variables": {
                        "deployment_environment": {"value": "production"},
                        "maintenance_mode": {"value": True},
                    },
                    "resource_changes": [change(OTHER_POLICY, "create"), health],
                }, "--arg", "mode", "startup-maintenance")
                self.assertEqual(result.returncode, 0 if expected else 5, result.stderr)
