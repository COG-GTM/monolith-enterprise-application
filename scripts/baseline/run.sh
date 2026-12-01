#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.."

: "${JAVA_HOME:?Set JAVA_HOME to a JDK 8 installation}"
source_revision=$(git rev-parse HEAD)
source_status=$(git status --porcelain)
if [[ -n "$source_status" && "${BASELINE_ALLOW_DIRTY:-0}" != 1 ]]; then
    printf '%s\n' 'Refusing to run on a dirty worktree; commit changes or set BASELINE_ALLOW_DIRTY=1.' >&2
    exit 1
fi
out=${1:-target/ab-658-baseline}
while [[ "$out" != / && "$out" == */ ]]; do out=${out%/}; done
if [[ -L "$out" ]]; then
    printf 'Refusing to use a symlink as the output directory: %s\n' "$out" >&2
    exit 1
fi
mkdir -p "$out"
out=$(realpath "$out")
tmp_parent=$(cd -- "${TMPDIR:-/tmp}" && pwd -P)
run=$(mktemp -d "$tmp_parent/snowman-ab658.XXXXXXXXXX")
work="$run/work"
mysql_image=${MYSQL_IMAGE:-mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b}
broker_image=${BROKER_IMAGE:-apache/activemq-classic:5.18.7@sha256:65814d0a18a16bef9096ce7829fcb27e501e281e0ef1064857b9eded4927508c}
jre_image=${JRE_IMAGE:-eclipse-temurin:8-jre@sha256:68e8313d6f8d85753934d883f0eee201293eb1f0b09c387bdf39f9f3c7f168f7}
run_id="snowman-ab658-$$-$(printf '%s' "${run##*.}" | tr '[:upper:]' '[:lower:]')"
evidence="$out/$run_id"
network_id=
image_built=0
app_image="$run_id:local"
mvn_args=(-B -Dstyle.color=never -Dspring.version=4.3.30.RELEASE
    -Djetty.version=9.4.57.v20241219 -Djackson.databind.version=2.13.5
    -Dhibernate.core.version=4.3.11.Final)
if [[ -n ${BASELINE_M2:-} ]]; then
    mvn_args+=("-Dmaven.repo.local=$BASELINE_M2")
fi
stage_evidence() {
    local bundle=$1 artifact
    mkdir "$bundle" || return 1
    cp -p "$run/results.txt" "$bundle/" || return 1
    for artifact in "$run"/*.log; do
        [[ -f "$artifact" ]] || continue
        cp -p "$artifact" "$bundle/" || return 1
    done
    if [[ -f "$run/compat-dependency-tree.txt" ]]; then
        {
            printf 'Run ID: %s\n' "$run_id" &&
                cat "$run/compat-dependency-tree.txt"
        } > "$bundle/compat-dependency-tree.txt" || return 1
    fi
    if [[ -e "$evidence" || -L "$evidence" ]]; then
        printf 'Refusing to replace an existing evidence target: %s\n' "$evidence" >&2
        return 1
    fi
}
cleanup() {
    local status=$?
    local name id publish_dir
    trap - EXIT
    trap '' INT TERM
    for name in hibernate-probe jms-probe app mq db; do
        [[ -s "$run/$name.cid" ]] || continue
        id=$(< "$run/$name.cid")
        if docker container inspect "$id" >/dev/null 2>&1; then
            docker logs "$id" 2>&1 | sed '/GENERATED ROOT PASSWORD/d' > "$run/$run_id-$name.log" || status=1
            docker rm -fv "$id" >/dev/null || status=1
        fi
    done
    if [[ -n "$network_id" ]]; then
        docker network rm "$network_id" >/dev/null || status=1
    fi
    if [[ "$image_built" == 1 ]]; then
        docker image rm "$app_image" >/dev/null 2>&1 || true
    fi
    if [[ -d "$work" ]]; then
        rm -r -- "$work" || status=1
    fi
    exec >&3 2>&4 3>&- 4>&-
    if [[ ! -f "$run/compat-dependency-tree.txt" ]]; then
        printf 'Dependency tree: absent (not generated for this run)\n' >> "$run/results.txt" || status=1
    fi
    printf 'Baseline harness exit: %s\n' "$status" >> "$run/results.txt" || status=1
    cat "$run/results.txt" || status=1
    if publish_dir=$(mktemp -d "$out/.baseline-export.XXXXXXXX") &&
        stage_evidence "$publish_dir/$run_id" &&
        mv "$publish_dir/$run_id" "$out/"; then
        printf 'Evidence: %s\n' "$evidence"
        rm -r -- "$run" || status=1
    else
        printf 'Evidence export failed; retained private run directory: %s\n' "$run" >&2
        status=1
    fi
    if [[ -n "$publish_dir" ]]; then
        rm -r -- "$publish_dir" || status=1
    fi
    exit "$status"
}
exec 3>&1 4>&2
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
exec >"$run/results.txt" 2>&1
printf 'Run ID: %s\n' "$run_id"
mkdir "$work"

wait_for() {
    local limit=$1
    shift
    for ((i = 0; i < limit; i++)); do
        if "$@" >/dev/null 2>&1; then return 0; fi
        sleep 1
    done
    return 1
}

printf 'Source: %s\n' "$source_revision"
if [[ -n "$source_status" ]]; then
    printf 'Source worktree: dirty (explicit override)\n'
else
    printf 'Source worktree: clean\n'
fi
"$JAVA_HOME/bin/java" -version
cp pom.xml "$work/"
cp -R src "$work/"
cp scripts/baseline/*Probe.java "$work/"
(
    cd "$work"
    mvn "${mvn_args[@]}" -Dliquibase.should.run=false -DskipTests package
    mvn "${mvn_args[@]}" org.apache.maven.plugins:maven-dependency-plugin:3.6.1:tree -DoutputFile="$run/compat-dependency-tree.txt"
    mvn "${mvn_args[@]}" org.apache.maven.plugins:maven-dependency-plugin:3.6.1:copy \
        -Dartifact=org.slf4j:slf4j-simple:1.7.25 -DoutputDirectory="$work/target"
) > "$run/build.log" 2>&1
echo 'BUILD: shaded JAR (compatibility inputs, unchanged Java source)'
shaded="$work/target/Snowman.jar"
test -s "$shaded"
sha256sum "$shaded" | awk '{print "JAR SHA-256: " $1}'

network_id=$(docker network create "$run_id")
# These match the hard-coded legacy raw JDBC fixture. No existing database is used.
docker run -d --name "$run_id-db" --cidfile "$run/db.cid" --network "$network_id" -p 127.0.0.1::3306 -p 127.0.0.1::8090 \
    -e MYSQL_RANDOM_ROOT_PASSWORD=yes -e MYSQL_DATABASE=snowman \
    -e MYSQL_USER=username -e MYSQL_PASSWORD=password "$mysql_image" \
    --default-authentication-plugin=mysql_native_password --lower-case-table-names=1 >/dev/null
db=$(< "$run/db.cid")
docker run -d --name "$run_id-mq" --cidfile "$run/mq.cid" --network "$network_id" --network-alias broker "$broker_image" >/dev/null
mq=$(< "$run/mq.cid")
mysql_query() {
    docker exec "$db" mysql -h 127.0.0.1 -u username -ppassword -N -B snowman "$@"
}
wait_for 90 mysql_query -e 'SELECT 1'
broker_ready() {
    docker logs "$mq" 2>&1 | grep -F 'Listening for connections' >/dev/null
}
wait_for 90 broker_ready
if ! docker image inspect "$jre_image" >/dev/null 2>&1; then
    if ! docker pull "$jre_image" >"$run/jre-pull.log" 2>&1; then
        if [[ "$jre_image" != eclipse-temurin:* ]]; then
            echo "Could not pull $jre_image; see $evidence/jre-pull.log" >&2
            exit 1
        fi
        jre_image="mirror.gcr.io/library/$jre_image"
        docker pull "$jre_image" >>"$run/jre-pull.log" 2>&1 || {
            echo "Could not pull $jre_image; see $evidence/jre-pull.log" >&2
            exit 1
        }
    fi
fi
for image in "$mysql_image" "$broker_image" "$jre_image"; do
    docker image inspect "$image" --format 'Image: {{index .RepoDigests 0}}'
done
mysql_addr=$(docker port "$db" 3306/tcp)
(
    cd "$work"
    mvn "${mvn_args[@]}" liquibase:update \
        "-Dliquibase.url=jdbc:mysql://$mysql_addr/snowman?allowPublicKeyRetrieval=true&useSSL=false&nullNamePatternMatchesAll=true" \
        -Dliquibase.changeLogFile=src/main/resources/db/liquibase-changelog-local-demo.xml
) > "$run/liquibase.log" 2>&1
echo 'LIQUIBASE: update complete'
mysql_query -e "
  SELECT 'mysql_version', VERSION();
  SELECT 'employee_role', COUNT(*) FROM employee_role
  UNION ALL SELECT 'employee', COUNT(*) FROM employee
  UNION ALL SELECT 'client', COUNT(*) FROM client
  UNION ALL SELECT 'project', COUNT(*) FROM project
  UNION ALL SELECT 'employee_project', COUNT(*) FROM employee_project
  UNION ALL SELECT 'user', COUNT(*) FROM user
  UNION ALL SELECT 'app_info', COUNT(*) FROM app_info
  UNION ALL SELECT 'changesets', COUNT(*) FROM DATABASECHANGELOG;
  SELECT 'allocated_schema_bytes_estimate', SUM(DATA_LENGTH+INDEX_LENGTH)
  FROM information_schema.tables WHERE TABLE_SCHEMA='snowman';
" 2>"$run/mysql-client.log"

docker build --build-arg "JRE_IMAGE=$jre_image" -t "$app_image" \
    -f scripts/baseline/Dockerfile "$work/target" >"$run/image-build.log" 2>&1
image_built=1
echo 'DOCKER: baseline image built'
mkdir "$work/local-probe"
"$JAVA_HOME/bin/javac" -cp "$shaded" -d "$work/local-probe" "$work/SyntheticAccessProbe.java"
mkdir -p "$work/probe-descriptor/webapp/WEB-INF"
sed 's/\.SnowmanAccessFilter</.SyntheticAccessProbe$LocalFilter</' \
    "$work/src/main/resources/webapp/WEB-INF/web.xml" > "$work/probe-descriptor/webapp/WEB-INF/web.xml"
"$JAVA_HOME/bin/jar" cMf "$work/local-probe/descriptor.jar" \
    -C "$work/probe-descriptor" webapp/WEB-INF/web.xml
echo 'HTTP: using a synthetic verifier mounted only into the local probe container'
docker run -d --name "$run_id-app" --cidfile "$run/app.cid" --network "container:$db" \
    -v "$work/local-probe:/local-probe:ro" --entrypoint java "$app_image" \
    -Dorg.slf4j.simpleLogger.showDateTime=true -Djms.brokerUrl=tcp://broker:61616 \
    -cp '/local-probe/descriptor.jar:Snowman.jar:slf4j-simple-1.7.25.jar:/local-probe' \
    com.mycompany.entapp.snowman.EnterpriseApplication >/dev/null
app=$(< "$run/app.cid")
base="http://$(docker port "$db" 8090/tcp)"
authorization='Authorization: Bearer local.synthetic.admin'
ready() { curl -fsS --max-time 2 -H "$authorization" -o /dev/null "$base/health"; }

probe() {
    local method=$1 path=$2 expected=$3 status
    shift 3
    status=$(curl -sS --max-time 5 -o "$run/response.tmp" -w '%{http_code}' \
        -H "$authorization" -X "$method" "$@" "$base$path") || status=000
    printf 'HTTP %-6s %-25s %s\n' "$method" "$path" "$status"
    if [[ "$status" != "$expected" ]]; then
        echo "Unexpected status (baseline: $expected)"
        unexpected=1
    fi
    case "$path:$status" in
        /user/1:200)
            if jq -e '.userId == 1 and (.username | type) == "string" and keys == ["userId", "username"]' \
                "$run/response.tmp" >/dev/null; then
                echo 'JdbcTemplate read: redacted user contract verified'
            else
                echo 'JdbcTemplate read: unexpected user response shape'
                unexpected=1
            fi ;;
        /app/info:200)
            if grep -Eq '"version"[[:space:]]*:[[:space:]]*"1\.0\.0"' "$run/response.tmp"; then
                echo 'RAW JDBC: app-info seed version verified'
            else
                echo 'RAW JDBC: expected app-info seed version missing'
                unexpected=1
            fi ;;
        /health:200)
            if jq -es 'length == 1 and .[0].status == "UP"' "$run/response.tmp" >/dev/null; then
                echo 'Health payload: UP'
            else
                echo 'Health payload: expected status UP'
                unexpected=1
            fi ;;
    esac
    rm -f "$run/response.tmp"
}

unexpected=0
if wait_for 30 ready; then
    for path in /health /app/info /cache/clientFindCache/clear; do
        probe GET "$path" 200
    done
    probe GET /user/1 200
    for path in /employee/1 /client/1 /client/6 /project/1; do
        probe GET "$path" 500
    done
    for path in /user/create /user/update; do
        probe POST "$path" 500 --data 'userId=9001&username=synthetic&firstName=Local&secondName=Pilot'
    done
    probe DELETE /user/4/delete 200
    remaining=$(mysql_query -e 'SELECT COUNT(*) FROM user WHERE id=4' 2>>"$run/mysql-client.log")
    echo "JdbcTemplate delete row count (fixture ID 4): $remaining"
    if [[ "$remaining" != 0 ]]; then unexpected=1; fi
    probe POST /employee/create 500 --data 'firstName=Local&secondName=Pilot&role=Synthetic'
    probe POST /employee/update 500 --data 'employeeId=1&firstName=Local&secondName=Pilot&role=Synthetic'
    probe DELETE /employee/1/delete 500
    probe POST /client/new 500 -H 'Content-Type: application/json' --data '{"clientId":9001,"clientName":"Synthetic"}'
    probe POST /client/update 500 -H 'Content-Type: application/json' --data '{"clientId":1,"clientName":"Synthetic"}'
    probe DELETE /client/1 500
    probe POST /project/create 500
    probe DELETE /project/1/delete 500
    probe POST /project/update%7D 500
    probe GET /project/update 400

    # Capture trigger timestamps only, never reporting data or HTTP response bodies.
    sleep 11
    if ! docker logs --timestamps "$app" 2>&1 | awk '
        /event=reporting_snapshot outcome=/ {
            print "Quartz fired at " $1;
            split(substr($1, 12, 12), clock, ":");
            tick = 3600000 * clock[1] + 60000 * clock[2] + 1000 * substr(clock[3], 1, 2);
            tick += substr(clock[3], 4, 3);
            interval = (tick - previous + 86400000) % 86400000;
            if (count++ && interval >= 4000 && interval <= 6000) good++;
            previous = tick;
        }
        END { if (good < 2) exit 1; }
    '; then
        echo 'Quartz: fewer than two 4–6 s trigger intervals observed'
        unexpected=1
    fi
else
    echo 'HTTP and Quartz: unavailable; shaded JAR health endpoint did not respond successfully'
    unexpected=1
fi

"$JAVA_HOME/bin/javac" -cp "$shaded" -d "$work/target" "$work/"*Probe.java
docker run --rm --cidfile "$run/hibernate-probe.cid" --network "container:$db" -v "$work/target:/baseline:ro" "$jre_image" \
    java -cp '/baseline:/baseline/Snowman.jar:/baseline/slf4j-simple-1.7.25.jar' HibernateProbe \
    2>"$run/hibernate.log"
docker run --rm --cidfile "$run/jms-probe.cid" --network "$network_id" -v "$work/target:/baseline:ro" "$jre_image" \
    java -cp '/baseline:/baseline/Snowman.jar:/baseline/slf4j-simple-1.7.25.jar' JmsProbe \
    2>"$run/jms.log"
exit "$unexpected"
