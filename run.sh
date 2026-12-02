#!/bin/bash

# Snowman.jar loads lib/*.jar (LGPL) and drivers/mysql-connector-j.jar (GPL, runtime-provided) via its manifest Class-Path
java -jar target/Snowman.jar
