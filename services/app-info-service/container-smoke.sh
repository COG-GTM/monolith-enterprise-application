#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

image=${1:-app-info-service:local}
monolith_image=${2:-snowman:local}
mysql_image=${MYSQL_IMAGE:-mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b}
broker_image=${BROKER_IMAGE:-apache/activemq-classic:5.18.7@sha256:65814d0a18a16bef9096ce7829fcb27e501e281e0ef1064857b9eded4927508c}
network="app-info-smoke-$$-$RANDOM"
db="$network-db"
mq="$network-mq"
monolith="$network-monolith"
service="$network-service"
root_password="smoke-$(openssl rand -hex 12)"
owner_password="smoke-$(openssl rand -hex 12)"
reader_password="smoke-$(openssl rand -hex 12)"
jdbc_url='jdbc:mysql://db:3306/snowman?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=2000&socketTimeout=3000'
monolith_env=(-e "JDBC_URL=$jdbc_url" -e JDBC_USERNAME=smoke -e "JDBC_PASSWORD=$owner_password"
    -e JMS_BROKER_URL=tcp://broker:61616 -e CLIENT_SYSTEM_URL=http://client-system:8080/client-system
    -e SNOWMAN_SCHEDULER_ENABLED=false)

cleanup() {
    local status=$?
    if (( status != 0 )); then
        docker logs --tail 50 "$monolith" >&2 || true
        docker logs --tail 50 "$service" >&2 || true
    fi
    docker rm -fv "$service" "$monolith" "$mq" "$db" >/dev/null 2>&1 || true
    docker network rm "$network" >/dev/null 2>&1 || true
}
trap cleanup EXIT

retry() {
    for ((attempt = 0; attempt < 90; attempt++)); do
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    printf 'Timed out waiting for %s\n' "$1" >&2
    return 1
}

db_query() {
    docker exec -e "MYSQL_PWD=$root_password" "$db" mysql -N -B snowman -e "$1"
}

mysql_ready() {
    docker exec -e "MYSQL_PWD=$owner_password" "$db" mysql -h 127.0.0.1 -usmoke -e 'SELECT 1' snowman
}

broker_ready() {
    [[ "$(docker logs "$mq" 2>&1)" == *'Listening for connections'* ]]
}

app_info_response() {
    local response metadata body cache_control
    response=$(curl -fsS --max-time 4 -D - -H 'Accept: application/json' -w '\n%{http_code} %{content_type}' "$@") || return
    cache_control=$(awk 'tolower($0) ~ /^cache-control:/ { sub(/^[^:]*:[[:blank:]]*/, ""); sub(/\r$/, ""); print }' \
        <<< "${response%%$'\r\n\r\n'*}")
    response=${response#*$'\r\n\r\n'}
    metadata=${response##*$'\n'}
    body=$(jq -cS . <<< "${response%$'\n'*}") || return
    printf '%s %s; Cache-Control: %s\n' "$metadata" "$body" "$cache_control"
}

[[ "$(docker run --rm --entrypoint id "$image" -u)" == 10001 ]]
echo 'AppInfo image: runs as non-root UID 10001'
docker network create "$network" >/dev/null
docker run -d --name "$db" --network "$network" --network-alias db \
    -e "MYSQL_ROOT_PASSWORD=$root_password" -e MYSQL_DATABASE=snowman \
    -e MYSQL_USER=smoke -e "MYSQL_PASSWORD=$owner_password" "$mysql_image" >/dev/null
docker run -d --name "$mq" --network "$network" --network-alias broker "$broker_image" >/dev/null
retry mysql_ready
retry broker_ready

timeout 60s docker run --rm --network "$network" "${monolith_env[@]}" "$monolith_image" migrate
db_query "CREATE USER 'appinfo'@'%' IDENTIFIED BY '$reader_password';
    GRANT SELECT ON snowman.app_info TO 'appinfo'@'%';
    UPDATE app_info SET id = 42, version = '9.8.7-smoke';"

docker run -d --name "$monolith" --network "$network" -p 127.0.0.1::8090 \
    "${monolith_env[@]}" -v "$PWD/target/test-classes:/checks:ro" --entrypoint java "$monolith_image" \
    -cp /app/snowman.jar:/checks com.mycompany.entapp.snowman.ContainerDependencyProbe serve >/dev/null
docker run -d --name "$service" --network "$network" -p 127.0.0.1::8091 \
    -e "SPRING_DATASOURCE_URL=$jdbc_url" -e SPRING_DATASOURCE_USERNAME=appinfo \
    -e "SPRING_DATASOURCE_PASSWORD=$reader_password" "$image" >/dev/null

monolith_base="http://$(docker port "$monolith" 8090/tcp)"
service_base="http://$(docker port "$service" 8091/tcp)"
operator_header='Authorization: Bearer local.synthetic.operator'
retry curl -fsS --max-time 4 -H "$operator_header" "$monolith_base/health"
retry curl -fsS --max-time 4 "$service_base/actuator/health/readiness"
for endpoint in health health/liveness health/readiness; do
    curl -fsS --max-time 4 "$service_base/actuator/$endpoint" | jq -e '.status == "UP"' >/dev/null
done
echo 'AppInfo actuator health, liveness and readiness: status UP'

reference=$(app_info_response -H "$operator_header" "$monolith_base/app/info")
actual=$(app_info_response "$service_base/app/info")
[[ "$reference" == '200 application/json {"id":42,"version":"9.8.7-smoke"}; Cache-Control: no-store' ]]
if [[ "$actual" != "$reference" ]]; then
    printf 'AppInfo parity mismatch\nmonolith: %s\nservice:  %s\n' "$reference" "$actual" >&2
    exit 1
fi
printf 'AppInfo parity: GET /app/info matches running monolith: %s\n' "$actual"
[[ "$(db_query 'SELECT COUNT(*) FROM DATABASECHANGELOG')" == 4 ]]
echo 'Shared MySQL: SELECT-only AppInfo runtime; monolith Liquibase history unchanged'
