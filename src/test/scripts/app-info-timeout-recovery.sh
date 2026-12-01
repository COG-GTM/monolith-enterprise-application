#!/usr/bin/env bash
set -euo pipefail

# Run from the repository root with a packaged JAR and an empty app_info table
# in a fully migrated, disposable local MySQL container with Performance Schema enabled.
# Set FIXTURE_JDBC_USERNAME and FIXTURE_JDBC_PASSWORD for that container.
fixture=${1:?Pass the local MySQL container name}
schema=${2:?Pass the disposable schema name}
export JDBC_USERNAME="${FIXTURE_JDBC_USERNAME:?Set the disposable MySQL username}"
export JDBC_PASSWORD="${FIXTURE_JDBC_PASSWORD:?Set the disposable MySQL password}"
unset JMS_BROKER_URL JMS_USERNAME JMS_PASSWORD MESSAGING_PROVIDER PUBSUB_PROJECT_ID PUBSUB_EMULATOR_HOST GOOGLE_CLOUD_PROJECT
[[ "$schema" =~ ^[a-zA-Z0-9_]+$ && "$JDBC_USERNAME" =~ ^[a-zA-Z0-9_]+$ ]]
binding=$(docker port "$fixture" 3306)
[[ "$binding" =~ ^127\.0\.0\.1:[0-9]+$ ]]
export JDBC_URL="jdbc:mysql://$binding/$schema" JDBC_MAXIMUM_POOL_SIZE=2
export PORT=${PORT:-18114}
base="http://127.0.0.1:$PORT"
log=${APP_LOG:-$HOME/snowman-app-info-recovery.log}

mysql() {
    docker exec -i "$fixture" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -u root -sN --unbuffered "$1"' mysql "$schema"
}

api_sessions() {
    mysql <<< "SELECT p.ID
        FROM information_schema.PROCESSLIST AS p
        JOIN performance_schema.session_connect_attrs AS a ON a.PROCESSLIST_ID = p.ID
        WHERE p.DB = '$schema' AND p.USER = '$JDBC_USERNAME'
          AND a.ATTR_NAME = 'snowman_pool' AND a.ATTR_VALUE = 'api' ${1:-};"
}

[[ $(mysql <<< 'SELECT COUNT(*) FROM app_info;') == 0 ]]
LOG_LEVEL=INFO ./run.sh > "$log" 2>&1 &
app=$!
paused=0
cleanup() {
    if (( paused )); then docker unpause "$fixture" >/dev/null; fi
    kill -TERM "$app" 2>/dev/null || true
    wait "$app" || true
}
trap cleanup EXIT

for i in $(seq 1 25); do
    if curl -fs --max-time 2 "$base/health" >/dev/null; then break; fi
    kill -0 "$app"
    sleep 1
done
health() {
    curl -sS --max-time 12 -w '\nHTTP %{http_code}' "$base/health"
}
echo '$ curl /health (MySQL running)'
status=$(health)
printf '%s\n' "$status"
[[ "$status" == $'{"status":"UP"}\nHTTP 200' ]]
sleep 1.1
initial_ids=()
for i in $(seq 1 20); do
    mapfile -t initial_ids < <(api_sessions)
    if (( ${#initial_ids[@]} == JDBC_MAXIMUM_POOL_SIZE )); then break; fi
    sleep .1
done
(( ${#initial_ids[@]} == JDBC_MAXIMUM_POOL_SIZE ))

mysql <<< "LOCK TABLES app_info WRITE; SELECT 'lock-ready'; DO SLEEP(10); UNLOCK TABLES;" > "$log.lock" &
locker=$!
for i in $(seq 1 20); do
    if rg -q '^lock-ready$' "$log.lock"; then break; fi
    sleep .1
done
rg -q '^lock-ready$' "$log.lock"

curl -sS --max-time 9 -o /dev/null -w 'HTTP %{http_code} in %{time_total}s\n' "$base/app/info" > "$log.request" &
request=$!
broken_id=''
for i in $(seq 1 12); do
    broken_id=$(api_sessions "AND p.STATE LIKE 'Waiting%' AND p.INFO LIKE 'SELECT%FROM app_info'")
    if [[ -n "$broken_id" ]]; then break; fi
    sleep .07
done
[[ "$broken_id" =~ ^[0-9]+$ ]]
[[ " ${initial_ids[*]} " == *" $broken_id "* ]]
printf 'API MySQL connection in flight: %s\n' "$broken_id"
docker pause "$fixture" >/dev/null
paused=1
wait "$request"
echo '$ curl /app/info (query in flight, MySQL paused)'
result=$(<"$log.request")
printf '%s\n' "$result"
[[ "$result" == 'HTTP 500 in '* ]]
rg -o 'marked as broken because of SQLSTATE\(08S01\)|Application info query failed \(SQL state 08S01\)' "$log"
rg -q 'marked as broken because of SQLSTATE\(08S01\)' "$log"
rg -q 'Application info query failed \(SQL state 08S01\)' "$log"

docker unpause "$fixture" >/dev/null
paused=0
wait "$locker"
deadline=$((SECONDS + 15))
failed_session=$(api_sessions "AND p.ID = $broken_id")
while (( SECONDS < deadline )); do
    if [[ -z "$failed_session" ]]; then break; fi
    sleep .1
    failed_session=$(api_sessions "AND p.ID = $broken_id")
done
if [[ -n "$failed_session" ]]; then
    printf 'Pool did not retire failed API connection %s within 15 seconds\n' "$broken_id" >&2
    exit 1
fi
printf 'Pool retired failed API connection %s without manual intervention\n' "$broken_id"
for id in "${initial_ids[@]}"; do
    [[ "$id" =~ ^[0-9]+$ ]]
    [[ "$id" != "$broken_id" ]] || continue
    if [[ $(api_sessions "AND p.ID = $id") == "$id" ]]; then
        mysql <<< "KILL CONNECTION $id;"
        deadline=$((SECONDS + 15))
        while :; do
            session=$(mysql <<< "SELECT ID FROM information_schema.PROCESSLIST WHERE ID = $id;")
            [[ -n "$session" ]] || break
            if (( SECONDS >= deadline )); then
                printf 'Original API connection %s remained in the processlist after KILL\n' "$id" >&2
                exit 1
            fi
            sleep .1
        done
        printf 'Original API connection %s is gone from the processlist after KILL\n' "$id"
    fi
done
for id in "${initial_ids[@]}"; do
    [[ -z $(api_sessions "AND p.ID = $id") ]]
done
mysql <<< "INSERT INTO app_info (id, version) VALUES (1, 'recovered');"
echo '$ curl /app/info (MySQL resumed)'
result=$(curl -fsS --max-time 12 -w '\nHTTP %{http_code}' "$base/app/info")
printf '%s\n' "$result"
[[ "$result" == $'{"id":1,"version":"recovered"}\nHTTP 200' ]]
replacement_sessions=$(api_sessions)
[[ -n "$replacement_sessions" ]]
while read -r id; do
    [[ "$id" =~ ^[0-9]+$ ]]
    [[ " ${initial_ids[*]} " != *" $id "* ]]
done <<< "$replacement_sessions"
printf 'Recovery used a replacement; remaining API connection IDs: %s\n' "${replacement_sessions//$'\n'/ }"
echo '$ curl /health (MySQL resumed)'
status=$(health)
printf '%s\n' "$status"
[[ "$status" == $'{"status":"UP"}\nHTTP 200' ]]

docker stop "$fixture" >/dev/null
echo '$ curl /health (MySQL stopped)'
sleep 1.1
status=$(health)
printf '%s\n' "$status"
[[ "$status" == $'{"status":"DOWN"}\nHTTP 503' ]]
