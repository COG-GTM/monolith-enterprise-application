from argparse import ArgumentParser
from base64 import urlsafe_b64encode
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from http.client import HTTPConnection
import json
import re
from select import select
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlsplit
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import uuid4


class NoRedirectHandler(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


BASE_URL = "http://127.0.0.1:8090"
DIRECT_OPENER = build_opener(ProxyHandler({}), NoRedirectHandler())
USER_PASSWORD_FIXTURE = "smoke-password-value"
DEFAULT_REQUEST_BODY_MAX_BYTES = 64 * 1024


def request(method, path, *, payload=None, payload_size=None, form=None, plain_text=None,
            assertion=None, sec_fetch_site=None, origin=None, timeout=10):
    req = Request(BASE_URL + path, method=method)
    if assertion is not None:
        req.add_header("X-Goog-IAP-JWT-Assertion", assertion)
    if sec_fetch_site is not None:
        req.add_header("Sec-Fetch-Site", sec_fetch_site)
    if origin is not None:
        req.add_header("Origin", origin)
    if payload is not None:
        req.data = json.dumps(payload).encode()
        if payload_size is not None:
            req.data = req.data.ljust(payload_size)
            check(len(req.data) == payload_size, f"JSON body exceeds requested size of {payload_size} bytes")
        req.add_header("Content-Type", "application/json")
    if form is not None:
        req.data = urlencode(form).encode()
        req.add_header("Content-Type", "application/x-www-form-urlencoded")
    if plain_text is not None:
        req.data = plain_text.encode()
        req.add_header("Content-Type", "text/plain")
    try:
        with DIRECT_OPENER.open(req, timeout=timeout) as response:
            return response.status, response.read(), response.headers
    except HTTPError as response:
        with response:
            return response.code, response.read(), response.headers


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def expect(method, path, expected, *, retry_after=None, cache_control=None, **kwargs):
    status, body, headers = request(method, path, **kwargs)
    if path.startswith("/user/"):
        check(not re.search(rb'"password"\s*:', body) and USER_PASSWORD_FIXTURE.encode() not in body,
              f"{method} {path}: user response exposed a password")
    check(status == expected, f"{method} {path}: expected {expected}, got {status}: {body[:500]!r}")
    if retry_after is not None:
        check(headers.get("Retry-After") == retry_after, f"{method} {path}: expected Retry-After: {retry_after}")
    if cache_control is not None:
        check(headers.get("Cache-Control") == cache_control, f"{method} {path}: expected Cache-Control: {cache_control}")
    print(f"{method} {path} -> {status}", flush=True)
    return body


def expect_incomplete_body(method, path, partial_body, expected, *, timeout, content_type=None, assertion=None):
    with closing(HTTPConnection(urlsplit(BASE_URL).netloc, timeout=timeout)) as connection:
        connection.putrequest(method, path)
        connection.putheader("Content-Length", "64")
        if content_type is not None:
            connection.putheader("Content-Type", content_type)
        if assertion is not None:
            connection.putheader("X-Goog-IAP-JWT-Assertion", assertion)
        connection.endheaders(partial_body)
        with connection.getresponse() as response:
            check(response.status == expected,
                  f"{method} {path}: expected incomplete body to return {expected}, got {response.status}")
    print(f"{method} {path} with an incomplete body -> {expected}", flush=True)


def expected_health(expected_revision):
    if expected_revision is None:
        return {"status": "UP"}
    return {"status": "UP", "revision": expected_revision}


def wait_for_snowman(expected_revision=None):
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        try:
            status, body, _ = request("GET", "/health")
            if status == 200 and json.loads(body) == expected_health(expected_revision):
                return
        except (URLError, TimeoutError, ConnectionResetError):
            pass
        time.sleep(2)
    raise SystemExit("Snowman did not report database health UP within 120 seconds")


def sql(statement):
    # Use the isolated Compose database to find or set up disposable write fixtures.
    return subprocess.check_output([
        "docker", "compose", "exec", "-T", "mysql", "sh", "-ec",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"',
        "mysql", statement,
    ], text=True).strip()


def expect_deleted(table, row_id):
    remaining = sql(f"SELECT COUNT(*) FROM {table} WHERE id = {row_id}")
    check(remaining == "0", f"{table} row {row_id} still exists after DELETE")


def expect_stub_project(client, client_id):
    check(client["clientId"] == client_id, f"Expected client {client_id}")
    projects = [(p["projectId"], p["title"]) for p in client["projects"]]
    expected = [(client_id * 1000 + 1, f"DC demo project for client {client_id}")]
    check(projects == expected, f"Unexpected stub projects for client {client_id}: {projects!r}")
    print(f"Client-system received bound client ID {client_id}; Snowman attached the stub project", flush=True)


def check_database_lookup_timeout(assertion):
    subprocess.run(["docker", "compose", "pause", "mysql"], check=True)
    try:
        start = time.monotonic()
        expect("GET", "/client/1", 503, assertion=assertion)
        elapsed = time.monotonic() - start
        check(elapsed < 8, f"Paused-MySQL lookup took {elapsed:.2f}s (6s deadline plus 2s margin)")
    finally:
        subprocess.run(["docker", "compose", "unpause", "mysql"], check=True)
    print(f"Paused-MySQL lookup returned 503 in {elapsed:.2f}s", flush=True)


def control_gates(script, client_ids):
    gates = [f"/tmp/snowman-smoke-enrichment-{client_id}" for client_id in client_ids]
    return subprocess.run(
        ["docker", "compose", "exec", "-T", "client-system", "sh", "-ec",
         script, "smoke-gates", *gates],
        check=True, stdout=subprocess.PIPE, text=True,
    ).stdout


def check_client_read_iap(assertion, wrong_audience):
    unknown_id = 2_147_483_647
    check(sql(f"SELECT COUNT(*) FROM client WHERE id = {unknown_id}") == "0",
          f"Client {unknown_id} is not an unknown ID")
    invalid_signature = with_invalid_signature(assertion)
    for client_id in (1, 6, unknown_id):
        path = f"/client/{client_id}"
        for token in (None, invalid_signature, wrong_audience):
            expect("GET", path, 401, assertion=token, cache_control="no-store")
    expect("GET", f"/client/{unknown_id}", 404, assertion=assertion, cache_control="no-store")
    client = json.loads(expect("GET", "/client/1", 200, assertion=assertion, cache_control="no-store"))
    check(client["clientId"] == 1 and [project["title"] for project in client["projects"]] == ["project 1"],
          "Client 1 did not include its seeded project")


@contextmanager
def hold_project_reads():
    with subprocess.Popen([
        "docker", "compose", "exec", "-T", "mysql", "sh", "-ec",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N --unbuffered -u"$MYSQL_USER" "$MYSQL_DATABASE"',
    ], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as locker:
        try:
            locker.stdin.write("LOCK TABLES project WRITE; SELECT 'locked';\n")
            locker.stdin.flush()
            check(bool(select([locker.stdout], [], [], 5)[0]) and locker.stdout.readline().strip() == "locked",
                  "Could not acquire the project table lock")
            yield
        finally:
            locker.stdin.close()
            try:
                locker.wait(timeout=5)
            except subprocess.TimeoutExpired:
                locker.terminate()
                raise


def check_unsigned_read_budget(assertion):
    def check_four_admitted(executor, *, check_exemptions):
        with hold_project_reads():
            held = [executor.submit(expect, "GET", "/project/1", 200) for _ in range(4)]
            deadline = time.monotonic() + 3
            while time.monotonic() < deadline:
                waiting = sql("SELECT COUNT(*) FROM information_schema.PROCESSLIST "
                              "WHERE STATE = 'Waiting for table metadata lock' AND LOWER(INFO) LIKE '%project%'")
                if waiting == "4":
                    break
                time.sleep(0.05)
            else:
                raise AssertionError("Four unsigned project reads did not reach the MySQL lock")
            expect("GET", "/app/info", 503, retry_after="1", cache_control="no-store", timeout=2)
            if check_exemptions:
                expect("GET", "/app/info", 200, assertion=assertion, timeout=2)
                check_health()
            check(not any(response.done() for response in held), "A held project read finished before lock release")
        for response in held:
            response.result()

    with ThreadPoolExecutor(max_workers=4) as executor:
        check_four_admitted(executor, check_exemptions=True)
        check_four_admitted(executor, check_exemptions=False)
    expect("GET", "/app/info", 200)
    print("Shared unsigned read limit rejected app-info while four project reads were held; "
          "signed app-info and health stayed available, and all four unsigned read permits recovered", flush=True)


def check_capacity_smoke_caps():
    for name in ("CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER", "CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER"):
        result = subprocess.run(
            ["docker", "compose", "exec", "-T", "app", "sh", "-c",
             '[ "$(printenv "$1")" = 0 ]', "capacity-smoke", name],
        )
        check(result.returncode == 0, f"Capacity smoke requires {name}=0 in the Compose app container")


def check_project_enrichment_capacity(admitted_ids, overflow_id, assertion):
    overflow_path = f"/client/{overflow_id}"
    all_ids = [*admitted_ids, overflow_id]
    control_gates('mkdir "$@"', all_ids)
    try:
        with ThreadPoolExecutor(max_workers=4) as executor:
            try:
                admitted = {client_id: executor.submit(expect, "GET", f"/client/{client_id}", 200, assertion=assertion)
                            for client_id in admitted_ids}
                control_gates('for i in $(seq 1 125); do '
                              'ready=0; for gate; do for arrival in "$gate"/arrival-*; do '
                              'if [ -f "$arrival" ]; then ready=$((ready + 1)); break; fi; done; done; '
                              '[ "$ready" -eq 4 ] && exit 0; sleep 0.01; '
                              'done; echo "Four distinct clients did not reach the stub" >&2; exit 1', admitted_ids)
                overflow_started = time.monotonic()
                expect("GET", overflow_path, 503, timeout=0.75, assertion=assertion)
                elapsed = time.monotonic() - overflow_started
            finally:
                control_gates('for gate; do touch "$gate/release"; done', all_ids)
            check(elapsed < 0.75, f"Enrichment overflow took {elapsed:.2f}s instead of rejecting immediately")
            for client_id, response in admitted.items():
                expect_stub_project(json.loads(response.result()), client_id)
            holds = control_gates('for gate; do set -- "$gate"/arrival-*; '
                                  '[ "$#" -eq 1 ] && [ -f "$1" ] || '
                                  '{ echo "Expected one upstream call without retries for $gate" >&2; exit 1; }; '
                                  'cat -- "$1"; done', admitted_ids).splitlines()
            control_gates('for arrival in "$1"/arrival-*; do if [ -f "$arrival" ]; then '
                          'echo "Overflow client reached the stub" >&2; exit 1; fi; done', [overflow_id])
            check(len(holds) == 4, f"Expected each of four upstream calls to report its hold time; got {holds!r}")
            hold = max(map(float, holds))
            check(hold < 2.5, f"Stub held requests for up to {hold:.2f}s (expected under 2.5s)")
    finally:
        control_gates('for gate; do rm -f -- "$gate"/arrival-* "$gate/release"; rmdir "$gate"; done', all_ids)
    expect_stub_project(json.loads(expect("GET", overflow_path, 200, assertion=assertion)), overflow_id)
    print(f"Client enrichment admitted four calls without retries, rejected the fifth in {elapsed:.2f}s, "
          f"and recovered (stub held requests for up to {hold:.2f}s)", flush=True)


@contextmanager
def clean_up_row(table, predicate):
    try:
        yield
    finally:
        sql(f"DELETE FROM {table} WHERE {predicate}")


def sign_iap_assertion(subject, *, audience="snowman-compose-smoke"):
    def encode(data):
        return urlsafe_b64encode(data).rstrip(b"=")

    now = int(time.time())
    claims = {"iss": "https://cloud.google.com/iap", "aud": audience,
              "sub": subject, "iat": now, "exp": now + 60}
    message = encode(b'{"alg":"ES256","typ":"JWT"}') + b"." + encode(json.dumps(claims).encode())
    der = subprocess.run([
        "docker", "compose", "run", "--rm", "--no-deps", "-T", "--entrypoint", "openssl",
        "certs", "dgst", "-sha256", "-sign", "/iap-private/signer.pem",
    ], input=message, stdout=subprocess.PIPE, check=True).stdout
    # ES256 encodes the two DER integers as fixed-width, unsigned R and S.
    check(len(der) >= 8 and der[0] == 0x30 and der[1] == len(der) - 2, "Invalid ECDSA signature")
    offset = 2
    signature = b""
    for _ in range(2):
        check(offset + 2 <= len(der) and der[offset] == 2, "Invalid ECDSA integer")
        size = der[offset + 1]
        end = offset + 2 + size
        check(1 <= size <= 33 and end <= len(der), "Invalid ECDSA integer size")
        signature += int.from_bytes(der[offset + 2:end], "big").to_bytes(32, "big")
        offset = end
    check(offset == len(der), "Unexpected trailing ECDSA signature bytes")
    return (message + b"." + encode(signature)).decode()


def with_invalid_signature(assertion):
    message, signature = assertion.rsplit(".", 1)
    first_char = "B" if signature[0] == "A" else "A"
    return f"{message}.{first_char}{signature[1:]}"


def expect_iap_write_rejections(method, path, assertion, wrong_audience, **kwargs):
    expect(method, path, 401, **kwargs)
    expect(method, path, 401, assertion=with_invalid_signature(assertion), **kwargs)
    expect(method, path, 401, assertion=wrong_audience, **kwargs)


def expect_client_content_type_rejections(path, assertion, form):
    for body in ({"form": form}, {"plain_text": urlencode(form)}):
        expect("POST", path, 401, **body)
        expect("POST", path, 415, assertion=assertion, **body)


@contextmanager
def user_fixture(*, bound=True):
    fixture = uuid4()
    user_id = 1_000_000_000 + fixture.int % 1_000_000_000
    subject = f"smoke-owner:{fixture.hex}"
    email = "smoke@example.test"
    binding = f"'{subject}'" if bound else "NULL"
    sql("INSERT INTO user (id, username, email, iap_subject, password) "
        f"VALUES ({user_id}, 'smoke-user', '{email}', {binding}, '{USER_PASSWORD_FIXTURE}')")
    with clean_up_row("user", f"id = {user_id}"):
        yield user_id, subject, email


def check_legacy_user_access():
    with user_fixture() as (user_id, subject, email):
        path = f"/user/{user_id}"
        expect("GET", path, 401)
        owner = sign_iap_assertion(subject)
        user = json.loads(expect("GET", path, 200, assertion=owner))
        check(user["userId"] == user_id and user["email"] == email, "Expected the seeded owner account")
        update = {"userId": user_id, "username": "smoke-user-updated", "email": "updated@example.test"}
        non_owner = sign_iap_assertion(f"smoke-non-owner:{uuid4().hex}")
        expect("POST", "/user/update", 403, assertion=non_owner, form=update)
        expect("DELETE", f"{path}/delete", 403, assertion=non_owner)
        expect("POST", "/user/update", 500, assertion=owner, form=update)
        expect("POST", "/user/create", 500, payload=update)
        existing_update = expect("POST", "/user/update", 500, payload=update)
        missing_id = 2_147_483_647
        check(sql(f"SELECT COUNT(*) FROM user WHERE id = {missing_id}") == "0", f"User {missing_id} exists")
        missing_update = expect("POST", "/user/update", 500, payload={**update, "userId": missing_id})
        check(existing_update == missing_update == b"", "Unsigned legacy user updates did not return empty bodies")
        check(json.loads(expect("GET", path, 200, assertion=owner)) == user, "Unsigned legacy update changed the user")
        bound_delete = expect("DELETE", f"{path}/delete", 200)
        check(json.loads(expect("GET", path, 200, assertion=owner)) == user, "Unsigned delete changed the bound user")
        check(sql(f"SELECT iap_subject FROM user WHERE id = {user_id}") == subject, "Unsigned delete changed the IAP binding")
    with user_fixture(bound=False) as (user_id, _, _):
        path = f"/user/{user_id}"
        unbound_delete = expect("DELETE", f"{path}/delete", 200)
        check(sql(f"SELECT COUNT(*) FROM user WHERE id = {user_id} AND iap_subject IS NULL") == "1",
              "Unsigned delete changed or removed the unbound user")
        missing_delete = expect("DELETE", f"/user/{missing_id}/delete", 200)
        check(bound_delete == unbound_delete == missing_delete == b"",
              "Unsigned legacy user deletes did not return empty bodies")
    with user_fixture() as (user_id, _, _):
        path = f"/user/{user_id}"
        admin = sign_iap_assertion("smoke-admin")
        expect("DELETE", f"{path}/delete", 200, assertion=admin)
        expect("GET", path, 404, assertion=admin)
    print("Legacy /user smoke passed (unsigned read 401, signed owner read 200 without password, "
          "signed non-owner update/delete 403, signed owner update 500, signed admin delete 200; "
          "unsigned create/update 500, unsigned bound, unbound, and missing deletes return empty 200; "
          "bound and unbound users and the binding preserved)", flush=True)


def check_user_ownership():
    wait_for_snowman()
    writer = sign_iap_assertion("smoke-writer")
    wrong_audience = sign_iap_assertion("smoke-writer", audience="snowman-wrong-audience")
    check_client_read_iap(writer, wrong_audience)
    user = {"userId": 1, "username": "smoke-user", "email": "smoke@example.test"}
    expect("GET", "/user/1", 401)
    expect("POST", "/user/create", 401, payload=user)
    expect("POST", "/user/update", 401, payload=user)
    expect("DELETE", "/user/1/delete", 401)
    with user_fixture() as (user_id, subject, email):
        path = f"/user/{user_id}"
        expect("GET", path, 401)
        owner_assertion = sign_iap_assertion(subject)
        owner = json.loads(expect("GET", path, 200, assertion=owner_assertion))
        check(owner["userId"] == user_id and owner["email"] == email,
              "Expected the seeded owner account")
        check("password" not in owner and "iapSubject" not in owner,
              "Owner response exposed private fields")
        non_owner = sign_iap_assertion(f"smoke-non-owner:{uuid4().hex}")
        expect("GET", path, 403, assertion=non_owner)
        update = {"userId": user_id, "username": "smoke-user-updated", "email": "updated@example.test"}
        expect("POST", "/user/update", 500, assertion=owner_assertion, payload=update)
        expect("POST", "/user/update", 403, assertion=non_owner, payload=update)
        expect("POST", "/user/update", 500, assertion=owner_assertion, form=update)
        expect("POST", "/user/update", 403, assertion=non_owner, form=update)
        expect("DELETE", f"{path}/delete", 403, assertion=non_owner)
        remaining = json.loads(expect("GET", path, 200, assertion=sign_iap_assertion(subject)))
        check(remaining == owner, "The update or delete requests changed the seeded owner account")
        admin = sign_iap_assertion("smoke-admin")
        expect("GET", path, 200, assertion=admin)
        expect("DELETE", f"{path}/delete", 200, assertion=owner_assertion)
        expect("GET", path, 404, assertion=admin)
        print("Compose IAP smoke passed (owner read/delete 200, non-owner read/delete 403, "
              "JSON/form updates: owner 500, non-owner 403; unauthenticated 401, "
              "admin read 200 before delete and 404 after)", flush=True)


def check_health(path="/health", *, expected_revision=None):
    health = json.loads(expect("GET", path, 200))
    expected = expected_health(expected_revision)
    check(health == expected, f"{path}: expected {expected!r}, got {health!r}")


def check_maintenance(expected_revision=None):
    wait_for_snowman(expected_revision)
    check_health(expected_revision=expected_revision)
    check_health("/health/", expected_revision=expected_revision)
    expect("GET", "/app/info?password=smoke-placeholder", 400)
    expect("GET", "/app/info", 503, retry_after="60")
    print("Maintenance smoke passed (/health and /health/ 200, password query 400, "
          "app info 503 with Retry-After: 60)", flush=True)
    if expected_revision is not None:
        print(f"Production image maintenance health reported revision {expected_revision}", flush=True)


def check_gtid_settings():
    settings = sql("SELECT @@GLOBAL.gtid_mode, @@GLOBAL.enforce_gtid_consistency").split()
    check(settings == ["ON", "ON"], f"Expected gtid_mode and enforce_gtid_consistency ON; got {settings!r}")
    print("MySQL GTID preflight passed (gtid_mode=ON, enforce_gtid_consistency=ON)", flush=True)


def check_migrations():
    migrations = sql("SELECT COUNT(*), COUNT(CASE WHEN ID = '008-validate-quartz-jobstore' "
                     "AND EXECTYPE IN ('EXECUTED', 'RERAN') THEN 1 END) FROM DATABASECHANGELOG")
    check(migrations.split() == ["14", "1"], f"Expected 14 Liquibase changesets including applied 008; got {migrations!r}")
    filenames = dict(line.rsplit("\t", 1) for line in sql(
        "SELECT CAST(FILENAME AS BINARY), COUNT(*) FROM DATABASECHANGELOG GROUP BY CAST(FILENAME AS BINARY)").splitlines())
    expected = {
        "001_Create_Schema.xml": "3",
        "002_Insert_Initial_Data.xml": "5",
        "003_Insert_App_Info.xml": "1",
        "004_Insert_Dummy_Users.xml": "1",
        "005_Client_Id_Auto_Increment.xml": "1",
        "006_Quartz_JobStore.sql": "1",
        "007_User_Iap_Subject.sql": "1",
        "008_Validate_Quartz_JobStore.xml": "1",
    }
    expected = {f"src/main/resources/db/changelog/{name}": count for name, count in expected.items()}
    check(filenames == expected, f"Liquibase filenames differ from the Maven changelog layout: {filenames!r}")
    print("Liquibase applied 14 changesets with Maven-compatible filenames, including Quartz validation (008)", flush=True)


def main():
    wait_for_snowman()
    check_capacity_smoke_caps()
    check_health()
    check_health("/health/")
    check_gtid_settings()
    check_migrations()
    app_info = json.loads(expect("GET", "/app/info", 200))
    check(app_info["version"] == "1.0.0", f"Unexpected app version: {app_info['version']!r}")
    cache_path = "/cache/clientFindCache/clear"
    expect("GET", cache_path, 405)
    expect("POST", cache_path, 401)
    cache = json.loads(expect("POST", cache_path, 200, assertion=sign_iap_assertion("smoke-admin")))
    check(cache == {"statusCode": 200, "description": "Client lookup cache is disabled; nothing to clear"},
          f"Unexpected cache-clear response: {cache!r}")

    writer = sign_iap_assertion("smoke-writer")
    wrong_audience = sign_iap_assertion("smoke-writer", audience="snowman-wrong-audience")
    check_unsigned_read_budget(writer)
    check_database_lookup_timeout(writer)
    check_client_read_iap(writer, wrong_audience)
    client = json.loads(expect("GET", "/client/6", 200, assertion=writer))
    expect_stub_project(client, 6)

    client_name = f"smoke-{uuid4().hex[:12]}"
    oversized_name = client_name + "-oversized"
    at_limit_name = client_name + "-at-limit"
    updated_name = client_name + "-updated"
    with clean_up_row(
        "client", f"client_name IN ('{client_name}', '{oversized_name}', '{at_limit_name}', '{updated_name}')"
    ):
        create = {"clientName": client_name, "projects": []}
        expect_iap_write_rejections("POST", "/client/new", writer, wrong_audience, payload=create)
        expect_client_content_type_rejections("/client/new", writer, {"clientName": client_name})
        for site in ("cross-site", "same-site"):
            expect("POST", "/client/new", 403, payload=create, assertion=writer, sec_fetch_site=site)
            check(sql(f"SELECT COUNT(*) FROM client WHERE client_name = '{client_name}'") == "0",
                  f"{site} write created a client despite HTTP 403")
        expect("POST", "/client/new", 403, payload=create, assertion=writer, origin="https://other.example.test")
        check(sql(f"SELECT COUNT(*) FROM client WHERE client_name = '{client_name}'") == "0",
              "Disallowed Origin write created a client despite HTTP 403")
        expect("POST", "/client/new", 200, payload=create, assertion=writer)
        client_id = int(sql(f"SELECT id FROM client WHERE client_name = '{client_name}'"))
        client_path = f"/client/{client_id}"
        update = {"clientId": client_id, "clientName": updated_name, "projects": []}
        expect_iap_write_rejections("POST", "/client/update", writer, wrong_audience, payload=update)
        expect_client_content_type_rejections("/client/update", writer,
                                              {"clientId": client_id, "clientName": updated_name})
        expect("POST", "/client/update", 413, payload={**update, "clientName": oversized_name},
               payload_size=DEFAULT_REQUEST_BODY_MAX_BYTES + 1, assertion=writer)
        client = json.loads(expect("GET", client_path, 200, assertion=writer))
        check(client["clientName"] == client_name, f"Oversized update changed client {client_id} name")
        expect("POST", "/client/update", 200, payload={**update, "clientName": at_limit_name},
               payload_size=DEFAULT_REQUEST_BODY_MAX_BYTES, assertion=writer)
        client = json.loads(expect("GET", client_path, 200, assertion=writer))
        check(client["clientName"] == at_limit_name, f"At-limit update did not change client {client_id} name")
        expect("POST", "/client/update", 200, payload=update, assertion=writer)
        updated_client = json.loads(expect("GET", client_path, 200, assertion=writer))
        check(updated_client["clientName"] == updated_name, f"Client {client_id} name was not updated")
        expect_stub_project(updated_client, client_id)
        enrichment_names = [f"'{client_name}-enrich-{i}'" for i in range(4)]
        enrichment_predicate = f"client_name IN ({', '.join(enrichment_names)})"
        with clean_up_row("client", enrichment_predicate):
            values = ", ".join(f"({name})" for name in enrichment_names)
            sql(f"INSERT INTO client (client_name) VALUES {values}")
            enrichment_ids = list(map(int, sql(f"SELECT id FROM client WHERE {enrichment_predicate}").split()))
            check(len(enrichment_ids) == 4, f"Expected four enrichment fixtures, got {enrichment_ids}")
            check_project_enrichment_capacity(enrichment_ids, client_id, writer)
        expect_iap_write_rejections("DELETE", client_path, writer, wrong_audience)
        expect("DELETE", client_path, 200, assertion=writer)
        expect_deleted("client", client_id)

    expect("GET", "/employee/1", 401)
    expect("HEAD", "/employee/1", 401)
    expect("GET", "/employee/1", 401, assertion=wrong_audience)
    employee = json.loads(expect("GET", "/employee/1", 200, assertion=writer))
    check(employee["employeeId"] == 1, "Expected employee 1")
    employee_id = int(sql("INSERT INTO employee (firstname, surname, employee_role_id) "
                          "VALUES ('Smoke', 'Employee', 3); SELECT LAST_INSERT_ID()"))
    with clean_up_row("employee", f"id = {employee_id}"):
        employee_form = {"firstName": "Smoke", "secondName": "Employee", "role": "Software Developer"}
        update_form = {**employee_form, "employeeId": employee_id}
        employee_path = f"/employee/{employee_id}"
        expect("POST", "/employee/create", 401, form=employee_form)
        expect("POST", "/employee/create", 500, form=employee_form, assertion=writer)
        expect("POST", "/employee/update", 401, form=update_form)
        expect("POST", "/employee/update", 500, form=update_form, assertion=writer)
        expect("DELETE", f"{employee_path}/delete", 401)
        expect("GET", employee_path, 200, assertion=writer)
        expect("DELETE", f"{employee_path}/delete", 200, assertion=writer)
        expect_deleted("employee", employee_id)

    project = json.loads(expect("GET", "/project/1", 200))
    check(project["projectId"] == 1 and project["title"] == "project 1", "Expected seeded project 1")
    check(json.loads(expect("GET", "/project/0x1", 200)) == project, "Hex project ID did not resolve to project 1")
    project_id = int(sql("INSERT INTO project (project_title, date_started, client_id) "
                         "VALUES ('Smoke project', '2020-01-01', 1); SELECT LAST_INSERT_ID()"))
    with clean_up_row("project", f"id = {project_id}"):
        delete_path = f"/project/{project_id}/delete"
        expect("GET", "/project/create", 405)
        expect("GET", "/project/update", 405)
        expect("GET", delete_path, 405)
        writer = sign_iap_assertion("smoke-writer")
        wrong_audience = sign_iap_assertion("smoke-writer", audience="snowman-wrong-audience")
        create = {"title": "Smoke project"}
        update = {"projectId": project_id, "title": "Smoke project"}
        expect_iap_write_rejections("POST", "/project/create", writer, wrong_audience, form=create)
        expect("POST", "/project/create", 500, form=create, assertion=writer)
        expect_iap_write_rejections("POST", "/project/update", writer, wrong_audience, form=update)
        expect("POST", "/project/update", 500, form=update, assertion=writer)
        expect_iap_write_rejections("DELETE", delete_path, writer, wrong_audience)
        expect("DELETE", delete_path, 200, assertion=writer)
        expect_deleted("project", project_id)

    expect_incomplete_body("GET", "/project/1", b"x", 400, timeout=2)
    expect_incomplete_body("POST", "/project/update", b"title=Smoke", 408, timeout=20,
                           content_type="application/x-www-form-urlencoded", assertion=writer)
    check_legacy_user_access()
    print("Simulated DC smoke test passed (19 endpoints)")


if __name__ == "__main__":
    parser = ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--maintenance", action="store_true", help="Check a stack started in maintenance mode")
    mode.add_argument("--user-ownership", action="store_true", help="Check a stack with user ownership enforced")
    parser.add_argument("--expected-revision", help="Require this revision in maintenance health responses")
    args = parser.parse_args()
    if args.expected_revision is not None and not args.maintenance:
        parser.error("--expected-revision requires --maintenance")
    if args.maintenance:
        check_maintenance(args.expected_revision)
    elif args.user_ownership:
        check_user_ownership()
    else:
        main()
