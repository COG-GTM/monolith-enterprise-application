def nonempty_string:
  type == "string" and . != "";

def task($job; $args):
  select(.name | if type == "string" then endswith("/jobs/" + $job) else false end) |
  .template.template |
  select(.serviceAccount | nonempty_string) |
  select(.vpcAccess.egress == "ALL_TRAFFIC" and (.vpcAccess.networkInterfaces |
    type == "array" and length == 1 and
    (.[0] | (.network | nonempty_string) and (.subnetwork | nonempty_string)))) |
  select(.containers | type == "array" and length == 1) |
  .containers[0] as $container |
  select($container.command == ["/liquibase/docker-entrypoint.sh"] and $container.args == $args) |
  ($container.env | arrays | sort_by(.name)) as $env |
  select(($env | map(.name)) == ["LIQUIBASE_COMMAND_CHANGELOG_FILE", "LIQUIBASE_COMMAND_URL",
    "LIQUIBASE_COMMAND_USERNAME", "LIQUIBASE_SEARCH_PATH"] and
    all($env[]; .valueSource == null and (.value | nonempty_string))) |
  {serviceAccount, vpcAccess, env: $env};

length == 2 and
([.[0] | task("snowman-liquibase-status"; ["status", "--verbose"])] as $status |
  [.[1] | task("snowman-liquibase"; ["update"])] as $update |
  ($status | length) == 1 and $status == $update)
