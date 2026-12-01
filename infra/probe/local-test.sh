#!/usr/bin/env bash
# Local rehearsal of the probe logic: an "authorized" container on the dependency network resolves
# and reaches MySQL, ActiveMQ and a Client System stub by private names; an "unauthorized" container
# on a separate network cannot reach them. Requires docker. Uses mirror.gcr.io to avoid Docker Hub limits.
set -euo pipefail
cd "$(dirname "$0")"

NET=snowman-probe-deps
ISOLATED=snowman-probe-isolated
IMG=snowman-connectivity-probe:local
cleanup() {
  docker rm -f probe-mysql probe-activemq probe-client-system >/dev/null 2>&1 || true
  docker network rm "$NET" "$ISOLATED" >/dev/null 2>&1 || true
}
trap cleanup EXIT
cleanup

docker build -q -t "$IMG" . >/dev/null
docker network create "$NET" >/dev/null
docker network create "$ISOLATED" >/dev/null

docker run -d --name probe-mysql --network "$NET" --network-alias mysql.snowman.internal \
  -e MYSQL_ROOT_PASSWORD=probe-only -e MYSQL_DATABASE=snowman mirror.gcr.io/library/mysql:8.0 >/dev/null
docker run -d --name probe-activemq --network "$NET" --network-alias activemq.snowman.internal \
  "${ACTIVEMQ_IMAGE:-apache/activemq-classic:5.18.6}" >/dev/null
docker run -d --name probe-client-system --network "$NET" --network-alias client-system.snowman.internal \
  mirror.gcr.io/library/nginx:1.27-alpine >/dev/null

echo "waiting for MySQL..."
for _ in $(seq 1 60); do
  docker exec probe-mysql mysqladmin ping -uroot -pprobe-only --silent >/dev/null 2>&1 && break
  sleep 2
done
sleep 5

TARGETS="mysql:3306 activemq:61616 client-system:80"
echo "--- authorized workload (same network as dependencies)"
docker run --rm --network "$NET" -e PROBE_NAME=authorized -e PROBE_EXPECT=reachable -e PROBE_TARGETS="$TARGETS" "$IMG"
echo "--- unauthorized workload (isolated network)"
docker run --rm --network "$ISOLATED" -e PROBE_NAME=unauthorized -e PROBE_EXPECT=blocked -e PROBE_TARGETS="$TARGETS" "$IMG"
echo "--- negative control: authorized expectation from the isolated network must fail"
if docker run --rm --network "$ISOLATED" -e PROBE_NAME=control -e PROBE_EXPECT=reachable -e PROBE_TARGETS="$TARGETS" "$IMG"; then
  echo "negative control unexpectedly passed" >&2; exit 1
fi
echo "LOCAL PROBE REHEARSAL PASSED"
