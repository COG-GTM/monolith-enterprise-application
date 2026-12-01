FROM maven:3.9.11-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
COPY src/main/ src/main/
RUN mvn --batch-mode --no-transfer-progress -Dmaven.test.skip=true package

FROM build AS liquibase-deps
COPY docker/liquibase/pom.xml ./liquibase-pom.xml
RUN mvn --batch-mode --no-transfer-progress -f liquibase-pom.xml \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies \
    -DincludeScope=runtime -DoutputDirectory=/build/liquibase-lib

FROM liquibase/liquibase:4.29.2 AS liquibase
COPY --from=liquibase-deps /build/liquibase-lib/ /liquibase/lib/
COPY src/main/resources/db/liquibase-changelog-schema.xml /liquibase/changelog/
COPY src/main/resources/db/changelog/ /liquibase/changelog/changelog/
ENV LIQUIBASE_COMMAND_CHANGELOG_FILE=liquibase-changelog-schema.xml
ENV LIQUIBASE_SEARCH_PATH=/liquibase/changelog
CMD ["update"]

FROM eclipse-temurin:17-jre-jammy AS app
WORKDIR /app
COPY --from=build /build/target/Snowman.jar ./Snowman.jar
USER 10001:10001
ENV PORT=8090
EXPOSE 8090
ENTRYPOINT ["java", "-jar", "Snowman.jar"]
