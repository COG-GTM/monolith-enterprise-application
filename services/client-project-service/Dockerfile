ARG JAVA_IMAGE=eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443
FROM ${JAVA_IMAGE}

WORKDIR /app
COPY --chown=10001:10001 --chmod=0444 target/client-project-service-*.jar service.jar
USER 10001:10001
EXPOSE 8094
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
