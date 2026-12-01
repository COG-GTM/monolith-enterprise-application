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
# Exact verify-return-revision.py bytes from #86 at 74497d69.
hash=$(jq -j '.args[1]' <<< "$task" | sha256sum)
[[ "${hash%% *}" == 49f36eb0fba423482c15b22b9cd0307cb386cfb83ade2eda19d5c32a2f211f94 ]]
printf '%s\n' "$task"
