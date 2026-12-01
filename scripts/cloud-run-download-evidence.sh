#!/usr/bin/env bash
set -euo pipefail

reference=$1
artifact=$2
directory=$3
run=${reference%/*}
requested_attempt=
if [[ "$reference" == */* ]]; then
  requested_attempt=${reference##*/}
  [[ "$requested_attempt" =~ ^[1-9][0-9]{0,8}$ ]] ||
    { echo "::error::Evidence attempt must be a positive attempt number." >&2; exit 1; }
fi
[[ "$run" =~ ^[1-9][0-9]*$ && "$run" != "$GITHUB_RUN_ID" ]] ||
  { echo "::error::Evidence must come from a previous Cloud Run CI/CD run." >&2; exit 1; }
workflow=$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/dc-smoke.yml" --jq '.id')
run_api="repos/$GITHUB_REPOSITORY/actions/runs/$run"
invalid_evidence() {
  echo "::error::Evidence must come from a successful Cloud Run CI/CD attempt on master for this exact commit." >&2
  exit 1
}
read_run_field() {
  local field=$1
  jq -ers --arg workflow "$workflow" --arg sha "$GITHUB_SHA" --arg repo "$GITHUB_REPOSITORY" \
    --arg run "$run" --arg attempt "${2:-}" '
      select(length == 1) | .[0] |
      select((.id | tostring) == $run and (.workflow_id | tostring) == $workflow and
        .head_sha == $sha and .head_branch == "master" and
        (.head_repository.full_name | ascii_downcase) == ($repo | ascii_downcase) and
        (.event == "push" or .event == "workflow_dispatch")) |
    '"$field"
}
latest_attempt=$(gh api "$run_api" |
  read_run_field '.run_attempt | numbers | tostring | select(test("^[1-9][0-9]{0,8}\\z"))') || invalid_evidence
first_attempt=${requested_attempt:-1}
last_attempt=${requested_attempt:-$latest_attempt}
(( last_attempt <= latest_attempt )) || invalid_evidence
for ((attempt = first_attempt; attempt <= last_attempt; attempt++)); do
  conclusion=$(gh api "$run_api/attempts/$attempt" |
    read_run_field 'select((.run_attempt | tostring) == $attempt and .status == "completed") |
      .conclusion | strings | select(length > 0)' "$attempt") || invalid_evidence
  if [[ "$conclusion" == success ]]; then
    gh run download "$run" --repo "$GITHUB_REPOSITORY" --name "$artifact-attempt-$attempt" --dir "$directory" ||
      { echo "::error::Could not download evidence from successful attempt $attempt; start a new dispatch." >&2; exit 1; }
    exit 0
  fi
done
invalid_evidence
