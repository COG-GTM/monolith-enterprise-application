#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

image=${1:-snowman:local}
mysql_image=${MYSQL_IMAGE:-mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b}
broker_image=${BROKER_IMAGE:-apache/activemq-classic:5.18.7@sha256:65814d0a18a16bef9096ce7829fcb27e501e281e0ef1064857b9eded4927508c}
prefix="snowman-smoke-$$-$RANDOM"
network="$prefix"
db="$prefix-db"
mq="$prefix-mq"
app="$prefix-app"
unmigrated="$prefix-unmigrated"
occupied="$prefix-occupied"
slow_response=
password="smoke-$(openssl rand -hex 12)"'${x}'
env_args=(
    -e 'JDBC_URL=jdbc:mysql://db:3306/snowman?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=2000&socketTimeout=3000'
    -e JDBC_USERNAME=smoke -e "JDBC_PASSWORD=$password"
    -e JMS_BROKER_URL=tcp://broker:61616
    -e CLIENT_SYSTEM_URL=http://client-system:8080/client-system
    -e SNOWMAN_SCHEDULER_ENABLED=false
)
probe_launcher=(-Dloader.path=/checks -Dloader.main=com.mycompany.entapp.snowman.ContainerDependencyProbe
    -cp /app/snowman.jar org.springframework.boot.loader.launch.PropertiesLauncher)

cleanup() {
    local status=$?
    if (( status != 0 )); then
        docker logs --tail 70 "$app" >&2 || true
        docker logs --tail 30 "$unmigrated" >&2 || true
        docker logs --tail 30 "$occupied" >&2 || true
    fi
    docker unpause "$db" >/dev/null 2>&1 || true
    for container in "$occupied" "$app" "$unmigrated" "$mq" "$db"; do
        docker rm -fv "$container" >/dev/null 2>&1 || true
    done
    docker network rm "$network" >/dev/null 2>&1 || true
    if [[ -n "$slow_response" ]]; then rm -f -- "$slow_response"; fi
}
trap cleanup EXIT

retry() {
    local limit=$1
    shift
    for ((i = 0; i < limit; i++)); do
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    return 1
}

db_query() {
    docker exec -e "MYSQL_PWD=$password" "$db" mysql -h 127.0.0.1 -usmoke -N -B snowman -e "$1"
}

broker_ready() {
    docker logs "$mq" 2>&1 | grep -F 'Listening for connections' >/dev/null
}

require_exit() {
    local expected=$1
    shift
    local status=0
    output=$("$@" 2>&1) || status=$?
    if [[ "$status" != "$expected" ]]; then
        printf 'Expected exit %s; got %s\n%s\n' "$expected" "$status" "$output" >&2
        return 1
    fi
}

run_app() {
    local port=$1
    local mode=$2
    shift 2
    local launcher=() args=()
    if [[ "$mode" == fixture ]]; then
        launcher=(-v "$PWD/target/test-classes:/checks:ro" --entrypoint java)
        args=("${probe_launcher[@]}" serve)
    fi
    docker run -d --name "$app" --network "$network" -p "127.0.0.1::$port" \
        "${env_args[@]}" "$@" "${launcher[@]}" "$image" "${args[@]}" >/dev/null
    base="http://$(docker port "$app" "$port/tcp")"
}

probe_up() {
    [[ "$(curl -fsS --max-time 4 -H "$operator_header" "$base/health" | jq -c .)" == '{"status":"UP"}' ]]
}

actuator_probe() {
    local path=$1 status=$2 code=$3
    [[ "$(curl -sS --max-time 5 -H "$operator_header" -w ' %{http_code}' "$base/actuator/health$path")" == "{\"status\":\"$status\"} $code" ]]
}

http_code() {
    curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$@"
}

reporting_cadence() {
    docker logs --timestamps "$app" 2>&1 | awk '
        /event=reporting_snapshot outcome=/ {
            split(substr($1, 12, 12), clock, ":");
            tick = 3600000 * clock[1] + 60000 * clock[2] + 1000 * substr(clock[3], 1, 2);
            tick += substr(clock[3], 4, 3);
            interval = (tick - previous + 86400000) % 86400000;
            if (count++ && interval >= 4000 && interval <= 6000) good++;
            previous = tick;
        }
        END { if (good < 2) exit 1; }
    '
}

stop_app() {
    local elapsed start code
    start=$(date +%s%N)
    docker stop -t 9 "$app" >/dev/null
    elapsed=$(( ($(date +%s%N) - start) / 1000000 ))
    code=$(docker inspect -f '{{.State.ExitCode}}' "$app")
    if [[ ( "$code" != 143 && "$code" != 0 ) || "$elapsed" -ge 9000 ]]; then
        printf 'SIGTERM failed: exit %s in %s ms\n' "$code" "$elapsed" >&2
        return 1
    fi
    docker logs "$app" 2>&1 | grep -F 'Shutdown complete: Jetty stopped and Spring context closed'
    printf 'SIGTERM: exit %s in %s ms\n' "$code" "$elapsed"
    docker rm "$app" >/dev/null
}

require_exit 2 docker run --rm "$image"
[[ "$output" == 'Configuration error: Missing required environment variable JDBC_URL' ]]
printf 'Missing config: %s\n' "$output"
require_exit 2 docker run --rm "$image" migrate --unknown
[[ "$output" == 'Configuration error: Usage: java -jar Snowman.jar [migrate [--local-demo]]' ]]
printf 'Invalid command: %s\n' "$output"
require_exit 2 docker run --rm -e PORT=0 "$image"
[[ "$output" == 'Configuration error: PORT (or -Dport) must be an integer from 1 to 65535' ]]
printf 'Invalid port: %s\n' "$output"
for invalid_jdbc_url in 'jdbc:mysql:invalid' 'jdbc:mysql://db/snowman?x=%zz'; do
    require_exit 2 docker run --rm -e "JDBC_URL=$invalid_jdbc_url" "$image"
    [[ "$output" == 'Configuration error: JDBC_URL must use jdbc:mysql:// with a host' ]]
    printf 'Invalid JDBC URL (exit 2): %s\n' "$output"
done
[[ "$(docker run --rm --entrypoint id "$image" -u)" == 10001 ]]
docker image inspect -f 'Image: {{.Size}} bytes; user {{.Config.User}}' "$image"
docker run --rm --entrypoint java "$image" -version

docker network create "$network" >/dev/null
docker run -d --name "$db" --network "$network" --network-alias db \
    -e MYSQL_RANDOM_ROOT_PASSWORD=yes -e MYSQL_DATABASE=snowman \
    -e MYSQL_USER=smoke -e "MYSQL_PASSWORD=$password" "$mysql_image" >/dev/null
docker run -d --name "$mq" --network "$network" --network-alias broker "$broker_image" >/dev/null
retry 90 db_query 'SELECT 1'
retry 90 broker_ready

docker pause "$db" >/dev/null
docker run -d --name "$unmigrated" --network "$network" "${env_args[@]}" \
    -e PORT=8090 \
    -e 'JDBC_URL=jdbc:mysql://db:3306/snowman?allowPublicKeyRetrieval=true&sslMode=DISABLED&connectTimeout=20000&socketTimeout=20000' \
    "$image" >/dev/null
hibernate_starting() {
    [[ "$(docker logs "$unmigrated" 2>&1)" == *'Hibernate ORM core version'* ]]
}
retry 15 hibernate_starting
# Check the container's own socket; a published port can be held open by Docker's proxy.
[[ "$(docker exec "$unmigrated" bash -c '(exec 3<>/dev/tcp/127.0.0.1/8090) 2>/dev/null && echo open || echo closed')" == closed ]]
echo 'TCP startup: port remains closed while Spring initializes against paused SQL'
docker unpause "$db" >/dev/null
[[ "$(timeout 45s docker wait "$unmigrated")" == 1 ]]
[[ "$(docker logs "$unmigrated" 2>&1)" == *'Schema-validation: missing table'* ]]
[[ "$(db_query 'SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()')" == 0 ]]
echo 'Unmigrated SQL: application exited without creating tables or serving readiness'

for attempt in 1 2; do
    timeout 60s docker run --rm --network "$network" "${env_args[@]}" "$image" migrate
    [[ "$(db_query 'SELECT COUNT(*) FROM DATABASECHANGELOG')" == 4 ]]
done
[[ "$(db_query 'SELECT COUNT(*) FROM user')" == 0 ]]
echo 'Liquibase release: 4 shared changesets; no demo users and second invocation applied none'
timeout 60s docker run --rm --network "$network" "${env_args[@]}" "$image" migrate --local-demo
[[ "$(db_query 'SELECT COUNT(*) FROM DATABASECHANGELOG')" == 10 ]]
[[ "$(db_query "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE FILENAME LIKE 'src/main/resources/db/changelog/%'")" == 10 ]]
echo 'Liquibase local demo: explicit opt-in applied the 6 fixture changesets'

history_query='SELECT ID, AUTHOR, FILENAME, DATEEXECUTED, ORDEREXECUTED, EXECTYPE FROM DATABASECHANGELOG ORDER BY ORDEREXECUTED'
history=$(db_query "$history_query")
db_query "$( < scripts/legacy-liquibase-checksums.sql)"
[[ "$(db_query "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE MD5SUM LIKE '7:%'")" == 10 ]]
legacy_upgrade=$(timeout 60s docker run --rm --network "$network" "${env_args[@]}" "$image" migrate --local-demo)
[[ "$legacy_upgrade" =~ Run:[[:space:]]+0 ]]
[[ "$legacy_upgrade" =~ Previously[[:space:]]run:[[:space:]]+10 ]]
[[ "$(db_query "$history_query")" == "$history" ]]
[[ "$(db_query "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE MD5SUM LIKE '9:%'")" == 10 ]]
echo 'Liquibase legacy history: 10 v7 checksums upgraded to v9; no changesets rerun'

run_app 8085 packaged -e PORT=8085
probe_denied() {
    [[ "$(curl -sS --max-time 4 -o /dev/null -w '%{http_code}' "$base/health")" == 401 ]]
}
retry 45 probe_denied
[[ "$(curl -sS --max-time 4 -H 'Accept: application/json' "$base/health")" == '{"status":401,"message":"Request failed"}' ]]
echo 'Packaged startup: unauthenticated health returns 401 with no verifier bypass'
for path in /actuator/health /actuator/health/liveness /actuator/health/readiness; do
    [[ "$(http_code "$base$path")" == 401 ]]
done
echo 'Packaged startup: all three Actuator probes require a bearer token (401 without one)'
require_exit 1 timeout 30s docker run --name "$occupied" --network "container:$app" \
    "${env_args[@]}" -e PORT=8085 "$image"
[[ "$output" == *'BindException: Address already in use'* ]]
[[ "$output" == *'Shutdown complete: Jetty stopped and Spring context closed'* ]]
echo 'Occupied port: startup exited 1 after closing Jetty and Spring'
docker rm "$occupied" >/dev/null
sleep 12
probe_denied
app_logs=$(docker logs "$app" 2>&1)
[[ "$app_logs" != *'event=reporting_snapshot outcome='* ]]
echo 'Quartz disabled: no reporting job log lines over 12 seconds'
stop_app

operator_header='Authorization: Bearer local.synthetic.operator'
admin_header='Authorization: Bearer local.synthetic.admin'
unassigned_header='Authorization: Bearer local.synthetic.unassigned'
run_app 8085 fixture -e PORT=8085
retry 45 probe_up
echo 'Authenticated readiness: GET /health on PORT=8085 returns 200 {"status":"UP"}'
for path in '' /liveness /readiness; do
    [[ "$(http_code -H "$unassigned_header" "$base/actuator/health$path")" == 403 ]]
    [[ "$(http_code -H "$admin_header" "$base/actuator/health$path")" == 200 ]]
    actuator_probe "$path" UP 200
done
echo 'Actuator: operator and admin probes return UP/200 without component details; unassigned identity gets 403'
actuator_not_found() {
    local header code
    for header in '' "$operator_header" "$admin_header"; do
        code=$(http_code -H "$header" "$@")
        if [[ "$code" != 404 ]]; then
            printf 'Expected HTTP 404 for Actuator request (%s), got %s\n' "$*" "$code" >&2
            return 1
        fi
    done
}

for path in /actuator /actuator/ /actuator/env /actuator/metrics /actuator/health/db \
    /actuator/health/snowmanDatabase /actuator/health/ /actuator/health/liveness/ \
    /actuator/health/readiness/ '/actuator;param/health' /%61ctuator/health; do
    actuator_not_found "$base$path"
    actuator_not_found -X OPTIONS "$base$path"
    actuator_not_found -X TRACE "$base$path"
done
for path in /actuator/health /actuator/health/liveness /actuator/health/readiness; do
    actuator_not_found --head "$base$path"
    for method in POST PUT PATCH DELETE OPTIONS TRACE; do
        actuator_not_found -X "$method" "$base$path"
    done
done
echo 'Exposure: every non-probe Actuator request returns 404, even for administrators'
for path in /swagger-ui.html /swagger-ui/index.html; do
    [[ "$(http_code "$base$path")" == 401 ]]
    [[ "$(http_code -H "$admin_header" "$base$path")" == 404 ]]
done
echo 'Exposure: Swagger UI is not available'
for path in /v3/api-docs /v3/api-docs.yaml; do
    [[ "$(http_code "$base$path")" == 401 ]]
    [[ "$(http_code -H "$operator_header" "$base$path")" == 403 ]]
done
openapi_json=$(curl -fsS --max-time 10 -H "$admin_header" "$base/v3/api-docs")
jq -e '
    (.openapi | startswith("3.")) and
    ([.servers[].url] == ["/"]) and
    (.components.securitySchemes.snowmanBearer.scheme == "bearer") and
    (.paths | has("/health") and has("/app/info") and has("/user/{userId}") and
        (keys | all(startswith("/actuator/") | not)))' <<<"$openapi_json" >/dev/null
jq -e '
    (.paths["/user/create"].post |
        (has("requestBody") | not) and
        ([.parameters[].name] | sort) == ["email", "firstName", "password", "secondName", "userId", "username"] and
        all(.parameters[]; .in == "query" and (.schema.type == "integer" or .schema.type == "string"))) and
    (.paths["/client/new"].post.requestBody.content | has("application/json"))' <<<"$openapi_json" >/dev/null
echo 'OpenAPI 3: user create documents flat query fields; client create still documents a JSON body'
jq -e '
    .components.schemas.ProjectResource.properties |
    all(.dateStarted, .dateEnded; .type == "integer" and .format == "int64")' <<<"$openapi_json" >/dev/null
echo 'OpenAPI 3: project response dates are documented as int64 epoch milliseconds'
openapi_yaml=$(curl -fsS --max-time 10 -H "$admin_header" "$base/v3/api-docs.yaml")
[[ "$openapi_yaml" == openapi:\ 3.* ]]
for locale in fr-CA de-DE en-GB es-MX ja-JP zh-TW pt-BR; do
    [[ "$(curl -fsS --max-time 10 -H "$admin_header" -H "Accept-Language: $locale" "$base/v3/api-docs")" == "$openapi_json" ]]
    [[ "$(curl -fsS --max-time 10 -H "$admin_header" -H "Accept-Language: $locale" "$base/v3/api-docs.yaml")" == "$openapi_yaml" ]]
done
echo 'OpenAPI 3: JSON and YAML remain unchanged across Accept-Language requests'
echo 'OpenAPI 3: JSON and YAML require an administrator; JSON documents the existing REST API, not Actuator'
echo 'OpenAPI 3: server URL is relative to the caller origin'
[[ "$(curl -fsS -H "$operator_header" "$base/app/info" | jq -r .version)" == 1.0.0 ]]
[[ "$(http_code -H "$operator_header" -H 'Accept: application/yaml' "$base/app/info")" == 406 ]]
for path in /client/new /client/update; do
    [[ "$(http_code -H "$admin_header" -H 'Content-Type: application/yaml' --data-binary 'clientId: 0' "$base$path")" == 415 ]]
done
echo 'Legacy REST API: application/yaml is rejected for responses (406) and request bodies (415)'
[[ "$(curl -sS -H "$operator_header" -o /dev/null -w '%{http_code}' "$base/user/4")" == 403 ]]
[[ "$(curl -fsS -H "$admin_header" "$base/user/4" | jq -c 'keys')" == '["userId","username"]' ]]
[[ "$(curl -sS -H "$admin_header" -H 'Accept: application/json' -w ' %{http_code}' "$base/does-not-exist")" == '{"status":404,"message":"Request failed"} 404' ]]
echo 'Jetty error JSON: 401 and 404 retain the sanitized Snowman payload'
curl -fsS -H "$admin_header" "$base/cache/clientFindCache/clear" >/dev/null
curl -fsS -H "$admin_header" -X DELETE "$base/user/4/delete" >/dev/null
[[ "$(db_query 'SELECT COUNT(*) FROM user WHERE id=4')" == 0 ]]
echo 'Spring/Jackson REST: app version, cache clear, and JDBC user delete'

timeout 35s docker run --rm --network "$network" "${env_args[@]}" \
    -v "$PWD/target/test-classes:/checks:ro" --entrypoint java "$image" \
    "${probe_launcher[@]}"

slow_response=$(mktemp)
curl -fsS --max-time 12 -H 'Authorization: Bearer local.synthetic.slow-operator' \
    -w ' %{http_code}' "$base/health" >"$slow_response" &
slow_pid=$!
in_flight() {
    [[ "$(docker logs --tail 20 "$app" 2>&1)" == *'Smoke: in-flight request entered verifier'* ]]
}
retry 5 in_flight
kill -0 "$slow_pid"
stop_app
wait "$slow_pid"
[[ "$( < "$slow_response")" == '{"status":"UP"} 200' ]]
echo 'SIGTERM drain: in-flight authenticated request completed with HTTP 200'

run_app 8090 fixture -e SNOWMAN_SCHEDULER_ENABLED=true
retry 45 probe_up
echo 'Default startup port: 8090'
retry 18 reporting_cadence
echo 'Quartz enabled: observed two reporting job intervals of 4–6 seconds'
docker stop "$db" >/dev/null
[[ "$(curl -sS --max-time 5 -H "$operator_header" -w ' %{http_code}' "$base/health")" == '{"status":"DOWN"} 503' ]]
echo 'SQL outage: GET /health returns 503 {"status":"DOWN"}'
actuator_probe '' DOWN 503
actuator_probe /readiness DOWN 503
actuator_probe /liveness UP 200
echo 'SQL outage: Actuator health and readiness return DOWN/503; liveness stays UP/200'
stop_app
