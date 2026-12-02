def desired_configuration:
  del(.uid, .generation, .observedGeneration, .etag, .createTime, .updateTime,
      .creator, .lastModifier, .executionCount, .latestCreatedExecution,
      .terminalCondition, .conditions, .reconciling, .satisfiesPzs,
      .client, .clientVersion, .template.client, .template.clientVersion,
      .template.template.containers[0].image) |
  if $job == "snowman-liquibase" and (.template.labels | type == "object") then
    del(.template.labels["client.knative.dev/nonce"]) |
    if .template.labels == {} then del(.template.labels) else . end
  else . end;

def pinned_execution:
  type == "object" and
  (.name | type == "string" and endswith("/jobs/" + $job)) and
  .reconciling != true and
  (.template.template.containers |
    type == "array" and length == 1 and
    (.[0] |
      .command == ["/liquibase/docker-entrypoint.sh"] and
      .args == (if $job == "snowman-liquibase" then ["update"] else ["status", "--verbose"] end)));

($job == "snowman-liquibase" or $job == "snowman-liquibase-status") and
length == 2 and all(.[]; pinned_execution) and
(.[0] | desired_configuration) == (.[1] | desired_configuration) and
($image == "" or .[1].template.template.containers[0].image == $image)
