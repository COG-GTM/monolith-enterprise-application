# ADR 0005: Extract the AppInfo read route without moving its data

- **Status:** Proposed
- **Date:** 2026-12-09
- **Ticket:** AB-671
- **ARB ticket:** TO BE CREATED
- **Related:** [ADR 0004](0004-strangler-fig-microservices-decomposition.md)

## Context

AB-671 introduces the first independently runnable service (ARB T1) while
keeping the monolith and its data source unchanged. The monolith serves
`GET /app/info` from a startup snapshot of `app_info`. An authorized read
returns HTTP 200 and JSON with a numeric `id` and string `version` from the
startup snapshot, rather than from build metadata. Exactly one distinct ID
is required, and the last row read for each ID wins. The seeded response is
`{"id":1,"version":"1.0.0"}`.

## Decision

We will run AppInfo independently on JDK 21 and Spring Boot, load the same
startup snapshot through a `SELECT`-only MySQL identity, and preserve the
successful HTTP read contract. The monolith remains the sole migrator of the
shared schema. AppInfo ships a Liquibase changelog only for a fresh, disposable
fixture database; it is disabled by default and must be explicitly enabled.
The changeset skips table creation and seeding if `app_info` already exists. No route
switch or new ingress is included in AB-671.

## Alternatives considered

- **Do nothing:** Leaves the monolith unchanged but does not establish the
  build, runtime or parity pattern for the first slice.
- **Enable service-side migrations against the shared schema:** Creates
  competing migration ownership and requires DDL privileges for a reader.
- **Proxy the monolith or store a new copy:** A proxy does not establish an
  independent reader; a new copy splits data and adds synchronization.

## Architecture

```mermaid
flowchart LR
    parity["Local parity smoke"]
    monolith["Snowman monolith (unchanged)"]
    appinfo["AppInfo service (private, no gateway route)"]
    db[("Existing MySQL: app_info")]
    parity -->|"HTTP GET; synthetic operator fixture"| monolith
    parity -->|"HTTP GET; loopback-bound fixture"| appinfo
    monolith -->|"JDBC; existing identity and migrations"| db
    appinfo -->|"JDBC; SELECT-only identity"| db
```

## Non-functional requirements

Availability must not regress on the monolith. Service liveness and readiness
are exposed via Actuator; readiness checks database connectivity and requires
exactly one distinct ID in the startup snapshot. Target SLOs, latency budget,
peak load and scaling limits are TBD before a shared rollout. There is no new shared data to restore
or reconcile (RPO unchanged); route rollback time is TBD in the gateway
rehearsal. No active traffic is moved by this change.

## Security and compliance

Only synthetic version metadata is used in the standalone fixture. The service
does not change residency, encryption at rest, or public auth. The service has
no public routing and does not replace the monolith operator authorization;
any later gateway opt-in must preserve that authorization. Keep Actuator
internal. Use a table-scoped `SELECT` identity and inject credentials at runtime
with the approved secret mechanism. Shared TLS/access requirements remain in
ADRs 0001 and 0003; loopback HTTP and cleartext Docker-network JDBC in smoke are
for synthetic local tests only. Keep correlation logging from service-commons;
do not log secrets or the response payload in shared environments.

## Cost

$0/month incremental cloud cost for this repository-only scaffold (existing
CI runners and local containers, no deployment). Shared deployment costs
are TBD.

## Operations

Run the monolith's existing migration before starting either runtime against
shared MySQL. Configure AppInfo via `SPRING_DATASOURCE_URL`,
`SPRING_DATASOURCE_USERNAME`, and `SPRING_DATASOURCE_PASSWORD`; leave
`SPRING_LIQUIBASE_ENABLED` off. To bootstrap a separate empty, disposable
fixture instead, enable it explicitly using a fixture migrator with DDL
privileges; disable it for subsequent reader runs.

```sh
mvn clean verify
mvn -f services/pom.xml clean verify
docker build -t snowman:local .
docker build -t app-info-service:local services/app-info-service
bash services/app-info-service/container-smoke.sh
```

The smoke uses the running monolith and AppInfo against the same synthetic
MySQL row with a non-default ID and version. It compares the status, JSON media
type, full JSON body and `Cache-Control` header, and checks AppInfo's health
probes. The service reactor also runs the standalone Liquibase fixture against
an in-memory database.

If a Docker Hub build fails, the services workflow retries with the same pinned
base digest from `mirror.gcr.io/library/`. The monolith reference build uses a
named build context without changing the monolith Dockerfile. To use the
fallback locally:

```sh
base=$(sed -n '1s/^FROM //p' Dockerfile)
docker build --build-context "${base}=docker-image://mirror.gcr.io/library/${base}" -t snowman:local .
base=$(sed -n 's/^ARG JAVA_IMAGE=//p' services/app-info-service/Dockerfile)
docker build --build-arg "JAVA_IMAGE=mirror.gcr.io/library/${base}" -t app-info-service:local services/app-info-service
```

If the MySQL pull is throttled, set `MYSQL_IMAGE` to the matching pinned
`mirror.gcr.io/library/mysql` image when running the smoke.

The Snowman application owner coordinates release and rollback. Follow the
[migration roadmap](../migration/microservices-roadmap.md) for the gateway
rehearsal. Because AB-671 moves no traffic, stop AppInfo to roll back this
scaffold without restoring the database. Shared owners, on-call rotation,
dashboards and alerts are TBD before rollout.

## Policy exceptions requested

None.
