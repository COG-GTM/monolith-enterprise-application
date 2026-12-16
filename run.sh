#!/bin/bash

script_dir="$(dirname -- "$0")"
jar="$script_dir/target/Snowman.jar"
if [[ ! -f "$jar" ]]; then
    printf 'Snowman executable JAR not found: %s\nBuild it with: mvn -B -ntp -f %q package\n' \
        "$jar" "$script_dir/pom.xml" >&2
    exit 1
fi

exec java "-Dloader.home=${LOADER_HOME:-$script_dir}" -jar "$jar" "$@"
