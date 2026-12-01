FROM eclipse-temurin:21-jdk-noble@sha256:ebc309f37978067412a3c572b0c1ecc9f9ac265ca995013bcbda64d115295600

WORKDIR /app
COPY --chown=10001:10001 --chmod=0444 target/Snowman-jar-with-dependencies.jar snowman.jar
USER 10001:10001
EXPOSE 8090
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/snowman.jar"]
