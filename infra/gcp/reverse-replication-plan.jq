def connector_mode($state):
  [$state.root_module.resources[]? |
    select(.address == "google_sql_database_instance.snowman") |
    .values.settings[0].connector_enforcement] | first // null;

def changes_replication_credentials:
  any(.resource_changes[]?;
    (.type == "google_sql_user" or .type == "google_secret_manager_secret_version")
    and .name == "reverse_replication"
    and .change.actions != ["no-op"]);

connector_mode(.prior_state.values) as $before |
connector_mode(.planned_values) as $after |
if ($after != "REQUIRED" and $after != "NOT_REQUIRED") then
  error("The plan must show the intended Cloud SQL connector mode.")
elif changes_replication_credentials and
    ($after != "REQUIRED" or ($before != "REQUIRED" and
      ($before != null or (any(.resource_changes[]?;
        .address == "google_sql_database_instance.snowman" and .change.actions == ["create"]) | not)))) then
  error("Do not change reverse-replication credentials unless connectors are required before and after the apply.")
else
  true
end
