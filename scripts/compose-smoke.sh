#!/usr/bin/env bash
# Runs docker-compose.yml end to end and proves the gateway contract (ADR 0007):
# monolith routes are unchanged through the gateway, /app/info moves to
# app-info-service only when enabled and only for callers the monolith
# authorizes, and flipping the flag back returns /app/info to the monolith.
# Build the images first: scripts/compose-build-images.sh <tag>.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

tag=${1:-local}
export SNOWMAN_IMAGE=${SNOWMAN_IMAGE:-snowman:$tag}
export APP_INFO_IMAGE=${APP_INFO_IMAGE:-app-info-service:$tag}
export USER_SERVICE_IMAGE=${USER_SERVICE_IMAGE:-user-service:$tag}
export WORKFORCE_SERVICE_IMAGE=${WORKFORCE_SERVICE_IMAGE:-workforce-service:$tag}
export CLIENT_PROJECT_SERVICE_IMAGE=${CLIENT_PROJECT_SERVICE_IMAGE:-client-project-service:$tag}
export GATEWAY_IMAGE=${GATEWAY_IMAGE:-gateway-service:$tag}
export SNOWMAN_DB_ROOT_PASSWORD="smoke-$(openssl rand -hex 12)"
export SNOWMAN_DB_PASSWORD="smoke-$(openssl rand -hex 12)"
# Quote and backslash prove db-grants escapes the password.
export APP_INFO_DB_PASSWORD="smoke'\\-$(openssl rand -hex 12)"
for port in GATEWAY_PORT GATEWAY_MANAGEMENT_PORT MONOLITH_PORT APP_INFO_PORT USER_SERVICE_PORT \
        WORKFORCE_SERVICE_PORT CLIENT_PROJECT_SERVICE_PORT; do
    export "$port=0"
done
export APP_INFO_ROUTE_ENABLED=false
project="snowman-compose-smoke-$$"
scratch=$(mktemp -d)

compose() {
    docker compose -p "$project" -f docker-compose.yml "$@"
}

cleanup() {
    local status=$?
    if (( status != 0 )); then
        compose ps -a >&2 || true
        compose logs --no-color --tail 40 gateway monolith app-info-service migrate db-grants >&2 || true
    fi
    compose down -v --remove-orphans >/dev/null 2>&1 || true
    rm -rf -- "$scratch"
}
trap cleanup EXIT

endpoint() {
    printf 'http://%s' "$(compose port "$1" "$2")"
}

db_query() {
    compose exec -T -e "MYSQL_PWD=$SNOWMAN_DB_ROOT_PASSWORD" db mysql -uroot -N -B snowman -e "$1"
}

header() {
    awk -v name="$1" 'BEGIN { IGNORECASE = 1 } tolower($0) ~ "^" name ":" {
        sub(/^[^:]*:[[:blank:]]*/, ""); sub(/\r$/, ""); value = $0 } END { print value }' "$scratch/headers"
}

# status|content type|cache-control|x-content-type-options|www-authenticate|normalized body
observe() {
    local base=$1 method=$2 path=$3 token=$4 status args=()
    [[ "$token" == none ]] || args=(-H "Authorization: Bearer $token")
    status=$(curl -sS --max-time 10 -X "$method" "${args[@]}" -D "$scratch/headers" -o "$scratch/body" \
        -w '%{http_code}' "$base$path") || { echo "curl failed: $method $base$path" >&2; return 1; }
    printf '%s|%s|%s|%s|%s|%s\n' "$status" "$(header content-type)" "$(header cache-control)" \
        "$(header x-content-type-options)" "$(header www-authenticate)" \
        "$(jq -cS . "$scratch/body" 2>/dev/null || cat "$scratch/body")"
}

controls=(
    "GET /health local.synthetic.operator"
    "GET /app/info local.synthetic.operator"
    "GET /app/info local.synthetic.admin"
    "GET /app/info none"
    "GET /app/info forged.synthetic.token"
    "POST /app/info local.synthetic.operator"
    "GET /user/4 local.synthetic.operator"
    "GET /user/4 local.synthetic.admin"
    "GET /employee/1 local.synthetic.admin"
    "GET /client/1 local.synthetic.admin"
    "GET /project/1 local.synthetic.admin"
    "GET /no/such/route local.synthetic.admin"
)

assert_parity() {
    local gateway monolith control expected actual
    gateway=$(endpoint gateway 8080)
    monolith=$(endpoint monolith 8090)
    for control in "${controls[@]}"; do
        read -r method path token <<< "$control"
        expected=$(observe "$monolith" "$method" "$path" "$token") || return 1
        actual=$(observe "$gateway" "$method" "$path" "$token") || return 1
        if [[ "$actual" != "$expected" ]]; then
            printf 'Gateway changed %s %s (%s)\nmonolith: %s\ngateway:  %s\n' \
                "$method" "$path" "$token" "$expected" "$actual" >&2
            return 1
        fi
        printf '  %-4s %-16s %-30s %s\n' "$method" "$path" "$token" "${actual%%|*}"
    done
}

app_info_via_gateway() {
    observe "$(endpoint gateway 8080)" GET /app/info "$1" | cut -d'|' -f1
}

route_app_info() {
    APP_INFO_ROUTE_ENABLED=$1 compose up -d --wait --wait-timeout 120 --no-deps gateway
    compose logs --no-color gateway | grep -F "route=app-info enabled=$1" >/dev/null
}

[[ "$(docker run --rm --entrypoint id "$GATEWAY_IMAGE" -u)" == 10001 ]]
echo 'Gateway image: runs as non-root UID 10001'
compose up -d --wait --wait-timeout 240
echo 'Compose: db, broker, migrate, db-grants, monolith, app-info, user, workforce, client-project and gateway up'
changelog_rows=$(db_query 'SELECT COUNT(*) FROM DATABASECHANGELOG')
for service_port in user-service:8092 workforce-service:8093 client-project-service:8094 app-info-service:8091 \
        gateway:8081; do
    service=${service_port%:*}
    for probe in health health/liveness health/readiness; do
        curl -fsS --max-time 5 "$(endpoint "$service" "${service_port#*:}")/actuator/$probe" \
            | jq -e '.status == "UP"' >/dev/null
    done
done
echo 'Actuator health, liveness and readiness UP: app-info, user, workforce, client-project, gateway'

echo 'Route disabled (default): every control request matches the monolith through the gateway'
assert_parity
compose stop app-info-service >/dev/null
[[ "$(app_info_via_gateway local.synthetic.operator)" == 200 ]]
echo 'Route disabled: GET /app/info still 200 with app-info-service stopped (served by the monolith)'
compose up -d --wait --wait-timeout 120 --no-deps app-info-service

route_app_info true
echo 'Route enabled (APP_INFO_ROUTE_ENABLED=true): every control request still matches the monolith'
assert_parity
[[ "$(app_info_via_gateway none)" == 401 ]]
[[ "$(app_info_via_gateway forged.synthetic.token)" == 401 ]]
[[ "$(app_info_via_gateway local.synthetic.operator)" == 200 ]]
echo 'Route enabled: unauthenticated and forged GET /app/info rejected 401; operator 200'
compose logs --no-color gateway | grep -F 'event=gateway_access route=app-info outcome=denied status=401' >/dev/null
echo 'Gateway log: event=gateway_access route=app-info outcome=denied status=401'
compose stop app-info-service >/dev/null
operator_status=$(app_info_via_gateway local.synthetic.operator)
anonymous_status=$(app_info_via_gateway none)
[[ "$operator_status" == 5* && "$anonymous_status" == 401 ]]
printf 'Route enabled: app-info-service stopped -> operator %s (served by the service), anonymous %s (denied before proxy)\n' \
    "$operator_status" "$anonymous_status"
compose up -d --wait --wait-timeout 120 --no-deps app-info-service
[[ "$(app_info_via_gateway local.synthetic.operator)" == 200 ]]

route_app_info false
echo 'Rollback (APP_INFO_ROUTE_ENABLED=false): every control request matches the monolith'
assert_parity
compose stop app-info-service >/dev/null
[[ "$(app_info_via_gateway local.synthetic.operator)" == 200 ]]
echo 'Rollback: GET /app/info 200 with app-info-service stopped (back on the monolith)'

[[ "$(db_query 'SELECT COUNT(*) FROM DATABASECHANGELOG')" == "$changelog_rows" ]]
[[ "$(db_query "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE FILENAME LIKE '%app-info%'")" == 0 ]]
[[ "$(db_query "SHOW GRANTS FOR 'appinfo'@'%'" | grep -c 'GRANT SELECT ON `snowman`.`app_info`')" == 1 ]]
echo "Shared MySQL: Liquibase history unchanged ($changelog_rows rows); app-info Liquibase never ran; appinfo is SELECT-only on app_info"
