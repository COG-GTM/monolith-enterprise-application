#!/bin/bash

jar="$(dirname -- "$0")/target/Snowman-jar-with-dependencies.jar"
if [[ ! -f "$jar" ]]; then
    printf 'Snowman executable JAR not found: %s\nBuild it with mvn -B -ntp package.\n' "$jar" >&2
    exit 1
fi

exec java -jar "$jar" "$@"
