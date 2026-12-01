import json
from pathlib import Path
import subprocess
import unittest


GATE = Path(__file__).resolve().parents[1] / "reverse-replication-plan.jq"
DATABASE = "google_sql_database_instance.snowman"
REPLICA = "google_sql_user.reverse_replication[0]"
SECRET_VERSION = "google_secret_manager_secret_version.reverse_replication[0]"
REQUIRED = "REQUIRED"
RELAXED = "NOT_REQUIRED"


def change(address, *actions, resource_type=None):
    return {
        "address": address,
        "type": resource_type or address.split(".", 1)[0],
        "change": {"actions": list(actions)},
    }


def state(connector_mode, database_version, name):
    resources = []
    if connector_mode is not None:
        resources.append({
            "address": DATABASE,
            "values": {
                "name": name,
                "database_version": database_version,
                "settings": [{"connector_enforcement": connector_mode}],
            },
        })
    return {"root_module": {"resources": resources}}


class ReverseReplicationPlanTest(unittest.TestCase):
    def check_gate(
        self, before, after, changes, rejection=None, after_version="MYSQL_8_0",
        after_name="snowman-return",
    ):
        plan = {
            "prior_state": {"values": state(before, "MYSQL_8_0", "snowman-return")},
            "planned_values": state(after, after_version, after_name),
            "resource_changes": changes,
        }
        result = subprocess.run(
            ["jq", "-e", "-f", str(GATE)],
            input=json.dumps(plan),
            capture_output=True,
            text=True,
        )
        if rejection:
            self.assertNotEqual(result.returncode, 0, result.stdout)
            self.assertIn(rejection, result.stderr)
        else:
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.strip(), "true")

    def test_connector_mode(self):
        credentials = "connectors are required before and after"
        cases = (
            (REQUIRED, REQUIRED, [change(REPLICA, "create")], None),
            (REQUIRED, RELAXED, [change(REPLICA, "no-op")], None),
            (REQUIRED, RELAXED, [change(REPLICA, "create")], credentials),
            (RELAXED, RELAXED, [change(REPLICA, "delete", "create")], credentials),
            (RELAXED, RELAXED, [change(REPLICA, "create", "delete")], credentials),
            (RELAXED, RELAXED, [change(REPLICA, "update")], credentials),
            (RELAXED, REQUIRED, [change(SECRET_VERSION, "create", "delete")], credentials),
            (RELAXED, REQUIRED, [change(REPLICA, "no-op")], None),
            (REQUIRED, REQUIRED, [change(REPLICA, "delete")], None),
            (None, REQUIRED, [change(REPLICA, "create")], credentials),
            (None, REQUIRED, [change(REPLICA, "create"), change(DATABASE, "create")], None),
            (REQUIRED, None, [change(REPLICA, "no-op")], "intended Cloud SQL connector mode"),
        )
        for before, after, changes, rejection in cases:
            with self.subTest(before=before, after=after, changes=changes):
                self.check_gate(before, after, changes, rejection)

    def test_allowed_database_changes(self):
        self.check_gate(REQUIRED, REQUIRED, [
            change(DATABASE, "update"),
            change(REPLICA, "create"),
            change("google_secret_manager_secret.reverse_replication[0]", "create"),
            change(SECRET_VERSION, "create"),
            change('google_sql_user.runtime["liquibase"]', "create"),
            change('google_service_account.run["liquibase"]', "create"),
            change('google_project_iam_member.cloud_sql["liquibase_login"]', "create"),
            change("google_cloud_run_v2_service.app", "no-op"),
            change("data.google_project.dc_verification[0]", "read"),
        ])

    def test_rejects_cloud_run_update_mixed_with_connector_change(self):
        for address in (
            "google_cloud_run_v2_service.app",
            "google_cloud_run_v2_job.liquibase[0]",
            "google_cloud_run_v2_job.liquibase_status[0]",
        ):
            with self.subTest(address=address):
                self.check_gate(REQUIRED, RELAXED, [
                    change(DATABASE, "update"),
                    change(address, "update"),
                ], f"Changes outside the reverse-replication allowlist: {address}")

    def test_rejects_deletes_and_replacements_of_workload_sql_access(self):
        for workload in ("app", "liquibase"):
            addresses = (
                f'google_sql_user.runtime["{workload}"]',
                f'google_project_iam_member.cloud_sql["{workload}_connect"]',
                f'google_project_iam_member.cloud_sql["{workload}_login"]',
            )
            for address in addresses:
                for actions in (("delete",), ("delete", "create"), ("create", "delete")):
                    with self.subTest(address=address, actions=actions):
                        self.check_gate(
                            REQUIRED, REQUIRED, [change(address, *actions)],
                            "Do not delete or replace workload Cloud SQL grants or IAM database users",
                        )

    def test_rejects_database_name_change(self):
        self.check_gate(
            REQUIRED, REQUIRED, [change(DATABASE, "delete", "create")],
            "Do not change the Cloud SQL instance name",
            after_name="snowman-mysql",
        )

    def test_rejects_database_version_change(self):
        self.check_gate(
            REQUIRED, REQUIRED, [change(DATABASE, "update")],
            "Do not change the Cloud SQL database version",
            after_version="MYSQL_8_4",
        )

    def test_rejects_other_addresses_even_for_allowed_resource_types(self):
        for address in (
            "google_compute_url_map.app",
            'google_secret_manager_secret.app["JMS_PASSWORD"]',
            'google_project_iam_member.cloud_sql["other_login"]',
            "module.other.google_sql_database_instance.snowman",
        ):
            with self.subTest(address=address):
                self.check_gate(REQUIRED, REQUIRED, [change(address, "update")], address)

    def test_rejects_wrong_type_at_allowed_address(self):
        self.check_gate(REQUIRED, REQUIRED, [
            change(DATABASE, "update", resource_type="google_cloud_run_v2_service"),
        ], f"Changes outside the reverse-replication allowlist: {DATABASE}")


if __name__ == "__main__":
    unittest.main()
