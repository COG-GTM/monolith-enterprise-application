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
client_stub="$prefix-client-system"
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
        docker logs --tail 70 "$occupied" >&2 || true
        docker logs --tail 20 "$client_stub" >&2 || true
    fi
    docker unpause "$db" >/dev/null 2>&1 || true
    for container in "$client_stub" "$occupied" "$app" "$unmigrated" "$mq" "$db"; do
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
    local expected_drain=${1:-completed} expected_workers=${2:-stopped} elapsed start code logs
    start=$(date +%s%N)
    docker stop -t 9 "$app" >/dev/null
    elapsed=$(( ($(date +%s%N) - start) / 1000000 ))
    code=$(docker inspect -f '{{.State.ExitCode}}' "$app")
    if [[ ( "$code" != 143 && "$code" != 0 ) || "$elapsed" -ge 9000 ]]; then
        printf 'SIGTERM failed: exit %s in %s ms\n' "$code" "$elapsed" >&2
        return 1
    fi
    logs=$(docker logs "$app" 2>&1)
    if [[ "$logs" == *'Shutdown Jetty stop failed:'* ]]; then
        echo 'SIGTERM failed: Jetty stop failed' >&2
        return 1
    fi
    if [[ "$expected_workers" == running ]]; then
        [[ "$logs" == *'Shutdown incomplete: Jetty workers still running'* ]]
        [[ "$logs" != *'Shutdown resources closed: Jetty and Spring context'* ]]
        echo 'SIGTERM: reported incomplete shutdown with live Jetty workers'
    else
        [[ "$logs" == *'Shutdown resources closed: Jetty and Spring context'* ]]
        [[ "$logs" != *'Shutdown incomplete: Jetty workers still running'* ]]
    fi
    [[ "$logs" == *"Shutdown drain $expected_drain"* ]]
    if [[ "$expected_drain" == completed ]]; then
        [[ "$logs" != *'Shutdown drain timed out'* && "$logs" != *'Shutdown drain failed'* ]]
    else
        [[ "$logs" != *'Shutdown drain completed'* && "$logs" != *'Shutdown drain failed'* ]]
    fi
    printf 'SIGTERM: drain %s, exit %s in %s ms\n' "$expected_drain" "$code" "$elapsed"
    docker rm "$app" >/dev/null
}

require_exit 2 docker run --rm "$image"
[[ "$output" == 'Configuration error: Missing required environment variable JDBC_URL' ]]
printf 'Missing config: %s\n' "$output"
require_exit 2 docker run --rm -e PORT=0 "$image"
[[ "$output" == 'Configuration error: PORT (or -Dport) must be an integer from 1 to 65535' ]]
printf 'Invalid port: %s\n' "$output"
for invalid_jdbc_url in 'jdbc:mysql:invalid' 'jdbc:mysql://db/snowman?x=%zz'; do
    require_exit 2 docker run --rm -e "JDBC_URL=$invalid_jdbc_url" "$image"
    [[ "$output" == 'Configuration error: JDBC_URL must use jdbc:mysql:// with a host' ]]
    printf 'Invalid JDBC URL (exit 2): %s\n' "$output"
done
[[ "$(docker run --rm --entrypoint id "$image" -u)" == 10001 ]]
[[ "$(docker run --rm --entrypoint id "$image" -g)" == 10001 ]]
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

run_app 8085 packaged -e PORT=8085 -e JAVA_TOOL_OPTIONS=-Dport=8086
probe_denied() {
    [[ "$(curl -sS --max-time 4 -o /dev/null -w '%{http_code}' "$base/health")" == 401 ]]
}
retry 45 probe_denied
echo 'Packaged startup: unauthenticated health returns 401 with no verifier bypass'
[[ "$(curl -sS -H 'Accept: application/json' -w ' %{http_code}' "$base/health")" == '{"status":401,"message":"Request failed"} 401' ]]
echo 'Packaged errors: legacy redacted JSON for authentication denial'
for probe in health health/liveness health/readiness; do
    [[ "$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$base/actuator/$probe")" == 401 ]]
done
[[ "$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$base/v3/api-docs")" == 401 ]]
echo 'Packaged Actuator and OpenAPI: unauthenticated requests are denied'
echo 'Port precedence: PORT=8085 overrides -Dport=8086'
require_exit 1 timeout 30s docker run --name "$occupied" --network "container:$app" \
    "${env_args[@]}" -e PORT=8085 "$image"
[[ "$output" == *'Port 8085 was already in use'* ]]
[[ "$output" == *'Stopped oejs.Server@'* && "$output" == *'Closing JPA EntityManagerFactory'* ]]
echo 'Occupied port: startup exited 1 after closing Jetty and Spring'
docker rm "$occupied" >/dev/null
sleep 12
probe_denied
app_logs=$(docker logs "$app" 2>&1)
[[ "$app_logs" != *'event=reporting_snapshot outcome='* ]]
echo 'Quartz disabled: no reporting job log lines over 12 seconds'
stop_app
run_app 8086 packaged -e JAVA_TOOL_OPTIONS=-Dport=8086
retry 45 probe_denied
echo 'Packaged startup port: -Dport=8086 when PORT is unset'
stop_app

operator_header='Authorization: Bearer local.synthetic.operator'
admin_header='Authorization: Bearer local.synthetic.admin'
run_app 8085 fixture -e PORT=8085
retry 45 probe_up
echo 'Authenticated readiness: GET /health on PORT=8085 returns 200 {"status":"UP"}'
for probe in health health/liveness health/readiness; do
    curl -fsS --max-time 5 -H "$operator_header" "$base/actuator/$probe" |
        jq -e '.status == "UP" and (has("components") or has("details") | not)' >/dev/null
done
echo 'Actuator: aggregate health, liveness and readiness are UP without component details'
[[ "$(curl -sS --max-time 5 -H "$operator_header" -o /dev/null -w '%{http_code}' "$base/v3/api-docs")" == 403 ]]
curl -fsS --max-time 10 -H "$admin_header" "$base/v3/api-docs" |
    jq -e '(.openapi | startswith("3.")) and .paths["/health"].get and .paths["/app/info"].get
        and .paths["/employee/{employeeId}"].get and (.paths | has("/actuator/health") | not)
        and (.paths["/cache/{cacheName}/clear"] | has("get") and (has("options") | not))
        and (.paths | has("/project/update%7D") and (has("/project/update}") | not))
        and (.components.schemas.ProjectResource.properties.dateStarted | .type == "integer" and .format == "int64")
        and (.components.schemas.ProjectResource.properties.dateEnded
            | (.type | sort) == ["integer", "null"] and .format == "int64")' >/dev/null
echo 'OpenAPI 3: administrator receives spec with existing REST paths; operator is denied'
[[ "$(curl -fsS -H "$operator_header" "$base/app/info" | jq -r .version)" == 1.0.0 ]]
[[ "$(curl -sS -H "$operator_header" -H 'Accept: application/yaml' -o /dev/null -w '%{http_code}' "$base/app/info")" == 406 ]]
[[ "$(curl -fsS -H "$admin_header" "$base/app/info/" | jq -cS .)" == '{"id":1,"version":"1.0.0"}' ]]
[[ "$(curl -sS -H "$operator_header" -o /dev/null -w '%{http_code}' "$base/app/info/")" == 403 ]]
echo 'Spring MVC: legacy trailing-slash route preserves its JSON and authorization'
[[ "$(curl -sS -H "$operator_header" -o /dev/null -w '%{http_code}' "$base/user/4")" == 403 ]]
[[ "$(curl -fsS -H "$admin_header" "$base/user/4" | jq -c 'keys')" == '["userId","username"]' ]]
curl -fsS -H "$admin_header" "$base/cache/clientFindCache/clear" >/dev/null
curl -fsS -H "$admin_header" -X DELETE "$base/user/4/delete" >/dev/null
[[ "$(db_query 'SELECT COUNT(*) FROM user WHERE id=4')" == 0 ]]
echo 'Spring/Jackson REST: app version, cache clear, and JDBC user delete'

[[ "$(curl -fsS -H "$admin_header" "$base/employee/1" | jq -r .role)" == 'Software Developer' ]]
[[ "$(curl -fsS -H "$admin_header" "$base/project/1" | jq -r .title)" == 'project 1' ]]
[[ "$(curl -fsS -H "$admin_header" "$base/client/1" | jq -r '.projects[].title')" == 'project 1' ]]
curl -fsS -H "$admin_header" -X DELETE "$base/employee/4/delete" >/dev/null
[[ "$(db_query 'SELECT COUNT(*) FROM employee WHERE id=4')" == 0 ]]
[[ "$(db_query 'SELECT COUNT(*) FROM employee_project WHERE employee_id=4')" == 0 ]]
echo 'Hibernate REST: employee, project, and client reads; transactional employee delete'

curl -fsS -H "$admin_header" -H 'Content-Type: application/json' \
    -d '{"clientId":1,"clientName":"updated client","projects":[]}' "$base/client/update" >/dev/null
[[ "$(curl -fsS -H "$admin_header" "$base/client/1" | jq -r .clientName)" == 'updated client' ]]
app_logs=$(docker logs "$app" 2>&1)
[[ "$app_logs" == *'Retrieved client with id 1'* ]]
[[ "$app_logs" != *'Retrieved client:'* ]]
echo 'Hibernate REST: client update succeeds and refreshes the cached read'

[[ "$(curl -sS -H "$admin_header" -o /dev/null -w '%{http_code}' "$base/project/3/delete")" == 405 ]]
[[ "$(curl -sSI -H "$admin_header" -o /dev/null -w '%{http_code}' "$base/project/3/delete")" == 405 ]]
[[ "$(db_query 'SELECT COUNT(*) FROM project WHERE id=3')" == 1 ]]
echo 'Hibernate REST: project deletion rejects GET and HEAD without changing MySQL'

db_query "INSERT INTO project (project_title, date_started, client_id) VALUES ('second project', '2017-03-15', 3)"
[[ "$(curl -fsS -H "$admin_header" "$base/client/3" | jq -r '[.projects[].title] | sort | join(",")')" == 'financial project,second project' ]]
curl -fsS -X DELETE -H "$admin_header" "$base/project/3/delete" >/dev/null
[[ "$(db_query 'SELECT COUNT(*) FROM project WHERE id=3')" == 0 ]]
[[ "$(db_query 'SELECT COUNT(*) FROM employee_project WHERE project_id=3')" == 0 ]]
[[ "$(curl -fsS -H "$admin_header" "$base/client/3" | jq -r '.projects[].title')" == 'second project' ]]
echo 'Hibernate REST: client reads no longer list deleted projects'
curl -fsS -X DELETE -H "$admin_header" "$base/client/5" >/dev/null
[[ "$(db_query 'SELECT COUNT(*) FROM project WHERE id=5')" == 0 ]]
[[ "$(db_query 'SELECT COUNT(*) FROM employee_project WHERE project_id=5')" == 0 ]]
echo 'Hibernate REST: employee, project, and client deletes remove linked assignments'

curl -fsS -X DELETE -H "$admin_header" "$base/project/2/delete" >/dev/null
[[ "$(curl -fsS -H "$admin_header" "$base/client/2" | jq -c .projects)" == '[]' ]]
curl -fsS -H "$admin_header" -H 'Content-Type: application/json' \
    -d '{"clientId":2,"clientName":"client with no projects","projects":[]}' "$base/client/update" >/dev/null
echo 'Hibernate REST: clients with no projects can be read and written without Client System'
docker run -d --name "$client_stub" --network "$network" --network-alias client-system \
    -v "$PWD/target/test-classes:/checks:ro" --entrypoint java "$image" \
    "${probe_launcher[@]}" client-stub >/dev/null
client_stub_ready() {
    [[ "$(docker logs "$client_stub" 2>&1)" == *'Client System stub ready'* ]]
}
retry 10 client_stub_ready
client_stub_reached() {
    [[ "$(curl -fsS --max-time 4 -H "$admin_header" "$base/client/2" | jq -c .projects)" == '[]' ]] &&
        [[ "$(docker logs "$client_stub" 2>&1)" == *'Client System received GET /client-system/client/2/projects'* ]]
}
retry 15 client_stub_reached
echo 'Client System: packaged app requested projects at its configured URL'
curl -fsS -X DELETE -H "$admin_header" "$base/client/2" >/dev/null
[[ "$(db_query 'SELECT COUNT(*) FROM client WHERE id=2')" == 0 ]]

timeout 35s docker run --rm --network "$network" "${env_args[@]}" \
    -v "$PWD/target/test-classes:/checks:ro" --entrypoint java "$image" \
    "${probe_launcher[@]}"

slow_response=$(mktemp)
endpoint=${base#http://}
exec {keep_alive}<>"/dev/tcp/${endpoint%:*}/${endpoint##*:}"
printf 'HEAD /app/info HTTP/1.1\r\nHost: %s\r\n%s\r\n\r\n' "$endpoint" "$admin_header" >&"$keep_alive"
IFS= read -r -t 5 -u "$keep_alive" status_line
[[ "$status_line" == 'HTTP/1.1 200 '* ]]
while IFS= read -r -t 5 -u "$keep_alive" header && [[ "$header" != $'\r' ]]; do :; done
[[ "$header" == $'\r' ]]
curl -fsS --max-time 12 -H 'Authorization: Bearer local.synthetic.slow-operator' \
    -w ' %{http_code}' "$base/health" >"$slow_response" &
slow_pid=$!
in_flight() {
    [[ "$(docker logs --tail 20 "$app" 2>&1)" == *'Smoke: in-flight request entered verifier'* ]]
}
retry 5 in_flight
kill -0 "$slow_pid"
stop_app &
stop_pid=$!
drain_started() {
    [[ "$(docker logs --tail 20 "$app" 2>&1)" == *'Shutdown drain started'* ]]
}
retry 3 drain_started
printf 'HEAD /app/info HTTP/1.1\r\nHost: %s\r\n%s\r\nConnection: close\r\n\r\n' "$endpoint" "$admin_header" >&"$keep_alive"
IFS= read -r -t 5 -u "$keep_alive" status_line
exec {keep_alive}>&-
[[ "$status_line" == 'HTTP/1.1 503 '* ]]
fresh_connection=$(docker exec "$app" env LC_ALL=C bash -c 'exec 3<>/dev/tcp/127.0.0.1/8085' 2>&1) && {
    echo 'Jetty accepted a new TCP connection during shutdown' >&2
    exit 1
}
[[ "$fresh_connection" == *'Connection refused'* ]]
docker exec "$app" touch /tmp/snowman-drain-probes-complete
wait "$stop_pid"
wait "$slow_pid"
[[ "$( < "$slow_response")" == '{"status":"UP"} 200' ]]
echo 'SIGTERM drain: rejected a new request on an existing keep-alive connection with HTTP 503'
echo 'SIGTERM drain: refused a new TCP connection'
echo 'SIGTERM drain: in-flight authenticated request completed with HTTP 200'

run_app 8085 fixture -e PORT=8085
retry 45 probe_up
curl --silent --max-time 12 -H 'Authorization: Bearer local.synthetic.stalled-operator' \
    "$base/health" >/dev/null &
stalled_pid=$!
retry 5 in_flight
kill -0 "$stalled_pid"
stop_app 'timed out' running
wait "$stalled_pid" || true

run_app 8090 fixture -e SNOWMAN_SCHEDULER_ENABLED=true
retry 45 probe_up
echo 'Default startup port: 8090'
docker logs "$app" 2>&1 | awk '
    index($0, "Scheduler org.springframework.scheduling.quartz.SchedulerFactoryBean#0_$_") && / started[.]$/ {
        scheduler = NR
    }
    /Started ServerConnector@/ && !listener { listener = NR }
    END { exit !(scheduler && listener && scheduler < listener) }
'
echo 'Quartz enabled: scheduler started before Jetty opened its listener'
retry 18 reporting_cadence
echo 'Quartz enabled: observed two reporting job intervals of 4–6 seconds'
docker stop "$db" >/dev/null
[[ "$(curl -sS --max-time 5 -H "$operator_header" -w ' %{http_code}' "$base/health")" == '{"status":"DOWN"} 503' ]]
echo 'SQL outage: GET /health returns 503 {"status":"DOWN"}'
[[ "$(curl -sS --max-time 5 -H "$operator_header" -w ' %{http_code}' "$base/actuator/health/readiness")" == '{"status":"DOWN"} 503' ]]
[[ "$(curl -sS --max-time 5 -H "$operator_header" -w ' %{http_code}' "$base/actuator/health/liveness")" == '{"status":"UP"} 200' ]]
echo 'SQL outage: Actuator readiness is DOWN (503), while liveness is UP (200)'
stop_app
