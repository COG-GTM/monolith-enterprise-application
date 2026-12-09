ARG JAVA_IMAGE=eclipse-temurin:21-jdk-noble@sha256:ebc309f37978067412a3c572b0c1ecc9f9ac265ca995013bcbda64d115295600
FROM ${JAVA_IMAGE}

WORKDIR /app
COPY --chown=10001:10001 --chmod=0444 target/app-info-service-0.1.0-SNAPSHOT.jar app-info-service.jar
USER 10001:10001
EXPOSE 8091
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/app-info-service.jar"]
