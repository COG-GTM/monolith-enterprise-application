import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import runpy
import subprocess
import tempfile
import textwrap
from threading import Thread
import time
import unittest
from unittest.mock import Mock, patch

APP_DIGEST = "sha256:" + "a" * 64
VERIFIER_DIGEST = "sha256:" + "c" * 64
SQL_INSTANCE = "snowman-promoted"
SQL_SOCKET_FACTORY = "socketFactory=com.google.cloud.sql.mysql.SocketFactory"
SQL_IAM_QUERY = f"&{SQL_SOCKET_FACTORY}&enableIamAuth=true"
METHOD_ONLY_FENCE = "request.method != 'GET' && request.method != 'HEAD'"
API_READ_ONLY_FENCE = (f"({METHOD_ONLY_FENCE}) || "
                       "request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')")
ROLLOUT_BUDGET = {"ROLLOUT_MARGIN_SECONDS": "90", "RELEASE_HEALTH_ATTEMPTS": "12",
                  "RELEASE_HEALTH_REQUEST_SECONDS": "10", "RELEASE_HEALTH_BACKOFF_SECONDS": "10"}


def database_env(instance=SQL_INSTANCE, *, liquibase=False, query=SQL_IAM_QUERY, password=None, host=""):
    prefix = "LIQUIBASE_COMMAND" if liquibase else "JDBC"
    env = [{"name": f"{prefix}_URL", "value": f"jdbc:mysql://{host}/snowman?cloudSqlInstance=snowman-test:us-central1:{instance}{query}"},
           {"name": f"{prefix}_USERNAME", "value": "snowman-liquibase" if liquibase else "snowman-app"}]
    if password is not None:
        env.append({"name": f"{prefix}_PASSWORD", "value": password})
    return env


def liquibase_job_env():
    return database_env(liquibase=True) + [
        {"name": "LIQUIBASE_COMMAND_CHANGELOG_FILE", "value": "src/main/resources/db/liquibase-changelog-schema.xml"},
        {"name": "LIQUIBASE_SEARCH_PATH", "value": "/liquibase/changelog"},
    ]


VERIFIER_HASH_MOCK = """
sha256sum() {
  case "$(cat)" in
    "fixed verifier fixture") printf '%s  -\\n' 9e2bec2da280158c5baea04a5b03488ebd96fca407c103da22cf619272e0c379 ;;
    "status-only verifier fixture") printf '%s  -\\n' 49f36eb0fba423482c15b22b9cd0307cb386cfb83ade2eda19d5c32a2f211f94 ;;
    *) return 1 ;;
  esac
}
export -f sha256sum
"""
BOOTSTRAP_IMAGE = ("us-docker.pkg.dev/cloudrun/container/hello@"
                   "sha256:3507f639ad4691c681838df21d75ddc440eac855f0c3cb599b733a2fa2073e63")
VERIFIER_JOB = "projects/snowman-test/locations/us-central1/jobs/snowman-return-verification"
VERIFIER_EXECUTION = VERIFIER_JOB + "/executions/snowman-return-verification-example"

class CloudRunPreflightTest(unittest.TestCase):
    def test_database_connector_requires_socket_factory_and_passwordless_iam_auth(self):
        root = Path(__file__).resolve().parents[3]
        for liquibase in (False, True):
            prefix = "LIQUIBASE_COMMAND" if liquibase else "JDBC"
            for query, password, expected in (
                (SQL_IAM_QUERY, None, 0),
                (f"&{SQL_SOCKET_FACTORY}&enableIamAuth=TRUE", "", 0),
                (SQL_IAM_QUERY.replace("true", "%74rue"), "", 0),
                (SQL_IAM_QUERY.replace("com.google", "com%2Egoogle"), "", 0),
                (SQL_IAM_QUERY.replace("enableIamAuth", "enableiamauth"), "", 1),
                (SQL_IAM_QUERY.replace("true", "%2574rue"), "", 1),
                (SQL_IAM_QUERY.replace("true", "%7xrue"), "", 1),
                ("&enableIamAuth=true", "", 1),
                ("&socketFactory=other&enableIamAuth=true", None, 1),
                (f"&{SQL_SOCKET_FACTORY}", None, 1),
                (f"&{SQL_SOCKET_FACTORY}&enableIamAuth=false", "", 1),
                (SQL_IAM_QUERY + "&ENABLEIAMAUTH=false", "", 1),
                ("", "fixture-password", 1),
                ("&socketFactory=other", "fixture-password", 1),
                (f"&{SQL_SOCKET_FACTORY}", "fixture-password", 0),
            ):
                with self.subTest(liquibase=liquibase, query=query, expected=expected):
                    env = database_env(liquibase=liquibase, query=query, password=password)
                    result = subprocess.run(
                        ["jq", "-e", "--arg", "connection", f"snowman-test:us-central1:{SQL_INSTANCE}",
                         "--arg", "url", f"{prefix}_URL", "--arg", "user", f"{prefix}_USERNAME",
                         "--arg", "password", f"{prefix}_PASSWORD", "--arg", "account", env[1]["value"],
                         "-f", str(root / "scripts/cloud-run-check-database.jq")],
                        input=json.dumps({"env": env}), capture_output=True, text=True,
                    )
                    self.assertEqual(result.returncode, expected, result.stderr)
            for host in ("localhost", "127.0.0.1:3306"):
                with self.subTest(liquibase=liquibase, host=host):
                    env = database_env(liquibase=liquibase, query="", password="fixture-password", host=host)
                    result = subprocess.run(
                        ["jq", "-e", "--arg", "connection", f"snowman-test:us-central1:{SQL_INSTANCE}",
                         "--arg", "url", f"{prefix}_URL", "--arg", "user", f"{prefix}_USERNAME",
                         "--arg", "password", f"{prefix}_PASSWORD", "--arg", "account", env[1]["value"],
                         "-f", str(root / "scripts/cloud-run-check-database.jq")],
                        input=json.dumps({"env": env}), capture_output=True, text=True,
                    )
                    self.assertEqual(result.returncode, 1, result.stderr)

    def test_liquibase_status_job_uses_fixed_args_and_shares_update_runtime(self):
        root = Path(__file__).resolve().parents[3]

        def check_jobs(*jobs):
            return subprocess.run(
                ["jq", "--slurp", "--exit-status", "-f", str(root / "scripts/cloud-run-check-liquibase-status.jq")],
                input="\n".join(map(json.dumps, jobs)),
                capture_output=True, text=True,
            )

        def job(name, args):
            env = database_env(liquibase=True) + [
                {"name": "LIQUIBASE_COMMAND_CHANGELOG_FILE", "value": "src/main/resources/db/liquibase-changelog-schema.xml"},
                {"name": "LIQUIBASE_SEARCH_PATH", "value": "/liquibase/changelog"},
            ]
            task = {"serviceAccount": "snowman-liquibase@snowman-test.iam.gserviceaccount.com",
                    "vpcAccess": {"egress": "ALL_TRAFFIC", "networkInterfaces": [{"network": "snowman", "subnetwork": "liquibase"}]},
                    "containers": [{"command": ["/liquibase/docker-entrypoint.sh"], "args": args, "env": env}]}
            return {"name": f"projects/snowman-test/locations/us-central1/jobs/{name}", "template": {"template": task}}

        update = job("snowman-liquibase", ["update"])
        runbook = (root / "docs/migration/cloud-run-releases.md").read_text()
        status_check = runbook.split('<a id="liquibase-status-pre-freeze"></a>', 1)[1].split("```bash\n", 1)[1].split("```", 1)[0]
        mock = """
        gcloud() { [[ "$*" == "auth print-access-token" ]] && printf '%s\n' mock-token; }
        curl() {
          case "${!#}" in
            */jobs/snowman-liquibase-status) printf '%s\n' "$MOCK_STATUS" ;;
            */jobs/snowman-liquibase) printf '%s\n' "$MOCK_UPDATE" ;;
            *) return 1 ;;
          esac
        }
        """
        image = "registry/snowman-liquibase@" + APP_DIGEST
        with tempfile.TemporaryDirectory() as temp:
            status = job("snowman-liquibase-status", ["status", "--verbose"])
            status["template"]["template"]["containers"][0]["image"] = image
            baseline = Path(temp) / "status.json"
            baseline.write_text(json.dumps(status))
            for nonce in (False, True):
                with self.subTest(status_nonce=nonce):
                    if nonce:
                        status["template"]["labels"] = {"client.knative.dev/nonce": "unexpected"}
                    result = subprocess.run(
                        ["bash", "-eo", "pipefail", "-c", mock + status_check],
                        cwd=root, capture_output=True, text=True,
                        env={**os.environ, "PROJECT_ID": "snowman-test", "REGION": "us-central1",
                             "REVIEWED_STATUS_JOB_JSON": str(baseline), "REVIEWED_STATUS_IMAGE": image,
                             "MOCK_STATUS": json.dumps(status), "MOCK_UPDATE": json.dumps(update)},
                    )
                    self.assertEqual((result.returncode, result.stdout), (1, "") if nonce else (0, "true\n"),
                                     result.stderr)

        for case in ("ok", "missing", "missing-update", "wrong-args", "entrypoint", "db", "identity", "network"):
            with self.subTest(case=case):
                status = job("snowman-liquibase-status", ["status", "--verbose"])
                task = status["template"]["template"]
                container = task["containers"][0]
                if case == "wrong-args":
                    container["args"] = ["update"]
                elif case == "entrypoint":
                    container["command"] = ["sh"]
                elif case == "db":
                    container["env"][0]["value"] = "other-db"
                elif case == "identity":
                    task["serviceAccount"] = "other@example.test"
                elif case == "network":
                    task["vpcAccess"]["networkInterfaces"][0]["subnetwork"] = "other"
                jobs = (update,) if case == "missing" else (status,) if case == "missing-update" else (status, update)
                result = check_jobs(*jobs)
                self.assertEqual(result.returncode, int(case != "ok"), result.stderr)

        for name in ("LIQUIBASE_COMMAND_URL", "LIQUIBASE_COMMAND_USERNAME",
                     "LIQUIBASE_COMMAND_CHANGELOG_FILE", "LIQUIBASE_SEARCH_PATH"):
            for value in (None, "", 42):
                for invalid in ((0,), (1,), (0, 1)):
                    with self.subTest(name=name, value=value, invalid=invalid):
                        jobs = (job("snowman-liquibase-status", ["status", "--verbose"]),
                                job("snowman-liquibase", ["update"]))
                        for index in invalid:
                            env = jobs[index]["template"]["template"]["containers"][0]["env"]
                            next(setting for setting in env if setting["name"] == name)["value"] = value
                        result = check_jobs(*jobs)
                        self.assertEqual((result.returncode, result.stdout), (1, "false\n"), result.stderr)

    def check_verifier_script(self, script):
        root = Path(__file__).resolve().parents[3]
        identity = "snowman-return-verifier@snowman-test.iam.gserviceaccount.com"
        container = {
            "image": "verifier@" + VERIFIER_DIGEST, "command": ["python3"], "args": ["-c", script],
            "env": [{"name": name, "value": val} for name, val in (
                ("EXPECTED_REVISION", "snowman-return"), ("SERVICE_URL", "https://snowman-example.run.app"),
                ("TAG_URL", "https://return-check---snowman-example.run.app"))],
        }
        result = subprocess.run(
            ["bash", str(root / "scripts/cloud-run-check-verifier.sh"), VERIFIER_DIGEST, identity],
            input=json.dumps({"serviceAccount": identity, "containers": [container]}),
            capture_output=True, text=True,
        )
        return result, container

    def test_verifier_script_hash_requires_exact_health_revision(self):
        fixtures = Path(__file__).parent / "fixtures"
        status_only = (fixtures / "verify-return-revision-a3d4f710.py").read_bytes().decode("utf-8")
        exact_revision = (fixtures / "verify-return-revision-7d5618b5.py").read_bytes().decode("utf-8")
        for script, expected in ((status_only, 1), (exact_revision, 0)):
            with self.subTest(expected=expected):
                result, container = self.check_verifier_script(script)
                self.assertEqual(result.returncode, expected, result.stderr)
                if expected:
                    self.assertIn("The status-only verifier is not accepted.", result.stderr)
                else:
                    self.assertEqual(json.loads(result.stdout), container)

    def test_terraform_verifier_source_matches_pinned_hash_and_fixture(self):
        root = Path(__file__).resolve().parents[3]
        run_tf = root / "infra/gcp/run.tf"
        job = re.search(r'^resource "google_cloud_run_v2_job" "return_verification" \{\n(.*?)^\}',
                        run_tf.read_text(), re.MULTILINE | re.DOTALL)
        self.assertIsNotNone(job, "run.tf must define the return_verification job")
        args = re.search(r'^\s*args\s*=\s*\[\s*"-c"\s*,\s*file\("\$\{path\.module\}/([^"\n]+)"\)\s*\]\s*$',
                         job[1], re.MULTILINE)
        self.assertIsNotNone(args, "return_verification must load its -c source from a module file")
        source = (run_tf.parent / args[1]).read_bytes()
        result, _ = self.check_verifier_script(source.decode("utf-8"))
        self.assertEqual(result.returncode, 0, f"Terraform verifier {args[1]}: {result.stderr}")
        fixture = Path(__file__).parent / "fixtures/verify-return-revision-7d5618b5.py"
        self.assertEqual(source, fixture.read_bytes(), "Terraform verifier and exact-revision fixture differ")

    def workflow_script(self, step_name, filename="cloud-run-deploy.yml"):
        root = Path(__file__).resolve().parents[3]
        workflow = (root / ".github/workflows" / filename).read_text()
        step = workflow.split(f"- name: {step_name}\n", 1)[1]
        return textwrap.dedent(step.split("run: |\n", 1)[1].split("\n      - ", 1)[0])

    def test_manual_dispatch_input_validation(self):
        script = self.workflow_script("Validate manual deployment inputs", "dc-smoke.yml")
        defaults = {"GITHUB_REF": "refs/heads/master", "ENABLE_GCP_DEPLOY": "true",
                    "STAGING_RELEASE_RUN": "", "LIQUIBASE_PUBLICATION_RUN": "", "LIQUIBASE_EXECUTION": "",
                    "PROMOTE_TO_PRODUCTION": "false", "FIRST_CUTOVER": "false", "STAGING_BOOTSTRAP": "false",
                    "PREPARE_DC_RETURN": "false", "PREPARE_DC_RETURN_DIGEST": "", "VERIFY_DC_RETURN_DIGEST": ""}
        for changes, error in (
            ({"FIRST_CUTOVER": "true"}, "first_cutover requires promote_to_production"),
            ({"FIRST_CUTOVER": "true", "PROMOTE_TO_PRODUCTION": "true", "STAGING_RELEASE_RUN": "42"}, ""),
            ({"PROMOTE_TO_PRODUCTION": "true", "ENABLE_GCP_DEPLOY": "True", "STAGING_RELEASE_RUN": "42"}, ""),
            ({"PROMOTE_TO_PRODUCTION": "true"}, "requires the successful staging release run ID"),
            ({"LIQUIBASE_PUBLICATION_RUN": "42"}, "Provide both"),
            ({"LIQUIBASE_EXECUTION": "example"}, "Provide both"),
            ({"LIQUIBASE_PUBLICATION_RUN": "42", "LIQUIBASE_EXECUTION": "example"}, "Provide both"),
            ({"LIQUIBASE_PUBLICATION_RUN": "42/2", "LIQUIBASE_EXECUTION": "example"}, ""),
            ({"STAGING_BOOTSTRAP": "true"}, ""),
            ({"STAGING_BOOTSTRAP": "true", "PROMOTE_TO_PRODUCTION": "true"},
             "staging_bootstrap must run as a separate staging-only dispatch"),
            ({"FIRST_CUTOVER": "true", "PROMOTE_TO_PRODUCTION": "true", "PREPARE_DC_RETURN": "true"},
             "first_cutover cannot be combined with DC return"),
            ({"PREPARE_DC_RETURN": "true", "VERIFY_DC_RETURN_DIGEST": APP_DIGEST},
             "Prepare and verify DC return in separate dispatches"),
            ({"UPDATE_DC_RETURN": "true", "VERIFY_DC_RETURN_DIGEST": APP_DIGEST},
             "update_dc_return must run as a separate Liquibase-only dispatch"),
            ({"UPDATE_DC_RETURN": "true", "GITHUB_REF": "refs/heads/other"}, "Dispatch deployment from master"),
            ({"UPDATE_DC_RETURN": "true", "PROMOTE_TO_PRODUCTION": "true"}, ""),
            ({"PREPARE_DC_RETURN": "true", "PREPARE_DC_RETURN_DIGEST": APP_DIGEST}, ""),
            ({"PREPARE_DC_RETURN": "true"}, "Set prepare_dc_return_digest"),
            ({"PREPARE_DC_RETURN": "true", "PREPARE_DC_RETURN_DIGEST": "latest"}, "Set prepare_dc_return_digest"),
            ({"PREPARE_DC_RETURN_DIGEST": APP_DIGEST}, "prepare_dc_return_digest requires prepare_dc_return"),
            ({"PREPARE_DC_RETURN": "true", "GITHUB_REF": "refs/heads/other"},
             "Dispatch deployment from master"),
            ({"VERIFY_DC_RETURN_DIGEST": APP_DIGEST, "ENABLE_GCP_DEPLOY": ""},
             "Dispatch deployment from master"),
            ({"ENABLE_GCP_DEPLOY": "", "GITHUB_REF": "refs/heads/other"}, ""),
        ):
            with self.subTest(changes=changes):
                result = subprocess.run(["bash", "-eo", "pipefail", "-c", script],
                                        env={**os.environ, **defaults, **changes}, capture_output=True, text=True)
                self.assertEqual(result.returncode, int(bool(error)), result.stdout + result.stderr)
                self.assertIn(error, result.stdout)

    def test_release_image_smoke_requires_the_expected_revision_and_api(self):
        script = self.workflow_script("Smoke-test the production application entrypoint", "dc-smoke.yml")
        mock = """docker() {
          case "$1 $2" in
            "compose -f")
              [[ "$USER_OWNERSHIP_ENFORCED" == true && "$(cat)" == *'K_SERVICE: snowman-ci-release'* ]] || return 1
              printf 'mode=%s revision=%s\\n' "$MAINTENANCE_MODE" "$SMOKE_REVISION" ;;
            "compose ps") echo container ;;
            "image inspect"|"inspect --format={{.Image}}") echo image-id ;;
            *) return 1 ;;
          esac
        }
        curl() {
          case "${!#}" in
            */health)
              printf '%s\\n%s\\n' "$MOCK_HEALTH" "$MOCK_HEALTH_STATUS"
              [[ "$FAIL_PROBE" != health ]] ;;
            */app/info)
              [[ "$5 $7 $8" == "--output --write-out %{http_code}" ]] || return 1
              printf '%s\\n' "$MOCK_INFO" > "$6"
              printf '%s' "$MOCK_INFO_STATUS"
              [[ "$FAIL_PROBE" != info ]] ;;
            *) return 1 ;;
          esac
        }
        python3() {
          if [[ "$1" == -c ]]; then command python3 "$@"
          else [[ "$*" == "scripts/dc/smoke.py --maintenance --expected-revision snowman-ci-maintenance-probe" ]]
          fi
        }
        """
        health = {"status": "UP", "revision": "snowman-ci-release-probe"}
        valid_info = {"id": 1, "version": "1.0.0"}
        cases = (
            (health, valid_info, "200", "", True),
            (health, dict(valid_info, version=None), "200", "", True),
            (dict(health, revision="stale"), valid_info, "200", "", False),
            ({"status": "UP"}, valid_info, "200", "", False),
            (health, {"status": "DRAINED"}, "200", "", False),
            (health, valid_info, "200", "health", False),
            (health, valid_info, "200", "info", False),
            ([health], valid_info, "200", "", False),
            (health, [valid_info], "200", "", False),
            (health, valid_info, "201", "", False),
            (health, valid_info, "503", "", False),
            (health, {"version": "1.0.0"}, "200", "", False),
            (health, {"id": 1}, "200", "", False),
            (health, dict(valid_info, version=1), "200", "", False),
            (health, dict(valid_info, id="1"), "200", "", False),
            (health, dict(valid_info, id=True), "200", "", False),
            (health, dict(valid_info, id=1.0), "200", "", False),
        )
        raw_cases = [(json.dumps(body), json.dumps(info), code, probe, ok) for body, info, code, probe, ok in cases]
        raw_cases += [(f'null\n{json.dumps(health)}', json.dumps(valid_info), "200", "", False),
                      (json.dumps(health), f'false\n{json.dumps(valid_info)}', "200", "", False)]
        for body, info, code, fail_probe, success, health_code in (
            *(case + ("200",) for case in raw_cases),
            (json.dumps(health), json.dumps(valid_info), "200", "", False, "302"),
        ):
            with self.subTest(body=body, info=info, code=code, fail_probe=fail_probe, health_code=health_code):
                result = subprocess.run(
                    ["bash", "-c", mock + script],
                    env={**os.environ, "MOCK_HEALTH": body, "MOCK_HEALTH_STATUS": health_code, "MOCK_INFO": info,
                         "MOCK_INFO_STATUS": code, "FAIL_PROBE": fail_probe},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(not success), result.stdout + result.stderr)
                self.assertIn("mode=false revision=snowman-ci-release-probe", result.stdout)
                self.assertEqual("mode=true revision=snowman-ci-maintenance-probe" in result.stdout, success)

    def test_maintenance_smoke_checks_the_exact_revision_at_both_health_paths(self):
        root = Path(__file__).resolve().parents[3]
        smoke = runpy.run_path(str(root / "scripts/dc/smoke.py"))
        check_maintenance = smoke["check_maintenance"]
        revision = "snowman-ci-maintenance-probe"
        current = {"status": "UP", "revision": revision}
        for expected, root_health, slash_health, success in (
            (None, {"status": "UP"}, {"status": "UP"}, True),
            (revision, current, current, True),
            (revision, {"status": "UP"}, current, False),
            (revision, current, dict(current, revision="stale"), False),
            (revision, dict(current, status="DOWN"), current, False),
        ):
            with self.subTest(expected=expected, root=root_health, slash=slash_health):
                responses = {"/health": root_health, "/health/": slash_health}
                expect = Mock(side_effect=lambda method, path, code, **kwargs: json.dumps(responses.get(path, {})))
                wait = Mock()
                with patch.dict(check_maintenance.__globals__,
                                {"expect": expect, "wait_for_snowman": wait, "print": Mock()}):
                    if success:
                        check_maintenance(expected)
                        expect.assert_any_call("GET", "/health", 200)
                        expect.assert_any_call("GET", "/health/", 200)
                        expect.assert_any_call("GET", "/app/info", 503, retry_after="60")
                    else:
                        with self.assertRaisesRegex(AssertionError, "expected"):
                            check_maintenance(expected)
                    wait.assert_called_once_with(expected)

        wait_for_snowman = smoke["wait_for_snowman"]
        request = Mock(side_effect=[(200, json.dumps(dict(current, revision="stale")), {}),
                                    (200, json.dumps(current), {})])
        with patch.dict(wait_for_snowman.__globals__, {"request": request}), patch("time.sleep"):
            wait_for_snowman(revision)
        self.assertEqual(request.call_count, 2)

    def test_capacity_smoke_requires_explicit_zero_caps_in_the_running_app(self):
        root = Path(__file__).resolve().parents[3]
        check_caps = runpy.run_path(str(root / "scripts/dc/smoke.py"))["check_capacity_smoke_caps"]
        names = ("CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER")
        for overrides in ({}, {names[0]: None}, {names[1]: None}, {names[0]: "1"}, {names[1]: "1"}):
            with self.subTest(overrides=overrides):
                env = dict.fromkeys(names, "0") | overrides
                run = subprocess.run

                def compose_exec(command):
                    self.assertEqual(command[:5], ["docker", "compose", "exec", "-T", "app"])
                    return run(command[5:], env={key: value for key, value in env.items() if value is not None})

                with patch("subprocess.run", side_effect=compose_exec) as mocked:
                    if overrides:
                        with self.assertRaisesRegex(AssertionError, next(iter(overrides)) + "=0"):
                            check_caps()
                    else:
                        check_caps()
                        self.assertEqual([call.args[0][-1] for call in mocked.call_args_list], list(names))

    def test_smoke_client_does_not_follow_redirects(self):
        root = Path(__file__).resolve().parents[3]
        request = runpy.run_path(str(root / "scripts/dc/smoke.py"))["request"]
        paths = []

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                paths.append(self.path)
                self.send_response(302 if self.path != "/target" else 200)
                self.send_header("Location", "/target")
                self.end_headers()

            def log_message(self, *args):
                pass

        with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as server:
            worker = Thread(target=server.serve_forever)
            worker.start()
            try:
                with patch.dict(request.__globals__, {"BASE_URL": f"http://127.0.0.1:{server.server_port}"}):
                    for path in ("/health/", "/app/info"):
                        self.assertEqual(request("GET", path)[0], 302)
            finally:
                server.shutdown()
                worker.join()
        self.assertEqual(paths, ["/health/", "/app/info"])

    def test_incomplete_project_write_preserves_the_iap_assertion(self):
        root = Path(__file__).resolve().parents[3]
        expect_incomplete_body = runpy.run_path(str(root / "scripts/dc/smoke.py"))["expect_incomplete_body"]
        connection = Mock()
        connection.getresponse.return_value.__enter__ = Mock(return_value=Mock(status=408))
        connection.getresponse.return_value.__exit__ = Mock(return_value=False)
        with patch.dict(expect_incomplete_body.__globals__,
                        {"HTTPConnection": Mock(return_value=connection), "print": Mock()}):
            expect_incomplete_body("POST", "/project/update", b"title=Smoke", 408, timeout=20,
                                   content_type="application/x-www-form-urlencoded", assertion="compose-jwt")
        connection.putheader.assert_any_call("X-Goog-IAP-JWT-Assertion", "compose-jwt")
        connection.endheaders.assert_called_once_with(b"title=Smoke")

    def test_release_approval_scope_audit_fails_closed(self):
        script = self.workflow_script("Audit release approval variable scopes")
        mock = """
        gh() {
          if [[ "$1" == api && "$2" == "repos/test/snowman/environments/$TARGET/variables/"* ]]; then
            printf '%s\\n' "$2" >> "$CALLS"
            if [[ "$2" == */CLOUD_RUN_BOOTSTRAP_IMAGE && -n "${BOOTSTRAP_VARIABLE:-}" ]]; then
              printf '%s\\n' "$BOOTSTRAP_VARIABLE"
              return 0
            fi
            echo 'gh: HTTP 404' >&2
            return 1
          fi
          [[ "$1 $2 $3" == "api --paginate --slurp" ]] || return 1
          printf '%s\\n' "$4" >> "$CALLS"
          case "$4" in
            "repos/test/snowman/actions/variables?per_page=30") response=$REPO_VARIABLES ;;
            "repos/test/snowman/actions/organization-variables?per_page=30") response=$ORG_VARIABLES ;;
            "repos/test/snowman/environments/$TARGET/variables?per_page=30") response=$ENV_VARIABLES ;;
            *) return 1 ;;
          esac
          if [[ "$response" == 404 || "$response" == 403 ]]; then
            printf 'gh: HTTP %s\\n' "$response" >&2
            return 1
          fi
          printf '%s\\n' "$response"
        }
        """
        empty = [{"total_count": 0, "variables": []}]
        repo_call = "repos/test/snowman/actions/variables?per_page=30"
        org_call = "repos/test/snowman/actions/organization-variables?per_page=30"
        cases = [
            ("mock-token", empty, empty, "", [repo_call, org_call]),
            ("", empty, empty, "Set VARIABLE_SCOPE_AUDIT_TOKEN", []),
            ("mock-token", 404, empty, "Cannot audit variables", [repo_call]),
            ("mock-token", empty, 403, "Cannot audit organization-variables", [repo_call, org_call]),
            ("mock-token", empty, [{"total_count": 1, "variables": []}],
             "Cannot audit organization-variables", [repo_call, org_call]),
            ("mock-token", [{"total_count": 0, "variables": [{"value": "do-not-log"}]}], empty,
             "Cannot audit variables", [repo_call]),
        ]
        for name in ("APPROVED_LIQUIBASE_DIGEST", "CLOUD_RUN_CUTOVER_COMPLETE",
                     "CLOUD_RUN_CUTOVER_DRAIN_VERIFIED", "CLOUD_RUN_RETURN_IAM_VERIFIED", "CLOUD_RUN_BOOTSTRAP_IMAGE",
                     "PROGRAMMATIC_WRITER_CANARY_BACKEND", "PROGRAMMATIC_WRITER_CANARY_IAP_AUDIENCE"):
            first_page = {"total_count": 31, "variables": [{"name": f"UNRELATED_{i}"} for i in range(30)]}
            last_page = {"total_count": 31, "variables": [{"name": name.lower(), "value": "do-not-log"}]}
            pages = [first_page, last_page]
            cases.extend([
                ("mock-token", pages, empty, f"Remove {name} from variables scope", [repo_call]),
                ("mock-token", empty, pages, f"Remove {name} from organization-variables scope", [repo_call, org_call]),
            ])
        for token, repo, org, error, calls in cases:
            for target in ("staging", "production"):
                with self.subTest(target=target, error=error), tempfile.TemporaryDirectory() as temp:
                    call_log = Path(temp) / "calls"
                    output = Path(temp) / "environment"
                    result = subprocess.run(
                        ["bash", "-eo", "pipefail", "-c", mock + script],
                        env={**os.environ, "TARGET": target, "GH_TOKEN": token, "GITHUB_REPOSITORY": "test/snowman",
                             "REPO_VARIABLES": json.dumps(repo), "ORG_VARIABLES": json.dumps(org), "CALLS": str(call_log),
                             "ENV_VARIABLES": json.dumps(empty), "GITHUB_ENV": str(output),
                             "FIRST_CUTOVER": "false", "PREPARE_DC_RETURN": "false"},
                        capture_output=True, text=True,
                    )
                    expected_error = error
                    expected_calls = calls
                    if not error:
                        endpoint = f"repos/test/snowman/environments/{target}/variables"
                        expected_calls = [*calls, endpoint + "?per_page=30"]
                        if target == "production":
                            # Missing required production approval fails even with empty inventory.
                            expected_calls.append(endpoint + "/APPROVED_LIQUIBASE_DIGEST")
                            expected_error = "Cannot read APPROVED_LIQUIBASE_DIGEST"
                    self.assertEqual(result.returncode, int(bool(expected_error)), result.stdout + result.stderr)
                    self.assertIn(expected_error, result.stdout)
                    if not token:
                        self.assertIn(f"protected {target} environment", result.stdout)
                    self.assertNotIn("do-not-log", result.stdout + result.stderr)
                    self.assertEqual(call_log.read_text().splitlines() if call_log.exists() else [], expected_calls)

        for bootstrap in ("true", "false"):
            expected_calls = [repo_call, org_call, "repos/test/snowman/environments/staging/variables?per_page=30"]
            error = "Cannot list variables in the protected staging environment"
            with self.subTest(bootstrap=bootstrap), tempfile.TemporaryDirectory() as temp:
                call_log = Path(temp) / "calls"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "TARGET": "staging", "GH_TOKEN": "mock-token",
                         "GITHUB_REPOSITORY": "test/snowman", "STAGING_BOOTSTRAP": bootstrap,
                         "REPO_VARIABLES": json.dumps(empty), "ORG_VARIABLES": json.dumps(empty),
                         "ENV_VARIABLES": "403", "CALLS": str(call_log), "GITHUB_ENV": str(Path(temp) / "environment")},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stdout + result.stderr)
                self.assertIn(error, result.stdout)
                self.assertEqual(call_log.read_text().splitlines(), expected_calls)

        custom_image = "example.test/cloud-run/placeholder@" + APP_DIGEST
        for configured, expected in (("", BOOTSTRAP_IMAGE), (custom_image, custom_image), ("image:latest", None)):
            with self.subTest(configured=configured), tempfile.TemporaryDirectory() as temp:
                output = Path(temp) / "environment"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "TARGET": "staging", "GH_TOKEN": "mock-token",
                         "GITHUB_REPOSITORY": "test/snowman", "STAGING_BOOTSTRAP": "true",
                         "REPO_VARIABLES": json.dumps(empty), "ORG_VARIABLES": json.dumps(empty),
                         "CALLS": str(Path(temp) / "calls"), "GITHUB_ENV": str(output),
                         "ENV_VARIABLES": json.dumps([{"total_count": 1, "variables": [
                             {"name": "CLOUD_RUN_BOOTSTRAP_IMAGE"},
                         ]}]) if configured else json.dumps(empty),
                         "BOOTSTRAP_VARIABLE": json.dumps({"name": "CLOUD_RUN_BOOTSTRAP_IMAGE", "value": configured})},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(expected is None), result.stdout + result.stderr)
                if expected is None:
                    self.assertIn("must be a digest-pinned image", result.stdout)
                    self.assertNotIn("BOOTSTRAP_IMAGE=", output.read_text())
                else:
                    self.assertIn(f"BOOTSTRAP_IMAGE={expected}\n", output.read_text())

    def test_approval_values_come_from_the_environment_api(self):
        script = self.workflow_script("Audit release approval variable scopes")
        mock = """
        gh() {
          case "$*" in
            "api --paginate --slurp repos/test/snowman/actions/"*) echo '[{"total_count":0,"variables":[]}]' ;;
            "api --paginate --slurp repos/test/snowman/environments/production/variables?per_page=30")
              jq -c '[{total_count:length, variables:keys | map({name:.})}]' <<< "$ENV_VALUES" ;;
            "api repos/test/snowman/environments/production/variables/"*)
              printf '%s\\n' "${2##*/}" >> "$CALLS"
              jq -ec --arg name "${2##*/}" 'select(has($name)) | {name:$name, value:.[$name]}' <<< "$ENV_VALUES" ;;
            *) return 1 ;;
          esac
        }
        """
        digest, complete, drain, iam = (
            "APPROVED_LIQUIBASE_DIGEST", "CLOUD_RUN_CUTOVER_COMPLETE",
            "CLOUD_RUN_CUTOVER_DRAIN_VERIFIED", "CLOUD_RUN_RETURN_IAM_VERIFIED",
        )
        verifier = "APPROVED_RETURN_VERIFIER_DIGEST"
        app = "APPROVED_RETURN_APP_DIGEST"
        reviewed = "LIQUIBASE_REVIEWED_JOB_JSON"
        programmatic_backend = "PROGRAMMATIC_WRITER_CANARY_BACKEND"
        programmatic_audience = "PROGRAMMATIC_WRITER_CANARY_IAP_AUDIENCE"
        fake_password = "test-only-literal-value"

        def reviewed_job(password):
            return json.dumps({"template": {"template": {"containers": [
                {"env": [{"name": "LIQUIBASE_COMMAND_PASSWORD", **password}]}
            ]}}}, separators=(",", ":"))

        for first, returning, values, error in (
            (True, False, {digest: APP_DIGEST, drain: "maintenance-pin"}, ""),
            (False, False, {digest: APP_DIGEST, complete: "true"}, ""),
            (False, False, {digest: APP_DIGEST, complete: "true", programmatic_backend: "snowman-programmatic-canary",
                            programmatic_audience: "/projects/1/global/backendServices/5"}, ""),
            (False, True, {complete: "true", iam: "project/region/service", app: APP_DIGEST}, ""),
            (False, True, {complete: "true", iam: "project/region/service"}, app),
            (False, True, {complete: "true", iam: "project/region/service", app: APP_DIGEST, verifier: VERIFIER_DIGEST}, ""),
            (False, True, {complete: "true", iam: "project/region/service", app: APP_DIGEST}, verifier),
            (True, False, {digest: APP_DIGEST}, drain),
            (False, False, {digest: APP_DIGEST}, complete),
            (False, True, {complete: "true", app: APP_DIGEST}, iam),
            (False, False, {complete: "true"}, digest),
            (False, False, {digest: APP_DIGEST, complete: "bad\nFORGED=1"}, complete),
            (False, False, {digest: "", complete: "true"}, digest),
            (False, False, {digest: APP_DIGEST, complete: "true",
                            reviewed: reviewed_job({"value": fake_password})}, reviewed),
            (False, False, {digest: APP_DIGEST, complete: "true",
                            reviewed: reviewed_job({"valueSource": {"secretKeyRef": {
                                "secret": "example-secret", "version": "1"}}})}, ""),
        ):
            with self.subTest(first=first, returning=returning, error=error), tempfile.TemporaryDirectory() as temp:
                output, calls = Path(temp) / "environment", Path(temp) / "calls"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **dict.fromkeys(
                        (digest, complete, drain, iam, verifier, programmatic_backend, programmatic_audience),
                        "stale-queued-value"),
                         "TARGET": "production", "GH_TOKEN": "mock-token", "GITHUB_REPOSITORY": "test/snowman",
                         "GITHUB_ENV": str(output), "CALLS": str(calls), "ENV_VALUES": json.dumps(values),
                         "VERIFY_DC_RETURN_DIGEST": APP_DIGEST if verifier in values or error == verifier else "",
                         "FIRST_CUTOVER": str(first).lower(), "PREPARE_DC_RETURN": str(returning).lower()},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stdout + result.stderr)
                if error == reviewed:
                    self.assertIn("must be one job object", result.stdout)
                    self.assertNotIn(fake_password, result.stdout + result.stderr + output.read_text())
                    self.assertNotIn(f"{reviewed}=", output.read_text())
                elif error:
                    self.assertIn(f"Cannot read {error}", result.stdout)
                else:
                    environment = dict(line.split("=", 1) for line in output.read_text().splitlines())
                    self.assertTrue(environment.pop("DEPLOY_STARTED_AT").isdigit())
                    self.assertEqual(environment.pop("BOOTSTRAP_IMAGE"), BOOTSTRAP_IMAGE)
                    self.assertEqual(environment,
                                     {name: values.get(name, "") for name in (digest, complete, drain, iam, verifier, app,
                                                                              "LIQUIBASE_GUARD_STAGING_VERIFIED",
                                                                              "LIQUIBASE_REVIEWED_JOB_JSON",
                                                                              programmatic_backend, programmatic_audience)})
                    self.assertEqual(set(calls.read_text().splitlines()), set(values))

    def run_preflight(self, url, audience=None, backend_id="2",
                      iap_enabled=True, project="snowman-test", maintenance=None, project_number="1",
                      ownership_enforced=None, traffic=None, serving_modes=None, prepare=False,
                      event="workflow_dispatch", target="production", first_cutover=False, quartz=None,
                      drain_verified="snowman-maintenance", staging_bootstrap=False, serving_image=None,
                      serving_quartz="false", predns_id="3", predns_iap=True, predns_fence=True,
                      return_predns="absent", update=False, serving_instance=SQL_INSTANCE,
                      serving_digest=APP_DIGEST, serving_ready="True", bootstrap_image=BOOTSTRAP_IMAGE,
                      client_url="https://example.test/{clientId}", verify=False, registry_image_available=True,
                      read_only_fence=API_READ_ONLY_FENCE, canary_audience="", canary_backend_present=True,
                      programmatic_backend="", programmatic_audience="", live_programmatic_id="5", programmatic_iap=True):
        script = self.workflow_script("Check Terraform-managed release settings")
        if audience is None:
            audience = "/projects/1/global/backendServices/2"
            if first_cutover:
                audience += ",/projects/1/global/backendServices/3"
        settings = [
            {"name": "CLIENT_SYSTEM_PROJECTS_URL", "value": client_url},
            {"name": "IAP_AUDIENCE", "value": audience},
            {"name": "JMS_BROKER_URL", "value": url},
        ]
        if maintenance is not None:
            settings.append({"name": "MAINTENANCE_MODE", "value": maintenance})
        if ownership_enforced is not None:
            settings.append({"name": "USER_OWNERSHIP_ENFORCED", "value": ownership_enforced})
        if prepare:
            settings.append({"name": "QUARTZ_ENABLED", "value": "true"})
        if quartz is not None:
            settings.append({"name": "QUARTZ_ENABLED", "value": quartz})
        traffic = list(traffic) if traffic is not None else [{"revisionName": "snowman-active", "percent": 100}]
        if serving_modes is None:
            serving_modes = {"snowman-active": "false"}
        revisions = {
            name: {"metadata": {"name": name}, "spec": {"containers": [{"env": (
                [{"name": "MAINTENANCE_MODE", "value": mode}] if mode is not None else []
            ) + [
                {"name": "QUARTZ_ENABLED", "value": serving_quartz},
            ] + database_env(serving_instance)}]}}
            for name, mode in serving_modes.items()
        }
        for revision in revisions.values():
            revision["spec"]["containers"][0]["image"] = serving_image
            revision["status"] = {"imageDigest": serving_digest,
                                  "conditions": [{"type": "Ready", "status": serving_ready}]}
        service = {"spec": {"template": {"spec": {"containers": [{"env": settings}]}}},
                   "status": {"traffic": traffic}}
        if project_number is not None:
            service["metadata"] = {"namespace": project_number}
        mock = """gcloud() {
          case "$1 $2 $3" in
            "auth configure-docker us-central1-docker.pkg.dev") [[ "$4" == --quiet ]] ;;
            "run services describe") printf '%s\\n' "$MOCK_SERVICE" ;;
            "run revisions describe") jq -ec --arg name "$4" '.[$name]' <<< "$MOCK_REVISIONS" ;;
            "compute backend-services describe")
              [[ $# == 8 && "$5" == --global && "$6" == --project && "$7" == snowman-test ]] || return 1
              case "$4 $8" in
                "snowman --format=json(id,iap.enabled)") [[ -n "$MOCK_BACKEND" ]] && printf '%s\\n' "$MOCK_BACKEND" ;;
                "snowman-predns --format=json(id,iap.enabled)") printf '%s\\n' "$MOCK_PREDNS" ;;
                "snowman-browser-canary --format=json(id,iap.enabled)")
                  [[ "$MOCK_CANARY_BACKEND_PRESENT" == true ]] && printf '%s\\n' '{"id":"4","iap":{"enabled":true}}' ;;
                "snowman-programmatic-canary --format=json(id,iap.enabled)")
                  [[ -n "$MOCK_PROGRAMMATIC_BACKEND" ]] && printf '%s\\n' "$MOCK_PROGRAMMATIC_BACKEND" ;;
                "snowman-predns --format=json")
                  if [[ "$FIRST_CUTOVER" == true ]]; then
                    jq -ec '. + {name:"snowman-predns", securityPolicy:"projects/snowman-test/global/securityPolicies/snowman-predns"}' <<< "$MOCK_PREDNS"
                    return
                  fi
                  case "$MOCK_RETURN_PREDNS" in
                    absent)
                      printf '%s\\n' 'ERROR: (gcloud.compute.backend-services.describe) Could not fetch resource:' \
                        " - The resource 'projects/snowman-test/global/backendServices/snowman-predns' was not found" >&2
                      return 1 ;;
                    denied) echo 'Permission denied (or it may not exist)' >&2; return 1 ;;
                    present) jq -ec '. + {name:"snowman-predns", securityPolicy:"projects/snowman-test/global/securityPolicies/snowman-predns"}' <<< "$MOCK_PREDNS" ;;
                    *) printf '%s\\n' '{}' ;;
                  esac ;;
                "snowman --format=json")
                  jq -nc --arg path "projects/snowman-test/global/securityPolicies/$4" '{securityPolicy:$path}' ;;
                *) return 1 ;;
              esac ;;
            "compute security-policies describe")
              [[ "$4" == snowman || ( "$4" == snowman-predns && "$MOCK_PREDNS_FENCE" == true ) ]] || return 1
              printf '%s\\n' "$MOCK_POLICY" ;;
            *) return 1 ;;
          esac
        }
        docker() {
          case "$1" in
            pull)
              [[ "$2" == "$ARTIFACT_REGISTRY_REPOSITORY/snowman@$APPROVED_RETURN_APP_DIGEST" &&
                 "$MOCK_REGISTRY_IMAGE_AVAILABLE" == true ]] ;;
            run)
              shift
              local mount="type=bind,source=$validator_dir/CheckReturnClientProjectsUrl.class,target=/app/CheckReturnClientProjectsUrl.class,readonly"
              local expected=(--rm --interactive --pull=never --network none --read-only
                --cap-drop ALL --security-opt no-new-privileges --user 10001:10001
                --mount "$mount" --entrypoint /usr/bin/env
                "$ARTIFACT_REGISTRY_REPOSITORY/snowman@$APPROVED_RETURN_APP_DIGEST"
                -i /opt/java/openjdk/bin/java -XX:-UsePerfData -cp /app:/app/Snowman.jar CheckReturnClientProjectsUrl)
              [[ "$#" == "${#expected[@]}" && -f "$validator_dir/CheckReturnClientProjectsUrl.class" ]] || return 98
              local arg
              for arg in "${expected[@]}"; do [[ "$1" == "$arg" ]] || return 98; shift; done
              env -i "$(type -P java)" -cp "$validator_dir:$PWD/target/Snowman.jar" CheckReturnClientProjectsUrl ;;
            *) return 1 ;;
          esac
        }
        java() {
          if [[ "$UPDATE_DC_RETURN" == true || -n "$VERIFY_DC_RETURN_DIGEST" ]]; then
            return 99
          fi
          if [[ "$PREPARE_DC_RETURN" == true ]]; then
            return 99
          fi
          command java "$@"
        }
        """
        with tempfile.TemporaryDirectory() as temp:
            return subprocess.run(
                ["bash", "-eo", "pipefail", "-c", mock + script],
                env={**os.environ, "GCP_PROJECT_ID": project, "GCP_REGION": "us-central1",
                     "BROWSER_WRITER_CANARY_IAP_AUDIENCE": canary_audience,
                     "MOCK_CANARY_BACKEND_PRESENT": str(canary_backend_present).lower(),
                     "PROGRAMMATIC_WRITER_CANARY_BACKEND": programmatic_backend,
                     "PROGRAMMATIC_WRITER_CANARY_IAP_AUDIENCE": programmatic_audience,
                     "MOCK_PROGRAMMATIC_BACKEND": json.dumps({"id": live_programmatic_id, "iap": {
                         "enabled": programmatic_iap}}) if live_programmatic_id else "",
                     "CLOUD_SQL_INSTANCE_NAME": SQL_INSTANCE, "GITHUB_OUTPUT": str(Path(temp) / "output"),
                     "GITHUB_EVENT_NAME": event, "TARGET": target, "PREPARE_DC_RETURN": str(prepare).lower(),
                     "FIRST_CUTOVER": str(first_cutover).lower(), "VERIFY_DC_RETURN_DIGEST": APP_DIGEST if verify else "",
                     "PREPARE_DC_RETURN_DIGEST": APP_DIGEST if prepare and not verify else "",
                     "MOCK_REGISTRY_IMAGE_AVAILABLE": str(registry_image_available).lower(),
                     "GOOGLE_APPLICATION_CREDENTIALS": str(Path(temp) / "mock-adc.json"),
                     "CLOUDSDK_AUTH_CREDENTIAL_FILE_OVERRIDE": str(Path(temp) / "mock-adc.json"),
                     "UPDATE_DC_RETURN": str(update).lower(),
                     "APPROVED_RETURN_APP_DIGEST": APP_DIGEST,
                     "STAGING_BOOTSTRAP": str(staging_bootstrap).lower(), "BOOTSTRAP_IMAGE": bootstrap_image,
                     "ARTIFACT_REGISTRY_REPOSITORY": "us-central1-docker.pkg.dev/snowman-test/snowman",
                     "MOCK_PREDNS": json.dumps({"id": predns_id, "iap": {"enabled": predns_iap}}) if predns_id else "",
                     "MOCK_PREDNS_FENCE": str(predns_fence).lower(),
                     "MOCK_RETURN_PREDNS": return_predns,
                     "MOCK_POLICY": json.dumps({"rules": [{"priority": 10, "action": "deny(502)", "match": {
                         "expr": {"expression": read_only_fence}}}]}),
                     "CLOUD_RUN_CUTOVER_DRAIN_VERIFIED": drain_verified,
                     "MOCK_SERVICE": json.dumps(service), "MOCK_REVISIONS": json.dumps(revisions),
                     "MOCK_BACKEND": json.dumps({"id": backend_id, "iap": {"enabled": iap_enabled}}) if backend_id else ""},
                capture_output=True, text=True,
            )

    def test_client_url_requires_exactly_one_literal_placeholder(self):
        for url, accepted in (
            ("https://example.test/projects/{clientId}", True),
            ("https://example.test/projects?client={clientId}", True),
            ("https://example.test/projects/{clientId:digits}", False),
            ("https://example.test/projects/{clientId}?other={clientId:digits}", False),
            ("https://example.test/projects/{clientId}?other={clientId}", False),
            ("https://example.test/projects/{clientId}#}", False),
            ("https://example.test/projects/{/{clientId}", False),
            ("https://example.test/projects#{clientId}", False),
        ):
            with self.subTest(url=url):
                result = self.run_preflight("ssl://host:61617", client_url=url)
                self.assertEqual(result.returncode, 0 if accepted else 1, result.stderr)
                if not accepted:
                    self.assertIn("CLIENT_SYSTEM_PROJECTS_URL with exactly one literal {clientId}", result.stderr)

    def test_client_url_must_pass_application_validation(self):
        for url, accepted in (
            ("https://example.test/items/{clientId}?filter=[a|b]", False),
            ("https://example.test/items/{clientId}?filter=[a%7Cb]#section[1]", True),
            ("https://example.test/items/[{clientId}]", False),
            ("https://example.test/items/{clientId}#section#other", False),
            ("https://example.test/café/{clientId}?filter=東京", True),
            ("https://example.test/projects?client={clientId}&filter=a%20b%25", True),
            ("http://127.0.0.2:8080/{clientId}", True),
            ("http://[::1]:8080/{clientId}", True),
            ("http://[::ffff:7f00:1]/{clientId}", True),
            ("https://[::ffff:127.0.0.1]/{clientId}", False),
            ("http://example.test/{clientId}", False),
            ("http://[::2]/{clientId}", False),
            ("ftp://example.test/{clientId}", False),
            ("https:///projects/{clientId}", False),
            ("https://bad_host.test/{clientId}", False),
            ("https://example.test:65536/{clientId}", False),
            ("https://{clientId}@example.test/projects", False),
            ("https://example.test/{clientId}?filter=a b", False),
            ("https://example.test/{clientId}\n", False),
            ("https://example.test/{clientId}?filter=a\tb", False),
            ("https://example.test/{clientId}?filter=a\u00a0b", False),
            ("https://example.test/{clientId}?filter=%", False),
            ("https://example.test/{clientId}?filter=%0", False),
            ("https://example.test/{clientId}?filter=%GG", False),
            *((f"https://example.test/{{clientId}}?filter={char}", False) for char in '"<>\\^`|'),
        ):
            with self.subTest(url=url):
                result = self.run_preflight("ssl://host:61617", client_url=url)
                self.assertEqual(result.returncode, 0 if accepted else 1, result.stderr)
                if not accepted:
                    self.assertIn("CLIENT_SYSTEM_PROJECTS_URL with exactly one literal {clientId}", result.stderr)

    def test_client_url_validation_follows_return_dispatch(self):
        common = {"traffic": [{"revisionName": "snowman-maintenance", "percent": 100}],
                  "serving_modes": {"snowman-maintenance": "true"}}
        for mode, url, available, accepted in (
            ("prepare", "https://example.test/{clientId}", True, True),
            ("prepare", "https://example.test/{clientId}?q=a b", True, False),
            ("prepare", "https://example.test/{clientId}", False, False),
            ("verify", "https://example.test/{clientId}?q=a b", False, True),
            ("update", "https://example.test/{clientId}?q=a b", False, True),
        ):
            with self.subTest(mode=mode, url=url, available=available):
                result = self.run_preflight(
                    "ssl://host:61617", prepare=mode != "update", verify=mode == "verify",
                    update=mode == "update", maintenance=str(mode == "update").lower(),
                    quartz="false" if mode == "update" else "true",
                    client_url=url, registry_image_available=available, **common,
                )
                self.assertEqual(result.returncode, int(not accepted), result.stdout + result.stderr)
                if not accepted and available:
                    self.assertIn("CLIENT_SYSTEM_PROJECTS_URL with exactly one literal {clientId}", result.stderr)

    def test_return_preflight_rejects_a_method_only_fence(self):
        result = self.run_preflight(
            "ssl://host:61617", prepare=True, maintenance="false", quartz="true",
            read_only_fence=METHOD_ONLY_FENCE,
            traffic=[{"revisionName": "snowman-maintenance", "percent": 100}],
            serving_modes={"snowman-maintenance": "true"},
        )
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertIn("Enable return_api_read_only", result.stderr)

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
        live_audience = "/projects/1/global/backendServices/2"
        other_audience = "/projects/1/global/backendServices/4"
        for audiences in (f"{live_audience},{other_audience}", f"{other_audience},{live_audience}"):
            with self.subTest(audiences=audiences):
                mixed = self.run_preflight(url, audience=audiences)
                self.assertEqual(mixed.returncode, 1)
                self.assertIn("current Snowman IAP project number and backend ID", mixed.stderr)
        duplicates = self.run_preflight(url, audience=f"{live_audience}, {live_audience}")
        self.assertEqual(duplicates.returncode, 0, duplicates.stderr)
        other_project = self.run_preflight(url, audience="/projects/9/global/backendServices/2", project_number="9")
        self.assertEqual(other_project.returncode, 0, other_project.stderr)
        for number in (None, "", "0", "snowman-test"):
            with self.subTest(project_number=number):
                invalid = self.run_preflight(url, project_number=number)
                self.assertEqual(invalid.returncode, 1)
                self.assertIn("The Cloud Run service metadata.namespace", invalid.stderr)
        iap_disabled = self.run_preflight(url, iap_enabled=False)
        self.assertEqual(iap_disabled.returncode, 1)
        self.assertIn("Enable IAP on the public Snowman API backend", iap_disabled.stderr)
        unreadable = self.run_preflight(url, backend_id="")
        self.assertEqual(unreadable.returncode, 1)
        self.assertIn("compute.backendServices.get", unreadable.stderr)
        self.assertIn("snowmanCiBackendReader", unreadable.stderr)
        wrong_target = self.run_preflight(url, project="other-project")
        self.assertEqual(wrong_target.returncode, 1)
        self.assertIn("Cannot read the Snowman IAP backend", wrong_target.stderr)

    def test_pre_dns_audience_must_match_the_live_backend(self):
        main = "/projects/1/global/backendServices/2"
        predns = "/projects/1/global/backendServices/3"
        unexpected = "/projects/1/global/backendServices/4"
        for values, backend, enabled, success in (
            (f"{main},{predns}", "3", True, True),
            (f"{predns}, {main}", "3", True, True),
            (main, "", True, True),
            (predns, "3", True, False),
            (f"{main},{predns}", "", True, False),
            (f"{main},{predns},{unexpected}", "3", True, False),
            (f"{main},{predns}", "4", True, False),
            (f"{main},{predns}", "2", True, False),
            (f"{main},{predns}", "3", False, False),
            (f"{main},{predns}", "0", True, False),
        ):
            with self.subTest(values=values, backend=backend, enabled=enabled):
                result = self.run_preflight("ssl://host:61617", audience=values, predns_id=backend, predns_iap=enabled)
                self.assertEqual(result.returncode, int(not success), result.stderr)

    def test_browser_canary_audience_is_optional_and_distinct_from_public_backends(self):
        main = "/projects/1/global/backendServices/2"
        predns = "/projects/1/global/backendServices/3"
        canary = "/projects/1/global/backendServices/4"
        for values, expected, success in (
            (f"{main},{canary}", canary, True),
            (f"{main},{predns},{canary}", canary, True),
            (f"{main},{canary}", "", False),
            (f"{main},{predns}", predns, False),
            (main, canary, False),
            (f"{main},/projects/9/global/backendServices/4", "/projects/9/global/backendServices/4", False),
        ):
            with self.subTest(values=values, expected=expected):
                result = self.run_preflight("ssl://host:61617", audience=values, canary_audience=expected)
                self.assertEqual(result.returncode, int(not success), result.stderr)

    def test_programmatic_canary_requires_its_distinct_live_iap_audience(self):
        main, predns, browser, programmatic, wrong = [
            f"/projects/1/global/backendServices/{backend}" for backend in range(2, 7)
        ]
        backend = "snowman-programmatic-canary"
        for audiences, name, expected, live_id, iap, error in (
            (main, "", "", "", False, ""),
            (f"{main},{programmatic}", backend, programmatic, "5", True, ""),
            (f"{main},{predns},{browser},{programmatic}", backend, programmatic, "5", True, ""),
            (main, backend, programmatic, "5", True, "IAP_AUDIENCE is missing"),
            (f"{main},{wrong}", backend, wrong, "5", True, "Require the live IAP-enabled"),
            (f"{main},{programmatic}", backend, programmatic, "5", False, "Require the live IAP-enabled"),
            (f"{main},{programmatic}", backend, programmatic, "", True, "Require the live IAP-enabled"),
            (f"{main},{programmatic}", "", programmatic, "5", True, "Set PROGRAMMATIC_WRITER_CANARY_BACKEND"),
            (main, backend, "", "5", True, "Set PROGRAMMATIC_WRITER_CANARY_BACKEND"),
            (f"{main},{predns}", "snowman-predns", predns, "3", True, "Set PROGRAMMATIC_WRITER_CANARY_BACKEND"),
            (f"{main},{browser}", backend, browser, "4", True, "Set PROGRAMMATIC_WRITER_CANARY_BACKEND"),
            (f"{main},{programmatic}", "", "", "", False, "IAP_AUDIENCE must match"),
        ):
            with self.subTest(audiences=audiences, name=name, expected=expected, live_id=live_id, iap=iap):
                result = self.run_preflight("ssl://host:61617", audience=audiences, programmatic_backend=name,
                                            programmatic_audience=expected, live_programmatic_id=live_id,
                                            programmatic_iap=iap,
                                            canary_audience=browser if browser in audiences.split(",") else "")
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                self.assertIn(error, result.stderr)

    def test_retired_canary_requires_unsetting_github_audience(self):
        for configured in (True, False):
            with self.subTest(configured=configured):
                result = self.run_preflight("ssl://host:61617", canary_backend_present=False,
                                            canary_audience="/projects/1/global/backendServices/4" if configured else "")
                self.assertEqual(result.returncode, int(configured), result.stderr)
                if configured:
                    self.assertIn("unset BROWSER_WRITER_CANARY_IAP_AUDIENCE", result.stderr)

    def test_return_requires_the_write_fence_on_the_pre_dns_backend(self):
        main = "/projects/1/global/backendServices/2"
        dual = main + ",/projects/1/global/backendServices/3"
        for audiences, state, fenced, error in (
            (dual, "present", True, ""),
            (dual, "present", False, "write block on snowman-predns"),
            (main, "present", True, "IAP_AUDIENCE must match"),
            (main, "absent", True, ""),
            (main, "denied", True, "Cannot establish whether snowman-predns exists"),
            (main, "malformed", True, "Unexpected snowman-predns backend response"),
        ):
            with self.subTest(audiences=audiences, state=state, fenced=fenced):
                result = self.run_preflight("ssl://host:61617", audience=audiences, prepare=True,
                                            maintenance="false", quartz="true", predns_fence=fenced, return_predns=state,
                                            traffic=[{"revisionName": "snowman-maintenance", "percent": 100}],
                                            serving_modes={"snowman-maintenance": "true"})
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                self.assertIn(error, result.stderr)

    def test_return_update_requires_live_fences_and_promoted_maintenance_pin(self):
        audience = "/projects/1/global/backendServices/2,/projects/1/global/backendServices/3"
        for fence, latest, mode, quartz, instance, error in (
            (True, False, "true", "false", SQL_INSTANCE, ""),
            (False, False, "true", "false", SQL_INSTANCE, "write block on snowman-predns"),
            (True, True, "true", "false", SQL_INSTANCE, "Require a maintenance pin"),
            (True, False, "false", "false", SQL_INSTANCE, "does not match the requested release mode"),
            (True, False, "true", "true", SQL_INSTANCE, "does not match the requested release mode"),
            (True, False, "true", "false", "former-primary", "pin a maintenance revision against the promoted"),
        ):
            with self.subTest(fence=fence, latest=latest, mode=mode, quartz=quartz, instance=instance):
                result = self.run_preflight("ssl://host:61617", update=True, audience=audience, maintenance="true",
                                            quartz="false", return_predns="present", predns_fence=fence,
                                            traffic=[{"revisionName": "snowman-maintenance", "percent": 100,
                                                      "latestRevision": latest}],
                                            serving_modes={"snowman-maintenance": mode}, serving_quartz=quartz,
                                            serving_instance=instance)
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                self.assertIn(error, result.stdout + result.stderr)

    def test_return_requires_a_ready_maintenance_pin_at_the_approved_digest(self):
        for update in (False, True):
            for digest, ready in ((APP_DIGEST, "True"), (None, "True"),
                                  ("sha256:" + "b" * 64, "True"), (APP_DIGEST, "False")):
                with self.subTest(update=update, digest=digest, ready=ready):
                    result = self.run_preflight("ssl://host:61617", update=update, prepare=not update,
                                                maintenance=str(update).lower(), quartz="false" if update else None,
                                                traffic=[{"revisionName": "snowman-maintenance", "percent": 100}],
                                                serving_modes={"snowman-maintenance": "true"},
                                                serving_digest=digest, serving_ready=ready)
                    accepted = digest == APP_DIGEST and ready == "True"
                    self.assertEqual(result.returncode, int(not accepted), result.stderr)
                    if not accepted:
                        self.assertIn("Leave both DC routes in place", result.stdout)

    def test_maintenance_mode_blocks_releases(self):
        url = "ssl://host:61617"
        drained = self.run_preflight(url, maintenance="true")
        self.assertEqual(drained.returncode, 1)
        self.assertIn("End Cloud Run maintenance mode", drained.stderr)
        active = self.run_preflight(url, maintenance="false")
        self.assertEqual(active.returncode, 0, active.stderr)

    def test_first_cutover_configuration_blocks_normal_production_and_return_until_signoff(self):
        script = self.workflow_script("Check rollout configuration")
        for first, signed_off, prepare, event, target, expected in (
            (True, False, False, "workflow_dispatch", "production", 0),
            (True, True, False, "workflow_dispatch", "production", 1),
            (True, False, True, "workflow_dispatch", "production", 1),
            (True, False, False, "push", "production", 1),
            (True, False, False, "workflow_dispatch", "staging", 1),
            (False, False, False, "workflow_dispatch", "production", 1),
            (False, False, True, "workflow_dispatch", "production", 1),
            (False, True, True, "workflow_dispatch", "production", 0),
            (False, True, False, "workflow_dispatch", "production", 0),
            (False, False, False, "push", "staging", 0),
        ):
            with self.subTest(first=first, complete=signed_off, prepare=prepare, event=event, target=target):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", script],
                    env={**os.environ, "FIRST_CUTOVER": str(first).lower(),
                         "CLOUD_RUN_CUTOVER_COMPLETE": str(signed_off).lower(),
                         "PREPARE_DC_RETURN": str(prepare).lower(), "VERIFY_DC_RETURN_DIGEST": "",
                         "PREPARE_DC_RETURN_DIGEST": APP_DIGEST if prepare else "", "APPROVED_RETURN_APP_DIGEST": APP_DIGEST,
                         "GITHUB_EVENT_NAME": event, "TARGET": target, "GCP_PROJECT_ID": "snowman-test",
                         "GCP_REGION": "us-central1", "CLOUD_RUN_SERVICE": "snowman", "LIQUIBASE_JOB": "liquibase",
                         "ARTIFACT_REGISTRY_REPOSITORY": "us-central1-docker.pkg.dev/snowman-test/snowman",
                         "HEALTH_HOST": "release.example.test", "GCP_WIF_PROVIDER": "provider",
                         "GCP_DEPLOY_SERVICE_ACCOUNT": "deploy@example.test"},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)

    def test_prepare_return_workflow_reuses_the_dispatch_digest_without_building(self):
        workflows = Path(__file__).resolve().parents[3] / ".github/workflows"
        caller = (workflows / "dc-smoke.yml").read_text()
        deploy = (workflows / "cloud-run-deploy.yml").read_text()
        staging = caller.split("\n  staging:\n", 1)[1].split("\n  production:\n", 1)[0]
        production = caller.split("\n  production:\n", 1)[1]
        self.assertIn("prepare_dc_return_digest: ${{ !inputs.promote_to_production && inputs.prepare_dc_return_digest || '' }}",
                      staging)
        self.assertIn("prepare_dc_return_digest: ${{ inputs.prepare_dc_return_digest }}", production)
        self.assertIn("PREPARE_DC_RETURN_DIGEST: ${{ inputs.prepare_dc_return_digest }}", deploy.split("    steps:", 1)[0])
        for step in ("- uses: actions/download-artifact@", "- run: docker load --input snowman-images.tar.gz",
                     "- name: Push the release images to Artifact Registry"):
            with self.subTest(step=step):
                block = deploy.split(step, 1)[1].split("\n      - ", 1)[0]
                self.assertIn('if: "!inputs.prepare_dc_return && !inputs.update_dc_return && inputs.verify_dc_return_digest == \'\' && inputs.liquibase_execution == \'\'"', block)
        for step in ("Build the production application image", "Smoke-test the production application entrypoint"):
            block = caller.split(f"- name: {step}\n", 1)[1].split("\n      - ", 1)[0]
            self.assertIn('if: "!inputs.prepare_dc_return && !inputs.update_dc_return && inputs.verify_dc_return_digest == \'\'"', block)
        for step in ("Build simulated DC and Liquibase images", "Smoke-test all Snowman endpoints",
                     "Smoke-test enforced user ownership", "Smoke-test maintenance mode"):
            block = caller.split(f"- name: {step}\n", 1)[1].split("\n      - ", 1)[0]
            self.assertNotIn("if:", block)
        smoke = caller.split("\n  smoke:\n", 1)[1].split("\n  staging:\n", 1)[0]
        for step in ("- name: Export the release images", "- uses: actions/upload-artifact@"):
            block = smoke.split(step, 1)[1].split("\n      - ", 1)[0]
            self.assertRegex(block, r"(?m)^ *if: .*&& !inputs\.prepare_dc_return &&")

    def test_prepare_return_requires_the_protected_staging_digest(self):
        script = self.workflow_script("Check rollout configuration")
        for requested, rehearsed, expected in (
            (APP_DIGEST, APP_DIGEST, 0),
            (APP_DIGEST, VERIFIER_DIGEST, 1),
            (APP_DIGEST, "", 1),
            ("", APP_DIGEST, 1),
            ("latest", "latest", 1),
        ):
            with self.subTest(requested=requested, rehearsed=rehearsed):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", script],
                    env={**os.environ, "FIRST_CUTOVER": "false", "STAGING_BOOTSTRAP": "false",
                         "PREPARE_DC_RETURN": "true", "VERIFY_DC_RETURN_DIGEST": "",
                         "PREPARE_DC_RETURN_DIGEST": requested, "APPROVED_RETURN_APP_DIGEST": rehearsed,
                         "GITHUB_EVENT_NAME": "workflow_dispatch", "TARGET": "staging",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1",
                         "CLOUD_RUN_SERVICE": "snowman", "LIQUIBASE_JOB": "liquibase",
                         "ARTIFACT_REGISTRY_REPOSITORY": "us-central1-docker.pkg.dev/snowman-test/snowman",
                         "HEALTH_HOST": "release.example.test", "GCP_WIF_PROVIDER": "provider",
                         "GCP_DEPLOY_SERVICE_ACCOUNT": "deploy@example.test"},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
                if expected:
                    self.assertIn("match APPROVED_RETURN_APP_DIGEST", result.stdout)

    def test_registry_host_and_path_are_bound_to_google_resource_segments(self):
        script = self.workflow_script("Check rollout configuration")
        for region, project, repository, error in (
            ("us-central1", "snowman-test", "snowman", ""),
            ("example.test/", "snowman-test", "snowman", "Google resource segments"),
            ("us-central1", "snowman-test/other", "snowman", "Google resource segments"),
            ("us-central1", "snowman-test", "other/snowman", "Artifact Registry URL"),
        ):
            with self.subTest(region=region, project=project, repository=repository):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", script],
                    env={**os.environ, "FIRST_CUTOVER": "false", "STAGING_BOOTSTRAP": "false",
                         "PREPARE_DC_RETURN": "true", "VERIFY_DC_RETURN_DIGEST": APP_DIGEST,
                         "APPROVED_RETURN_APP_DIGEST": APP_DIGEST,
                         "GITHUB_EVENT_NAME": "workflow_dispatch", "TARGET": "staging",
                         "GCP_PROJECT_ID": project, "GCP_REGION": region, "CLOUD_RUN_SERVICE": "snowman",
                         "LIQUIBASE_JOB": "liquibase", "HEALTH_HOST": "release.example.test",
                         "GCP_WIF_PROVIDER": "provider", "GCP_DEPLOY_SERVICE_ACCOUNT": "deploy@example.test",
                         "ARTIFACT_REGISTRY_REPOSITORY": f"{region}-docker.pkg.dev/{project}/{repository}"},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stdout + result.stderr)
                self.assertIn(error, result.stdout)

    def test_normal_staging_preflight_requires_explicit_maintenance_off(self):
        for template, serving, error in (
            ("false", "false", ""),
            (None, "false", "in the staging service template"),
            ("true", "false", "in the staging service template"),
            ("false", None, "Serving revision snowman-active does not match"),
            ("false", "true", "Serving revision snowman-active does not match"),
        ):
            with self.subTest(template=template, serving=serving):
                result = self.run_preflight("ssl://mq.example.test:61617", target="staging",
                                            maintenance=template, serving_modes={"snowman-active": serving})
                self.assertEqual(result.returncode, int(bool(error)), result.stdout + result.stderr)
                if error:
                    self.assertIn(error, result.stderr)

    def test_staging_bootstrap_requires_the_placeholder_and_safe_template(self):
        for image, quartz, maintenance, success in (
            (BOOTSTRAP_IMAGE, "false", "true", True),
            ("unapproved/image", "false", "true", False),
            (BOOTSTRAP_IMAGE, "true", "true", False),
            (BOOTSTRAP_IMAGE, "false", "false", False),
        ):
            with self.subTest(image=image, quartz=quartz, maintenance=maintenance):
                result = self.run_preflight(
                    "ssl://mq.example.test:61617", target="staging", staging_bootstrap=True,
                    maintenance=maintenance, quartz=quartz, serving_image=image, drain_verified="",
                    traffic=[{"revisionName": "snowman-active", "percent": 100, "latestRevision": True}],
                )
                self.assertEqual(result.returncode, int(not success), result.stderr)

    def test_staging_bootstrap_accepts_only_the_configured_placeholder(self):
        custom = "example.test/cloud-run/placeholder@" + APP_DIGEST
        for image, success in ((custom, True), (BOOTSTRAP_IMAGE, False)):
            with self.subTest(image=image):
                result = self.run_preflight(
                    "ssl://mq.example.test:61617", target="staging", staging_bootstrap=True,
                    maintenance="true", quartz="false", serving_image=image, drain_verified="",
                    bootstrap_image=custom,
                    traffic=[{"revisionName": "snowman-active", "percent": 100, "latestRevision": True}],
                )
                self.assertEqual(result.returncode, int(not success), result.stderr)

    def test_staging_bootstrap_retries_only_on_a_safe_digest_pinned_snowman_revision(self):
        app = "us-central1-docker.pkg.dev/snowman-test/snowman/snowman"
        for image, maintenance, quartz, success in (
            (f"{app}@{APP_DIGEST}", "true", "false", True),
            (f"{app}@{APP_DIGEST}", "false", "false", False),
            (f"{app}@{APP_DIGEST}", "true", "true", False),
            (f"{app}:latest", "true", "false", False),
            (f"{app}-other@{APP_DIGEST}", "true", "false", False),
        ):
            with self.subTest(image=image, maintenance=maintenance, quartz=quartz):
                result = self.run_preflight(
                    "ssl://mq.example.test:61617", target="staging", staging_bootstrap=True,
                    maintenance="true", quartz="false", serving_image=image, drain_verified="",
                    serving_modes={"snowman-active": maintenance}, serving_quartz=quartz,
                    traffic=[{"revisionName": "snowman-active", "percent": 100}],
                )
                self.assertEqual(result.returncode, int(not success), result.stderr)

    def test_first_cutover_requires_safe_template_and_pinned_maintenance(self):
        pin = {"revisionName": "snowman-maintenance", "percent": 100}
        for maintenance, quartz, serving, traffic, expected in (
            ("true", "false", "true", [pin], 0),
            ("true", "true", "true", [pin], 1),
            ("false", "false", "true", [pin], 1),
            ("true", "false", "false", [pin], 1),
            ("true", "false", "true", [dict(pin, latestRevision=True)], 1),
            ("true", "false", "true", [pin, {"tag": "old", "revisionName": "snowman-old"}], 1),
        ):
            with self.subTest(maintenance=maintenance, quartz=quartz, serving=serving, traffic=traffic):
                result = self.run_preflight("ssl://host:61617", maintenance=maintenance, quartz=quartz,
                                            traffic=traffic, serving_modes={"snowman-maintenance": serving},
                                            first_cutover=True)
                self.assertEqual(result.returncode, expected, result.stderr)

    def test_first_cutover_requires_operator_drain_for_exact_maintenance_revision(self):
        for drain_verified in ("", "snowman-old", "snowman-maintenance"):
            with self.subTest(drain_verified=drain_verified):
                result = self.run_preflight("ssl://host:61617", maintenance="true", quartz="false",
                                            traffic=[{"revisionName": "snowman-maintenance", "percent": 100}],
                                            serving_modes={"snowman-maintenance": "true"}, first_cutover=True,
                                            drain_verified=drain_verified)
                self.assertEqual(result.returncode, int(drain_verified != "snowman-maintenance"), result.stderr)
                if result.returncode:
                    self.assertIn("Complete the operator revision drain", result.stderr)

    def test_first_cutover_requires_the_primary_and_permanent_pre_dns_write_fences(self):
        for expression, predns_fence, error in (
            (API_READ_ONLY_FENCE, True, ""),
            ("true", True, "Enable cutover_api_read_only"),
            (API_READ_ONLY_FENCE, False, "write block on snowman-predns"),
        ):
            with self.subTest(expression=expression, predns_fence=predns_fence):
                result = self.run_preflight(
                    "ssl://host:61617", maintenance="true", quartz="false",
                    traffic=[{"revisionName": "snowman-maintenance", "percent": 100}],
                    serving_modes={"snowman-maintenance": "true"}, first_cutover=True,
                    read_only_fence=expression, predns_fence=predns_fence,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                if error:
                    self.assertIn(error, result.stderr)

    def test_first_cutover_verifies_revision_settings_and_does_not_route(self):
        script = self.workflow_script("Verify first cutover revision remains in maintenance")
        mock = """gcloud() {
          case "$1 $2 $3" in
            "run revisions describe") printf '%s\\n' "$MOCK_REVISION" ;;
            "run services describe") printf '%s\\n' "$MOCK_SERVICE" ;;
            *) return 1 ;;
          esac
        }
        """
        cases = (
            ("true", "false", APP_DIGEST, "snowman-maintenance", 0),
            ("true", "true", APP_DIGEST, "snowman-maintenance", 1),
            ("false", "false", APP_DIGEST, "snowman-maintenance", 1),
            ("true", "false", "sha256:" + "b" * 64, "snowman-maintenance", 1),
            ("true", "false", APP_DIGEST, "snowman-cutover", 1),
        )
        for maintenance, quartz, live_digest, pin, expected, *bootstrap_retry in (
            *cases,
            ("true", "false", APP_DIGEST, "snowman-cutover", 0, False),
            ("true", "false", APP_DIGEST, "snowman-cutover", 0, True),
            ("true", "false", VERIFIER_DIGEST, "snowman-cutover", 1, False),
        ):
            maintenance_revision = "snowman-cutover" if bootstrap_retry else "snowman-maintenance"
            rev = {"metadata": {"name": "snowman-cutover"}, "status": {"imageDigest": "app@" + live_digest},
                   "spec": {"containers": [{"env": [{"name": "MAINTENANCE_MODE", "value": maintenance},
                                                  {"name": "QUARTZ_ENABLED", "value": quartz}]}]}}
            svc = {"status": {"latestCreatedRevisionName": "snowman-cutover", "latestReadyRevisionName": "snowman-cutover",
                              "traffic": [{"percent": 100, "revisionName": pin}]}}
            with self.subTest(maintenance=maintenance, quartz=quartz, pin=pin), tempfile.TemporaryDirectory() as temp:
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "RELEASE_REVISION": "snowman-cutover", "RELEASE_DIGEST": APP_DIGEST,
                         "MAINTENANCE_REVISION": maintenance_revision, "MOCK_REVISION": json.dumps(rev),
                         "STAGING_BOOTSTRAP": str(bootstrap_retry == [False]).lower(),
                         "FIRST_CUTOVER": str(bootstrap_retry != [False]).lower(),
                         "MOCK_SERVICE": json.dumps(svc), "GITHUB_STEP_SUMMARY": str(Path(temp) / "summary")},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
                if bootstrap_retry == [False] and expected == 0:
                    self.assertIn("The health probe must still pass", (Path(temp) / "summary").read_text())

    def test_cloud_run_requires_user_ownership(self):
        for value in (None, "true", "false", "", "invalid"):
            with self.subTest(value=value):
                result = self.run_preflight("ssl://host:61617", ownership_enforced=value)
                if value in (None, "true"):
                    self.assertEqual(result.returncode, 0, result.stderr)
                else:
                    self.assertEqual(result.returncode, 1)
                    self.assertIn("Set USER_OWNERSHIP_ENFORCED=true", result.stderr)

    def test_serving_revisions_block_release_even_after_template_leaves_maintenance(self):
        normal = {"revisionName": "snowman-active", "percent": 95}
        maintenance = {"revisionName": "snowman-maintenance", "percent": 5}
        modes = {"snowman-active": "false", "snowman-maintenance": "true"}
        for traffic, revisions, error in (
            ([dict(maintenance, percent=100)], modes, "Complete the operator-led return"),
            ([normal, maintenance], modes, "Complete the operator-led return"),
            ([normal, dict(maintenance, percent=0)], modes, None),
            ([normal, maintenance], {"snowman-active": "false"}, "Cannot inspect serving Cloud Run revision"),
            ([], modes, "Cannot identify the Cloud Run revisions serving traffic"),
            ([{"percent": 100}], modes, "Cannot identify the Cloud Run revisions serving traffic"),
        ):
            with self.subTest(traffic=traffic, revisions=revisions):
                result = self.run_preflight("ssl://host:61617", maintenance="false",
                                            traffic=traffic, serving_modes=revisions)
                self.assertEqual(result.returncode, 1 if error else 0, result.stderr)
                if error:
                    self.assertIn(error, result.stderr)

    def test_production_health_routes_to_current_cloud_run_revision(self):
        script = self.workflow_script("Check the release health route reaches Cloud Run")
        mock = """gcloud() {
          [[ "$*" == 'run services describe snowman --project snowman-test --region us-central1 --format=json(status.traffic)' ]] || return 1
          printf '%s\\n' '{"status":{"traffic":[{"revisionName":"snowman-active","percent":100},{"revisionName":"snowman-tagged","percent":0}]}}'
        }
        curl() {
          [[ "${!#}" == 'https://release.example.test/health' ]] || return 1
          while [[ "$1" != --output ]]; do shift; done
          printf '%s\\n' "$MOCK_BODY" > "$2"
          printf '%s' "$MOCK_HTTP_STATUS"
        }
        """
        for body, http_status, expected in [
            ({"status": "UP", "revision": "snowman-active"}, "200", 0),
            ({"status": "DOWN", "revision": "snowman-active"}, "503", 0),
            ({"status": "UP"}, "200", 1),
            ({"status": "UP", "revision": "snowman-tagged"}, "200", 1),
            ({"status": "UP", "revision": "snowman-other"}, "200", 1),
            ({"status": "UP", "revision": "snowman-active"}, "302", 1),
            ({"status": "UP", "revision": "snowman-active"}, "401", 1),
            ({"status": "UP", "revision": "snowman-active"}, "403", 1),
        ]:
            with self.subTest(body=body, http_status=http_status):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "CLOUD_RUN_SERVICE": "snowman", "GCP_PROJECT_ID": "snowman-test",
                         "PREPARE_DC_RETURN": "false",
                         "GCP_REGION": "us-central1", "HEALTH_HOST": "release.example.test",
                         "MOCK_BODY": json.dumps(body), "MOCK_HTTP_STATUS": http_status},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stderr)
                if expected:
                    self.assertIn("before Liquibase runs", result.stderr)
                if http_status in ("302", "401", "403"):
                    self.assertIn("Use Terraform domain or the configured predns_hostname, "
                                  "not an IAP-protected additional_certificate_domains alias",
                                  result.stderr)

    def test_normal_staging_requires_cloud_run_health_origin_before_liquibase(self):
        root = Path(__file__).resolve().parents[3]
        workflow = (root / ".github/workflows/cloud-run-deploy.yml").read_text()
        step = "Check the release health route reaches Cloud Run"
        self.assertLess(workflow.index(f"- name: {step}"),
                        workflow.index("- name: Publish or verify the Liquibase release"))
        self.assertIn("inputs.target == 'staging' && !inputs.staging_bootstrap",
                      workflow.split(f"- name: {step}\n", 1)[1].splitlines()[0])
        mock = r"""
        gcloud() { printf '%s\n' '{"status":{"traffic":[{"revisionName":"snowman-active","percent":100}]}}'; }
        curl() {
          [[ "${!#}" == 'https://release.example.test/health' ]] || return 1
          while (($#)); do
            case "$1" in
              --dump-header) printf 'HTTP/2 200\r\n%b\r\n' "$MOCK_HEADERS" > "$2"; shift ;;
              --output) printf '%s\n' "$MOCK_BODY" > "$2"; shift ;;
            esac
            shift
          done
          printf 200
        }
        """
        valid_header = "x-Snowman-Health-Origin: cloud-run\r\n"
        for headers, revision, expected in (
            (valid_header, "snowman-active", 0),
            ("", "snowman-active", 1),
            ("X-Snowman-Health-Origin: dc\r\n", "snowman-active", 1),
            (valid_header * 2, "snowman-active", 1),
            (valid_header, "snowman-other", 1),
        ):
            with self.subTest(headers=headers, revision=revision):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + self.workflow_script(step)],
                    env={**os.environ, "TARGET": "staging", "FIRST_CUTOVER": "false",
                         "HEALTH_HOST": "release.example.test", "MOCK_HEADERS": headers,
                         "MOCK_BODY": json.dumps({"status": "UP", "revision": revision})},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stderr)
                if expected:
                    self.assertIn("before Liquibase runs", result.stderr)

    def test_release_health_quota_backs_off_and_never_accepts_429(self):
        mock = """
        gcloud() {
          echo '{"status":{"traffic":[{"revisionName":"snowman-active","percent":100}]}}'
        }
        curl() {
          local calls=0 file
          if [[ -f "$STATE" ]]; then read -r calls < "$STATE"; fi
          printf '%s\\n' "$((calls + 1))" > "$STATE"
          while [[ "$1" != --output ]]; do shift; done
          printf '%s\\n' "$MOCK_HEALTH_BODY" > "$2"
          if [[ "$calls" == 0 || "$ALWAYS_THROTTLED" == true ]]; then printf 429; else printf 200; fi
        }
        sleep() { printf '%s\\n' "$1" >> "$WAITS"; }
        """
        for step, limit in (
            ("Check the release health route reaches Cloud Run", 6),
            ("Smoke-test the load balancer health route", 12),
        ):
            valid = '{"status":"UP","revision":"snowman-active"}'
            for throttled, body in ((False, valid), (True, valid), (False, 'null\n' + valid), (False, '[' + valid + ']')):
                with self.subTest(step=step, throttled=throttled, body=body), tempfile.TemporaryDirectory() as temp:
                    state, waits = Path(temp) / "calls", Path(temp) / "waits"
                    result = subprocess.run(
                        ["bash", "-eo", "pipefail", "-c", mock + self.workflow_script(step)],
                        cwd=temp, env={**os.environ, **ROLLOUT_BUDGET, "STATE": str(state), "WAITS": str(waits),
                                       "ALWAYS_THROTTLED": str(throttled).lower(), "RELEASE_REVISION": "snowman-active",
                                       "MOCK_HEALTH_BODY": body,
                                       "CLOUD_RUN_SERVICE": "snowman", "GCP_PROJECT_ID": "snowman-test",
                                       "GCP_REGION": "us-central1", "HEALTH_HOST": "release.example.test"},
                        capture_output=True, text=True,
                    )
                    attempts = limit if throttled or (body != valid and limit == 12) else 2
                    self.assertEqual(result.returncode, int(throttled or body != valid), result.stderr)
                    self.assertEqual(int(state.read_text()), attempts)
                    self.assertEqual(waits.read_text().splitlines(), ["10"] * (attempts - 1))

    def test_staging_checks_live_serving_mode_before_smoke(self):
        workflow = (Path(__file__).resolve().parents[3] / ".github/workflows/cloud-run-deploy.yml").read_text()
        step = "Verify serving staging revision is out of maintenance"
        gate = workflow.split(f"- name: {step}\n", 1)[1].split("\n      - ", 1)[0]
        self.assertIn("inputs.target == 'staging' && !inputs.staging_bootstrap", gate)
        self.assertIn("RELEASE_REVISION: ${{ steps.release.outputs.revision }}", gate)
        self.assertLess(workflow.index("- name: Route traffic to the release revision"), workflow.index(step))
        self.assertLess(workflow.index(step), workflow.index("- name: Smoke-test the load balancer health route"))
        mock = """gcloud() {
          [[ "$*" == "run revisions describe snowman-stage --project snowman-test --region us-central1 --format=json" &&
             -n "$MOCK_REVISION" ]] || return 1
          printf '%s\\n' "$MOCK_REVISION"
        }
        """
        normal = {"name": "MAINTENANCE_MODE", "value": "false"}
        for name, settings, accepted in (
            ("snowman-stage", [normal], True),
            ("snowman-stage", [dict(normal, value="true")], False),
            ("snowman-stage", [], False),
            ("snowman-stage", [{"name": "MAINTENANCE_MODE", "valueFrom": {}}], False),
            ("snowman-stage", [normal, normal], False),
            ("snowman-other", [normal], False),
            (None, [], False),
        ):
            with self.subTest(name=name, settings=settings):
                revision = {"metadata": {"name": name}, "spec": {"containers": [{"env": settings}]}}
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + self.workflow_script(step)],
                    env={**os.environ, "RELEASE_REVISION": "snowman-stage", "GCP_PROJECT_ID": "snowman-test",
                         "GCP_REGION": "us-central1", "MOCK_REVISION": json.dumps(revision) if name else ""},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(not accepted), result.stdout + result.stderr)
                if not accepted:
                    self.assertIn("must explicitly set MAINTENANCE_MODE=false before smoke testing", result.stdout)

    def test_first_cutover_resolves_the_production_app_digest_without_retagging(self):
        script = self.workflow_script("Push the release images to Artifact Registry")
        repository = "us-central1-docker.pkg.dev/snowman-prod/snowman"
        manifest = '{"schemaVersion":2}'
        digest = "sha256:" + hashlib.sha256(manifest.encode()).hexdigest()
        mock = r"""
        gcloud() {
          case "$*" in
            'auth configure-docker us-central1-docker.pkg.dev --quiet') ;;
            'auth print-access-token') echo mock-token ;;
            *) return 1 ;;
          esac
        }
        curl() {
          local header
          read -r header
          [[ "$header" == 'Authorization: Bearer mock-token' && "$*" == *'--header @-'* &&
             "$*" == *"https://us-central1-docker.pkg.dev/v2/snowman-prod/snowman/snowman/manifests/$STAGING_APP_DIGEST" &&
             -n "$MOCK_MANIFEST" ]] || return 1
          printf '%s' "$MOCK_MANIFEST"
        }
        docker() {
          [[ "$*" == *'/snowman-liquibase:'* ]] || { echo 'unexpected app tag/push' >&2; return 1; }
          if [[ "$1" == push ]]; then
            printf 'test: digest: %s size: 1\n' "$STAGING_LIQUIBASE_DIGEST"
          fi
        }
        """
        for staged, body in ((digest, manifest), (digest, ""), (digest, "{}"), ("invalid", manifest)):
            with self.subTest(staged=staged, body=body), tempfile.TemporaryDirectory() as temp:
                output = Path(temp) / "output"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script], cwd=temp,
                    env={**os.environ, "TARGET": "production", "FIRST_CUTOVER": "true",
                         "ARTIFACT_REGISTRY_REPOSITORY": repository, "STAGING_APP_DIGEST": staged,
                         "STAGING_LIQUIBASE_DIGEST": VERIFIER_DIGEST, "APPROVED_LIQUIBASE_DIGEST": VERIFIER_DIGEST,
                         "GCP_REGION": "us-central1",
                         "MOCK_MANIFEST": body, "GITHUB_OUTPUT": str(output),
                         "GITHUB_STEP_SUMMARY": str(Path(temp) / "summary"),
                         "GITHUB_SHA": "test", "GITHUB_RUN_ID": "1", "GITHUB_RUN_ATTEMPT": "1"},
                    capture_output=True, text=True,
                )
                allowed = staged == digest and body == manifest
                self.assertEqual(result.returncode, int(not allowed), result.stdout + result.stderr)
                if allowed:
                    self.assertIn(f"app={repository}/snowman@{digest}\n", output.read_text())
                else:
                    self.assertIn("must resolve in the production repository" if staged == digest else
                                  "before publishing", result.stdout + result.stderr)
                    self.assertFalse(output.exists())

    def test_production_requires_liquibase_approval_before_registry_writes(self):
        script = self.workflow_script("Push the release images to Artifact Registry")
        mock = """
        gcloud() { echo 'unexpected registry authentication' >&2; return 1; }
        docker() { echo 'unexpected image tag or push' >&2; return 1; }
        """
        for approved in ("", "malformed", VERIFIER_DIGEST):
            with self.subTest(approved=approved):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "TARGET": "production", "STAGING_APP_DIGEST": APP_DIGEST,
                         "STAGING_LIQUIBASE_DIGEST": APP_DIGEST, "APPROVED_LIQUIBASE_DIGEST": approved},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 1)
                self.assertIn("approval of the exact staging Liquibase digest before publishing", result.stderr)
                self.assertNotIn("unexpected", result.stderr)

    def test_first_cutover_requires_matching_staging_health_digest(self):
        record = self.workflow_script("Record verified staging health digest")
        require = self.workflow_script("Require exact-commit staging health evidence for first cutover")
        mock = """gcloud() { printf '%s\\n' "$MOCK_REVISION"; }
        """
        for digest, prefix in ((APP_DIGEST, ""), (VERIFIER_DIGEST, ""), ("", ""), (APP_DIGEST, "null\n")):
            with self.subTest(digest=digest, prefix=prefix), tempfile.TemporaryDirectory() as temp:
                output, summary = Path(temp) / "output", Path(temp) / "summary"
                env = {**os.environ, "GITHUB_OUTPUT": str(output), "GITHUB_STEP_SUMMARY": str(summary),
                       "RUNNER_TEMP": temp, "LIQUIBASE_DIGEST": VERIFIER_DIGEST, "LIQUIBASE_PUBLICATION_RUN": "42/2",
                       "IMAGE_ARCHIVE": "snowman-images-attempt-1",
                       "RELEASE_DIGEST": APP_DIGEST, "RELEASE_REVISION": "snowman-stage",
                       "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1",
                       "MOCK_REVISION": prefix + json.dumps({"metadata": {"name": "snowman-stage"},
                                                   "status": {"imageDigest": f"registry/snowman@{digest}"}})}
                result = subprocess.run(["bash", "-eo", "pipefail", "-c", mock + record],
                                        env=env, capture_output=True, text=True)
                self.assertEqual(result.returncode, int(digest != APP_DIGEST or bool(prefix)), result.stderr)
                if result.returncode == 0:
                    self.assertEqual(output.read_text(), f"digest={APP_DIGEST}\n")
                    self.assertEqual(json.loads((Path(temp) / "staging.json").read_text()), {
                        "app_digest": APP_DIGEST, "liquibase_digest": VERIFIER_DIGEST,
                        "health_verified_digest": APP_DIGEST, "publication_run": "42",
                        "image_archive": "snowman-images-attempt-1",
                    })
                    self.assertIn(f"HTTP 200 / UP on serving revision `snowman-stage` at digest `{APP_DIGEST}`.",
                                  summary.read_text())
                else:
                    self.assertFalse(output.exists())
                for repository, pinned_digest in (("prod", APP_DIGEST), ("prod", VERIFIER_DIGEST),
                                                  ("staging", APP_DIGEST)):
                    with self.subTest(repository=repository, pinned_digest=pinned_digest):
                        production = {"metadata": {"name": "snowman-maintenance"},
                                      "spec": {"containers": [{"image": f"{repository}/snowman@{pinned_digest}"}]},
                                      "status": {"imageDigest": f"registry/snowman@{pinned_digest}",
                                                 "conditions": [{"type": "Ready", "status": "True"}]}}
                        result = subprocess.run(
                            ["bash", "-eo", "pipefail", "-c", mock + require],
                            env={**env, "MAINTENANCE_REVISION": "snowman-maintenance",
                                 "RELEASE_IMAGE": f"prod/snowman@{APP_DIGEST}",
                                 "STAGING_HEALTH_VERIFIED_DIGEST": digest,
                                 "MOCK_REVISION": json.dumps(production)},
                            capture_output=True, text=True,
                        )
                        self.assertEqual(result.returncode,
                                         int(digest != APP_DIGEST or pinned_digest != APP_DIGEST or repository != "prod"),
                                         result.stdout + result.stderr)

    def test_first_cutover_health_requires_the_attested_staging_verified_production_pin(self):
        workflow = (Path(__file__).resolve().parents[3] / ".github/workflows/cloud-run-deploy.yml").read_text()
        step = workflow.split("- name: Check the release health route reaches Cloud Run\n", 1)[1]
        self.assertIn("STAGING_HEALTH_VERIFIED_DIGEST: ${{ steps.staging_evidence.outputs.health_verified_digest }}",
                      step.split("run: |", 1)[0])
        script = self.workflow_script("Check the release health route reaches Cloud Run")
        mock = r"""gcloud() {
          case "$1 $2 $3" in
            "run services describe") printf '%s\n' "$MOCK_SERVICE" ;;
            "run revisions describe")
              [[ "$4" == snowman-maintenance && "${!#}" == --format=json ]] || return 1
              printf '%s\n' "$MOCK_REVISION" ;;
            *) return 1 ;;
          esac
        }
        curl() {
          [[ "${!#}" == 'https://release.example.test/health' ]] || return 1
          while [[ "$1" != --output ]]; do shift; done
          printf '%s' "$MOCK_BODY" > "$2"
          printf '200'
        }
        """
        repository = "us-central1-docker.pkg.dev/snowman-prod/snowman"
        image = f"{repository}/snowman@{APP_DIGEST}"
        health = json.dumps({"status": "UP", "revision": "snowman-maintenance"})
        for name, latest, ref, resolved, quartz, body, accepted, *database in (
            ("snowman-maintenance", False, image, APP_DIGEST, "false", health, True),
            ("other", False, image, APP_DIGEST, "false", health, False),
            ("snowman-maintenance", True, image, APP_DIGEST, "false", health, False),
            ("snowman-maintenance", False, BOOTSTRAP_IMAGE, APP_DIGEST, "false", health, False),
            ("snowman-maintenance", False, f"{repository}/snowman@{VERIFIER_DIGEST}", VERIFIER_DIGEST,
             "false", health, False),
            ("snowman-maintenance", False, image, VERIFIER_DIGEST, "false", health, False),
            ("snowman-maintenance", False, image, APP_DIGEST, "true", health, False),
            ("snowman-maintenance", False, image, APP_DIGEST, "false", '{"status":"UP"}', False),
            ("snowman-maintenance", False, image, APP_DIGEST, "false",
             '{"status":"UP","revision":"other"}', False),
            ("snowman-maintenance", False, image, APP_DIGEST, "false", health, False,
             database_env("snowman-former"), {}),
            ("snowman-maintenance", False, image, APP_DIGEST, "false", health, False, [], {}),
            ("snowman-maintenance", False, image, APP_DIGEST, "false", health, False,
             database_env(), {"run.googleapis.com/cloudsql-instances": "snowman-test:us-central1:snowman-former"}),
            ("snowman-maintenance", False, image, APP_DIGEST, "false", health, True,
             database_env(), {"run.googleapis.com/cloudsql-instances": f"snowman-test:us-central1:{SQL_INSTANCE}"}),
        ):
            db_env, annotations = database or (database_env(), {})
            with self.subTest(pin=name, latest=latest, image=ref, resolved=resolved, quartz=quartz,
                              body=body, database=database):
                traffic = [{"revisionName": "snowman-maintenance", "percent": 100, "latestRevision": latest}]
                revision = {"metadata": {"name": "snowman-maintenance", "annotations": annotations},
                            "spec": {"containers": [{
                    "image": ref, "env": [{"name": "MAINTENANCE_MODE", "value": "true"},
                                          {"name": "QUARTZ_ENABLED", "value": quartz}] + db_env}]},
                    "status": {"imageDigest": f"{repository}/snowman@{resolved}",
                               "conditions": [{"type": "Ready", "status": "True"}]}}
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "CLOUD_RUN_SERVICE": "snowman", "GCP_PROJECT_ID": "snowman-test",
                         "GCP_REGION": "us-central1", "HEALTH_HOST": "release.example.test",
                         "FIRST_CUTOVER": "true", "MAINTENANCE_REVISION": "snowman-maintenance",
                         "CLOUD_SQL_INSTANCE_NAME": SQL_INSTANCE,
                         "ARTIFACT_REGISTRY_REPOSITORY": repository, "STAGING_HEALTH_VERIFIED_DIGEST": APP_DIGEST,
                         "CLOUD_RUN_CUTOVER_DRAIN_VERIFIED": name, "MOCK_BODY": body,
                         "MOCK_SERVICE": json.dumps({"status": {"traffic": traffic}}),
                         "MOCK_REVISION": json.dumps(revision), "BOOTSTRAP_IMAGE": BOOTSTRAP_IMAGE},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(not accepted), result.stdout + result.stderr)
                if not accepted:
                    self.assertIn("First-cutover", result.stderr)

    def test_return_requires_manual_dispatch_and_exact_maintenance_pin(self):
        pin = {"revisionName": "snowman-maintenance", "percent": 100}
        for traffic, mode, event, target, expected in (
            ([pin], "true", "workflow_dispatch", "production", 0),
            ([pin], "false", "workflow_dispatch", "production", 1),
            ([dict(pin, latestRevision=True)], "true", "workflow_dispatch", "production", 1),
            ([pin], "true", "push", "production", 1),
            ([pin], "true", "workflow_dispatch", "staging", 0),
            ([pin], "true", "workflow_dispatch", "unknown", 1),
        ):
            with self.subTest(traffic=traffic, mode=mode, event=event, target=target):
                result = self.run_preflight("ssl://host:61617", maintenance="false", traffic=traffic,
                                            serving_modes={"snowman-maintenance": mode}, prepare=True,
                                            event=event, target=target)
                self.assertEqual(result.returncode, expected, result.stderr)

    def test_bootstrap_exception_requires_the_exact_image_on_the_sole_serving_revision(self):
        bootstrap = ("us-docker.pkg.dev/cloudrun/container/hello@"
                     "sha256:3507f639ad4691c681838df21d75ddc440eac855f0c3cb599b733a2fa2073e63")
        script = self.workflow_script("Check the release health route reaches Cloud Run")
        mock = """gcloud() {
          case "$1 $2 $3" in
            "run services describe") printf '%s\\n' "$MOCK_SERVICE" ;;
            "run revisions describe")
              [[ "$4" == bootstrap ]] || return 1
              printf '%s\\n' "$MOCK_IMAGE" ;;
            *) return 1 ;;
          esac
        }
        curl() {
          while [[ "$1" != --output ]]; do shift; done
          printf '%s' "$MOCK_BODY" > "$2"
          printf '%s' "$MOCK_HTTP_STATUS"
        }
        """
        page = ("<title>Congratulations | Cloud Run</title>"
                "<div>Congratulations, you successfully deployed a container image to Cloud Run</div>")
        for image, status, http_status, body, expected in (
            (bootstrap, 100, "200", page, 0),
            (bootstrap, 100, "200", '{"status":"UP"}', 1),
            (bootstrap, 100, "404", "", 1),
            (bootstrap, 50, "200", page, 1),
            (bootstrap.replace("3507", "4507"), 100, "200", page, 1),
            (bootstrap, 100, "302", page, 1),
        ):
            traffic = [{"revisionName": "bootstrap", "percent": status},
                       {"revisionName": "other", "percent": 100 - status}]
            with self.subTest(image=image, status=status, http_status=http_status, body=body):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "PREPARE_DC_RETURN": "false", "MOCK_IMAGE": image,
                         "MOCK_HTTP_STATUS": http_status, "MOCK_BODY": body,
                         "MOCK_SERVICE": json.dumps({"status": {"traffic": traffic}}), "BOOTSTRAP_IMAGE": BOOTSTRAP_IMAGE},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stderr)
                if expected == 0:
                    self.assertIn("returned the Cloud Run bootstrap page", result.stdout)
                if body == '{"status":"UP"}':
                    self.assertIn("must return the Cloud Run bootstrap page", result.stderr)

    def test_return_deploy_and_ready_check_cannot_move_traffic(self):
        root = Path(__file__).resolve().parents[3]
        workflow = (root / ".github/workflows/cloud-run-deploy.yml").read_text()
        liquibase = workflow.split("- name: Publish or verify the Liquibase release\n", 1)[1]
        self.assertTrue(liquibase.startswith('        id: liquibase\n        if: "!inputs.prepare_dc_return && inputs.verify_dc_return_digest == \'\'"\n'))
        for name in ("Route traffic to the release revision", "Smoke-test the load balancer health route",
                     "Restore latest-revision routing after a healthy release"):
            step = workflow.split(f"- name: {name}\n", 1)[1]
            self.assertTrue(step.startswith('        if: "!inputs.first_cutover && !inputs.prepare_dc_return && !inputs.update_dc_return && inputs.verify_dc_return_digest == \'\' && steps.liquibase.outputs.verified == \'true\'"\n'))
        deploy = self.workflow_script("Update the existing Cloud Run service")
        verify = self.workflow_script("Verify the return revision is ready and traffic is still pinned")
        mock = """gcloud() {
          case "$1 $2 $3" in
            "run services update")
              [[ "$5" == --image && "$6" == "$ARTIFACT_REGISTRY_REPOSITORY/snowman@$PREPARE_DC_RETURN_DIGEST" ]] || return 1
              [[ "$*" == *'--no-traffic --tag return-check --revision-suffix return-12-1 '* ]] || return 1
              printf '%s\\n' snowman-return ;;
            "run services describe")
              if [[ -f "$MOCK_MOVED" ]]; then
                jq '.status.traffic[1].url = "https://return-check---snowman-changed.run.app"' <<< "$MOCK_SERVICE"
              else printf '%s\\n' "$MOCK_SERVICE"; fi ;;
            "run revisions describe") printf '%s\\n' "test/image@$MOCK_IMAGE_DIGEST" ;;
            "auth print-access-token ") printf '%s\\n' mock-token ;;
            *) return 1 ;;
          esac
        }
        curl() {
          case "${!#}" in
            "https://run.googleapis.com/v2/$MOCK_JOB_NAME") printf '%s\\n' "$MOCK_JOB" ;;
            "https://run.googleapis.com/v2/$MOCK_JOB_NAME:run")
              [[ "$8" == --json && "$9" == '{"etag":"checked-verifier"}' && $# == 10 ]] || return 1
              printf '%s\\n' probe-called >&2
              if [[ "$MOCK_PROBE" == stale-etag ]]; then return 22; fi
              if [[ "$MOCK_PROBE" == moved ]]; then touch "$MOCK_MOVED"; fi
              if [[ "$MOCK_PROBE" == wrong-execution ]]; then printf '%s\\n' '{"metadata":{"name":"wrong"}}'
              else jq -n --arg name "$MOCK_EXECUTION_NAME" '{metadata:{name:$name}}'; fi ;;
            "https://run.googleapis.com/v2/$MOCK_EXECUTION_NAME")
              if [[ "$MOCK_PROBE" == propagation && ! -f "${MOCK_MOVED}.poll" ]]; then
                touch "${MOCK_MOVED}.poll"
                return 22
              fi
              printf '%s\\n' "$MOCK_EXECUTION" ;;
            *) return 1 ;;
          esac
        }
        sleep() { :; }
        """
        tag = "https://return-check---snowman-example-uc.a.run.app"
        for ready, tag_url, probe, expected, called in (
            ("snowman-return", tag, "prepare", 0, False),
            ("snowman-return", tag, "ingress-drift", 1, False),
            ("snowman-return", tag, "success", 0, True),
            ("snowman-return", tag, "numeric-project", 0, True),
            ("snowman-return", tag, "missing-etag", 1, False),
            ("snowman-return", tag, "stale-etag", 1, True),
            ("snowman-return", tag, "propagation", 0, True),
            ("snowman-return", tag, "wrong-execution", 1, True),
            ("snowman-return", tag, "failure", 1, True),
            ("snowman-return", tag, "app-info-503", 1, True),
            ("snowman-return", tag, "moved", 1, True),
            ("snowman-return", tag, "wrong-target", 1, False),
            ("snowman-return", tag, "wrong-verifier-identity", 1, False),
            ("snowman-return", tag, "unpinned-verifier-image", 1, False),
            ("snowman-return", tag, "wrong-verifier-digest", 1, False),
            ("snowman-return", tag, "wrong-verifier-command", 1, False),
            ("snowman-return", tag, "status-only-verifier", 1, False),
            ("snowman-return", tag, "unexpected-verifier-env", 1, False),
            ("snowman-return", tag, "changed-execution-mount", 1, True),
            ("snowman-return", tag, "changed-execution-script", 1, True),
            ("snowman-return", tag, "changed-execution-identity", 1, True),
            ("snowman-return", tag, "wrong-tag", 1, False),
            ("snowman-return", tag, "wrong-service", 1, False),
            ("snowman-return", tag, "wrong-digest", 1, False),
            ("snowman-return", "https://other.example.test", "success", 1, False),
            ("snowman-maintenance", tag, "success", 1, False),
        ):
            status = {"latestCreatedRevisionName": "snowman-return", "latestReadyRevisionName": ready,
                      "traffic": [{"revisionName": "snowman-maintenance", "percent": 100},
                                  {"revisionName": "snowman-return", "tag": "return-check", "url": tag_url}]}
            with self.subTest(ready=ready, tag_url=tag_url, probe=probe), tempfile.TemporaryDirectory() as temp:
                env = [{"name": "TAG_URL", "value": tag + "/other" if probe == "wrong-tag" else tag},
                       {"name": "SERVICE_URL", "value": "https://snowman-other.run.app" if probe == "wrong-service"
                        else tag.replace("return-check---", "")},
                       {"name": "EXPECTED_REVISION", "value": "other" if probe == "wrong-target" else "snowman-return"}]
                verifier_identity = "snowman-return-verifier@snowman-test.iam.gserviceaccount.com"
                task = {"serviceAccount": "unexpected@example.test" if probe == "wrong-verifier-identity" else verifier_identity,
                        "containers": [{"env": env, "image": ("verifier:latest" if probe == "unpinned-verifier-image"
                                                              else "verifier@" + (APP_DIGEST if probe == "wrong-verifier-digest"
                                                                                  else VERIFIER_DIGEST)),
                                        "command": ["sh" if probe == "wrong-verifier-command" else "python3"],
                                        "args": ["-c", "fixed verifier fixture"]}]}
                if probe == "status-only-verifier":
                    task["containers"][0]["args"][1] = "status-only verifier fixture"
                if probe == "unexpected-verifier-env":
                    env.append({"name": "PYTHONPATH", "value": "/unexpected"})
                job_name = VERIFIER_JOB.replace("/snowman-test/", "/1234/") if probe == "numeric-project" else VERIFIER_JOB
                execution = job_name + "/executions/" + VERIFIER_EXECUTION.rsplit("/", 1)[1]
                job = {"name": job_name, "template": {"template": task}}
                if probe != "missing-etag":
                    job["etag"] = "checked-verifier"
                failed = probe in ("failure", "app-info-503")
                receipt = {"name": execution, "template": task, "completionTime": "2026-01-01T00:00:00Z",
                           "taskCount": 1, "succeededCount": int(not failed), "conditions": [
                               {"type": "Completed", "state":
                                "CONDITION_FAILED" if failed else "CONDITION_SUCCEEDED"}]}
                if probe == "changed-execution-identity":
                    receipt["template"] = dict(task, serviceAccount="unexpected@example.test")
                if probe == "changed-execution-script":
                    receipt["template"] = dict(task, containers=[dict(task["containers"][0], args=["-c", "different"])])
                if probe == "changed-execution-mount":
                    receipt["template"] = dict(task, containers=[dict(
                        task["containers"][0], volumeMounts=[{"name": "unexpected", "mountPath": "/unexpected"}])])
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c",
                     VERIFIER_HASH_MOCK + mock +
                     (deploy + "\n" if probe in ("prepare", "ingress-drift") else "") + verify],
                    env={**os.environ, "PREPARE_DC_RETURN": "true", "GITHUB_RUN_ID": "12",
                         "APPROVED_RETURN_VERIFIER_DIGEST": VERIFIER_DIGEST,
                         "GITHUB_RUN_ATTEMPT": "1", "GITHUB_OUTPUT": str(Path(temp) / "output"),
                         "GITHUB_STEP_SUMMARY": str(Path(temp) / "summary"), "APP_IMAGE": "test/image",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_PROJECT_NUMBER": "1234", "GCP_REGION": "us-central1",
                         "RETURN_VERIFICATION_JOB": "snowman-return-verification", "MOCK_PROBE": probe,
                         "RELEASE_REVISION": "snowman-return" if probe == "prepare" else "",
                         "ARTIFACT_REGISTRY_REPOSITORY": "us-central1-docker.pkg.dev/snowman-test/snowman",
                         "PREPARE_DC_RETURN_DIGEST": APP_DIGEST if probe in ("prepare", "ingress-drift") else "",
                         "VERIFY_DC_RETURN_DIGEST": "" if probe == "prepare" else APP_DIGEST,
                         "MAINTENANCE_REVISION": "snowman-maintenance",
                         "MOCK_IMAGE_DIGEST": "sha256:" + "b" * 64 if probe == "wrong-digest" else APP_DIGEST,
                         "MOCK_JOB": json.dumps(job), "MOCK_EXECUTION": json.dumps(receipt),
                         "MOCK_JOB_NAME": VERIFIER_JOB, "MOCK_EXECUTION_NAME": execution,
                         "MOCK_MOVED": str(Path(temp) / "moved"),
                         "MOCK_SERVICE": json.dumps({"status": status, "metadata": {"annotations": {
                             "run.googleapis.com/ingress": "all" if probe == "ingress-drift"
                             else "internal-and-cloud-load-balancing"}}})},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stderr)
                self.assertEqual("probe-called" in result.stderr, called, result.stderr)
                if probe in ("missing-etag", "stale-etag"):
                    self.assertIn("etag", result.stdout)
                    self.assertFalse((Path(temp) / "summary").exists())
                if probe == "status-only-verifier":
                    self.assertIn("revision == EXPECTED_REVISION", result.stderr)
                if probe == "ingress-drift":
                    self.assertIn("refusing to route traffic", result.stdout)
                if ready != "snowman-return":
                    self.assertIn("not ready", result.stdout)
                elif failed:
                    self.assertIn("Keep maintenance pinned", result.stdout)
                    self.assertEqual(result.stderr.count("probe-called"), 1)
                    self.assertFalse((Path(temp) / "summary").exists())
                elif probe == "prepare":
                    self.assertIn("Prepared return revision", (Path(temp) / "summary").read_text())
                elif expected == 0:
                    self.assertIn("snowman-return-verification-example", (Path(temp) / "summary").read_text())

    def test_return_requires_private_tag_settings_and_job_scoped_permissions(self):
        script = self.workflow_script("Check release permissions")
        mock = """gcloud() {
          if [[ "$*" == 'auth print-access-token' ]]; then printf '%s\\n' mock-token
          elif [[ "$1 $2 $3 $4" == 'compute security-policies describe snowman' ]]; then
            [[ "$MOCK_POLICY_ACCESS" == true ]] && printf '%s\\n' snowman
          else return 1; fi
        }
        curl() {
          case "${!#}" in
            */repositories/snowman:testIamPermissions)
              printf '%s\\n' '{"permissions":["artifactregistry.repositories.uploadArtifacts"]}' ;;
            */services/snowman:testIamPermissions)
              printf '%s\\n' '{"permissions":["run.services.get","run.services.update","run.operations.get","run.revisions.get"]}' ;;
            */services/snowman) printf '%s\\n' "$MOCK_SERVICE" ;;
            */serviceAccounts/app@example.test:testIamPermissions)
              printf '%s\\n' '{"permissions":["iam.serviceAccounts.actAs"]}' ;;
            */jobs/snowman-return-verification:testIamPermissions)
              printf '%s\\n' "$MOCK_PERMISSIONS" ;;
            */jobs/snowman-liquibase*) echo "App deployer must not query Liquibase" >&2; return 1 ;;
            https://us-central1-docker.pkg.dev/v2/snowman-test/snowman/snowman/manifests/sha256:*)
              [[ "$*" == *'--head'* && "$MOCK_REGISTRY_ACCESS" == true ]] ;;
            *) return 1 ;;
          esac
        }
        """
        granted = ["run.jobs.get", "run.jobs.run", "run.executions.get", "run.executions.list"]
        target = "snowman-test/us-central1/snowman"
        for verified, disabled, policy, verify, permissions, expected in (
            (target, False, True, True, granted, None),
            (target, False, True, False, [], None),
            (target, False, True, True, [p for p in granted if p != "run.jobs.run"], "job-scoped return verification grants"),
            (target, False, False, True, granted, "CI policy-read grant"),
            (target, True, True, True, granted, "Prepare private tag access"),
            (target, False, True, False, granted, "before deployment"),
            (target, False, True, False, granted, "app connector"),
            (target, False, True, False, granted, "app connector and IAM database user must match the active Cloud SQL instance. Require"),
            (target, False, True, False, granted, None),
            ("", False, True, False, [], "direct and inherited invocation access"),
            ("other/us-central1/snowman", False, True, False, [], "direct and inherited invocation access"),
            (target, False, True, True, granted, "approved app digest"),
            (target, False, True, False, [], "approved app digest"),
            (target, False, True, True, granted, "The live Cloud Run template"),
            (target, False, True, False, [], "The live Cloud Run template"),
        ):
            error = expected or ""
            app_query = "" if error.startswith("app connector and") else SQL_IAM_QUERY
            return_mode = verify or (expected is not None and error != "before deployment") or not permissions
            with self.subTest(verified=verified, disabled=disabled, permissions=permissions, expected=expected):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1",
                         "ARTIFACT_REGISTRY_REPOSITORY": "us-central1-docker.pkg.dev/snowman-test/snowman",
                         "CLOUD_RUN_SERVICE": "snowman", "RETURN_VERIFICATION_JOB": "snowman-return-verification",
                         "CLOUD_RUN_RETURN_IAM_VERIFIED": verified,
                         "MOCK_REGISTRY_ACCESS": str(expected != "approved app digest").lower(),
                         "PREPARE_DC_RETURN": str(return_mode).lower(),
                         "CLOUD_SQL_INSTANCE_NAME": SQL_INSTANCE, "LIQUIBASE_JOB": "snowman-liquibase",
                         "APPROVED_RETURN_APP_DIGEST": APP_DIGEST,
                         "VERIFY_DC_RETURN_DIGEST": APP_DIGEST if verify else "",
                         "PREPARE_DC_RETURN_DIGEST": APP_DIGEST if return_mode and not verify else "",
                         "MOCK_POLICY_ACCESS": str(policy).lower(),
                         "MOCK_SERVICE": json.dumps({"ingress": "INGRESS_TRAFFIC_ALL" if expected == "before deployment"
                                                     else "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER",
                                                     "defaultUriDisabled": disabled,
                                                     "template": {"serviceAccount": "app@example.test", "containers": [
                                                         {"image": "old-image" if error == "The live Cloud Run template" else
                                                          f"us-central1-docker.pkg.dev/snowman-test/snowman/snowman@{APP_DIGEST}",
                                                          "env": database_env("old-instance" if expected == "app connector"
                                                                              else SQL_INSTANCE,
                                                                              query=app_query, password="")}]}}),
                         "MOCK_PERMISSIONS": json.dumps({"permissions": permissions})},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, 1 if expected else 0, result.stderr)
                if expected:
                    self.assertIn(expected, result.stdout)

    def liquibase_slot_mock(self):
        return "export CLOUD_SQL_INSTANCE_NAME=" + SQL_INSTANCE + "\nMOCK_DEFAULT_ENV='" + json.dumps(
            liquibase_job_env()
        ) + "'\n" + """
        job_name=projects/snowman-test/locations/us-central1/jobs/snowman-liquibase
        export RUNNER_TEMP="$(mktemp -d)"
        trap 'rm -rf -- "$RUNNER_TEMP"' EXIT
        export GITHUB_OUTPUT=/dev/null GITHUB_RUN_ID=42 GITHUB_RUN_ATTEMPT=2 APP_DIGEST="" GCP_PROJECT_NUMBER=1234
        export IMAGE_ARCHIVE="snowman-images-attempt-1"
        export FIRST_CUTOVER=${FIRST_CUTOVER:-false} STAGING_BOOTSTRAP=${STAGING_BOOTSTRAP:-false}
        export UPDATE_DC_RETURN=${UPDATE_DC_RETURN:-false} STAGING_RELEASE_RUN=""
        export PUBLISHED=2026-01-01T00:00:00Z
        export LIQUIBASE_READER_TOKEN=reader-token
        mock_job() {
          jq -nc --arg name "$job_name" --arg image "$LIQUIBASE_IMAGE" \
            --arg timeout "${MOCK_LIQUIBASE_TIMEOUT:-1080}s" --arg retries "${MOCK_LIQUIBASE_RETRIES-0}" \
            --arg containers "$1" --argjson env "$MOCK_DEFAULT_ENV" '
              (if $containers == "" then [{command:["/liquibase/docker-entrypoint.sh"],args:["update"],env:$env}]
                else ($containers | fromjson) end) | map({image:$image} + .) as $tasks |
              {name:$name,etag:"checked-etag",updateTime:"2025-12-31T23:59:59Z",latestCreatedExecution:{name:"checked"},
                template:{taskCount:1,template:({timeout:$timeout,containers:$tasks} +
                if $retries == "" then {} else {maxRetries:($retries | tonumber)} end)}}'
        }
        export LIQUIBASE_GUARD_STAGING_VERIFIED="${MOCK_GUARD_VERIFIED-true}"
        export LIQUIBASE_REVIEWED_JOB_JSON="$(mock_job "${MOCK_LIQUIBASE_CONTAINERS:-}")"
        gcloud() {
          case "$1 $2 $3" in
            "auth print-access-token ") printf '%s\n' token ;;
            "run jobs update") echo 'unexpected CI job update' >&2; return 1 ;;
            *) return 1 ;;
          esac
        }
        mock_execution() {
          case "${!#}" in
            */jobs/snowman-liquibase:run)
              echo 'unexpected CI execution request' >&2; return 1 ;;
            */executions/checked)
              jq -nc --arg name "${MOCK_EXECUTION_RESOURCE:-$job_name/executions/checked}" \
                --arg job "${MOCK_EXECUTION_JOB:-$job_name}" \
                --arg command "${MOCK_EXECUTION_COMMAND:-}" \
                --arg args "${MOCK_EXECUTION_ARGS:-}" \
                --argjson env "${MOCK_EXECUTION_ENV:-$MOCK_DEFAULT_ENV}" \
                --argjson settings "${MOCK_EXECUTION_SETTINGS:-"{}"}" \
                --argjson volumes "${MOCK_EXECUTION_VOLUMES:-"[]"}" \
                --argjson retries "${MOCK_EXECUTION_RETRIES-0}" \
                --arg image "${MOCK_EXECUTION_IMAGE:-$LIQUIBASE_IMAGE}" \
                --arg start "${MOCK_EXECUTION_START:-2026-01-01T00:00:01Z}" \
                --arg success "${MOCK_EXECUTE_SUCCESS:-true}" '
                {name:$name,job:$job,taskCount:1,succeededCount:(if $success == "true" then 1 else 0 end),
                  template:{maxRetries:$retries,volumes:$volumes,containers:[({image:$image,env:$env,
                    command:(if $command == "" then ["/liquibase/docker-entrypoint.sh"] else ($command|fromjson) end),
                    args:(if $args == "" then ["update"] else ($args|fromjson) end)} + $settings)]},createTime:$start,startTime:$start,
                  completionTime:"2026-01-01T00:05:00Z",
                  conditions:[{type:"Completed",state:"CONDITION_SUCCEEDED"}]}' ;;
            *) return 1 ;;
          esac
        }
        curl() {
          local auth
          read -r auth
          [[ "$auth" == 'Authorization: Bearer reader-token' ]] || return 1
          case "${!#}" in
            */executions)
              [[ "${MOCK_CAN_LIST_EXECUTIONS:-true}" == true ]] || return 1
              if [[ "$*" == *pageToken=next* ]]; then printf '%s\\n' "$MOCK_LIQUIBASE_PAGE"
              else
                mock_execution "$job_name/executions/checked" |
                  jq --arg later "${MOCK_LATEST_EXECUTION:-}" \
                    --arg page "${MOCK_LIQUIBASE_PAGE:-}" '
                    {executions:[.]}
                    | if $later == "" then . else
                       .executions += [(.executions[0] | .name |= sub("checked$";$later) |
                         .createTime = "2026-01-01T00:00:02Z")] end
                    | if $page == "" then . else .nextPageToken = "next" end'
              fi ;;
            */jobs/snowman-liquibase) echo "Unexpected CI job read" >&2; return 1 ;;
            *) mock_execution "$@" ;;
          esac
        }
        """

    def test_approved_liquibase_digest(self):
        digest = "sha256:" + "a" * 64
        image = "test-registry/snowman-liquibase@" + digest
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock()
        for target, approved, error in [
            ("production", digest, None),
            ("production", "sha256:" + "b" * 64, "does not match APPROVED_LIQUIBASE_DIGEST"),
            ("production", "", "Set the production environment variable APPROVED_LIQUIBASE_DIGEST"),
            ("production", "sha256:abcd", "Set the production environment variable APPROVED_LIQUIBASE_DIGEST"),
            ("staging", "", None),
        ]:
            with self.subTest(target=target, approved=approved), tempfile.TemporaryDirectory() as temp:
                summary = Path(temp) / "summary"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "TARGET": target, "APPROVED_LIQUIBASE_DIGEST": approved,
                         "LIQUIBASE_IMAGE": image, "LIQUIBASE_JOB": "snowman-liquibase",
                         "DEPLOY_TIMEOUT_SECONDS": "1500", "DEPLOY_STARTED_AT": str(int(time.time())),
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1",
                         "GITHUB_STEP_SUMMARY": str(summary)},
                    capture_output=True, text=True,
                )
                if error:
                    self.assertEqual(result.returncode, 1)
                    self.assertIn(error, result.stderr)
                    self.assertEqual(result.stdout, "")
                else:
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(result.stdout, "")
                    self.assertNotIn("unexpected CI job update", result.stderr)
                    self.assertNotIn("unexpected CI execution request", result.stderr)
                self.assertEqual(summary.exists(), not error)
                if not error:
                    self.assertIn(f"Liquibase published for {target}: {image}", summary.read_text())
                    self.assertIn("publication 42/2", summary.read_text())

    def test_staging_liquibase_verifies_the_execution_project(self):
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock() + r"""
        gcloud() { printf 'gcloud %s\n' "$*" >> "$MOCK_CI_CALLS"; return 1; }
        eval "$(declare -f curl | sed '1s/^curl /mock_reader_curl /')"
        curl() {
          case "${!#}" in
            */executions) permission=run.executions.list ;;
            */executions/checked) permission=run.executions.get ;;
            *) permission=unexpected ;;
          esac
          printf '%s\n' "$permission" >> "$MOCK_CI_CALLS"
          mock_reader_curl "$@"
        }
        """
        for project, region, job, overrides, error in (
            ("snowman-test", "us-central1", "snowman-liquibase", {}, ""),
            ("1234", "us-central1", "snowman-liquibase", {}, ""),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_LIQUIBASE_TIMEOUT": "1180"}, ""),
            ("4321", "us-central1", "snowman-liquibase", {}, "expected Liquibase job"),
            ("other", "us-central1", "snowman-liquibase", {}, "expected Liquibase job"),
            ("1234", "us-east1", "snowman-liquibase", {}, "expected Liquibase job"),
            ("1234", "us-central1", "snowman-liquibase-status", {}, "expected Liquibase job"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTE_SUCCESS": "false"}, "did not succeed"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_RETRIES": "3"}, "retry limit does not match"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_RETRIES": "null"}, "retry limit does not match"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_IMAGE": "other@" + APP_DIGEST}, "image differs"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ARGS": '["status","--verbose"]'}, "pinned Liquibase update"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_COMMAND": '["other"]'}, "pinned Liquibase update"),
            ("1234", "us-central1", "snowman-liquibase",
             {"MOCK_EXECUTION_VOLUMES": '[{"name":"changelog","secret":{"secret":"unreviewed"}}]'}, "execution volumes"),
            ("1234", "us-central1", "snowman-liquibase",
             {"MOCK_EXECUTION_SETTINGS": '{"volumeMounts":[{"name":"changelog","mountPath":"/liquibase/changelog"}]}'},
             "execution container settings"),
            ("1234", "us-central1", "snowman-liquibase",
             {"MOCK_EXECUTION_SETTINGS": '{"workingDir":"/unreviewed"}'}, "execution container settings"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                database_env("other-instance", liquibase=True))}, "JDBC URL"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": "[]"}, "JDBC URL"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                database_env(SQL_INSTANCE, liquibase=True) * 2)}, "JDBC URL"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                [dict(entry, value="other.xml") if entry["name"] == "LIQUIBASE_COMMAND_CHANGELOG_FILE"
                 else entry for entry in liquibase_job_env()])}, "environment does not match"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                liquibase_job_env()[:-1])}, "environment does not match"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                liquibase_job_env() + [{"name": "LIQUIBASE_COMMAND_CONTEXT_FILTER", "value": "other"}])},
             "environment does not match"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                liquibase_job_env() + [liquibase_job_env()[-1]])}, "distinct nonempty names"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_ENV": json.dumps(
                list(reversed(liquibase_job_env())))}, ""),
            ("1234", "us-central1", "snowman-liquibase",
             {"MOCK_EXECUTION_JOB": "projects/1234/locations/us-central1/jobs/snowman-liquibase-status"}, "different execution"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_EXECUTION_START": "2026-01-01T00:00:00Z"}, "not start after"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_CAN_LIST_EXECUTIONS": "false"}, "job-scoped run.executions.list"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_LIQUIBASE_PAGE": '{"executions":[{"name":"unfinished"}]}'}, "unfinished execution"),
            ("1234", "us-central1", "snowman-liquibase", {"MOCK_LATEST_EXECUTION": "newer"}, "not the latest"),
        ):
            with self.subTest(project=project, overrides=overrides, error=error), tempfile.TemporaryDirectory() as temp:
                summary = Path(temp) / "summary"
                calls = Path(temp) / "ci-calls"
                execution = f"projects/{project}/locations/{region}/jobs/{job}/executions/checked"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "TARGET": "staging", "FIRST_CUTOVER": "false",
                         "LIQUIBASE_IMAGE": "job@" + APP_DIGEST, "LIQUIBASE_JOB": "snowman-liquibase",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_PROJECT_NUMBER": "1234", "GCP_REGION": "us-central1",
                         "DEPLOY_TIMEOUT_SECONDS": "1500", "DEPLOY_STARTED_AT": str(int(time.time())),
                         "GITHUB_STEP_SUMMARY": str(summary),
                         "MOCK_CI_CALLS": str(calls),
                         "LIQUIBASE_EXECUTION": execution,
                         "MOCK_EXECUTION_RESOURCE": execution, **overrides},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                self.assertEqual(result.stdout, "")
                self.assertNotIn("unexpected CI execution request", result.stderr)
                requests = calls.read_text().splitlines() if calls.exists() else []
                self.assertLessEqual(set(requests), {"run.executions.get", "run.executions.list"})
                if not error:
                    self.assertEqual(requests, ["run.executions.get", "run.executions.list"])
                    self.assertIn(execution, summary.read_text())
                else:
                    self.assertIn(error, result.stderr)
                    self.assertFalse(summary.exists())

    def test_resume_requires_matching_cloud_run_v2_secret_references(self):
        job = "projects/snowman-test/locations/us-central1/jobs/snowman-liquibase"
        numeric_job = "projects/1234/locations/us-central1/jobs/snowman-liquibase"
        name = numeric_job + "/executions/checked"
        image = "registry/snowman-liquibase@" + APP_DIGEST
        jdbc_url = database_env(liquibase=True)[0]["value"]
        reviewed_job = {"template": {"template": {"maxRetries": 0, "containers": [{
            "command": ["/liquibase/docker-entrypoint.sh"], "args": ["update"], "env": [
            {"name": "LIQUIBASE_COMMAND_URL", "value": jdbc_url},
            {"name": "LIQUIBASE_COMMAND_PASSWORD", "valueSource": {
                "secretKeyRef": {"secret": "migration-password", "version": "7"}}},
        ]}]}}}
        started = "2026-01-01T00:00:01Z"
        completed = "2026-01-01T00:00:02Z"
        with tempfile.TemporaryDirectory() as temp:
            receipt, listing = Path(temp) / "execution.json", Path(temp) / "executions.jsonl"
            listing.write_text(json.dumps({"name": name, "createTime": started, "completionTime": completed}) + "\n")
            for secret, version in (("migration-password", "7"), ("other-password", "7"), ("migration-password", "8")):
                with self.subTest(secret=secret, version=version):
                    receipt.write_text(json.dumps({
                        "job": numeric_job, "name": name, "createTime": started, "startTime": started,
                        "completionTime": completed, "taskCount": 1, "succeededCount": 1,
                        "conditions": [{"type": "Completed", "state": "CONDITION_SUCCEEDED"}],
                        "template": {"maxRetries": 0, "containers": [{
                            "image": image, "command": ["/liquibase/docker-entrypoint.sh"], "args": ["update"],
                            "env": [{"name": "LIQUIBASE_COMMAND_PASSWORD", "valueSource": {
                                "secretKeyRef": {"secret": secret, "version": version}}},
                                {"name": "LIQUIBASE_COMMAND_URL", "value": jdbc_url}],
                        }]},
                    }))
                    result = subprocess.run(
                        ["python3", "scripts/cloud-run-liquibase-evidence.py", "verify", name, job, numeric_job,
                         image, "2026-01-01T00:00:00Z", str(receipt), str(listing)],
                        input=json.dumps(reviewed_job), capture_output=True, text=True,
                    )
                    matches = (secret, version) == ("migration-password", "7")
                    self.assertEqual(result.returncode, int(not matches), result.stderr)
                    self.assertEqual(result.stdout, name + "\n" if matches else "")
                    if not matches:
                        self.assertIn("environment does not match", result.stderr)

    def test_staging_bootstrap_liquibase_job_has_explicit_update_args_before_publication(self):
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock()
        image = "test-registry/snowman-liquibase@" + APP_DIGEST
        # #86's snowman-liquibase job has explicit args even when liquibase_image is unset.
        for args in ({"command": ["/liquibase/docker-entrypoint.sh"], "args": ["update"]}, {}):
            with self.subTest(args=args):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "TARGET": "staging", "STAGING_BOOTSTRAP": "true",
                         "FIRST_CUTOVER": "false", "UPDATE_DC_RETURN": "false", "LIQUIBASE_IMAGE": image,
                         "LIQUIBASE_JOB": "snowman-liquibase", "GCP_PROJECT_ID": "snowman-test",
                         "GCP_REGION": "us-central1", "DEPLOY_TIMEOUT_SECONDS": "1500",
                         "DEPLOY_STARTED_AT": str(int(time.time())),
                         "GITHUB_STEP_SUMMARY": os.devnull,
                         "MOCK_LIQUIBASE_CONTAINERS": json.dumps([{"image": BOOTSTRAP_IMAGE,
                              "env": database_env(SQL_INSTANCE, liquibase=True), **args}])},
                    capture_output=True, text=True,
                )
                if args:
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                    self.assertEqual(result.stdout, "")
                    self.assertNotIn("unexpected CI job update", result.stderr)
                    self.assertNotIn("unexpected CI execution request", result.stderr)
                else:
                    self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                    self.assertIn("Invalid Liquibase reviewed baseline", result.stderr)
                    self.assertEqual(result.stdout, "")

    def test_operator_executor_guards_the_exact_etag_and_polls(self):
        mock = self.liquibase_slot_mock() + """
        updated=false
        gcloud() {
          local executor=snowman-liquibase-executor@snowman-test.iam.gserviceaccount.com
          case "$*" in
            "auth print-access-token --impersonate-service-account $executor") printf '%s\n' operator-token ;;
            "run jobs update snowman-liquibase --image $LIQUIBASE_IMAGE --project snowman-test --region us-central1 --impersonate-service-account $executor --quiet")
              echo operator-update-called >&2
              [[ "$MOCK_CASE" != update-failed ]] || return 1
              updated=true ;;
            *) return 1 ;;
          esac
        }
        curl() {
          local auth
          read -r auth
          [[ "$auth" == 'Authorization: Bearer operator-token' ]] || return 1
          case "${!#}" in
            */executions) echo '{}' ;;
            */jobs/snowman-liquibase)
              mock_job "$MOCK_CONTAINERS" |
                jq --arg updated "$updated" --arg scenario "$MOCK_CASE" '
                  if $updated == "true" then
                    .etag = "post-update-etag" |
                    if $scenario == "post-args" then .template.template.containers[0].args += ["--verbose"]
                    elif $scenario == "post-command" then .template.template.containers[0].command = ["other"]
                    elif $scenario == "post-env" then .template.template.containers[0].env = []
                    elif $scenario == "post-other-label" then .template.labels.unreviewed = "new"
                    elif $scenario == "post-nonce" then .template.labels["client.knative.dev/nonce"] = "new"
                    elif $scenario == "stale-image" then .template.template.containers[0].image = "previous"
                    else . end
                  else .template.template.containers[0].image = "previous" end' ;;
            */jobs/snowman-liquibase:run)
              [[ "$*" == *'--json {"etag":"post-update-etag"} '* ]] || return 1
              echo 'operator-run-called' >&2
              [[ "$MOCK_CASE" != stale ]] || return 22
              echo '{"name":"projects/1234/locations/us-central1/operations/example"}' ;;
            */operations/example)
              jq -n --arg image "$LIQUIBASE_IMAGE" '
                {name:"projects/1234/locations/us-central1/operations/example",done:true,
                  response:{name:"projects/1234/locations/us-central1/jobs/snowman-liquibase/executions/checked",
                  taskCount:1,succeededCount:1,template:{containers:[{image:$image}]},
                  conditions:[{type:"Completed",state:"CONDITION_SUCCEEDED"}]}}' ;;
            *) return 1 ;;
          esac
        }
        printf '%s\n' "$LIQUIBASE_REVIEWED_JOB_JSON" > "$RUNNER_TEMP/baseline"
        source scripts/cloud-run-execute-liquibase.sh snowman-test 1234 us-central1 \
          snowman-liquibase "$LIQUIBASE_IMAGE" "$RUNNER_TEMP/baseline"
        """
        for case in ("ok", "stale", "drift", "update-failed", "stale-image",
                     "post-args", "post-command", "post-env", "post-other-label", "post-nonce"):
            with self.subTest(case=case):
                result = subprocess.run(["bash", "-eo", "pipefail", "-c", mock],
                                        env={**os.environ, "MOCK_CASE": case,
                                             "MOCK_CONTAINERS": '[{"command":["other"],"args":["update"]}]' if case == "drift" else "",
                                             "LIQUIBASE_IMAGE": f"us-central1-docker.pkg.dev/snowman-test/snowman/snowman-liquibase@{APP_DIGEST}"},
                                        capture_output=True, text=True)
                success = case in ("ok", "post-nonce")
                self.assertEqual(result.returncode, int(not success), result.stderr)
                self.assertEqual("operator-update-called" in result.stderr, case != "drift", result.stderr)
                self.assertEqual("operator-run-called" in result.stderr, success or case == "stale", result.stderr)
                if success:
                    self.assertIn("projects/1234/locations/us-central1/jobs/snowman-liquibase/executions/checked", result.stdout)
                else:
                    self.assertEqual(result.stdout, "")

    def test_cross_dispatch_evidence_requires_a_successful_exact_master_run(self):
        mock = r"""
        gh() {
          case "$*" in
            *'/actions/workflows/dc-smoke.yml --jq .id') echo 51 ;;
            *'/actions/runs/42') printf '%s\n' "$MOCK_RUN" ;;
            *'/actions/runs/42/attempts/'*)
              jq -ce --arg attempt "${2##*/}" '.[$attempt] // empty' <<< "$MOCK_ATTEMPTS" ;;
            'run download 42 --repo org/repo --name '*)
              [[ "$7" == "$MOCK_ARTIFACT" ]] || return 1
              printf '%s\n' "$7" ;;
            *) return 1 ;;
          esac
        }
        source scripts/cloud-run-download-evidence.sh "$@"
        """
        run = {"id": 42, "run_attempt": 1, "workflow_id": 51, "head_sha": "master-sha", "head_branch": "master",
               "head_repository": {"full_name": "ORG/REPO"}, "event": "workflow_dispatch",
               "status": "completed", "conclusion": "success"}
        for fields, attempts, artifact, expected in (
            ({}, {"1": run}, "artifact-attempt-1", "artifact-attempt-1"),
            ({"head_sha": "other"}, {"1": run}, "artifact-attempt-1", ""),
            ({"head_branch": "other"}, {"1": run}, "artifact-attempt-1", ""),
            ({"workflow_id": 52}, {"1": run}, "artifact-attempt-1", ""),
            ({"head_repository": {"full_name": "fork/repo"}}, {"1": run}, "artifact-attempt-1", ""),
            ({"event": "pull_request"}, {"1": run}, "artifact-attempt-1", ""),
            ({"status": "in_progress"}, {"1": dict(run, status="in_progress")}, "artifact-attempt-1", ""),
            ({"conclusion": "failure"}, {"1": dict(run, conclusion="failure")}, "artifact-attempt-1", ""),
            ({"run_attempt": 2, "conclusion": "failure"}, {"1": run}, "artifact-attempt-1", "artifact-attempt-1"),
            ({"run_attempt": 2, "status": "in_progress"}, {"1": run}, "artifact-attempt-1", "artifact-attempt-1"),
            ({"run_attempt": 2}, {"1": dict(run, conclusion="failure"), "2": dict(run, run_attempt=2)},
             "artifact-attempt-2", "artifact-attempt-2"),
            ({"run_attempt": 2}, {"1": run, "2": dict(run, run_attempt=2)}, "artifact-attempt-1", "artifact-attempt-1"),
            ({"run_attempt": 2}, {"1": run, "2": dict(run, run_attempt=2)}, "artifact-attempt-2", ""),
            ({"run_attempt": 2}, {"2": dict(run, run_attempt=2)}, "artifact-attempt-2", ""),
            ({}, {"1": dict(run, run_attempt=2)}, "artifact-attempt-1", ""),
            ({}, {"1": dict(run, head_sha="other")}, "artifact-attempt-1", ""),
        ):
            with self.subTest(fields=fields, attempts=attempts, artifact=artifact):
                result = subprocess.run(["bash", "-eo", "pipefail", "-c", mock, "_",
                                         "42", "artifact", "output"],
                                        env={**os.environ, "GITHUB_SHA": "master-sha", "GITHUB_REPOSITORY": "org/repo",
                                             "GITHUB_RUN_ID": "43", "MOCK_RUN": json.dumps({**run, **fields}),
                                             "MOCK_ATTEMPTS": json.dumps(attempts), "MOCK_ARTIFACT": artifact},
                                        capture_output=True, text=True)
                self.assertEqual(result.returncode, int(not expected), result.stderr)
                self.assertEqual(result.stdout, expected + "\n" if expected else "", result.stderr)

    def test_release_evidence_upload_names_include_attempt(self):
        workflow = (Path(__file__).resolve().parents[3] / ".github/workflows/cloud-run-deploy.yml").read_text()
        for name in ("snowman-${{ inputs.target }}-publication", "snowman-staging-evidence"):
            self.assertIn("name: " + name + "-attempt-${{ github.run_attempt }}\n", workflow)

    def test_explicit_publication_attempt_never_falls_back(self):
        mock = r"""
        gh() {
          case "$*" in
            *'/actions/workflows/dc-smoke.yml --jq .id') echo 51 ;;
            *'/actions/runs/42') printf '%s\n' "$MOCK_RUN" ;;
            *'/actions/runs/42/attempts/2') printf '%s\n' "$MOCK_ATTEMPT" ;;
            'run download 42 --repo org/repo --name snowman-staging-publication-attempt-2 --dir output')
              printf '%s\n' "$7" ;;
            *) return 1 ;;
          esac
        }
        source scripts/cloud-run-download-evidence.sh "$@"
        """
        run = {"id": 42, "run_attempt": 3, "workflow_id": 51, "head_sha": "master-sha", "head_branch": "master",
               "head_repository": {"full_name": "org/repo"}, "event": "workflow_dispatch",
               "status": "completed", "conclusion": "failure"}
        for reference, conclusion in (("42/2", "success"), ("42/2", "failure"), ("42/4", "success"), ("42/02", "success")):
            with self.subTest(reference=reference, conclusion=conclusion):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock, "_", reference, "snowman-staging-publication", "output"],
                    env={**os.environ, "GITHUB_SHA": "master-sha", "GITHUB_REPOSITORY": "org/repo", "GITHUB_RUN_ID": "43",
                         "MOCK_RUN": json.dumps(run), "MOCK_ATTEMPT": json.dumps(dict(run, run_attempt=2, conclusion=conclusion))},
                    capture_output=True, text=True,
                )
                success = reference == "42/2" and conclusion == "success"
                self.assertEqual(result.returncode, int(not success), result.stderr)
                self.assertEqual(result.stdout, "snowman-staging-publication-attempt-2\n" if success else "")

    def test_production_selects_the_staging_attested_archive_not_a_rerun(self):
        load = self.workflow_script("Load the exact-commit staging health evidence")
        select = self.workflow_script("Select the release image archive")
        mock = r"""
        bash() {
          [[ "$*" == scripts/cloud-run-download-evidence.sh\ 44\ snowman-staging-evidence\ * ]] || return 1
          printf '%s\n' "$MOCK_STAGING" > "${!#}/staging.json"
        }
        """
        for archive in ("snowman-images-attempt-1", "", "snowman-images"):
            with self.subTest(archive=archive), tempfile.TemporaryDirectory() as temp:
                output = Path(temp) / "output"
                evidence = dict(app_digest=APP_DIGEST, liquibase_digest=VERIFIER_DIGEST,
                                health_verified_digest=APP_DIGEST, publication_run="42", image_archive=archive)
                env = {**os.environ, "GITHUB_OUTPUT": str(output), "TMPDIR": temp, "STAGING_RELEASE_RUN": "44",
                       "MOCK_STAGING": json.dumps(evidence), "BUILD_ARCHIVE": "snowman-images-attempt-9",
                       "GITHUB_RUN_ID": "45", "TARGET": "production"}
                result = subprocess.run(["bash", "-eo", "pipefail", "-c", mock + load],
                                        env=env, capture_output=True, text=True)
                self.assertEqual(result.returncode, int(archive != "snowman-images-attempt-1"), result.stderr)
                fields = dict(line.split("=", 1) for line in output.read_text().splitlines())
                if result.returncode == 0:
                    self.assertEqual(fields["app_digest"], APP_DIGEST)
                    self.assertEqual(fields["liquibase_digest"], VERIFIER_DIGEST)
                result = subprocess.run(["bash", "-eo", "pipefail", "-c", select],
                                        env={**env, "STAGING_ARCHIVE": fields.get("image_archive", ""),
                                             "STAGING_ARCHIVE_RUN": fields.get("publication_run", "")},
                                        capture_output=True, text=True)
                self.assertEqual(result.returncode, int(archive != "snowman-images-attempt-1"), result.stderr)
                if result.returncode == 0:
                    self.assertTrue(output.read_text().endswith("name=snowman-images-attempt-1\nrun=42\n"))

    def test_resume_publication_is_bound_to_target_mode_and_approved_digests(self):
        script = self.workflow_script("Load the successful Liquibase publication record")
        mock = """
        bash() {
          [[ "$*" == scripts/cloud-run-download-evidence.sh\\ 42/2\\ snowman-production-publication\\ * ]] || return 1
          printf '%s\n' "$MOCK_PUBLICATION" > "${!#}/publication.json"
        }
        """
        publication = dict(target="production", project="snowman-test", project_number="1234",
                           region="us-central1", job="snowman-liquibase", first_cutover="false",
                           staging_bootstrap="false", return_update="false", staging_run="41",
                           liquibase_digest=VERIFIER_DIGEST, app_digest=APP_DIGEST,
                           published="2026-01-01T00:00:00Z", publication="42/2", image_archive="snowman-images-attempt-1")
        for fields in ({}, {"target": "staging"}, {"project": "other"}, {"project_number": "2345"},
                       {"region": "us-east1"}, {"job": "snowman-liquibase-status"}, {"first_cutover": "true"},
                       {"staging_bootstrap": "true"}, {"return_update": "true"}, {"staging_run": "40"},
                       {"liquibase_digest": APP_DIGEST}, {"app_digest": VERIFIER_DIGEST}, {"published": ""},
                       {"publication": "42/1"}, {"image_archive": "snowman-images-attempt-2"}, {"image_archive": ""}):
            with self.subTest(fields=fields), tempfile.TemporaryDirectory() as temp:
                output = Path(temp) / "output"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "GITHUB_OUTPUT": str(output), "TMPDIR": temp, "TARGET": "production",
                         "LIQUIBASE_PUBLICATION_RUN": "42/2", "GCP_PROJECT_ID": "snowman-test",
                         "GCP_PROJECT_NUMBER": "1234", "GCP_REGION": "us-central1",
                         "LIQUIBASE_JOB": "snowman-liquibase", "ARTIFACT_REGISTRY_REPOSITORY": "registry",
                         "FIRST_CUTOVER": "false", "STAGING_BOOTSTRAP": "false", "UPDATE_DC_RETURN": "false",
                         "STAGING_RELEASE_RUN": "41", "STAGING_APP_DIGEST": APP_DIGEST,
                         "STAGING_LIQUIBASE_DIGEST": VERIFIER_DIGEST, "APPROVED_LIQUIBASE_DIGEST": VERIFIER_DIGEST,
                         "STAGING_ARCHIVE": "snowman-images-attempt-1",
                         "MOCK_PUBLICATION": json.dumps({**publication, **fields})},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(fields)), result.stdout + result.stderr)
                if not fields:
                    self.assertIn(f"app=registry/snowman@{APP_DIGEST}\n", output.read_text())
                    self.assertIn(f"liquibase=registry/snowman-liquibase@{VERIFIER_DIGEST}\n", output.read_text())
                else:
                    self.assertEqual(output.read_text(), "")

    def test_liquibase_requires_the_fixed_update_command_outside_return(self):
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock() + 'gcloud() { [[ "$1" == auth ]] || printf "%s\\n" "$*"; }\n'
        for target in ("staging", "production"):
            for container in ({"command": ["/liquibase/docker-entrypoint.sh"], "args": ["status", "--verbose"]},
                              {"command": ["/liquibase/docker-entrypoint.sh"], "args": ["update", "--verbose"]},
                              {"command": ["/liquibase/docker-entrypoint.sh"], "args": ["update"], "env": []},
                              {"command": ["other"], "args": ["update"]},
                              {"command": False, "args": ["update"]}, {}):
                with self.subTest(target=target, container=container):
                    result = subprocess.run(
                        ["bash", "-eo", "pipefail", "-c", mock + script],
                        env={**os.environ, "TARGET": target, "UPDATE_DC_RETURN": "false",
                             "APPROVED_LIQUIBASE_DIGEST": APP_DIGEST, "LIQUIBASE_IMAGE": "job@" + APP_DIGEST,
                             "LIQUIBASE_JOB": "snowman-liquibase", "GCP_PROJECT_ID": "snowman-test",
                             "GCP_REGION": "us-central1", "MOCK_LIQUIBASE_CONTAINERS": json.dumps([container])},
                        capture_output=True, text=True,
                    )
                    self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                    self.assertIn("target database" if container.get("env") == [] else
                                  "Invalid Liquibase reviewed baseline", result.stderr)
                    self.assertEqual(result.stdout, "")

    def test_liquibase_checks_task_settings_without_charging_timeout_to_publication(self):
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock() + """
        date() { if [[ "$1" == -u ]]; then command date "$@"; else printf '%s\\n' "$MOCK_NOW"; fi; }
        """
        for timeout, retries, elapsed, error in (
            ("3600", "0", 0, None),
            ("1180", "0", 0, None),
            ("1080", "0", 99, None),
            ("1080", "0", 100, None),
            ("invalid", "0", 0, "Terraform-managed timeout"),
            ("300", "", 0, "explicit maxRetries=0"),
            ("300", "3", 0, "explicit maxRetries=0"),
        ):
            with self.subTest(timeout=timeout, retries=retries, elapsed=elapsed):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "TARGET": "staging", "FIRST_CUTOVER": "false",
                         "LIQUIBASE_IMAGE": "job@" + APP_DIGEST, "LIQUIBASE_JOB": "snowman-liquibase",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1",
                         "DEPLOY_TIMEOUT_SECONDS": "1500", "DEPLOY_STARTED_AT": "1000",
                         "GITHUB_STEP_SUMMARY": os.devnull,
                         "MOCK_NOW": str(1000 + elapsed),
                         "MOCK_LIQUIBASE_TIMEOUT": timeout, "MOCK_LIQUIBASE_RETRIES": retries},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                if error:
                    self.assertIn(error, result.stderr)
                    self.assertEqual(result.stdout, "")
                else:
                    self.assertEqual(result.stdout, "")
                    self.assertNotIn("unexpected CI job update", result.stderr)
                    self.assertNotIn("unexpected CI execution request", result.stderr)

    def test_release_refuses_to_update_service_without_the_probe_budget(self):
        script = self.workflow_script("Update the existing Cloud Run service")
        mock = """
        date() { printf '%s\\n' "$MOCK_NOW"; }
        gcloud() {
          case "$1 $2 $3" in
            "run services update")
              [[ "$*" == *'--no-traffic'* ]] || return 1
              echo 'updated service' >&2
              echo candidate ;;
            "run services describe")
              jq -nc '{metadata:{annotations:{"run.googleapis.com/ingress":"internal-and-cloud-load-balancing"}},
                spec:{template:{spec:{containers:[{env:[
                  {name:"MAINTENANCE_MODE",value:"true"},{name:"QUARTZ_ENABLED",value:"false"}]}]}}}}' ;;
            *) return 1 ;;
          esac
        }
        """
        for remaining in (321, 320, 91, 90):
            first_cutover = remaining < 320
            has_budget = remaining > (90 if first_cutover else 320)
            with self.subTest(remaining=remaining), tempfile.TemporaryDirectory() as temp:
                output = Path(temp) / "output"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "DEPLOY_STARTED_AT": "1000",
                         "DEPLOY_TIMEOUT_SECONDS": "1500", "MOCK_NOW": str(2500 - remaining),
                         "CLOUD_RUN_SERVICE": "snowman", "APP_IMAGE": "app@" + APP_DIGEST,
                         "FIRST_CUTOVER": str(first_cutover).lower(), "PREPARE_DC_RETURN": "false", "GITHUB_OUTPUT": str(output),
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1"},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(not has_budget), result.stdout + result.stderr)
                self.assertEqual("updated service" in result.stderr, has_budget)
                if has_budget:
                    self.assertEqual(output.read_text(), "revision=candidate\n")
                else:
                    self.assertIn("leaving the service and traffic unchanged", result.stdout)
                    self.assertFalse(output.exists())

    def test_release_refuses_to_route_candidate_after_slow_service_update(self):
        script = self.workflow_script("Route traffic to the release revision")
        mock = """
        date() { printf '%s\\n' "$MOCK_NOW"; }
        gcloud() {
          case "$1 $2 $3" in
            "run services update-traffic") echo 'moved traffic' ;;
            "run services describe") echo '{"status":{"traffic":[{"revisionName":"candidate","percent":100}]}}' ;;
            *) return 1 ;;
          esac
        }
        """
        for remaining in (321, 320):
            with self.subTest(remaining=remaining):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "DEPLOY_STARTED_AT": "1000",
                         "DEPLOY_TIMEOUT_SECONDS": "1500", "MOCK_NOW": str(2500 - remaining),
                         "CLOUD_RUN_SERVICE": "snowman", "RELEASE_REVISION": "candidate",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1"},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(remaining == 320), result.stderr)
                self.assertEqual("moved traffic" in result.stdout, remaining > 320)
                if remaining == 320:
                    self.assertIn("refusing to route traffic to the candidate", result.stdout)

    def test_first_cutover_records_liquibase_success_only_after_execution(self):
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock() + 'gcloud() { [[ "$3" != execute || "$MOCK_EXECUTE_SUCCESS" == true ]]; }\n'
        with tempfile.TemporaryDirectory() as temp:
            summary = Path(temp) / "summary"
            for success in (False, True):
                with self.subTest(success=success):
                    result = subprocess.run(
                        ["bash", "-eo", "pipefail", "-c", mock + script],
                        env={**os.environ, **ROLLOUT_BUDGET, "TARGET": "production", "FIRST_CUTOVER": "true",
                             "APPROVED_LIQUIBASE_DIGEST": APP_DIGEST, "LIQUIBASE_IMAGE": "app@" + APP_DIGEST,
                             "LIQUIBASE_JOB": "snowman-liquibase", "GCP_PROJECT_ID": "snowman-test",
                             "DEPLOY_TIMEOUT_SECONDS": "1500", "DEPLOY_STARTED_AT": str(int(time.time())),
                             "GCP_REGION": "us-central1", "GITHUB_STEP_SUMMARY": str(summary),
                             "LIQUIBASE_EXECUTION": "projects/snowman-test/locations/us-central1/jobs/snowman-liquibase/executions/checked",
                             "MOCK_EXECUTE_SUCCESS": str(success).lower()},
                        capture_output=True, text=True,
                    )
                    self.assertEqual(result.returncode, int(not success), result.stderr)
                    self.assertEqual(summary.exists(), success)
                    if success:
                        self.assertIn("Keep Quartz off until the operator verifies repeatable 008", summary.read_text())

    def test_return_update_records_the_approved_registry_image_without_changing_the_job(self):
        script = self.workflow_script("Publish or verify the Liquibase release")
        mock = self.liquibase_slot_mock() + """
        export LIQUIBASE_REVIEWED_JOB_JSON="$MOCK_BASELINE"
        curl() {
          case "${!#}" in
            */manifests/"$APPROVED_LIQUIBASE_DIGEST") [[ "$MOCK_REGISTRY" == true ]] ;;
            */executions) printf '%s\n' "$MOCK_EXECUTIONS" ;;
            */jobs/snowman-liquibase) printf '%s\n' "$MOCK_JOB" ;;
            *) mock_execution "$@" ;;
          esac
        }
        """
        repository = "us-central1-docker.pkg.dev/snowman-test/snowman"
        for case, error in (
            ("ok", ""),
            ("unapproved", "APPROVED_LIQUIBASE_DIGEST"), ("missing-image", "Cannot read"),
            ("wrong-db", "target database"), ("wrong-command", "Invalid Liquibase reviewed baseline"),
            ("gate-off", "LIQUIBASE_GUARD_STAGING_VERIFIED"),
        ):
            with self.subTest(case=case), tempfile.TemporaryDirectory() as temp:
                job = {"name": "projects/snowman-test/locations/us-central1/jobs/snowman-liquibase",
                       "etag": "checked-etag", "updateTime": "2025-12-31T23:59:59Z",
                       "template": {"taskCount": 1, "template": {"maxRetries": 0, "timeout": "1080s", "containers": [
                    {"image": "previous", "command": ["/liquibase/docker-entrypoint.sh"],
                     "args": ["status"] if case == "wrong-command" else ["update"],
                     "env": database_env("former-primary" if case == "wrong-db" else SQL_INSTANCE, liquibase=True)}
                ]}}}
                summary = Path(temp) / "summary"
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, **ROLLOUT_BUDGET, "TARGET": "production", "FIRST_CUTOVER": "false", "UPDATE_DC_RETURN": "true",
                         "APPROVED_LIQUIBASE_DIGEST": "" if case == "unapproved" else APP_DIGEST,
                         "ARTIFACT_REGISTRY_REPOSITORY": repository, "LIQUIBASE_JOB": "snowman-liquibase",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1", "CLOUD_SQL_INSTANCE_NAME": SQL_INSTANCE,
                         "DEPLOY_TIMEOUT_SECONDS": "1500", "DEPLOY_STARTED_AT": str(int(time.time())),
                         "GITHUB_STEP_SUMMARY": str(summary), "MOCK_JOB": json.dumps(job),
                         "MOCK_BASELINE": json.dumps(job),
                         "MOCK_GUARD_VERIFIED": "" if case == "gate-off" else "true",
                         "MOCK_REGISTRY": str(case != "missing-image").lower(),
                         "MOCK_EXECUTIONS": '{"executions":[{}]}' if case == "unfinished" else "{}"},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stderr)
                self.assertIn(error, result.stdout + result.stderr)
                self.assertEqual(summary.exists(), not error)
                self.assertEqual(result.stdout, "")
                self.assertNotIn("unexpected CI job update", result.stderr)
                self.assertNotIn("unexpected CI execution request", result.stderr)
                if not error:
                    self.assertIn(f"{repository}/snowman-liquibase@{APP_DIGEST}", summary.read_text())

    def test_operator_return_promotes_only_ready_revision_and_rolls_back_on_failed_health(self):
        root = Path(__file__).resolve().parents[3]
        script = (root / "scripts/cloud-run-promote-return.sh").read_text()
        mock = """gcloud() {
          case "$1 $2 ${3:-}" in
            "auth print-access-token ") printf '%s\\n' mock-token ;;
            "run services describe")
              if [[ -f "$MOCK_SHIFTED.restored" ]]; then printf '%s\\n' "$MOCK_SERVICE"
              elif [[ -f "$MOCK_SHIFTED.removed" ]]; then
                jq '.metadata.annotations["run.googleapis.com/default-url-disabled"] = "true" |
                  .status.traffic = [{"revisionName":"snowman-return","percent":100}]' <<< "$MOCK_SERVICE"
              elif [[ -f "$MOCK_SHIFTED" ]]; then
                jq '.status.traffic = [{"revisionName":"snowman-return","percent":100,"tag":"return-check"}]' <<< "$MOCK_SERVICE"
              else printf '%s\\n' "$MOCK_SERVICE"; fi ;;
            "run revisions describe")
              if [[ "${!#}" == --format=json ]]; then
                if [[ "$4" == snowman-maintenance ]]; then printf '%s\\n' "$MOCK_MAINTENANCE_DB"
                else printf '%s\\n' "$MOCK_RETURN_DB"; fi
              else printf '%s\\n' "test/image@$MOCK_IMAGE_DIGEST"; fi ;;
            "compute backend-services describe")
              if [[ "$4" != snowman-predns ]]; then printf '%s\\n' "$MOCK_BACKEND"
              elif [[ "$MOCK_PREDNS_STATUS" == present ]]; then printf '%s\\n' "$MOCK_PREDNS_BACKEND"
              elif [[ "$MOCK_PREDNS_STATUS" == absent ]]; then
                printf '%s\\n' 'ERROR: (gcloud.compute.backend-services.describe) Could not fetch resource:' \
                  " - The resource 'projects/snowman-test/global/backendServices/snowman-predns' was not found" >&2
                return 1
              else echo 'Permission denied (or it may not exist)' >&2; return 1; fi ;;
            "compute security-policies describe")
              if [[ "$4" == snowman-predns ]]; then printf '%s\\n' "$MOCK_PREDNS_POLICY"
              else printf '%s\\n' "$MOCK_POLICY"; fi ;;
            "compute forwarding-rules list")
              printf '%s\\n' "$MOCK_BROWSER_FORWARDING" ;;
            "run services update-traffic")
              printf '%s\\n' "$*"
              if [[ "${!#}" == --to-revisions=snowman-maintenance=100 ]]; then touch "$MOCK_SHIFTED.restored"; fi
              if [[ "${!#}" == --remove-tags=return-check && "$MOCK_TAG_REMAINS" != true ]]; then
                touch "$MOCK_SHIFTED.removed"
              fi
              if [[ "${!#}" == --to-revisions=snowman-return=100 ]]; then
                touch "$MOCK_SHIFTED"
                if [[ "$MOCK_SIGNAL_STAGE" == update ]]; then
                  bash -c 'kill -s "$1" "$PPID"' bash "$MOCK_SIGNAL"
                fi
              fi ;;
            *) return 1 ;;
          esac
        }
        curl() {
          if [[ "${!#}" == "$MOCK_EXECUTION_URL" ]]; then
            read -r auth
            [[ "$auth" == "Authorization: Bearer mock-token" && "$MOCK_EXECUTION" != null ]] || return 1
            printf '%s\\n' "$MOCK_EXECUTION"
            return
          fi
          [[ "${!#}" == 'https://release.example.test/health' ]] || return 1
          while [[ "$1" != --output ]]; do shift; done
          if [[ -f "$MOCK_SHIFTED.removed" ]]; then
            if [[ "$MOCK_SIGNAL_STAGE" == health ]]; then kill -s "$MOCK_SIGNAL" "$$"; fi
            [[ "$MOCK_SIGNAL_STAGE" != update ]] || { echo "Health was called after interrupting the shift" >&2; return 1; }
            printf '%s\\n' "$MOCK_HEALTH" > "$2"
            printf '%s\\n' x >> "$MOCK_SHIFTED.probes"
            printf '%s' "${MOCK_HEALTH_STATUS:-200}"
          else return 1; fi
        }
        sleep() { printf '%s\\n' "$1" >> "$MOCK_SHIFTED.waits"; }
        """
        shift = "--to-revisions=snowman-return=100"
        restore = "--to-revisions=snowman-maintenance=100"
        remove_tag = "--remove-tags=return-check"
        rule = {"priority": 10, "action": "deny(502)",
                "match": {"expr": {"expression": API_READ_ONLY_FENCE}}}
        pin = {"revisionName": "snowman-maintenance", "percent": 100}
        tag = {"revisionName": "snowman-return", "tag": "return-check",
               "url": "https://return-check---snowman-example-uc.a.run.app"}
        for ready, health_revision, signal, signal_stage, expected, changes, overrides in (
            ("snowman-return", "snowman-return", "", "", 0, [shift, remove_tag], {}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"return_gates": "reverse-replica-retired"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"return_gates": "not-verified"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"return_gates": "old-instance"}),
            ("snowman-return", "snowman-return", "", "", 1, [shift, remove_tag, restore], {"checks": "failed"}),
            ("snowman-return", "snowman-return", "", "", 1, [shift, remove_tag, restore], {"tag_remains": True}),
            ("snowman-return", "snowman-other", "", "", 1, [shift, remove_tag, restore], {}),
            ("snowman-return", "snowman-return", "", "", 1, [shift, remove_tag, restore], {"health_status": "429"}),
            ("snowman-return", "snowman-return", "INT", "health", 130, [shift, remove_tag, restore], {}),
            ("snowman-return", "snowman-return", "TERM", "health", 143, [shift, remove_tag, restore], {}),
            ("snowman-return", "snowman-return", "INT", "update", 130, [shift, restore], {}),
            ("snowman-return", "snowman-return", "TERM", "update", 143, [shift, restore], {}),
            ("snowman-maintenance", "snowman-return", "", "", 1, [], {}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"rules": []}),
            ("snowman-return", "snowman-return", "", "", 1, [],
             {"rules": [dict(rule, match={"expr": {"expression": METHOD_ONLY_FENCE}})]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"rules": [dict(rule, preview=True)]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"rules": [rule, {"priority": 0, "action": "allow"}]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"backend": {}}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"browser_forwarding": [{"name": "snowman-browser-canary"}]}),
            ("snowman-return", "snowman-return", "", "", 0, [shift, remove_tag], {"predns": True}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"predns": True, "predns_rules": []}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"predns": True, "single_audience": True, "predns_rules": []}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"predns_status": "denied"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"completed": "CONDITION_FAILED"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verified_revision": "snowman-other"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verified_tag": "https://wrong.run.app"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verified_service": "https://wrong.run.app"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verified_job": "other"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verifier_digest": APP_DIGEST}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verifier_args": ["-c", "different"]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verifier_args": ["-c", "status-only verifier fixture"]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verifier_env": "UNEXPECTED"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verifier_volume": True}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"verifier_mount": True}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"maintenance_db": "old-instance"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"maintenance_digest": "sha256:" + "b" * 64}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"maintenance_ready": "False"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"maintenance_db_query": "&enableIamAuth=true"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"return_db_query": f"&{SQL_SOCKET_FACTORY}"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"maintenance_db_query": "", "db_password": "fixture-password"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"return_db_query": "", "db_password": "fixture-password"}),
            ("snowman-return", "snowman-return", "", "", 1, [],
             {"maintenance_db_query": SQL_IAM_QUERY.replace("enableIamAuth", "enableiamauth")}),
            ("snowman-return", "snowman-return", "", "", 0, [shift, remove_tag],
             {"return_db_query": SQL_IAM_QUERY.replace("true", "%74rue")}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"unavailable": True}),
            ("snowman-return", "snowman-return", "", "", 0, [shift, remove_tag], {"numeric": True}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"digest": "sha256:" + "b" * 64}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"default_url_disabled": "true"}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"traffic": [pin]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"traffic": [dict(pin, latestRevision=True)]}),
            ("snowman-return", "snowman-return", "", "", 1, [], {"traffic": [dict(pin, revisionName="other")]}),
        ):
            status = {"latestCreatedRevisionName": "snowman-return", "latestReadyRevisionName": ready,
                      "traffic": overrides.get("traffic", [pin, tag])}
            annotations = {"run.googleapis.com/default-url-disabled": overrides.get("default_url_disabled", "false")}
            audience = "/projects/1234/global/backendServices/2"
            if overrides.get("predns") and not overrides.get("single_audience"):
                audience += ",/projects/1234/global/backendServices/3"
            spec = {"template": {"spec": {"containers": [{"env": [
                {"name": "IAP_AUDIENCE", "value": audience},
                {"name": "JDBC_PASSWORD", "value": "template-fixture-password"},
            ]}]}}}
            execution_name = VERIFIER_EXECUTION.replace("snowman-test", "1234") if overrides.get("numeric") else VERIFIER_EXECUTION
            job = execution_name.rsplit("/executions/", 1)[0]
            receipt = {"name": execution_name, "job": overrides.get("verified_job", job),
                       "completionTime": "2026-01-01T00:00:00Z",
                       "taskCount": 1, "succeededCount": 1,
                       "conditions": [{"type": "Completed", "state": overrides.get("completed", "CONDITION_SUCCEEDED")}],
                       "template": {"serviceAccount": "snowman-return-verifier@snowman-test.iam.gserviceaccount.com",
                                    "containers": [{"image": "verifier@" + overrides.get("verifier_digest", VERIFIER_DIGEST),
                                                    "command": ["python3"],
                                                    "args": overrides.get("verifier_args", ["-c", "fixed verifier fixture"]),
                                                    "env": [
                           {"name": "EXPECTED_REVISION", "value": overrides.get("verified_revision", "snowman-return")},
                           {"name": "TAG_URL", "value": overrides.get("verified_tag", tag["url"])},
                           {"name": "SERVICE_URL", "value": overrides.get("verified_service",
                                                                          "https://snowman-example-uc.a.run.app")},
                       ]}]}}
            if overrides.get("verifier_env"):
                receipt["template"]["containers"][0]["env"].append(
                    {"name": overrides["verifier_env"], "value": "verifier-fixture-secret"})
            if overrides.get("verifier_volume"):
                receipt["template"]["volumes"] = [{"name": "unexpected", "emptyDir": {}}]
            if overrides.get("verifier_mount"):
                receipt["template"]["containers"][0]["volumeMounts"] = [
                    {"name": "unexpected", "mountPath": "/unexpected"}]
            with (self.subTest(ready=ready, health_revision=health_revision, signal=signal, signal_stage=signal_stage,
                               overrides=overrides), tempfile.TemporaryDirectory() as temp):
                receipt_path = Path(temp) / "receipt"
                receipt_path.write_text(json.dumps({"name": execution_name, "succeededCount": 1}))
                result = subprocess.run(
                    ["bash", "-c", VERIFIER_HASH_MOCK + mock + "exec 9>&2\nBASH_XTRACEFD=9\nset -x\n" + script,
                     "scripts/cloud-run-promote-return.sh", "--operator-verified",
                     "snowman-maintenance", "snowman-return", APP_DIGEST, str(receipt_path)],
                    env={**os.environ, "CLOUD_RUN_SERVICE": "snowman", "GCP_PROJECT_ID": "snowman-test",
                         "APPROVED_RETURN_VERIFIER_DIGEST": VERIFIER_DIGEST,
                         "CLOUD_SQL_INSTANCE_NAME": SQL_INSTANCE,
                         "MOCK_MAINTENANCE_DB": json.dumps({"status": {
                             "imageDigest": overrides.get("maintenance_digest", APP_DIGEST),
                             "conditions": [{"type": "Ready", "status": overrides.get("maintenance_ready", "True")}],
                         }, "spec": {"containers": [{"env": [
                             {"name": "MAINTENANCE_MODE", "value": "true"}, {"name": "QUARTZ_ENABLED", "value": "false"},
                         ] + database_env(overrides.get("maintenance_db", SQL_INSTANCE),
                                          query=overrides.get("maintenance_db_query", SQL_IAM_QUERY),
                                          password=overrides.get("db_password", ""))}]}}),
                         "MOCK_RETURN_DB": json.dumps({"spec": {"containers": [{"env": [
                             {"name": "MAINTENANCE_MODE", "value": "false"}, {"name": "QUARTZ_ENABLED", "value": "true"},
                         ] + database_env(query=overrides.get("return_db_query", SQL_IAM_QUERY),
                                          password=overrides.get("db_password", ""))}]}}),
                         "GCP_REGION": "us-central1", "HEALTH_HOST": "release.example.test",
                         "MOCK_SERVICE": json.dumps({"metadata": {"annotations": annotations, "namespace": "1234"},
                                                     "status": status, "spec": spec}),
                         "MOCK_IMAGE_DIGEST": overrides.get("digest", APP_DIGEST),
                         "MOCK_EXECUTION_URL": "https://run.googleapis.com/v2/" + execution_name,
                         "MOCK_EXECUTION": json.dumps(None if overrides.get("unavailable") else receipt),
                         "MOCK_BACKEND": json.dumps(overrides.get(
                             "backend", {"securityPolicy": "projects/snowman-test/global/securityPolicies/snowman"})),
                         "MOCK_POLICY": json.dumps({"rules": overrides.get("rules", [rule])}),
                         "MOCK_BROWSER_FORWARDING": json.dumps(overrides.get("browser_forwarding", [])),
                         "MOCK_PREDNS_BACKEND": json.dumps({
                             "name": "snowman-predns",
                             "securityPolicy": "projects/snowman-test/global/securityPolicies/snowman-predns"}),
                         "MOCK_PREDNS_STATUS": overrides.get("predns_status", "present" if overrides.get("predns") else "absent"),
                         "MOCK_PREDNS_POLICY": json.dumps({"rules": overrides.get("predns_rules", [rule])}),
                         "MOCK_SIGNAL": signal, "MOCK_SHIFTED": str(Path(temp) / "shifted"),
                         "MOCK_SIGNAL_STAGE": signal_stage,
                         "MOCK_TAG_REMAINS": str(overrides.get("tag_remains", False)).lower(),
                         "MOCK_HEALTH_STATUS": overrides.get("health_status", ""),
                         "MOCK_HEALTH": json.dumps({"status": "UP", "revision": health_revision})},
                    input=overrides.get("return_gates", SQL_INSTANCE) +
                          "\nverifier-removed\nroutes-ready\n" + overrides.get("checks", "checks-passed") + "\n",
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, expected, result.stderr)
                self.assertNotIn("mock-token", result.stderr)
                self.assertNotIn("template-fixture-password", result.stdout + result.stderr)
                self.assertNotIn("fixture-password", result.stdout + result.stderr)
                self.assertNotIn("verifier-fixture-secret", result.stdout + result.stderr)
                if overrides.get("verifier_env"):
                    self.assertIn("only the three target environment variables", result.stderr)
                if expected == 0:
                    self.assertIn("+ backends=(snowman)", result.stderr)
                self.assertNotIn("Health was called after interrupting the shift", result.stderr)
                self.assertEqual("gcloud run revisions delete" in result.stdout, expected == 0)
                if overrides.get("health_status") == "429":
                    self.assertEqual((Path(temp) / "shifted.probes").read_text().splitlines(), ["x"] * 12)
                    self.assertEqual((Path(temp) / "shifted.waits").read_text().splitlines(), ["10"] * 11)
                    self.assertNotIn("HTTPS health passed", result.stdout)
                self.assertEqual([line.split("--quiet ", 1)[1] for line in result.stdout.splitlines()
                                  if line.startswith("run services update-traffic")], changes)


    def test_release_restores_latest_only_if_it_still_serves_the_verified_revision(self):
        script = self.workflow_script("Restore latest-revision routing after a healthy release")
        mock = """phase=before
        gcloud() {
          case "$1 $2 $3" in
            "run services describe")
              case "$phase" in
                before) printf '%s\\n' "$MOCK_BEFORE" ;;
                latest) printf '%s\\n' "$MOCK_LATEST" ;;
                pinned) printf '%s\\n' "$MOCK_PINNED" ;;
              esac ;;
            "run services update-traffic")
              case "$5" in
                --to-latest) phase=latest ;;
                --to-revisions=release=100) phase=pinned ;;
                *) return 1 ;;
              esac
              printf '%s\\n' "$phase" ;;
            *) return 1 ;;
          esac
        }
        """

        def service(created="release", ready="release", serving="release", latest=False):
            return json.dumps({"status": {"latestCreatedRevisionName": created, "latestReadyRevisionName": ready,
                                          "traffic": [{"revisionName": serving, "percent": 100,
                                                       "latestRevision": latest}]}})

        for before, after, actions, error in (
            (service(), service(latest=True), ["latest"], ""),
            (service(created="pending"), service(latest=True), [], "leaving traffic pinned"),
            (service(), service(serving="different", latest=True), ["latest", "pinned"], "restored the exact pin"),
            (service(), service(latest=False), ["latest", "pinned"], "restored the exact pin"),
        ):
            with self.subTest(before=before, after=after):
                result = subprocess.run(
                    ["bash", "-eo", "pipefail", "-c", mock + script],
                    env={**os.environ, "CLOUD_RUN_SERVICE": "snowman", "RELEASE_REVISION": "release",
                         "GCP_PROJECT_ID": "snowman-test", "GCP_REGION": "us-central1",
                         "MOCK_BEFORE": before, "MOCK_LATEST": after, "MOCK_PINNED": service()},
                    capture_output=True, text=True,
                )
                self.assertEqual(result.returncode, int(bool(error)), result.stdout + result.stderr)
                self.assertIn(error, result.stdout)
                self.assertEqual([line for line in result.stdout.splitlines() if not line.startswith("::")], actions)

    def test_operator_restores_latest_only_for_the_dns_verified_pin(self):
        script = (Path(__file__).resolve().parents[3] / "scripts/cloud-run-promote-return.sh").read_text()
        mock = """
        curl() {
          while [[ "$1" != --output ]]; do shift; done
          case "$QUOTA" in
            exhausted) printf 429 ;;
            transient) if [[ ! -f "$SHIFTED.retry" ]]; then touch "$SHIFTED.retry"; printf 429; else printf 200; fi ;;
            *) printf 200 ;;
          esac
          printf '{"status":"UP","revision":"%s"}\\n' "$DNS_REVISION" > "$2"
        }
        sleep() { printf '%s\\n' "$1" >> "$SHIFTED.waits"; }
        gcloud() {
          case "$1 $2 $3 ${!#}" in
            'run services update-traffic --to-latest') touch "$SHIFTED" ;;
            'run services update-traffic --to-revisions=api=100')
              touch "$SHIFTED.restored"
              [[ "$FAIL_REPIN" != true ]] ;;
            'run services describe --format=json')
              latest=false
              if [[ -f "$SHIFTED" && "$VERIFY_LATEST" == true &&
                ( ! -f "$SHIFTED.restored" || "$FAIL_REPIN" == true ) ]]; then latest=true; fi
              if [[ -f "$SHIFTED" ]]; then CREATED="$CREATED_AFTER"; fi
              printf '{"metadata":{"annotations":{"run.googleapis.com/default-url-disabled":"%s"}},"status":{"latestCreatedRevisionName":"%s","latestReadyRevisionName":"%s","traffic":[{"revisionName":"api","percent":100,"latestRevision":%s}]}}\\n' \
                "$DEFAULT_URL_DISABLED" "$CREATED" "$READY" "$latest" ;;
            *) return 1 ;;
          esac
        }
        """
        for dns, ready, created, created_after, allowed, verified, failed_repin, quota, *retirement in (
            ("api", "api", "api", "api", True, True, False, ""),
            ("api", "api", "api", "api", True, False, False, ""),
            ("api", "api", "api", "replacement", True, True, False, ""),
            ("api", "api", "api", "replacement", True, True, True, ""),
            ("maintenance", "api", "api", "api", False, True, False, ""),
            ("api", "replacement", "replacement", "replacement", False, True, False, ""),
            ("api", "api", "replacement", "replacement", False, True, False, ""),
            ("api", "api", "api", "api", True, True, False, "transient"),
            ("api", "api", "api", "api", False, True, False, "exhausted"),
            ("api", "api", "api", "api", True, True, False, "", "reverse-replica-retired", "true"),
            ("api", "api", "api", "api", False, True, False, "", "not-verified", "true"),
            ("api", "api", "api", "api", False, True, False, "", "reverse-replica-retired", "false"),
        ):
            with self.subTest(dns=dns, ready=ready, created=created, created_after=created_after,
                              verified=verified, retirement=retirement), tempfile.TemporaryDirectory() as temp:
                shifted = Path(temp) / "shifted"
                result = subprocess.run(
                    ["bash", "-c", mock + script, "promote-return", "--restore-latest-after-dns", "api",
                     *(["--reverse-replica-retired"] if retirement else [])],
                    env={**os.environ, "CLOUD_RUN_SERVICE": "snowman", "GCP_PROJECT_ID": "snowman-test",
                         "GCP_REGION": "us-central1", "HEALTH_HOST": "release.example.test",
                         "DNS_REVISION": dns, "READY": ready, "CREATED": created, "SHIFTED": str(shifted),
                         "VERIFY_LATEST": str(verified).lower(), "CREATED_AFTER": created_after,
                         "FAIL_REPIN": str(failed_repin).lower(), "QUOTA": quota,
                         "DEFAULT_URL_DISABLED": retirement[1] if retirement else "true"},
                    input=retirement[0] + "\n" if retirement else None,
                    capture_output=True, text=True,
                )
                success = allowed and verified and created_after == "api"
                self.assertEqual(result.returncode, int(not success), result.stderr)
                self.assertEqual("Keep the return write deny on until the DC app JVM has exited"
                                 in result.stdout, success and not retirement)
                self.assertEqual(("a migrated reader's write is denied without a database change and an approved "
                                  "writer succeeds through the approved path. Do not resume routine writes or CI "
                                  "until both checks pass.") in result.stdout, success and not retirement)
                self.assertEqual("Skip the marker checks only after the rollback window has closed and replication is retired."
                                 in result.stdout, success and not retirement)
                self.assertEqual("Restored normal LATEST routing with reverse replication retired"
                                 in result.stdout, success and bool(retirement))
                self.assertEqual(shifted.exists(), allowed)
                if quota:
                    self.assertEqual(shifted.with_suffix(".waits").read_text().splitlines(),
                                     ["10"] * (1 if quota == "transient" else 5))
                self.assertEqual(shifted.with_suffix(".restored").exists(), allowed and not success)
                if failed_repin:
                    self.assertIn("pin NOT confirmed", result.stderr)
                    self.assertIn('"revisionName":"api","percent":100,"latestRevision":true', result.stderr)


if __name__ == "__main__":
    unittest.main()
