def task($job; $args):
  select(.name | strings | endswith("/jobs/" + $job)) |
  .template.template |
  select(.serviceAccount | strings | length > 0) |
  select(.vpcAccess.egress == "ALL_TRAFFIC" and (.vpcAccess.networkInterfaces | length) == 1) |
  select((.containers | length) == 1) |
  .containers[0] as $container |
  select(($container.command // []) == [] and $container.args == $args) |
  ($container.env | arrays | sort_by(.name)) as $env |
  select(($env | map(.name)) == ["LIQUIBASE_COMMAND_CHANGELOG_FILE", "LIQUIBASE_COMMAND_URL",
    "LIQUIBASE_COMMAND_USERNAME", "LIQUIBASE_SEARCH_PATH"] and
    all($env[]; .valueSource == null and (.value | strings | length > 0))) |
  {serviceAccount, vpcAccess, env: $env};

length == 2 and
([.[0] | task("snowman-liquibase-status"; ["status", "--verbose"])] as $status |
  [.[1] | task("snowman-liquibase"; ["update"])] as $update |
  ($status | length) == 1 and $status == $update)
