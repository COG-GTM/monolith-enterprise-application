def instance_scope($project; $instance):
  "resource.name == 'projects/\($project)/instances/\($instance)'";

def is_workload_grant($project; $target):
  . as $resource |
  any(["app", "liquibase"][]; . as $workload |
    any({connect: "roles/cloudsql.client", login: "roles/cloudsql.instanceUser"} | to_entries[];
      $resource.address == "google_project_iam_member.cloud_sql[\"\($workload)_\(.key)\"]" and
      $resource.change.after.role == .value and
      $resource.change.after.member == "serviceAccount:snowman-\($workload)@\($project).iam.gserviceaccount.com")) and
  .type == "google_project_iam_member" and
  .change.after.project == $project and
  (.change.after.condition | length) == 1 and
  .change.after.condition[0].title == "snowman-active-cloud-sql-instance" and
  .change.after.condition[0].expression == instance_scope($project; $target);

def without_instance_scope:
  del(.id, .etag, .condition[0].expression) |
  walk(if type == "object" then with_entries(select(.value != null and .value != "")) else . end);

.variables as $inputs |
$inputs.project_id.value as $project |
$inputs.cloud_sql_instance_name.value as $target |
(($inputs.forced_failback_fence.value == true and
  $inputs.restore_workload_iam_under_forced_deny.value == true) or
 ($inputs.reverse_replica_retired.value == true and
  $inputs.return_api_read_only.value == true)) as $fenced_restore |
if ($project | type) != "string" or ($target | type) != "string" or $former == "" or $target == $former then
  error("Record the former instance and plan against a different, adopted Cloud SQL instance.")
elif any(.resource_changes[]?;
    .change.actions != ["no-op"] and .change.actions != ["read"] and
    (is_workload_grant($project; $target) and
      (.change.actions == ["create"] or
       ($fenced_restore and $inputs.maintenance_mode.value == true and
        $inputs.quartz_enabled.value == false and
        (.change.actions == ["delete", "create"] or .change.actions == ["create", "delete"]) and
        .change.before.condition[0].expression == instance_scope($project; $former) and
        (.change.before | without_instance_scope) == (.change.after | without_instance_scope))) | not)) then
  error("Only workload IAM grant creation or instance-condition-only replacement under the PITR write fence is permitted.")
else
  true
end
