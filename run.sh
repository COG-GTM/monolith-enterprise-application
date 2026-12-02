#!/bin/bash

if [ "${JDBC_URL+x}" != x ]; then
    export JDBC_URL='jdbc:mysql://localhost:3306/snowman'
    export JDBC_USERNAME="${JDBC_USERNAME-username}"
fi

exec java -jar target/Snowman.jar
