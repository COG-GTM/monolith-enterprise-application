# 0002. JDK 21 runtime and reproducible Snowman container

- **Status:** Proposed
- **Date:** 2026-12-01
- **ARB ticket:** TO BE CREATED
- **Authors:** AB-659 migration workstream
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related ADRs:** [0001](0001-private-gcp-synthetic-pilot.md), epic AB-657

## Context

The AB-658 discovery found a reference app with no known live workload and an
unreproducible Java 7/8-era build that ran Liquibase from Maven's resource phase.
ADR 0001 selects JDK 21 and Cloud Run but does not choose compatible framework
versions or how a single artifact serves API and migration roles. This decision
is scoped to the existing application and synthetic pilot; it makes no new
infrastructure or public-access decision.

## Decision

We will build on JDK 21 using pinned Maven plugins and framework dependencies
and ship the executable Spring MVC 6.2 and Jetty 12 (Jakarta Servlet) monolith
on a digest-pinned Temurin 21 runtime as a non-root OCI image. We will keep
Spring's native Hibernate integration using Hibernate 5.6 Jakarta as a
compatibility bridge, keep the existing MySQL schema and validation-only runtime,
and update the ActiveMQ OpenWire client without moving queues, topics or payload
contracts. We will replace the removed Spring Ehcache 2 integration with a bounded
instance-local Caffeine cache, retaining the heap bound, idle expiry and TTL;
there is no disk overflow. We will run Liquibase via an explicit `migrate`
argument on the same immutable digest, using a distinct migration identity.
Shared releases exclude fixture data; only disposable local databases use
`migrate --local-demo`. [ADR 0003](0003-identity-based-pilot-access.md)
defines caller authorization; use a TCP startup probe and authenticated HTTP
readiness checks.

## Alternatives considered

| Alternative | Pros | Cons | Why rejected |
| --- | --- | --- | --- |
| Do nothing | No code churn | Legacy JDK, ranged dependencies, build-time DB writes | Not a deployable pilot baseline |
| Keep legacy `javax` Spring and Jetty on a new JDK | Smaller migration diff | Keeps outdated Spring and Servlet stack | Does not establish a maintained HTTP framework line |
| Switch to JPA repositories / Hibernate 6+ now | Removes the Hibernate 5.6 bridge | Larger transaction and DAO behavior changes amid known demo gaps | Track separately; keep this change focused on packaging and runtime parity |

## Architecture

```mermaid
C4Container
    title Snowman build and release roles
    Person(caller, "Private pilot caller")
    System_Ext(ci, "GitHub Actions", "JDK 21 Maven and local Docker smoke")
    System_Ext(registry, "Pilot registry", "Immutable digests and scoped identity")
    System_Ext(broker, "Private ActiveMQ Classic", "Existing OpenWire destinations")
    System_Ext(client, "Private Client System or stub", "Existing HTTP contract")
    System_Boundary(snowman, "Private synthetic pilot (ADR 0001)") {
        Container(api, "Snowman API", "Jetty 12 + Spring MVC 6.2", "REST and SQL health; scheduler disabled on pilot API")
        Container(migrate, "Snowman migrate mode", "Same OCI image + Liquibase", "Explicit release operation")
        ContainerDb(sql, "MySQL 8.0", "Private Cloud SQL", "Synthetic tables")
    }
    Rel(ci, registry, "Future promotion by HTTPS / scoped workload identity")
    Rel(registry, api, "Read digest / runtime identity")
    Rel(registry, migrate, "Read same digest / release identity")
    Rel(caller, api, "Private HTTPS / Cloud Run invoker ID token")
    Rel(api, sql, "MySQL TLS / runtime database identity")
    Rel(migrate, sql, "MySQL TLS / migration database identity")
    Rel(api, broker, "OpenWire TLS / producer ACL")
    Rel(api, client, "Private HTTPS / approved caller identity")
```

## Non-functional requirements

| NFR | Proposed pilot gate | How measured |
| --- | --- | --- |
| Availability | Inherit ADR 0001: ≥99.5% eligible probes over 24 h | Authorized `/health` queries SQL and reports status only |
| p95 latency | ≤500 ms at 5 req/s warm | Measure supported reads in private staging |
| RPO / RTO | ≤5 min / ≤30 min | ADR 0001 restore and rollback rehearsal |
| Startup / termination | HTTP readiness only after Spring startup and SQL check; fit Cloud Run's 10-second termination budget | Local OCI smoke; repeat on platform |
| Load, scale, retention | 5 req/s for synthetic testing; start at one replica; ADR 0001 retention applies | Use the staged workload and measure cache staleness before scale-out |

## Security & compliance

- **Data and residency:** Synthetic data only. Private region, retention and
  encryption-at-rest controls are ADR 0001 decisions pending ARB sign-off.
- **Transport and identity:** Keep private Cloud Run access, private egress,
  TLS and separate application/release database identities as in ADR 0001.
  Run with UID/GID 10001; no database or broker credentials in the image.
  Require settings at boot and inject credentials through Secret Manager.
- **Audit and threats:** Log rollout, migration status and timing. Do not expose
  diagnostics in health bodies; do not run against real user data until legacy
  route/reporting exposure and least-privilege access are addressed. Keep the
  broker private and consumers allowlisted for JMS object messages.
- **Policy:** No infrastructure or deployment is added here. The GCP service
  and region exceptions are separately proposed in ADR 0001.

## Cost

No additional service, reservation or cloud resource from this change. ADR
0001's low-volume pilot estimate of approximately USD 162/month still applies.
The Snowman release owner must confirm the image's CPU and memory profile in
staging before adjusting that estimate. Builds use the repository's GitHub
Actions allocation.

## Operations

- **On-call:** Snowman application duty owns the build and dependency upkeep;
  platform duty owns private revision rollout; named owners TBD-owner-confirm.
- **Runbook:** [Container build and release](../migration/ab-659-container-build.md).
- **Dashboards / alarms:** Track startup probe errors, SQL availability and
  revision transitions according to ADR 0001. CI records local container checks.
- **Rollback:** Reuse the last approved immutable digest. Obtain data-owner
  sign-off and restore or roll back incompatible schema before routing traffic.
- **Migration / cutover:** Back up first and run the separate Liquibase release
  mode before the API. Synthetic rehearsal only; no live cutover or GCP apply.

## Policy exceptions requested

None for AB-659; ADR 0001 tracks the epic's GCP exceptions.

## Consequences

- Positive: Build and runtime no longer perform schema writes; the release
  command uses the same JAR as the application. Packaged tests exercise Java 21,
  real local SQL and real OpenWire rather than only unit mocks.
- Risks: Hibernate 5.6 is an end-of-life compatibility bridge. The mechanism
  preserves the legacy native DAO API but carries upkeep and patch risks;
  resolve the Hibernate upgrade plan before any real workload. The Caffeine
  change preserves expiry/heap limits but not LFU disk overflow.
- Compatibility: Spring 6 stops matching implicit `.json` suffix aliases
  such as `/app/info.json` and `/health.json`. They were not in the AB-658
  supported route inventory; callers should use the unsuffixed routes with
  `Accept: application/json`.
- Follow-ups: Move off the Hibernate bridge; finish real downstream and
  scheduler/rollback proofs in the epic; update base and dependency pins as
  newer patches are approved.

## Rollback to Liquibase 3.0.5

AB-659 upgrades stored Liquibase checksums from version 7 to version 9.
Liquibase 3.0.5 successfully ran `update` against that history in disposable
MySQL with no checksum reset or changeset rerun. It rewrote the checksums
from v9 to v7 in `DATABASECHANGELOG`, so it still writes migration history.

After taking the rollback snapshot and confirming schema compatibility, use
a private, disposable checkout of the legacy release under JDK 8. Restrict
`src/main/resources/db/liquibase.properties` to owner-only access
(`chmod 600`). Set that file's `url` to the intended rollback database and
its `username` and `password` to the release identity; do not put credentials
on the command line or commit the file. Confirm the database in `url` before
running the configured legacy plugin:

```bash
mvn -B -ntp org.liquibase:liquibase-maven-plugin:3.0.5:update \
  -Dliquibase.promptOnNonLocalDatabase=false \
  -Dliquibase.changeLogFile=src/main/resources/db/liquibase-changelog-schema.xml
```

Use the changelog for the rollback target (the legacy local-demo changelog
only for a disposable demo database, if that release provides it). Dispose
of the credential-bearing checkout after the operation.

## Open questions

- Confirm named app and release owners, library maintenance plan, staging
  profile, region and approved runtime thresholds before shared deployment.

## Architecture review

**ARB_REQUIRED — T7. ARB ticket: TO BE CREATED. Status: Proposed.**
Manual triage: JDK 7/8 → 21 and major Spring, Jetty, messaging and cache changes
are T7. There is no new deployable service beyond the already proposed API
and migration roles, data store, vendor, cross-domain contract, policy exception,
auth/network boundary, shared ownership or committed cloud spend in AB-659.
Reviewers: Application, Platform and Security. The epic PR to master awaits
ARB sign-off.
