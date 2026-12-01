def main_probe:
  .address == "google_monitoring_alert_policy.iap_probe[\"read\"]";

def without_metadata:
  del(.documentation, .display_name, .user_labels);

def metadata_only_update:
  .change |
  .actions == ["update"] and
  (.before | type == "object") and (.after | type == "object") and
  ((.before | without_metadata) == (.after | without_metadata)) and
  (any(.after_unknown // {} | without_metadata | ..; . == true) | not);

if $ARGS.named.mode == "startup-maintenance" then
  if .variables.deployment_environment.value != "production" or
     .variables.maintenance_mode.value != true then
    error("This gate mode requires a production startup maintenance plan.")
  else
    .
  end
elif .variables.iap_synthetic_probe_bootstrap.value != true then
  error("This gate requires a first-probe bootstrap plan.")
elif ([.resource_changes[]? | select(main_probe) | .change.actions] != [["create"]]) then
  error("Bootstrap must create a new main probe policy, not change or replace an existing one.")
else
  .
end |
if any(.resource_changes[]?;
  .type == "google_monitoring_alert_policy" and
  .change.actions != ["create"] and .change.actions != ["no-op"] and
  (metadata_only_update | not)) then
  error("Bootstrap may only update documentation, display name, or user labels on existing alert policies.")
else
  true
end
