#!/usr/bin/env bash
set -euo pipefail

digest=${1:?Supply the independently approved verifier image digest}
identity=${2:?Supply the dedicated verifier identity}
[[ "$digest" =~ ^sha256:[0-9a-f]{64}$ ]] || exit 1
task=$(jq -ce --arg digest "$digest" --arg identity "$identity" '
  select(.serviceAccount == $identity and (.containers | length) == 1 and
    (.volumes == null or .volumes == [])) |
  .containers[0] |
  select((.image | strings | test("^[^[:space:]@]+@sha256:[0-9a-f]{64}\\z") and endswith("@" + $digest)) and
    .command == ["python3"] and
    (.volumeMounts == null or .volumeMounts == []) and
    (.env | type == "array" and
      (map(.name) | sort) == ["EXPECTED_REVISION", "SERVICE_URL", "TAG_URL"] and
      all(.[]; (.value | type == "string" and length > 0) and .valueSource == null)) and
    (.args | type == "array" and length == 2 and .[0] == "-c" and (.[1] | type == "string")))
')
hash=$(jq -j '.args[1]' <<< "$task" | sha256sum)
if [[ "${hash%% *}" != 9e2bec2da280158c5baea04a5b03488ebd96fca407c103da22cf619272e0c379 ]]; then
  echo "Require the approved #86 verifier script to check /health status UP and revision == EXPECTED_REVISION. The status-only verifier is not accepted." >&2
  exit 1
fi
printf '%s\n' "$task"
