#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 3 || "$1" != --operator-verified ]]; then
  echo "Usage: bash $0 --operator-verified MAINTENANCE_REVISION RETURN_REVISION" >&2
  exit 1
fi
maintenance=$2
revision=$3
: "${CLOUD_RUN_SERVICE:?}" "${GCP_PROJECT_ID:?}" "${GCP_REGION:?}" "${HEALTH_HOST:?}"
[[ "$HEALTH_HOST" =~ ^[a-zA-Z0-9.-]+$ ]] || { echo "HEALTH_HOST must be a hostname." >&2; exit 1; }
target=(--project "$GCP_PROJECT_ID" --region "$GCP_REGION")

gcloud run services describe "$CLOUD_RUN_SERVICE" "${target[@]}" --format=json |
  jq --slurp --exit-status --arg revision "$revision" --arg maintenance "$maintenance" '
    length == 1 and (.[0] |
    $revision != $maintenance and
    .status.latestCreatedRevisionName == $revision and .status.latestReadyRevisionName == $revision and
    ([.status.traffic[] | select((.percent // 0) > 0)] |
      length == 1 and .[0].revisionName == $maintenance and .[0].percent == 100 and .[0].latestRevision != true) and
    ([.status.traffic[] | select((.tag // "") != "")] |
      length == 1 and .[0].tag == "return-check" and .[0].revisionName == $revision and (.[0].percent // 0) == 0))
  ' > /dev/null || { echo "Return revision is not Ready, tagged, and behind the maintenance pin." >&2; exit 1; }

health=$(mktemp)
health_passed=false
finish() {
  local status=$?
  trap - EXIT
  trap '' INT TERM
  if [[ "$health_passed" != true ]]; then
    echo "Return traffic or health verification failed; restoring $maintenance." >&2
    gcloud run services update-traffic "$CLOUD_RUN_SERVICE" "${target[@]}" --quiet \
      --to-revisions="$maintenance=100" --remove-tags=return-check ||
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
