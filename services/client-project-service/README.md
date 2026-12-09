# Client-Project service

Client and project lifecycle. This skeleton exposes only internal actuator health and probes.
It has no business endpoints, database or broker connection, or gateway route.

## Ownership and ports

- Proposed table ownership: `client`, `project`, per [ADR 0004](../../docs/adr/0004-strangler-fig-microservices-decomposition.md). The monolith still owns all reads, writes and migrations.
- Future application ports, not implemented: Client and project lifecycle operations (inbound); client/project persistence and the invoice adapter (outbound). The cascading `project.client_id` foreign key keeps clients and projects together. Invoice sends stay in the monolith.
- Internal HTTP: `8094` by default (`SERVER_PORT` overrides it). Health endpoints: `/actuator/health`, `/actuator/health/liveness`, and `/actuator/health/readiness`.

The `domain`, `application`, `adapter.inbound` and `adapter.outbound` packages
reserve the hexagonal boundaries. Health uses the shared actuator setup and
does not enter the domain.

## Build and smoke

From the repository root with JDK 21. The smoke check requires Docker, `curl`
and `jq`:

```sh
mvn -f services/pom.xml -pl client-project-service -am clean verify
docker build -t client-project-service:local services/client-project-service
bash scripts/service-container-smoke.sh client-project-service:local 8094
```

If Docker Hub rate-limits the base image pull, use
`--build-arg JAVA_IMAGE=mirror.gcr.io/library/eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443`
with the same build command.
