#!/bin/bash

if [[ ! -v JDBC_URL ]]; then
    export JDBC_URL='jdbc:mysql://localhost:3306/snowman'
    export JDBC_USERNAME="${JDBC_USERNAME-username}"
    export JDBC_PASSWORD="${JDBC_PASSWORD-password}"
fi

exec java -jar target/Snowman.jar
