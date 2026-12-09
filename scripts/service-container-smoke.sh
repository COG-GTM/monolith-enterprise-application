#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
    echo "Usage: $0 IMAGE CONTAINER_PORT" >&2
    exit 2
fi

image=$1
port=$2
container="snowman-service-smoke-$$-$RANDOM"

cleanup() {
    local status=$?
    if (( status != 0 )); then
        docker logs --tail 70 "$container" >&2 || true
    fi
    docker rm -f "$container" >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker run -d --name "$container" -p "127.0.0.1::$port" "$image" >/dev/null
base="http://$(docker port "$container" "$port/tcp")"

probe() {
    local response body
    response=$(curl -sS --max-time 2 -w '\n%{http_code}' "$base$1") || return 1
    [[ "${response##*$'\n'}" == 200 ]] || return 1
    body=${response%$'\n'*}
    jq -es 'length == 1 and (.[0] | type == "object" and .status == "UP")' <<<"$body" >/dev/null &&
        jq --stream -es '[.[] | select(length == 2 and .[0][0] == "status")] == [[["status"], "UP"]]' \
            <<<"$body" >/dev/null
}

for ((attempt = 0; attempt < 30; attempt++)); do
    if probe /actuator/health/readiness 2>/dev/null; then
        break
    fi
    sleep 1
done

for path in /actuator/health /actuator/health/liveness /actuator/health/readiness; do
    probe "$path"
    printf '%s %s: UP\n' "$image" "$path"
done

[[ "$(curl -sS --max-time 2 -o /dev/null -w '%{http_code}' "$base/")" == 404 ]]
[[ "$(curl -sS --max-time 2 -o /dev/null -w '%{http_code}' "$base/actuator")" == 404 ]]
[[ "$(curl -sS --max-time 2 -o /dev/null -w '%{http_code}' "$base/actuator/info")" == 404 ]]
printf '%s /, /actuator and /actuator/info: 404\n' "$image"
