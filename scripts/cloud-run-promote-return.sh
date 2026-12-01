#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 5 || "$1" != --operator-verified ]]; then
  echo "Usage: bash $0 --operator-verified MAINTENANCE_REVISION RETURN_REVISION APP_DIGEST VERIFICATION_EXECUTION_JSON" >&2
  exit 1
fi
maintenance=$2
revision=$3
digest=$4
receipt=$5
: "${CLOUD_RUN_SERVICE:?}" "${GCP_PROJECT_ID:?}" "${GCP_REGION:?}" "${HEALTH_HOST:?}"
[[ "$HEALTH_HOST" =~ ^[a-zA-Z0-9.-]+$ ]] || { echo "HEALTH_HOST must be a hostname." >&2; exit 1; }
target=(--project "$GCP_PROJECT_ID" --region "$GCP_REGION")

[[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] ||
  { echo "Supply the approved app image digest." >&2; exit 1; }
service=$(gcloud run services describe "$CLOUD_RUN_SERVICE" "${target[@]}" --format=json)
project_number=$(jq -er '.metadata.namespace | select(type == "string" and test("^[1-9][0-9]*$"))' <<< "$service")
job_suffix="locations/$GCP_REGION/jobs/snowman-return-verification"
jq --slurp --exit-status --arg revision "$revision" --arg job "projects/$GCP_PROJECT_ID/$job_suffix" \
  --arg numeric "projects/$project_number/$job_suffix" '
    length == 1 and (.[0] |
      def execution_of($job):
        ($job + "/executions/") as $prefix | startswith($prefix) and (ltrimstr($prefix) | test("^[a-z0-9-]+$"));
      (.name | type == "string" and (execution_of($job) or execution_of($numeric))) and
      (.completionTime | type == "string" and length > 0) and
      .taskCount == 1 and .succeededCount == 1 and
      any(.conditions[]?; .type == "Completed" and .state == "CONDITION_SUCCEEDED") and
      ([.template.containers[0].env[]? | select(.name == "EXPECTED_REVISION")] |
        length == 1 and .[0].value == $revision and .[0].valueSource == null))
  ' -- "$receipt" > /dev/null || { echo "Require a saved successful in-VPC job execution for the exact return revision." >&2; exit 1; }

jq --slurp --exit-status --arg revision "$revision" --arg maintenance "$maintenance" '
    length == 1 and (.[0] |
    $revision != $maintenance and
    .metadata.annotations["run.googleapis.com/default-url-disabled"] == "true" and
    .status.latestCreatedRevisionName == $revision and .status.latestReadyRevisionName == $revision and
    ([.status.traffic[] | select((.percent // 0) > 0)] |
      length == 1 and .[0].revisionName == $maintenance and .[0].percent == 100 and .[0].latestRevision != true) and
    all(.status.traffic[]; (.tag // "") == ""))
  ' <<< "$service" > /dev/null || { echo "Require the verified Ready revision behind the maintenance pin, with no tags and the default URL disabled." >&2; exit 1; }

image=$(gcloud run revisions describe "$revision" "${target[@]}" --format='value(status.imageDigest)')
[[ "${image##*@}" == "$digest" ]] ||
  { echo "The verified Ready revision does not match the approved image digest." >&2; exit 1; }

gcloud compute backend-services describe snowman --global --project "$GCP_PROJECT_ID" --format=json |
  jq --slurp --exit-status --arg project "$GCP_PROJECT_ID" '
    ("projects/" + $project + "/global/securityPolicies/snowman") as $policy |
    length == 1 and (.[0].securityPolicy | type == "string" and (. == $policy or endswith("/" + $policy)))
  ' > /dev/null || { echo "Cannot verify the Cloud Armor policy attached to the Snowman API backend." >&2; exit 1; }

method_match="request.method != 'GET' && request.method != 'HEAD'"
gcloud compute security-policies describe snowman --project "$GCP_PROJECT_ID" --format=json |
  jq --slurp --exit-status --arg match "$method_match" '
    length == 1 and (.[0].rules | type == "array" and
      all(.[]; .priority >= 10 or .preview == true) and
      any(.[]; .priority == 10 and .preview != true and
        .action == "deny(502)" and .match.expr.expression == $match))
  ' > /dev/null || { echo "Enable the live priority-10 return API write block through Terraform before shifting traffic." >&2; exit 1; }

health=$(mktemp)
trap 'rm -f "$health"' EXIT
if ! code=$(curl --silent --show-error --max-time 10 --header 'Cache-Control: no-cache' \
  --output "$health" --write-out '%{http_code}' "https://$HEALTH_HOST/health") ||
  ! jq --slurp --exit-status --arg code "$code" --arg revision "$maintenance" '
    length == 1 and (.[0] | (($code == "200" and .status == "UP") or ($code == "503" and .status == "DOWN")) and
      (.revision == $revision or (has("revision") | not)))
  ' "$health" > /dev/null; then
  echo "Verify that the restored public health route reaches the pinned maintenance revision before shifting traffic." >&2
  exit 1
fi
health_passed=false
finish() {
  local status=$?
  trap - EXIT
  trap '' INT TERM
  if [[ "$health_passed" != true ]]; then
    echo "Return traffic or health verification failed; restoring $maintenance." >&2
    gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet \
      --to-revisions="$maintenance=100" ||
      { echo "Could not restore maintenance traffic. Re-pin $maintenance immediately; do not resume writes." >&2; status=1; }
  fi
  rm -f "$health"
  exit "$status"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet --to-revisions="$revision=100"; then
  for attempt in {1..12}; do
    if code=$(curl --silent --show-error --max-time 10 --header 'Cache-Control: no-cache' \
      --output "$health" --write-out '%{http_code}' "https://$HEALTH_HOST/health") &&
      [[ "$code" == 200 ]] &&
      jq --slurp --exit-status --arg revision "$revision" \
        'length == 1 and (.[0] | .status == "UP" and .revision == $revision)' "$health" > /dev/null; then
      health_passed=true
      echo "HTTPS health passed for $revision. Keep writes paused until the remaining return checks pass."
      exit 0
    fi
    if [[ "$attempt" != 12 ]]; then sleep 10; fi
  done
fi

exit 1
