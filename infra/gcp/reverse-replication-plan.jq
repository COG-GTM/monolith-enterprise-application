def database_values($state):
  [$state.root_module.resources[]? |
    select(.address == "google_sql_database_instance.snowman") |
    .values] | first // null;

def mutates:
  .change.actions != ["no-op"] and .change.actions != ["read"];

def allowed_database_change:
  .address as $address |
  .type == ($address | split(".")[0]) and
  ([
    "google_sql_database_instance.snowman",
    "google_sql_user.reverse_replication[0]",
    "google_secret_manager_secret.reverse_replication[0]",
    "google_secret_manager_secret_version.reverse_replication[0]",
    "google_sql_user.runtime[\"app\"]",
    "google_sql_user.runtime[\"liquibase\"]",
    "google_service_account.run[\"app\"]",
    "google_service_account.run[\"liquibase\"]",
    "google_project_iam_member.cloud_sql[\"app_connect\"]",
    "google_project_iam_member.cloud_sql[\"app_login\"]",
    "google_project_iam_member.cloud_sql[\"liquibase_connect\"]",
    "google_project_iam_member.cloud_sql[\"liquibase_login\"]"
  ] | index($address) != null);

def changes_replication_credentials:
  any(.resource_changes[]?;
    mutates and (.address == "google_sql_user.reverse_replication[0]" or
                 .address == "google_secret_manager_secret_version.reverse_replication[0]"));

def deletes_workload_sql_access:
  (.change.actions | index("delete")) != null and
  (.address as $address | [
    "google_sql_user.runtime[\"app\"]",
    "google_sql_user.runtime[\"liquibase\"]",
    "google_project_iam_member.cloud_sql[\"app_connect\"]",
    "google_project_iam_member.cloud_sql[\"app_login\"]",
    "google_project_iam_member.cloud_sql[\"liquibase_connect\"]",
    "google_project_iam_member.cloud_sql[\"liquibase_login\"]"
  ] | index($address) != null);

database_values(.prior_state.values) as $prior_db |
database_values(.planned_values) as $planned_db |
$prior_db.settings[0].connector_enforcement as $before |
$planned_db.settings[0].connector_enforcement as $after |
[.resource_changes[]? | select(mutates and (allowed_database_change | not)) | .address] as $outside_allowlist |
if ($outside_allowlist | length) > 0 then
  error("Changes outside the reverse-replication allowlist: " + ($outside_allowlist | join(", ")))
elif any(.resource_changes[]?; deletes_workload_sql_access) then
  error("Do not delete or replace workload Cloud SQL grants or IAM database users in a reverse-replication plan.")
elif ($after != "REQUIRED" and $after != "NOT_REQUIRED") then
  error("The plan must show the intended Cloud SQL connector mode.")
elif ($prior_db != null and $prior_db.name != $planned_db.name) then
  error("Do not change the Cloud SQL instance name in a reverse-replication plan.")
elif ($prior_db != null and $prior_db.database_version != $planned_db.database_version) then
  error("Do not change the Cloud SQL database version in a reverse-replication plan.")
elif changes_replication_credentials and
    ($after != "REQUIRED" or ($before != "REQUIRED" and
      ($before != null or (any(.resource_changes[]?;
        .address == "google_sql_database_instance.snowman" and .change.actions == ["create"]) | not)))) then
  error("Do not change reverse-replication credentials unless connectors are required before and after the apply.")
else
  true
end
