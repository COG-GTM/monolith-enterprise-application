# 0004. Hibernate 6 via Spring JPA

- **Status:** Proposed
- **Date:** 2026-12-17
- **Migration ticket:** AB-708
- **ARB ticket:** TO BE CREATED
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related ADR:** [0002](0002-jdk21-container-build.md)

## Context

ADR 0002 kept Hibernate 5.6 Jakarta as a compatibility bridge. It is now
end-of-life, and removing it unblocks the later Spring Boot 3.5 migration.
The ORM major-version change and Spring ORM integration change trigger
architecture review (T7). This phase must preserve the MySQL schema and
Liquibase release process.

## Decision

We will use Hibernate ORM 6.6 as Spring 6.2's Jakarta Persistence provider,
with Spring-managed entity managers and DAO transactions. The runtime will
infer the MySQL dialect and validate the existing schema without modifying it.
JDBC repositories, the Caffeine method cache, and the Liquibase migration
entry point stay unchanged.

## Alternatives considered

| Alternative | Reason rejected |
| --- | --- |
| Keep Hibernate 5.6 Jakarta | Keeps an unsupported bridge and blocks the Spring Boot upgrade. |
| Keep Spring's native Hibernate 5 adapter with Hibernate 6.6 | Spring recommends Hibernate 6 through JPA; staying on the legacy bootstrap would carry a compatibility risk into the next phase. |
| Upgrade Spring Boot in the same change | Combines DAO and bootstrap changes with a wider application configuration migration, making verification and rollback harder. |

## Architecture

```mermaid
C4Container
    title Snowman persistence, existing pilot boundary
    Container(api, "Snowman API", "Spring 6.2 JPA / Hibernate 6.6", "Read and write existing entities")
    Container(migrate, "Snowman migrate mode", "Liquibase", "Apply the existing changesets")
    ContainerDb(sql, "Existing MySQL 8.0", "Private Cloud SQL", "Synthetic pilot data")
    Rel(api, sql, "JDBC over MySQL TLS / runtime database identity")
    Rel(migrate, sql, "JDBC over MySQL TLS / migration database identity")
```

## Non-functional requirements

Inherit ADR 0002's pilot availability, latency, load, scaling, RPO and RTO
targets. Confirm API readiness after schema validation, authenticated
JPA-backed reads and writes, and migration idempotence in the disposable MySQL
container test. Pilot latency and resource use remain staging gates, not
results from the local smoke test.

## Security & compliance

ADR 0001's synthetic-only data, residency, encryption at rest and secret
management decisions still apply. ADR 0003's caller authentication,
authorization and audit logging are unchanged. Keep separate runtime and
migration database identities over MySQL TLS. This change introduces no
external service or access boundary.

## Cost

No incremental service or infrastructure cost is expected; reuse the pilot
resources and existing CI allocation described in ADR 0002. Confirm runtime
CPU and memory usage in staging before revising the pilot estimate.

## Operations

The Snowman application duty owns ORM regressions; platform duty owns pilot
revision rollout. Named owners and on-call rotation remain TBD. Follow the
[container runbook](../migration/ab-659-container-build.md) and existing startup
and SQL availability alarms. Roll back by redeploying the prior approved image;
this change has no schema migration to reverse.

## Policy exceptions requested

None for AB-708. Existing pilot exceptions are tracked in ADR 0001.
