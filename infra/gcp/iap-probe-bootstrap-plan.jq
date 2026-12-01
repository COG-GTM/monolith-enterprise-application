def main_probe:
  .address == "google_monitoring_alert_policy.iap_probe[\"read\"]";

if .variables.iap_synthetic_probe_bootstrap.value != true then
  error("This gate requires a first-probe bootstrap plan.")
elif ([.resource_changes[]? | select(main_probe) | .change.actions] != [["create"]]) then
  error("Bootstrap must create a new main probe policy, not change or replace an existing one.")
elif any(.resource_changes[]?;
  .type == "google_monitoring_alert_policy" and .change.actions != ["create"] and .change.actions != ["no-op"]) then
  error("Bootstrap must not modify an existing alert policy.")
else
  true
end
