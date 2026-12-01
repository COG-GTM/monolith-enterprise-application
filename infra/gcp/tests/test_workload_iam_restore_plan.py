from copy import deepcopy
import json
from pathlib import Path
import subprocess
import unittest


GATE = Path(__file__).resolve().parents[1] / "workload-iam-restore-plan.jq"


def grant(workload, role, instance):
    return {
        "project": "snowman-test",
        "member": f"serviceAccount:snowman-{workload}@snowman-test.iam.gserviceaccount.com",
        "role": f"roles/cloudsql.{role}",
        "condition": [{
            "title": "snowman-active-cloud-sql-instance",
            "expression": f"resource.name == 'projects/snowman-test/instances/{instance}'",
        }],
    }


def plan():
    return {
        "variables": {
            key: {"value": value} for key, value in {
                "project_id": "snowman-test",
                "cloud_sql_instance_name": "snowman-restored",
                "forced_failback_fence": True,
                "restore_workload_iam_under_forced_deny": True,
                "maintenance_mode": True,
                "quartz_enabled": False,
            }.items()
        },
        "resource_changes": [
            {
                "address": f'google_project_iam_member.cloud_sql["{workload}_{key}"]',
                "type": "google_project_iam_member",
                "change": {
                    "actions": ["delete", "create"],
                    "before": grant(workload, role, "snowman-former"),
                    "after": grant(workload, role, "snowman-restored"),
                },
            }
            for workload in ("app", "liquibase")
            for key, role in (("connect", "client"), ("login", "instanceUser"))
        ],
    }


class WorkloadIamRestorePlanTest(unittest.TestCase):
    def check_gate(self, fixture, allowed):
        result = subprocess.run(
            ["jq", "-e", "--arg", "former", "snowman-former", "-f", str(GATE)],
            input=json.dumps(fixture),
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode == 0, allowed, result.stderr)

    def test_allows_four_condition_replacements_or_missing_grant_creation(self):
        fixture = plan()
        self.check_gate(fixture, True)
        fixture["resource_changes"][0]["change"].update(actions=["create"], before=None)
        self.check_gate(fixture, True)
        for resource in fixture["resource_changes"]:
            resource["change"].update(actions=["create"], before=None)
        fixture["variables"]["forced_failback_fence"]["value"] = False
        self.check_gate(fixture, True)

    def test_treats_empty_and_unset_optional_fields_equally(self):
        fixture = plan()
        for resource in fixture["resource_changes"]:
            resource["change"]["before"]["condition"][0]["description"] = ""
            resource["change"]["after"]["condition"][0]["description"] = None
        fixture["resource_changes"][0]["change"]["after"]["condition"][0].pop("description")
        self.check_gate(fixture, True)

    def test_rejects_replacements_without_maintenance_and_forced_deny(self):
        for key in ("forced_failback_fence", "restore_workload_iam_under_forced_deny",
                    "maintenance_mode", "quartz_enabled"):
            with self.subTest(key=key):
                fixture = plan()
                var = fixture["variables"][key]
                var["value"] = not var["value"]
                self.check_gate(fixture, False)

    def test_post_retirement_allows_method_specific_deny_instead_of_forced(self):
        fixture = plan()
        fixture["variables"].update({
            "forced_failback_fence": {"value": False},
            "restore_workload_iam_under_forced_deny": {"value": False},
            "return_api_read_only": {"value": True},
            "reverse_replica_retired": {"value": True},
        })
        self.check_gate(fixture, True)
        for key in ("return_api_read_only", "reverse_replica_retired"):
            changed = deepcopy(fixture)
            changed["variables"][key]["value"] = False
            self.check_gate(changed, False)

    def test_rejects_changes_other_than_the_scope_replacement(self):
        fixture = plan()
        for action in ("delete", "update"):
            changed = deepcopy(fixture)
            changed["resource_changes"][0]["change"]["actions"] = [action]
            self.check_gate(changed, False)
        for field in ("role", "project", "member"):
            changed = deepcopy(fixture)
            changed["resource_changes"][0]["change"]["before"][field] = "unexpected"
            self.check_gate(changed, False)
        for side, field in (("before", "expression"), ("after", "expression"),
                            ("after", "description")):
            changed = deepcopy(fixture)
            changed["resource_changes"][0]["change"][side]["condition"][0][field] = "unexpected"
            self.check_gate(changed, False)
        fixture["resource_changes"].append({
            "address": 'google_sql_user.runtime["app"]',
            "type": "google_sql_user",
            "change": {"actions": ["delete", "create"]},
        })
        self.check_gate(fixture, False)
