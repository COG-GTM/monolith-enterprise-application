#!/bin/bash
# Starts Snowman. Datadog APM tracing is off unless DD_TRACE_ENABLED=true; the
# agent then reports to DD_AGENT_HOST / DD_TRACE_AGENT_PORT (default localhost:8126).
# Extra JVM flags go in JAVA_OPTS, e.g. JAVA_OPTS="-Dport=9090".

cd "$(dirname "$0")"

JAVA_ARGS=()

if [ "${DD_TRACE_ENABLED}" = "true" ]; then
    DD_JAVA_AGENT_JAR="${DD_JAVA_AGENT_JAR:-target/dd-java-agent.jar}"
    if [ ! -f "${DD_JAVA_AGENT_JAR}" ]; then
        echo "DD_TRACE_ENABLED=true but ${DD_JAVA_AGENT_JAR} is missing; run 'mvn package' first" >&2
        exit 1
    fi
    export DD_SERVICE="${DD_SERVICE:-snowman}"
    # Write endpoints take emails, names and passwords as query parameters; keep them out of span tags
    export DD_HTTP_SERVER_TAG_QUERY_STRING="${DD_HTTP_SERVER_TAG_QUERY_STRING:-false}"
    JAVA_ARGS+=("-javaagent:${DD_JAVA_AGENT_JAR}")
fi

exec java "${JAVA_ARGS[@]}" ${JAVA_OPTS} -jar target/Snowman.jar "$@"
