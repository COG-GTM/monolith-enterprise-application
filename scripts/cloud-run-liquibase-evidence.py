import json
import re
import sys


def execution_id(name, job, numeric_job):
    if isinstance(name, str):
        for resource in (job, numeric_job):
            prefix = resource + "/executions/"
            if name.startswith(prefix) and re.fullmatch(r"[a-z0-9-]+", name[len(prefix):]):
                return name[len(prefix):]
    raise ValueError("Execution name must identify the expected Liquibase job, region, and project")


def timestamp(value):
    if isinstance(value, str):
        match = re.fullmatch(r"(\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d)(?:\.(\d{1,9}))?Z", value)
        if match:
            return match[1], (match[2] or "").ljust(9, "0")
    raise ValueError("Missing or invalid Cloud Run timestamp")


def jdbc_url(container):
    urls = [entry for entry in container.get("env", []) if entry.get("name") == "LIQUIBASE_COMMAND_URL"]
    if len(urls) != 1:
        return None
    entry = urls[0]
    value = entry.get("value")
    if isinstance(value, str) and value and not any(key in entry for key in ("valueSource", "valueFrom")):
        return value
    return None


def environment_by_name(container):
    entries = {}
    for entry in container["env"]:
        name = entry.get("name")
        if not isinstance(name, str) or not name or name in entries:
            raise ValueError("Liquibase environment entries require distinct nonempty names")
        entries[name] = entry
    return entries


def container_settings(container):
    settings = {key: value for key, value in container.items() if key not in ("image", "env")}
    settings.setdefault("volumeMounts", [])
    return settings


def verify_execution(requested, job, numeric_job, image, published, reviewed_job, response, executions):
    if not job.endswith("/jobs/snowman-liquibase") or not numeric_job.endswith("/jobs/snowman-liquibase"):
        raise ValueError("Resume requires the Liquibase update job")
    requested_id = execution_id(requested, job, numeric_job)
    if response.get("job") not in (job, numeric_job) or execution_id(response["name"], job, numeric_job) != requested_id:
        raise ValueError("Cloud Run returned a different execution")
    published_at = timestamp(published)
    created_at = timestamp(response["createTime"])
    started_at = timestamp(response["startTime"])
    if not published_at < created_at <= started_at:
        raise ValueError("The execution did not start after publication")
    matches = 0
    for entry in executions:
        if not entry.get("completionTime"):
            raise ValueError("Liquibase has an unfinished execution")
        listed_id = execution_id(entry["name"], job, numeric_job)
        listed_at = timestamp(entry["createTime"])
        if listed_id == requested_id and listed_at == created_at:
            matches += 1
        elif listed_at >= created_at:
            raise ValueError("The supplied execution is not the latest on the expected job")
    if matches != 1:
        raise ValueError("The supplied execution is absent or duplicated in the job execution list")
    if (
        timestamp(response["completionTime"]) < started_at
        or response["taskCount"] != 1
        or response["succeededCount"] != 1
        or [condition["state"] for condition in response["conditions"]
            if condition["type"] == "Completed"] != ["CONDITION_SUCCEEDED"]
    ):
        raise ValueError("The exact Liquibase execution did not succeed")
    execution_template = response["template"]
    containers = execution_template["containers"]
    if [container["image"] for container in containers] != [image]:
        raise ValueError("The execution image differs from the published Liquibase digest")
    if containers[0].get("command") != ["/liquibase/docker-entrypoint.sh"] or containers[0].get("args") != ["update"]:
        raise ValueError("The execution did not use the pinned Liquibase update command and arguments")
    reviewed_template = reviewed_job["template"]["template"]
    reviewed_retries = reviewed_template.get("maxRetries")
    execution_retries = execution_template.get("maxRetries")
    if (
        type(reviewed_retries) is not int or reviewed_retries != 0
        or type(execution_retries) is not int or execution_retries != reviewed_retries
    ):
        raise ValueError("The execution retry limit does not match the reviewed Liquibase job's zero retries")
    reviewed_container = reviewed_template["containers"][0]
    reviewed_url = jdbc_url(reviewed_container)
    if reviewed_url is None or jdbc_url(containers[0]) != reviewed_url:
        raise ValueError("The execution JDBC URL does not match the reviewed Liquibase database")
    if environment_by_name(containers[0]) != environment_by_name(reviewed_container):
        raise ValueError("The execution environment does not match the reviewed Liquibase job")
    if execution_template.get("volumes", []) != reviewed_template.get("volumes", []):
        raise ValueError("The execution volumes do not match the reviewed Liquibase job")
    if container_settings(containers[0]) != container_settings(reviewed_container):
        raise ValueError("The execution container settings do not match the reviewed Liquibase job")
    return response["name"]


if __name__ == "__main__":
    try:
        action, requested, job, numeric_job, *args = sys.argv[1:]
        if action == "id" and not args:
            print(execution_id(requested, job, numeric_job))
        elif action == "verify":
            image, published, execution_file, list_file = args
            with open(execution_file, encoding="utf-8") as execution, open(list_file, encoding="utf-8") as listing:
                print(verify_execution(requested, job, numeric_job, image, published,
                                       json.load(sys.stdin), json.load(execution), (json.loads(line) for line in listing)))
        else:
            raise ValueError("Unknown Liquibase evidence operation")
    except (KeyError, OSError, TypeError, ValueError) as error:
        sys.exit(f"Liquibase evidence rejected: {error}")
