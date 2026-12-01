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


def verify_execution(requested, job, numeric_job, image, published, response, executions):
    requested_id = execution_id(requested, job, numeric_job)
    if execution_id(response["name"], job, numeric_job) != requested_id:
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
    if [container["image"] for container in response["template"]["containers"]] != [image]:
        raise ValueError("The execution image differs from the published Liquibase digest")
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
                                       json.load(execution), (json.loads(line) for line in listing)))
        else:
            raise ValueError("Unknown Liquibase evidence operation")
    except (KeyError, OSError, TypeError, ValueError) as error:
        sys.exit(f"Liquibase evidence rejected: {error}")
