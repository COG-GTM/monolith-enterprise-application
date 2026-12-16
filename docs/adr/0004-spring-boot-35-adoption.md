# 0004. Adopt Spring Boot 3.5 for Snowman startup and packaging

- **Status:** Proposed
- **Date:** 2026-12-16
- **ARB ticket:** [AB-713](https://cog-gtm.atlassian.net/browse/AB-713)
- **Authors:** AB-710 architecture review workstream
- **Owning team:** Snowman application owner — TBD — owner to confirm before ARB
- **Related ADRs:** [0001: Private GCP synthetic pilot](0001-private-gcp-synthetic-pilot.md), [0002: JDK 21 container build](0002-jdk21-container-build.md), [0003: Identity-based pilot access](0003-identity-based-pilot-access.md)
- **Work item:** [AB-710](https://cog-gtm.atlassian.net/browse/AB-710), epic [AB-706](https://cog-gtm.atlassian.net/browse/AB-706)

## Context

On `devin/ab-657-snowman-gcp-migration`, Snowman already uses JDK 21, Spring Framework 6.2.18, Hibernate ORM 6.6.59.Final and Jetty 12.0.38 (EE 10). The servlet, persistence and JMS code already use Jakarta APIs; this is not a `javax`-to-`jakarta` migration. The base's explicit Java and dependency pins in `pom.xml` take precedence over older version references in the earlier ADRs.

`EnterpriseApplication.main` dispatches the standalone database migration before it starts the web server. For web startup it builds the Spring web context and Jetty connector, mounts `DispatcherServlet` at `/` and `SnowmanAccessFilter` once at `/*` for `REQUEST` dispatches, and installs redacted error handling and graceful shutdown. There is no `web.xml` to migrate. Maven Shade 3.6.1 flattens dependencies into `Snowman-jar-with-dependencies.jar`, strips signatures and module descriptors, merges service and Spring metadata, and writes the main-class and multi-release manifest entries. The Dockerfile copies that artifact to `/app/snowman.jar` and executes it with Java as UID/GID 10001.

We want one maintained framework lifecycle and standard executable packaging rather than owning the connector, context startup and Shade assembly. Boot is a major change to startup, configuration precedence and class loading even with the same JDK and servlet engine. **ARB is required (T7)**; this ADR is the review proposal, not approval or implementation. AB-706 holds REST paths, JSON payloads, the `SnowmanAccessFilter` implementation, the schema and Liquibase unchanged. The Boot cutover PR must not open until ARB clears the proposal.

## Decision

We will adopt a supported Spring Boot 3.5 patch on JDK 21, retain Jetty EE 10 as the embedded server, and use Boot's Maven repackage goal for the executable jar. We will bring the existing explicit Spring configuration into the Boot context, register the unmodified `SnowmanAccessFilter` exactly once with its existing `/*` and `REQUEST` mapping, and retain the redacted server error and Spring MVC behavior. We will keep the image entrypoint `java -jar /app/snowman.jar`, listener and health contracts, and the separate `migrate [--local-demo]` command that runs without starting the web context. We will reconcile Boot's BOM and auto-configuration with the current pins and beans before removing Shade, without changing Liquibase or adopting new database, JMS, scheduler, cache or management defaults.

## Alternatives considered

| Alternative | Pros | Cons | Why rejected |
| --- | --- | --- | --- |
| Do nothing: retain hand-built Jetty and Shade | No change to class loading, runtime or tests | Keeps custom server, Spring lifecycle and artifact assembly | Does not meet AB-706's Boot adoption goal |
| Use Boot with its default embedded Tomcat | Less server-specific Boot configuration | Changes the servlet engine as well as bootstrap; adds connector, dispatch, error and shutdown parity work | Keeping Jetty limits what changes at cutover |
| Adopt Boot startup but retain Shade | Delays nested-jar test changes | Keeps bespoke resource merging and a nonstandard Boot artifact | Does not meet the packaging goal; the test harness still needs to exercise the real shipped launch path |

## Architecture

```mermaid
C4Container
    title Snowman private pilot — proposed runtime after Boot cutover
    Person(caller, "Pilot operator or admin", "Approved private principal")
    System_Ext(keys, "Google identity key service", "Existing token verification keys")
    System_Ext(consumers, "Existing payroll, invoice and notification test consumers", "No production subscriptions")
    System_Ext(client, "Client System contract stub", "Existing conditional dependency; consumer identity pending ADR 0001")
    System_Boundary(pilot, "Proposed private GCP pilot (ADR 0001)") {
        Container(api, "Snowman API", "JDK 21 / Boot 3.5 / Jetty EE 10 on Cloud Run", "Boot launcher, unchanged Spring MVC and access filter; instance-local Caffeine and existing Quartz configuration")
        Container(migrate, "Explicit migration runner", "Same OCI image, separate migrate command", "Existing Liquibase release mode; no web listener")
        ContainerDb(sql, "Private Cloud SQL", "MySQL 8.0", "Existing synthetic schema")
        Container(broker, "Private ActiveMQ Classic", "OpenWire", "Existing queues and topic")
    }
    Rel(caller, api, "Private HTTPS / Cloud Run IAM ID token plus Snowman bearer ID token")
    Rel(api, keys, "HTTPS / Google public signing keys, no client credential")
    Rel(api, sql, "MySQL TLS / scoped application DB identity")
    Rel(migrate, sql, "MySQL TLS / separate scoped migration identity")
    Rel(api, broker, "OpenWire TLS / scoped producer credentials")
    Rel(broker, consumers, "OpenWire TLS / scoped consumer credentials")
    Rel(api, client, "Private HTTPS / service identity proposed in ADR 0001")
```

This changes the application inside its existing image; the cloud diagram shows the proposed pilot topology, not deployed infrastructure. There is no GCP IaC on the base branch, and the [AB-657 verification record](../migration/ab-657-epic-verification.md) documents outstanding pilot policy and platform gates. The separate scheduler role in ADR 0001 is not implemented or approved here. Preserve the existing `SNOWMAN_SCHEDULER_ENABLED` setting and keep Quartz disabled in the pilot API as proposed.

The cutover must account for Boot's dependency management and bean discovery. Keep the existing MVC and Jackson configuration, the Hibernate/JdbcTemplate/direct JDBC paths with schema validation, the ActiveMQ Classic 6.2.10 client and message contracts, the Quartz 2.5.2 reporting job and in-process Caffeine 3.2.3 `clientFindCache` rather than adding replacement beans or stores. The base uses Caffeine, not Ehcache. Baseline Liquibase 4.33.0 runs explicitly and the API never applies migrations. Validate the resolved dependency tree and runtime class loading; do not turn on Actuator endpoints or allow Boot defaults such as a new error body, secondary management listener or automatic SQL initialization to alter the contract.

## NFRs

| NFR | Target | How measured |
| --- | --- | --- |
| Availability SLO | TBD — owner to confirm before ARB | Compare authenticated SQL-backed `GET /health` probes against the baseline |
| Latency target | TBD — owner to confirm before ARB | Compare warm p95 supported reads and measure cold startup separately at the agreed load |
| RPO / RTO | TBD — owner to confirm before ARB | Time digest rollback and confirm unchanged SQL data and integration behavior; use the existing pilot restore rehearsal for data recovery |
| Expected peak load | TBD — owner to confirm before ARB | Measure throughput, CPU, RSS and SQL connections at the agreed synthetic load |
| Scaling model | No change to the proposed Cloud Run model in ADR 0001; concrete limits TBD — owner to confirm before ARB | Compare resource use and instance-local cache behavior before allowing scale-out |

Preserve `PORT` precedence over `-Dport` and the local 8090 default, binding on `0.0.0.0`. Prove startup does not accept traffic before the application context and schema validation succeed, and repeat the authenticated `/health` and SIGTERM drain checks within the existing platform timing budget. ADR 0001's numerical gates are pilot proposals, not approved targets for this cutover.

## Security & compliance

- **Data classification / residency:** Synthetic internal pilot data only; credentials remain restricted. No new region, data class, retention or data path. Residency approval remains with ADR 0001.
- **Encryption at rest and in transit:** Retain the proposed ADR 0001 controls: regional encryption keys for supported data and artifacts, private HTTPS ingress, and TLS on shared SQL and OpenWire paths. Local disposable smoke is not evidence that cloud encryption controls are deployed.
- **AuthN / AuthZ:** Keep private Cloud Run ingress, IAM invocation and the separate Snowman bearer token with the same audience and operator/admin subject lists. Prove the existing dispatch coverage, denial and error behavior, including protected `/health`, and no new unauthenticated routing or diagnostics.
- **Secrets management:** Use the existing runtime inputs and proposed Secret Manager references. Preserve separate database identities for API and migrations. Do not ship test verifiers, credentials or trust bypasses in the image.
- **Audit logging:** Preserve redacted access and failure events, record release digests and migration outcomes, and confirm that Boot startup and error handling do not log tokens, secrets or payloads.
- **Policy sections satisfied:** No new infrastructure policy scope or exception in AB-710. ADR 0001 tracks private networking, encryption, least privilege, and the outstanding GCP service and region exceptions; the base does not contain `policy/approved-infra.yaml`. This ADR is not a claim of GCP policy compliance.

## Cost

Monthly estimate: TBD — owner to confirm before ARB. No new service, vendor or reservation is proposed. Estimate any delta from measured API and migration CPU, memory, execution time, artifact storage and build time using the existing region and agreed synthetic load; retain unchanged SQL and broker assumptions. Confirm the total and flag it if above USD 2,000/month.

## Operations

- **Ownership / on-call:** Snowman application duty owns dependency pins, parity and triage; platform duty owns revision checks and rollback execution. Named owners and rotation: TBD — owner to confirm before ARB.
- **Runbooks:** [Container build and release](../migration/ab-659-container-build.md) and [pilot access verification](../migration/ab-660-access-verification.md). The cutover PR must update artifact and launch instructions where needed.
- **Artifact naming:** The cutover PR must keep `target/Snowman-jar-with-dependencies.jar` as the Boot artifact path (for example, via Maven's `finalName`) or update [`run.sh`](../../run.sh), the [README](../../README.md) launch and migration commands, the [Dockerfile](../../Dockerfile) `COPY` source, and the [`.dockerignore`](../../.dockerignore) allowlist. An outdated build path breaks the image build before smoke runs. Verify the local commands separately: container smoke uses `/app/snowman.jar` and can pass even if they point to a missing jar.
- **Dashboards / alarms:** Compare startup failures, authenticated health and SQL availability, termination/drain failures, API latency and memory, and revision changes. Dashboard links, alert thresholds and escalation: TBD — owner to confirm before ARB.
- **Verification before rollout:** Run `mvn -B -ntp clean verify`, build the non-root image and run the adapted `scripts/container-smoke.sh` against it. The smoke script currently invokes `java -cp /app/snowman.jar:/checks ...ContainerDependencyProbe` in both modes and its `serve` mode calls package-private `EnterpriseApplication.serve` with a test-only filter fixture. Boot moves classes and dependencies to `BOOT-INF/classes` and `BOOT-INF/lib`; a flat classpath will no longer find them and the helper is tied to the deleted bootstrap. Adapt both probe paths to load the packaged application and reach the actual Boot startup without introducing a production bypass. Preserve separate direct-entrypoint checks against the untouched image; retain migration idempotency, HTTP/JSON, auth denials, Hibernate transactions, JMS round-trips and QoS, Quartz on/off cadence, cache operations, SQL outage, startup failure cleanup and in-flight drain coverage. Rehearse authenticated before/after checks in approved private staging when available.
- **Reproducible builds:** With identical inputs and platform, build the Boot jar twice from clean Maven builds and build the resulting image twice without cache. Require matching executable jar SHA-256 digests and matching image manifest digests across the two builds.
- **Packaged configuration parity:** Launch the Boot artifact with runtime settings (not unit-test injection) and verify `PORT` overrides `-Dport`, `-Dport` works when `PORT` is unset, and neither set defaults to 8090. Set `CLIENT_SYSTEM_URL` to a stub and verify that looking up a client with no projects makes the outbound `GET /client/{id}/projects` request to the configured stub.
- **Rollback:** Record and retain the last approved shaded-image digest and revision settings. If auth, REST/JSON, dependency, readiness or drain parity fails, stop promotion and route traffic back to that revision (or redeploy the pinned digest with the same settings). Recheck authenticated health, representative REST, broker behavior and logs. No schema or Liquibase changes are permitted, so rollback does not run migrations or restore data; an unexpected schema or changelog change is a stop condition. Rehearse and time rollback before any pilot promotion.

## Policy exceptions requested

None for AB-710. The existing GCP exceptions and release gates in ADR 0001 remain separate.

## Consequences

- Boot replaces bespoke server lifecycle and Shade assembly; the new launcher, resource discovery and defaults require explicit parity checks.
- Retaining Jetty and the existing application beans limits the runtime change, but does not eliminate connector, configuration ordering or dependency resolution risks.
- Existing ADRs and cloud approval gates still apply. Only the startup and packaging portions of ADR 0002 are superseded if ARB accepts this proposal.

## Open questions

- Confirm named application, release and rollback owners, the on-call rotation, dashboard links and alert thresholds.
- Confirm the availability SLO, latency target, RPO/RTO, expected peak load, scaling limits and monthly cost inputs and estimate.
- Which supported Boot 3.5 patch preserves required dependency pins or needs explicit overrides? Confirm the resolved versions and patch ownership.
- Which test-only launcher arrangement runs both smoke probe modes against the repackaged artifact and proves the real entrypoint has no bypass?
- Confirm the approved staging environment and the startup, drain and rollback evidence needed before private pilot promotion.

## Architecture review

| Trigger | Design-level assessment |
| --- | --- |
| T1 | No new independently deployed service; retain the same API and migration roles. |
| T2 | No new data store, schema or persistence topology. |
| T3 | No new vendor, hosted service or external integration; Boot is a new in-process framework dependency assessed under T7. |
| T4 | No change to REST routes, JSON, JMS contracts or data classification. |
| T5 | No new infrastructure, resource types or regions. Existing GCP exceptions remain open under ADR 0001. |
| T6 | No intended auth or network boundary change. The internal launcher changes but the image entrypoint, ingress, bind and port behavior, auth enforcement and authenticated health path do not; require parity proof and re-triage any proposed divergence. |
| T7 | Major: Spring Boot 3.5 takes over the manually constructed Spring MVC/Jetty lifecycle, Java filter mounting and executable jar launch. Jakarta EE 10 is already in use. |
| T8 | No new cross-domain ownership or integration boundary; application and platform rollout responsibilities remain as documented. |
| T9 | No new cloud resource, reserved capacity or proposed spending commitment; measure runtime cost delta. |

**ARB_REQUIRED — T7.** ARB ticket: [AB-713](https://cog-gtm.atlassian.net/browse/AB-713). This is a design-level determination; there is no Boot implementation diff to review yet.
