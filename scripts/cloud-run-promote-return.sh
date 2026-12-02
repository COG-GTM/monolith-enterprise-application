#!/usr/bin/env bash
set -euo pipefail

release_health() {
  local revision=$1 attempts=$2 retry_only_throttle=$3 code attempt
  health=$(mktemp) || return
  for ((attempt=1; attempt<=attempts; attempt++)); do
    code=
    if code=$(curl --silent --show-error --max-time 10 --header 'Cache-Control: no-cache' \
      --output "$health" --write-out '%{http_code}' "https://$HEALTH_HOST/health") &&
      [[ "$code" == 200 ]] &&
      jq -es --arg revision "$revision" \
        'length == 1 and (.[0] | type == "object" and .status == "UP" and .revision == $revision)' "$health" > /dev/null; then
      rm -f "$health"
      health=
      return 0
    fi
    if ((attempt == attempts)) || [[ "$retry_only_throttle" == true && "$code" != 429 ]]; then break; fi
    if [[ "$code" == 429 ]]; then
      echo "HEALTH_HOST /health rate limited (HTTP 429); backing off 10 seconds before retrying." >&2
    fi
    sleep 10
  done
  rm -f "$health"
  health=
  return 1
}

describe_service() (
  set +x
  gcloud run services describe "$CLOUD_RUN_SERVICE" "${target[@]}" --format=json
)

check_browser_listener_closed() {
  gcloud compute forwarding-rules list --global --project "$GCP_PROJECT_ID" \
    --filter='name=snowman-browser-canary' --format=json |
    jq -es 'length == 1 and .[0] == []' > /dev/null ||
    { echo "Keep the isolated browser canary listener closed during the route handoff." >&2; return 1; }
}

restore_pin() {
  local revision=$1 updated=false traffic
  if gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet --to-revisions="$revision=100"; then
    updated=true
  fi
  if traffic=$(describe_service |
    jq -ce '.status.traffic | arrays'); then
    if [[ "$updated" == true ]] && jq -e --arg revision "$revision" '
      map(select((.percent // 0) > 0)) |
      length == 1 and .[0].revisionName == $revision and .[0].percent == 100 and .[0].latestRevision != true
    ' <<< "$traffic" > /dev/null; then
      return 0
    fi
    echo "Live Cloud Run traffic: $traffic" >&2
  else
    echo "Live Cloud Run traffic could not be read." >&2
  fi
  echo "pin NOT confirmed for $revision. Keep writes frozen and escalate immediately." >&2
  return 1
}

if [[ ${1:-} == --restore-latest-after-dns && ( $# == 2 || ( $# == 3 && "$3" == --reverse-replica-retired ) ) ]]; then
  revision=$2
  retired=false
  if [[ ${3:-} == --reverse-replica-retired ]]; then
    read -r -p "Confirm the pre-start Quartz checks passed and the applied Terraform has reverse_replica_retired=true, with the window closed and no cutover, failback or tagged-return controls. Enter reverse-replica-retired: " answer
    [[ "$answer" == reverse-replica-retired ]] || exit 1
    retired=true
  fi
  : "${CLOUD_RUN_SERVICE:?}" "${GCP_PROJECT_ID:?}" "${GCP_REGION:?}" "${HEALTH_HOST:?}"
  [[ "$HEALTH_HOST" =~ ^[a-zA-Z0-9.-]+$ ]] || { echo "HEALTH_HOST must be a hostname." >&2; exit 1; }
  target=(--project "$GCP_PROJECT_ID" --region "$GCP_REGION")
  release_health "$revision" 6 true ||
    { echo "Keep the exact revision pinned: the verified DNS endpoint must serve healthy $revision." >&2; exit 1; }
  describe_service |
    jq -e --arg revision "$revision" --arg retired "$retired" '
      .status.latestReadyRevisionName == $revision and .status.latestCreatedRevisionName == $revision and
      ($retired != "true" or .metadata.annotations["run.googleapis.com/default-url-disabled"] == "true") and
      all(.status.traffic[]; (.tag // "") == "") and
      ([.status.traffic[] | select((.percent // 0) > 0)] |
        length == 1 and .[0].revisionName == $revision and .[0].percent == 100 and .[0].latestRevision != true)
    ' > /dev/null ||
    { echo "Do not switch to LATEST: require $revision to be latest-created, latest-ready, untagged and pinned at 100%, with the default URL disabled on the retired-replica path. Verify the new revision before retrying." >&2; exit 1; }
  if ! gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet --to-latest ||
    ! describe_service |
    jq -e --arg revision "$revision" --arg retired "$retired" '
      .status.latestReadyRevisionName == $revision and .status.latestCreatedRevisionName == $revision and
      ($retired != "true" or
        (.metadata.annotations["run.googleapis.com/default-url-disabled"] == "true" and
          all(.status.traffic[]; (.tag // "") == ""))) and
      ([.status.traffic[] | select((.percent // 0) > 0)] |
        length == 1 and .[0].revisionName == $revision and .[0].percent == 100 and .[0].latestRevision == true)
    ' > /dev/null; then
    echo "Could not verify LATEST serves $revision; restoring its exact pin. Keep writes frozen." >&2
    restore_pin "$revision" || exit 1
    exit 1
  fi
  if [[ "$retired" == true ]]; then
    echo "Restored normal LATEST routing with reverse replication retired; do not enable cutover, failback or tagged-return controls."
  else
    echo "Keep the return write deny on until the DC app JVM has exited and all applicable return checks pass."
    echo "After lifting the temporary Cloud Run fence, verify a migrated reader's write is denied without a database change and an approved writer succeeds through the approved path. Do not resume routine writes or CI until both checks pass."
    echo "Keep queued legacy /user deletes paused until all post-DNS checks pass, the public fence lifts, and routine writes resume. Drain them only through verified IAP-backed replacements."
    echo "While DC reverse replication is active, verify both marker GTIDs and row changes. Skip the marker checks only after the rollback window has closed and replication is retired."
  fi
  exit 0
fi

if [[ $# != 5 || "$1" != --operator-verified ]]; then
  echo "Usage: bash $0 --operator-verified MAINTENANCE_REVISION RETURN_REVISION APP_DIGEST VERIFICATION_EXECUTION_JSON" >&2
  echo "   or: bash $0 --restore-latest-after-dns VERIFIED_REVISION [--reverse-replica-retired]" >&2
  exit 1
fi
maintenance=$2
revision=$3
digest=$4
receipt=$5
: "${CLOUD_RUN_SERVICE:?}" "${GCP_PROJECT_ID:?}" "${GCP_REGION:?}" "${HEALTH_HOST:?}" "${APPROVED_RETURN_VERIFIER_DIGEST:?}" "${CLOUD_SQL_INSTANCE_NAME:?}"
[[ "$HEALTH_HOST" =~ ^[a-zA-Z0-9.-]+$ ]] || { echo "HEALTH_HOST must be a hostname." >&2; exit 1; }
target=(--project "$GCP_PROJECT_ID" --region "$GCP_REGION")

[[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] ||
  { echo "Supply the approved app image digest." >&2; exit 1; }
shell_flags=$-
set +x
service=$(describe_service)
project_number=$(jq -er '.metadata.namespace | select(type == "string" and test("^[1-9][0-9]*$"))' <<< "$service")
job_suffix="locations/$GCP_REGION/jobs/snowman-return-verification"
job="projects/$GCP_PROJECT_ID/$job_suffix"
numeric_job="projects/$project_number/$job_suffix"
execution=$(jq -ser --arg job "$job" --arg numeric "$numeric_job" '
    def execution_of($job):
      ($job + "/executions/") as $prefix | startswith($prefix) and (ltrimstr($prefix) | test("^[a-z0-9-]+\\z"));
    select(length == 1) | .[0].name |
    select(type == "string" and (execution_of($job) or execution_of($numeric)))
  ' -- "$receipt") || { echo "Require the saved execution name for the Snowman in-VPC verifier." >&2; exit 1; }

jq --slurp --exit-status --arg revision "$revision" --arg maintenance "$maintenance" '
    length == 1 and (.[0] |
    $revision != $maintenance and
    .metadata.annotations["run.googleapis.com/default-url-disabled"] != "true" and
    .status.latestCreatedRevisionName == $revision and .status.latestReadyRevisionName == $revision and
    ([.status.traffic[] | select((.percent // 0) > 0)] |
      length == 1 and .[0].revisionName == $maintenance and .[0].percent == 100 and .[0].latestRevision != true) and
    ([.status.traffic[] | select((.tag // "") != "")] |
      length == 1 and .[0].tag == "return-check" and .[0].revisionName == $revision and (.[0].percent // 0) == 0))
  ' <<< "$service" > /dev/null || { echo "Require the exact Ready return-check revision at zero traffic behind the maintenance pin." >&2; exit 1; }

script_dir="$(dirname -- "${BASH_SOURCE[0]:-$0}")"
check_database() {
  gcloud run revisions describe "$1" "${target[@]}" --format=json |
    jq -e --arg maintenance "$2" --arg digest "$digest" '
      select($maintenance != "true" or (
        any(.status.conditions[]?; .type == "Ready" and .status == "True") and
        (.status.imageDigest | if type == "string" then (split("@") | last) == $digest else false end))) |
      .spec.containers[0] |
      select([.env[]? | select(.name == "MAINTENANCE_MODE") | .value] == [$maintenance] and
        [.env[]? | select(.name == "QUARTZ_ENABLED") | .value] ==
        [if $maintenance == "true" then "false" else "true" end])
    ' |
    jq -e --arg connection "$GCP_PROJECT_ID:$GCP_REGION:$CLOUD_SQL_INSTANCE_NAME" \
      --arg url JDBC_URL --arg user JDBC_USERNAME --arg password JDBC_PASSWORD --arg account snowman-app \
      -f "$script_dir/cloud-run-check-database.jq" > /dev/null
}
check_database "$maintenance" true && check_database "$revision" false ||
  { echo "Require a Ready maintenance pin at the approved digest and both revisions to target the promoted Cloud SQL instance. Require the Cloud SQL socket factory and enableIamAuth=true for passwordless login." >&2; exit 1; }

tag_url=$(jq -er '.status.traffic[] | select(.tag == "return-check") | .url |
  select(type == "string" and test("^https://return-check---[a-z0-9-]+([.][a-z0-9-]+)*[.]run[.]app\\z"))' <<< "$service")
unset service
service_url="https://${tag_url#https://return-check---}"
receipt=$(
  token=$(gcloud auth print-access-token) || exit
  curl --fail --silent --show-error --max-time 30 --header @- "https://run.googleapis.com/v2/$execution" \
    <<< "Authorization: Bearer $token"
)
jq -e --arg job "$job" --arg numeric "$numeric_job" --arg id "${execution##*/}" \
    --arg revision "$revision" --arg tag "$tag_url" --arg service "$service_url" '
    def matches($name; $value):
      [.template.containers[0].env[]? | select(.name == $name)] |
        length == 1 and .[0].value == $value and .[0].valueSource == null;
    (.name == ($job + "/executions/" + $id) or .name == ($numeric + "/executions/" + $id)) and
    (.job == $job or .job == $numeric) and
    (.completionTime | type == "string" and length > 0) and .taskCount == 1 and .succeededCount == 1 and
    any(.conditions[]?; .type == "Completed" and .state == "CONDITION_SUCCEEDED") and
    matches("EXPECTED_REVISION"; $revision) and matches("TAG_URL"; $tag) and matches("SERVICE_URL"; $service)
  ' <<< "$receipt" > /dev/null || { echo "Require a live successful verifier execution for the exact revision and URLs." >&2; exit 1; }
jq -e '.template' <<< "$receipt" |
  bash "$script_dir/cloud-run-check-verifier.sh" "$APPROVED_RETURN_VERIFIER_DIGEST" "snowman-return-verifier@$GCP_PROJECT_ID.iam.gserviceaccount.com" > /dev/null ||
  { echo "Require the verifier execution to use the dedicated account, approved image digest, fixed command, only the three target environment variables, and no volumes or mounts." >&2; exit 1; }
unset receipt
if [[ "$shell_flags" == *x* ]]; then set -x; fi

image=$(gcloud run revisions describe "$revision" "${target[@]}" --format='value(status.imageDigest)')
[[ "${image##*@}" == "$digest" ]] ||
  { echo "The verified Ready revision does not match the approved image digest." >&2; exit 1; }

backends=(snowman)
predns_missing="ERROR: (gcloud.compute.backend-services.describe) Could not fetch resource:"$'\n'" - The resource 'projects/$GCP_PROJECT_ID/global/backendServices/snowman-predns' was not found"
if predns_backend=$(gcloud compute backend-services describe snowman-predns --global \
  --project "$GCP_PROJECT_ID" --format=json 2>&1); then
  jq -se 'length == 1 and .[0].name == "snowman-predns"' <<< "$predns_backend" > /dev/null ||
    { echo "Unexpected snowman-predns backend response." >&2; exit 1; }
  backends+=(snowman-predns)
elif [[ "$predns_backend" != "$predns_missing" ]]; then
  echo "Cannot establish whether snowman-predns exists; verify the backend reader binding." >&2
  exit 1
fi
read_only_match="(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
check_browser_listener_closed
for backend in "${backends[@]}"; do
  policy="projects/$GCP_PROJECT_ID/global/securityPolicies/$backend"
  gcloud compute backend-services describe "$backend" --global --project "$GCP_PROJECT_ID" --format=json |
    jq --slurp --exit-status --arg policy "$policy" '
      length == 1 and (.[0].securityPolicy | type == "string" and (. == $policy or endswith("/" + $policy)))
    ' > /dev/null || { echo "Cannot verify the Cloud Armor policy attached to $backend." >&2; exit 1; }
  gcloud compute security-policies describe "$backend" --project "$GCP_PROJECT_ID" --format=json |
    jq --slurp --exit-status --arg match "$read_only_match" '
      length == 1 and (.[0].rules | type == "array" and
        all(.[]; .priority >= 10 or .preview == true) and
        any(.[]; .priority == 10 and .preview != true and
          .action == "deny(502)" and .match.expr.expression == $match))
    ' > /dev/null || { echo "Enable the live priority-10 return API write block on $backend through Terraform before shifting traffic." >&2; exit 1; }
done

read -r -p "Confirm the pre-start Quartz checks passed and the rebuilt DC reverse channel passed GTID and zero-lag checks. Require Terraform to have applied cutover_reverse_replication_verified=true and reverse_replica_retired=false. Enter the applied cutover_reverse_replication_instance_name: " answer
[[ "$answer" == "$CLOUD_SQL_INSTANCE_NAME" ]] ||
  { echo "Tagged return requires a live reverse-replication attestation for $CLOUD_SQL_INSTANCE_NAME; a different instance or retired replica cannot qualify." >&2; exit 1; }

check_route() {
  describe_service |
    jq -e --arg revision "$revision" --arg tag "$1" '
      ([.status.traffic[] | select((.percent // 0) > 0)] |
        length == 1 and .[0].revisionName == $revision and .[0].percent == 100 and .[0].latestRevision != true) and
      ([.status.traffic[] | select((.tag // "") != "")] |
        if $tag == "" then length == 0
        else length == 1 and .[0].tag == $tag and .[0].revisionName == $revision end)
    ' > /dev/null
}
health=
handoff_passed=false
finish() {
  local status=$?
  trap - EXIT
  trap '' INT TERM
  if [[ "$handoff_passed" != true ]]; then
    echo "Return handoff did not pass; restoring $maintenance. Keep writes frozen." >&2
    restore_pin "$maintenance" || status=1
  fi
  if [[ -n "$health" ]]; then rm -f "$health"; fi
  exit "$status"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet --to-revisions="$revision=100" &&
  check_route return-check; then
  echo "Confirmed 100% Cloud Run traffic on $revision with return-check retained."
  read -r -p "Remove the temporary verifier job and grants now. Enter verifier-removed to remove return-check: " answer
  [[ "$answer" == verifier-removed ]] || exit 1
  gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet --remove-tags=return-check
  check_route ""
  read -r -p "Tag removal confirmed. Record the database clock checkpoint now. Keep health on DC until tag access is disabled and the public invoker is restored. Then restore both Cloud Run load-balancer routes with writes still blocked. Enter routes-ready: " answer
  [[ "$answer" == routes-ready ]] || exit 1
  describe_service |
    jq -e '.metadata.annotations["run.googleapis.com/default-url-disabled"] == "true"' > /dev/null
  if release_health "$revision" 12 false; then
    echo "HTTPS health passed for $revision."
    read -r -p "Verify signed-in reads, the write deny, the active-instance-only app and Liquibase database access, and serving Quartz check-ins newer than the checkpoint and within 22.5s. Enter checks-passed: " answer
    [[ "$answer" == checks-passed ]] || exit 1
    check_route ""
    check_browser_listener_closed
    handoff_passed=true
    echo "Keep the public priority-10 deny active. Follow the isolated final-hostname canary procedure before lifting the public fence."
    echo "If retiring that backend, verify its audience is absent from the service and BROWSER_WRITER_CANARY_IAP_AUDIENCE is absent from the GitHub environment before resuming CI."
    printf 'Keep maintenance available until --restore-latest-after-dns succeeds for %q. Only then drain and delete it: gcloud run revisions delete %q --project %q --region %q\n' \
      "$revision" "$maintenance" "$GCP_PROJECT_ID" "$GCP_REGION"
    exit 0
  fi
fi

exit 1
