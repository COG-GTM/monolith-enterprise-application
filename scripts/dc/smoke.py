from contextlib import contextmanager
import json
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode
from urllib.request import Request, urlopen
from uuid import uuid4


BASE_URL = "http://127.0.0.1:8090"


def request(method, path, *, payload=None, form=None):
    req = Request(BASE_URL + path, method=method)
    if payload is not None:
        req.data = json.dumps(payload).encode()
        req.add_header("Content-Type", "application/json")
    if form is not None:
        req.data = urlencode(form).encode()
        req.add_header("Content-Type", "application/x-www-form-urlencoded")
    try:
        with urlopen(req, timeout=10) as response:
            return response.status, response.read()
    except HTTPError as response:
        with response:
            return response.code, response.read()


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def expect(method, path, expected, **kwargs):
    status, body = request(method, path, **kwargs)
    check(status == expected, f"{method} {path}: expected {expected}, got {status}: {body[:500]!r}")
    print(f"{method} {path} -> {status}", flush=True)
    return body


def wait_for_snowman():
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        try:
            status, body = request("GET", "/health")
            if status == 200 and json.loads(body) == {"status": "UP"}:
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


@contextmanager
def clean_up_row(table, predicate):
    try:
        yield
    finally:
        sql(f"DELETE FROM {table} WHERE {predicate}")


def main():
    wait_for_snowman()
    health = json.loads(expect("GET", "/health", 200))
    check(health == {"status": "UP"}, f"Unexpected health response: {health!r}")
    app_info = json.loads(expect("GET", "/app/info", 200))
    check(app_info["version"] == "1.0.0", f"Unexpected app version: {app_info['version']!r}")
    expect("GET", "/cache/clientFindCache/clear", 405)
    expect("POST", "/cache/clientFindCache/clear", 401)

    client = json.loads(expect("GET", "/client/1", 200))
    check(client["clientId"] == 1 and client["projects"][0]["title"] == "project 1",
          "Client 1 did not include its seeded project")
    client = json.loads(expect("GET", "/client/6", 200))
    expect_stub_project(client, 6)

    client_name = f"smoke-{uuid4().hex[:12]}"
    updated_name = client_name + "-updated"
    with clean_up_row("client", f"client_name IN ('{client_name}', '{updated_name}')"):
        expect("POST", "/client/new", 200, payload={"clientName": client_name, "projects": []})
        client_id = int(sql(f"SELECT id FROM client WHERE client_name = '{client_name}'"))
        expect("POST", "/client/update", 200,
               payload={"clientId": client_id, "clientName": updated_name, "projects": []})
        updated_client = json.loads(expect("GET", f"/client/{client_id}", 200))
        check(updated_client["clientName"] == updated_name, f"Client {client_id} name was not updated")
        expect_stub_project(updated_client, client_id)
        expect("DELETE", f"/client/{client_id}", 200)
        expect_deleted("client", client_id)

    employee = json.loads(expect("GET", "/employee/1", 200))
    check(employee["employeeId"] == 1, "Expected employee 1")
    employee_id = int(sql("INSERT INTO employee (firstname, surname, employee_role_id) "
                          "VALUES ('Smoke', 'Employee', 3); SELECT LAST_INSERT_ID()"))
    with clean_up_row("employee", f"id = {employee_id}"):
        employee_form = {"firstName": "Smoke", "secondName": "Employee", "role": "Software Developer"}
        expect("POST", "/employee/create", 500, form=employee_form)
        expect("POST", "/employee/update", 500, form={**employee_form, "employeeId": employee_id})
        expect("DELETE", f"/employee/{employee_id}/delete", 200)
        expect_deleted("employee", employee_id)

    project = json.loads(expect("GET", "/project/1", 200))
    check(project["projectId"] == 1 and project["title"] == "project 1", "Expected seeded project 1")
    project_id = int(sql("INSERT INTO project (project_title, date_started, client_id) "
                         "VALUES ('Smoke project', '2020-01-01', 1); SELECT LAST_INSERT_ID()"))
    with clean_up_row("project", f"id = {project_id}"):
        expect("POST", "/project/create", 500, form={"title": "Smoke project"})
        expect("POST", "/project/update", 500, form={"projectId": project_id, "title": "Smoke project"})
        expect("DELETE", f"/project/{project_id}/delete", 200)
        expect_deleted("project", project_id)

    user = {"userId": 1, "username": "smoke-user", "email": "smoke@example.test"}
    expect("GET", "/user/1", 401)
    expect("POST", "/user/create", 401, payload=user)
    expect("POST", "/user/update", 401, payload=user)
    expect("DELETE", "/user/1/delete", 401)
    print("Simulated DC smoke test passed (19 endpoints)")


if __name__ == "__main__":
    main()
