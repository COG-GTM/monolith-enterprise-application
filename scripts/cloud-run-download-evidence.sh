#!/usr/bin/env bash
set -euo pipefail

run=$1
artifact=$2
directory=$3
[[ "$run" =~ ^[1-9][0-9]*$ && "$run" != "$GITHUB_RUN_ID" ]] ||
  { echo "::error::Evidence must come from a previous Cloud Run CI/CD run." >&2; exit 1; }
workflow=$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/dc-smoke.yml" --jq '.id')
gh api "repos/$GITHUB_REPOSITORY/actions/runs/$run" |
  jq -es --arg workflow "$workflow" --arg sha "$GITHUB_SHA" --arg repo "$GITHUB_REPOSITORY" '
    length == 1 and (.[0] |
      (.workflow_id | tostring) == $workflow and
      .head_sha == $sha and .head_branch == "master" and
      (.head_repository.full_name | ascii_downcase) == ($repo | ascii_downcase) and
      (.event == "push" or .event == "workflow_dispatch") and
      .status == "completed" and .conclusion == "success")
  ' > /dev/null ||
  { echo "::error::Evidence must come from a successful Cloud Run CI/CD run on master for this exact commit." >&2; exit 1; }
gh run download "$run" --repo "$GITHUB_REPOSITORY" --name "$artifact" --dir "$directory"
