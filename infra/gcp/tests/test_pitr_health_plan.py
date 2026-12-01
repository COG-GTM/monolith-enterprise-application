from copy import deepcopy
import json
from pathlib import Path
import shutil
import subprocess
from tempfile import TemporaryDirectory
import unittest


ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "tests" / "fixtures"


class PitrHealthPlanTest(unittest.TestCase):
    def test_health_reroute_only_updates_health_services(self):
        with TemporaryDirectory() as directory:
            config = Path(directory)
            for source in ROOT.glob("*.tf"):
                (config / source.name).symlink_to(source)
            for name in (".terraform.lock.hcl", "modules", "verify-return-revision.py"):
                (config / name).symlink_to(ROOT / name)
            terraform_dir = config / ".terraform"
            terraform_dir.mkdir()
            for name in ("modules", "providers"):
                (terraform_dir / name).symlink_to(ROOT / ".terraform" / name)
            probe_dir = config / "synthetics" / "iap-read"
            shutil.copytree(
                ROOT / "synthetics" / "iap-read", probe_dir,
                ignore=shutil.ignore_patterns("node_modules"),
            )
            # Allow teardown of mocked IAP settings without editing the real configuration.
            (config / "iap_cleanup_override.tf.json").write_text(json.dumps({
                "resource": {"google_iap_settings": {
                    name: {"lifecycle": {"prevent_destroy": False}} for name in (
                        "app_programmatic_access",
                        "dc_programmatic_access",
                        "dc_api_programmatic_access",
                    )
                }},
            }))
            shutil.copy(FIXTURES / "pitr_health.tftest.hcl", config)
            result = subprocess.run(
                ["terraform", "test", "-json", "-verbose"],
                cwd=config,
                capture_output=True,
                text=True,
                check=False,
            )
            events = self.read_test_events(result)
            first_archives = list(terraform_dir.glob("snowman-iap-probe-*.zip"))
            self.assertEqual(len(first_archives), 1, first_archives)
            first_zip, = first_archives
            first_contents = first_zip.read_bytes()
            with (probe_dir / "read.js").open("a", encoding="utf-8") as source:
                source.write("\n// alternate probe source\n")
            second_result = subprocess.run(
                ["terraform", "test", "-json"],
                cwd=config,
                capture_output=True,
                text=True,
                check=False,
            )
            self.read_test_events(second_result)
            new_archives = set(terraform_dir.glob("snowman-iap-probe-*.zip")) - {first_zip}
            self.assertEqual(len(new_archives), 1, new_archives)
            second_zip, = new_archives
            self.assertEqual(first_zip.read_bytes(), first_contents)
            self.assertNotEqual(second_zip.read_bytes(), first_contents)

        def managed_changes(run):
            plans = [
                event["test_plan"]
                for event in events
                if event["type"] == "test_plan" and event["@testrun"] == run
            ]
            self.assertEqual(len(plans), 1)
            return {
                resource["address"]: resource["change"]
                for resource in plans[0]["resource_changes"]
                if resource["mode"] == "managed"
            }

        pending = managed_changes("inspect_pending_workload_grant_removals")
        self.assertEqual(
            {
                address: change["actions"]
                for address, change in pending.items()
                if change["actions"] != ["no-op"]
            },
            {
                f'google_project_iam_member.cloud_sql["{role}"]': ["delete"]
                for role in ("app_connect", "app_login", "liquibase_connect", "liquibase_login")
            },
        )
        changes = managed_changes("return_health_to_cloud_run_before_enabling_cloud_run_only_pitr")
        self.assertEqual(changes["google_cloud_run_v2_service.app"]["actions"], ["no-op"])
        self.assertEqual(
            {
                address: change["actions"]
                for address, change in changes.items()
                if change["actions"] != ["no-op"]
            },
            {"google_compute_url_map.app": ["update"]},
        )

        url_map = changes["google_compute_url_map.app"]
        dc_health = changes["google_compute_backend_service.dc_health[0]"]["before"]["id"]
        cloud_run_health = changes["google_compute_backend_service.health"]["after"]["id"]
        self.assertNotEqual(dc_health, cloud_run_health)

        expected = deepcopy(url_map["before"])
        for host, matcher_name in (
            ("snowman.example.org", "snowman"),
            ("preflight.snowman.example.org", "snowman-predns"),
        ):
            with self.subTest(host=host):
                self.assertEqual(
                    [rule["path_matcher"] for rule in expected["host_rule"] if host in rule["hosts"]],
                    [matcher_name],
                )
                [matcher] = [m for m in expected["path_matcher"] if m["name"] == matcher_name]
                [health_rule] = [rule for rule in matcher["path_rule"] if rule["paths"] == ["/health"]]
                [health_test] = [
                    case for case in expected["test"] if case["host"] == host and case["path"] == "/health"
                ]
                for entry in (health_rule, health_test):
                    self.assertEqual(entry["service"], dc_health)
                    entry["service"] = cloud_run_health
        self.assertEqual(url_map["after"], expected)

    def read_test_events(self, result):
        events = [json.loads(line) for line in result.stdout.splitlines()]
        diagnostics = [
            event["diagnostic"]["detail"] or event["@message"]
            for event in events if event["type"] == "diagnostic"
        ]
        self.assertEqual(result.returncode, 0, "\n".join([result.stderr, *diagnostics]))
        return events
