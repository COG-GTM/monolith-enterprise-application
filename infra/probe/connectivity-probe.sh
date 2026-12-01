#!/bin/sh
# Connectivity probe run inside the Snowman VPC (Cloud Run job) or locally against docker containers.
# PROBE_EXPECT=reachable: every dependency must resolve via private DNS and accept a TCP connection.
# PROBE_EXPECT=blocked:   every dependency must be unreachable (DNS may resolve; TCP must fail).
# Exit 0 when every check matches the expectation, 1 otherwise.
set -u

DOMAIN="${PROBE_DOMAIN:-snowman.internal}"
EXPECT="${PROBE_EXPECT:-reachable}"
TIMEOUT="${PROBE_TIMEOUT_SECONDS:-5}"
TARGETS="${PROBE_TARGETS:-mysql:3306 activemq:61617 client-system:443}"
# In GCP the unauthorized probe shares the VPC's private DNS, so "blocked" must mean resolved but TCP closed.
REQUIRE_DNS="${PROBE_REQUIRE_DNS:-false}"

case "$EXPECT" in
  reachable|blocked) ;;
  *) echo "PROBE_EXPECT must be reachable or blocked" >&2; exit 2 ;;
esac

failures=0
for target in $TARGETS; do
  host="${target%%:*}.${DOMAIN}"
  port="${target##*:}"
  addr="$(getent hosts "$host" | awk '{print $1; exit}')"
  if [ -n "$addr" ]; then dns="resolved:$addr"; else dns="unresolved"; fi

  if [ -n "$addr" ] && nc -z -w "$TIMEOUT" "$addr" "$port" >/dev/null 2>&1; then
    tcp="open"
  else
    tcp="closed"
  fi

  if [ "$EXPECT" = reachable ]; then
    if [ -n "$addr" ] && [ "$tcp" = open ]; then result=PASS; else result=FAIL; fi
  else
    if [ "$tcp" = closed ] && { [ "$REQUIRE_DNS" != true ] || [ -n "$addr" ]; }; then result=PASS; else result=FAIL; fi
  fi
  [ "$result" = FAIL ] && failures=$((failures + 1))
  printf '{"probe":"%s","target":"%s","port":%s,"dns":"%s","tcp":"%s","expect":"%s","result":"%s"}\n' \
    "${PROBE_NAME:-local}" "$host" "$port" "$dns" "$tcp" "$EXPECT" "$result"
done

[ "$failures" -eq 0 ]
