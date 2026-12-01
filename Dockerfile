FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
COPY src/main/ src/main/
RUN mvn --batch-mode --no-transfer-progress -Dliquibase.should.run=false -Dmaven.test.skip=true package

FROM build AS liquibase-tls-driver
RUN cd target/classes \
    && jar --create --file /mysql-tls-driver.jar \
        com/mycompany/entapp/snowman/infrastructure/db/LiquibaseJdbcDriver.class \
        com/mycompany/entapp/snowman/infrastructure/db/MysqlTlsDriver.class \
        com/mycompany/entapp/snowman/infrastructure/db/MysqlTlsPolicy*.class

FROM build AS cloud-sql-jdbc
RUN connector=/root/.m2/repository/com/google/cloud/sql/mysql-socket-factory-connector-j-8 \
    && mvn --batch-mode --no-transfer-progress -Dliquibase.should.run=false \
        --file "$connector"/*/mysql-socket-factory-connector-j-8-*.pom \
        org.apache.maven.plugins:maven-dependency-plugin:3.10.0:copy-dependencies \
        -DincludeScope=runtime -DexcludeArtifactIds=slf4j-api -DoutputDirectory=/jdbc \
    && cp "$connector"/*/mysql-socket-factory-connector-j-8-*.jar /jdbc/

FROM liquibase/liquibase:4.29.2 AS liquibase
COPY --from=liquibase-tls-driver /mysql-tls-driver.jar /liquibase/lib/
COPY --from=build /root/.m2/repository/com/mysql/mysql-connector-j/*/mysql-connector-j-*.jar /liquibase/lib/
COPY --from=cloud-sql-jdbc /jdbc/ /liquibase/lib/
COPY src/main/resources/db/liquibase-changelog-schema.xml /liquibase/changelog/src/main/resources/db/
COPY src/main/resources/db/changelog/ /liquibase/changelog/src/main/resources/db/changelog/
ENV LIQUIBASE_COMMAND_CHANGELOG_FILE=src/main/resources/db/liquibase-changelog-schema.xml
ENV LIQUIBASE_COMMAND_DRIVER=com.mycompany.entapp.snowman.infrastructure.db.LiquibaseJdbcDriver
ENV LIQUIBASE_SEARCH_PATH=/liquibase/changelog
CMD ["update"]

FROM eclipse-temurin:17-jre-jammy AS app
WORKDIR /app
COPY --from=build /build/target/Snowman.jar ./Snowman.jar
USER 10001:10001
ENV PORT=8090
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "Snowman.jar"]

FROM build AS dc-test-classes
COPY src/test/java/com/mycompany/entapp/snowman/infrastructure/rest/security/ComposeTestApplication.java src/test/java/com/mycompany/entapp/snowman/infrastructure/rest/security/
RUN mvn --batch-mode --no-transfer-progress -Dliquibase.should.run=false test-compile

FROM app AS dc-app
COPY --from=dc-test-classes /build/target/test-classes/com/mycompany/entapp/snowman/infrastructure/rest/security/ComposeTestApplication.class ./test-classes/com/mycompany/entapp/snowman/infrastructure/rest/security/
COPY src/test/compose/META-INF/application-context.xml ./test-classes/META-INF/
ENTRYPOINT ["java", "-cp", "Snowman.jar:test-classes", "com.mycompany.entapp.snowman.infrastructure.rest.security.ComposeTestApplication"]

FROM app
