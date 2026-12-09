#!/usr/bin/env bash
# Builds the jars and the images docker-compose.yml runs, falling back to
# mirror.gcr.io when Docker Hub rate-limits the pinned base images.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

tag=${1:-local}

mvn -B -ntp -DskipTests package
mvn -B -ntp -DskipTests -f services/pom.xml package

monolith_base=$(sed -n '1s/^FROM //p' Dockerfile)
if ! docker build -t "snowman:$tag" .; then
    docker build --build-context "${monolith_base}=docker-image://mirror.gcr.io/library/${monolith_base}" \
        -t "snowman:$tag" .
fi

for service in app-info-service user-service workforce-service client-project-service gateway-service; do
    if ! docker build -t "$service:$tag" "services/$service"; then
        base=$(sed -n 's/^ARG JAVA_IMAGE=//p' "services/$service/Dockerfile")
        docker build --build-arg "JAVA_IMAGE=mirror.gcr.io/library/${base}" -t "$service:$tag" "services/$service"
    fi
done
