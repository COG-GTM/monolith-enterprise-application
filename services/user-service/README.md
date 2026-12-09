# User service

User records. This skeleton exposes only internal actuator health and probes.
It has no business endpoints, database or broker connection, or gateway route.

## Ownership and ports

- Proposed table ownership: `user`, per [ADR 0004](../../docs/adr/0004-strangler-fig-microservices-decomposition.md). The monolith still owns all reads, writes and migrations.
- Future application ports, not implemented: User lifecycle operations (inbound) and user persistence (outbound). Credentials stay in the monolith for this epic.
- Internal HTTP: `8092` by default (`SERVER_PORT` overrides it). Health endpoints: `/actuator/health`, `/actuator/health/liveness`, and `/actuator/health/readiness`.

The `domain`, `application`, `adapter.inbound` and `adapter.outbound` packages
reserve the hexagonal boundaries. Health uses the shared actuator setup and
does not enter the domain.

## Build and smoke

From the repository root with JDK 21. The smoke check requires Docker, `curl`
and `jq`:

```sh
mvn -f services/pom.xml -pl user-service -am clean verify
docker build -t user-service:local services/user-service
bash scripts/service-container-smoke.sh user-service:local 8092
```

If Docker Hub rate-limits the base image pull, use
`--build-arg JAVA_IMAGE=mirror.gcr.io/library/eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443`
with the same build command.
