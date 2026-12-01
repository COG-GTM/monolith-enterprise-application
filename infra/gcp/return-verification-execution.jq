select(.error == null)
| (.response.name // .metadata.name)
| select(type == "string")
| . as $name
| split("/") as $parts
| select(($parts | length) == 8 and
    $parts[0] == "projects" and
    ($parts[1] == $project_id or
      ($parts[1] == $project_number and ($project_number | test("^[0-9]+$")))) and
    $parts[2] == "locations" and $parts[3] == $region and
    $parts[4] == "jobs" and $parts[5] == "snowman-return-verification" and
    $parts[6] == "executions" and ($parts[7] | test("^[a-z0-9-]+$")))
| $name
