#!/usr/bin/env bash
set -euo pipefail

: "${JDBC_URL:?Set the JDBC URL for an empty disposable local MySQL schema}"
: "${JDBC_USERNAME:?Set the disposable MySQL username}"
: "${JDBC_PASSWORD:?Set a synthetic fixture password, never a deployed credential}"
[[ "$JDBC_URL" =~ ^jdbc:mysql://(localhost|127\.0\.0\.1):[0-9]+/[a-zA-Z0-9_]+$ ]]
unset LIQUIBASE_COMMAND_PASSWORD MAVEN_ARGS
umask 077
log=$(mktemp)
trap 'rm -f "$log"' EXIT

if env -u JDBC_PASSWORD mvn -B compile liquibase:update >"$log" 2>&1; then
    echo 'Liquibase unexpectedly ran without JDBC_PASSWORD' >&2
    exit 1
fi
rg -qF 'JDBC_PASSWORD must be set unless using Cloud SQL IAM authentication' "$log"

status=0
mvn -B -X liquibase:update >"$log" 2>&1 || status=$?
if rg -qF -- "$JDBC_PASSWORD" "$log"; then
    echo 'The synthetic JDBC_PASSWORD appeared in Maven debug output' >&2
    exit 1
fi
(( status == 0 ))
rg -qF 'driver = com.mycompany.entapp.snowman.infrastructure.db.LiquibaseJdbcDriver' "$log"
rg -qF 'BUILD SUCCESS' "$log"
echo 'Maven Liquibase loaded LiquibaseJdbcDriver and required JDBC_PASSWORD; update succeeded without logging it'
