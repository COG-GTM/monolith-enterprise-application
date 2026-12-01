#!/usr/bin/env bash
set -euo pipefail
set +x

project=$1
number=$2
region=$3
job=$4
image=$5
baseline=$6
[[ "$project" =~ ^[a-z][a-z0-9-]{4,28}[a-z0-9]$ && "$number" =~ ^[1-9][0-9]*$ &&
  "$region" =~ ^[a-z]+-[a-z]+[0-9]+$ && "$job" == snowman-liquibase &&
  "$image" == "$region-docker.pkg.dev/$project/snowman/snowman-liquibase@"* &&
  "$image" =~ @sha256:[0-9a-f]{64}$ ]] ||
  { echo "Require the reviewed target job and Liquibase image digest." >&2; exit 1; }

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
job_suffix="locations/$region/jobs/$job"
job_resource="projects/$project/$job_suffix"
numeric_job="projects/$number/$job_suffix"
api=https://run.googleapis.com/v2
executor="snowman-liquibase-executor@$project.iam.gserviceaccount.com"
token=$(gcloud auth print-access-token --impersonate-service-account "$executor")
[[ -n "$token" ]]
run_api() {
  curl --fail --silent --show-error --max-time 30 --header @- "$@" <<< "Authorization: Bearer $token"
}

page_token=
while :; do
  page=$(run_api --get --data-urlencode "pageToken=$page_token" "$api/$job_resource/executions")
  jq -es 'length == 1 and (.[0] | type == "object" and
    ((.executions // []) | type == "array" and all(.[]; (.completionTime | type == "string" and length > 0))))' <<< "$page" > /dev/null ||
    { echo "Cannot verify that no Liquibase execution is unfinished." >&2; exit 1; }
  next=$(jq -er '(.nextPageToken // "") | strings' <<< "$page")
  [[ -n "$next" ]] || break
  [[ "$next" != "$page_token" ]]
  page_token=$next
done

guard_job() {
  live=$(run_api "$api/$job_resource")
  { cat "$baseline"; printf '\n%s\n' "$live"; } |
    jq -es --arg job "$job" --arg image "$1" -f "$root/infra/gcp/liquibase-job.jq" > /dev/null ||
    { echo "Guard rejected the stored job or reviewed digest. Do not execute." >&2; exit 1; }
}
guard_job ""
gcloud run jobs update "$job" --image "$image" --project "$project" --region "$region" \
  --impersonate-service-account "$executor" --quiet >&2
guard_job "$image"
etag=$(jq -er --arg job "$job_resource" --arg numeric "$numeric_job" '
  select(.name == $job or .name == $numeric) | .etag | strings | select(length > 0)
' <<< "$live")
timeout=$(jq -er '
  select(.template.taskCount == 1 and .template.template.maxRetries == 0) |
  .template.template.timeout | strings | capture("^(?<seconds>[1-9][0-9]{0,5})s$").seconds
' <<< "$live")
deadline=$(( $(date +%s) + timeout + 90 ))
operation=$(run_api --json "$(jq -nc --arg etag "$etag" '{etag:$etag}')" "$api/$job_resource:run" |
  jq -er --arg id "projects/$project/locations/$region/operations/" \
    --arg numeric "projects/$number/locations/$region/operations/" '
      select(.error == null) | .name | strings |
      def matches($prefix): startswith($prefix) and (ltrimstr($prefix) | test("^[a-zA-Z0-9_-]+\\z"));
      select(matches($id) or matches($numeric))
    ') ||
  { echo "Execution did not start against the checked etag. Stop and reverify; do not retry unconditionally." >&2; exit 1; }
while (( $(date +%s) < deadline )); do
  receipt=$(run_api "$api/$operation")
  if jq -es --arg operation "$operation" 'length == 1 and .[0].name == $operation and .[0].done == true' <<< "$receipt" > /dev/null; then
    execution=$(jq -er --arg image "$image" '
      select(.error == null) | .response |
      select(.taskCount == 1 and .succeededCount == 1 and
        [.conditions[]? | select(.type == "Completed") | .state] == ["CONDITION_SUCCEEDED"] and
        [.template.containers[].image] == [$image]) | .name | strings
    ' <<< "$receipt") ||
      { echo "The exact Liquibase execution did not succeed." >&2; exit 1; }
    python3 "$root/scripts/cloud-run-liquibase-evidence.py" id "$execution" "$job_resource" "$numeric_job" > /dev/null
    printf '%s\n' "$execution"
    exit 0
  fi
  sleep 5
done
echo "Execution did not reach terminal state in time. Check it before taking further action." >&2
exit 1
