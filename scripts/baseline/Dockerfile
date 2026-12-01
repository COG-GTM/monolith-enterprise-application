ARG JRE_IMAGE=eclipse-temurin:8-jre
FROM ${JRE_IMAGE}
WORKDIR /baseline
COPY Snowman.jar slf4j-simple-1.7.25.jar ./
USER 65534:65534
ENTRYPOINT ["java", "-Dorg.slf4j.simpleLogger.showDateTime=true", "-Djms.brokerUrl=tcp://broker:61616", "-cp", "Snowman.jar:slf4j-simple-1.7.25.jar", "com.mycompany.entapp.snowman.EnterpriseApplication"]
