# 0004. Snowman Actuator probes and OpenAPI 3

- **Status:** Proposed
- **Date:** 2026-12-16
- **ARB ticket:** TO BE CREATED
- **Authors:** AB-711 migration workstream
- **Owning team:** Snowman application owner — TBD — owner to confirm before ARB
- **Related:** AB-711 (AB-706 Wave 4), [ADR 0001](0001-private-gcp-synthetic-pilot.md), [ADR 0002](0002-jdk21-container-build.md), [ADR 0003](0003-identity-based-pilot-access.md)

## Context

After the Spring Boot 3.5 cutover, the legacy authenticated `GET /health` remains
useful to operators but cannot distinguish a live process from one that should
not accept traffic during a database outage. Probe callers need that distinction
without a Snowman bearer token; administrators also need a machine-readable
description of the existing REST API. The change must preserve existing
REST paths, JSON payloads, role checks, and the separate Liquibase release
command without any schema or changelog changes.

Manual triage is **ARB_REQUIRED — T6 (authentication boundary)** because the
three new probe routes accept anonymous requests at the application port.
They are not anonymous Cloud Run invocations. T3 was considered: Actuator and
Springdoc are in-process libraries and introduce no new network callout.

## Decision

We will add three exact, anonymous `GET` routes on the existing application
port: `/actuator/health` reports aggregate health, including the database;
`/actuator/health/liveness` reports application liveness without SQL; and
`/actuator/health/readiness` combines Boot's readiness state with the existing
Snowman database check. We will expose only the Actuator health endpoint,
without discovery or component details, and publish the OpenAPI 3 document at
`/v3/api-docs` and `/v3/api-docs.yaml` to Snowman administrators only, without
Swagger UI. No existing application route gets an authorization exemption, and
this change does not configure platform probes or alter ingress or IAM.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Do nothing: retain the legacy health check and source-based API documentation | The existing probe couples database availability to health, cannot distinguish liveness from readiness, and provides no OpenAPI document. |
| Require Snowman tokens on all probes | Would leave platform or local probes dependent on token minting and verification in addition to the app behavior they are meant to measure. The exact GET exemption does not exempt ingress checks. |
| Use a separate management listener | A listener adds network and operational configuration, and can be healthy while the application listener is unavailable. |
| Enable Swagger UI or publish docs anonymously | Neither is needed for machine-readable documentation; both would increase exposure of API capabilities. |

## Architecture

```mermaid
C4Container
    title AB-711 request paths and trust boundaries
    Person(admin, "Approved Snowman administrator", "Has Cloud Run invoker access and an application administrator token")
    System_Ext(prober, "Approved local or platform probe client", "Caller configuration is out of scope")
    System_Ext(keys, "Google Accounts", "Existing public certificates for application ID token verification")
    System_Boundary(pilot, "Private Cloud Run pilot design (ADR 0001)") {
        Container(ingress, "Cloud Run ingress and IAM", "Existing private HTTPS entry point")
        Container(app, "Snowman Spring Boot 3.5 and Jetty", "SnowmanAccessFilter guards the existing application port")
        Container(probes, "Actuator health", "In-process library in the Snowman JVM; no separate listener")
        Container(docs, "Springdoc OpenAPI 3", "In-process library in the Snowman JVM; no Swagger UI")
        ContainerDb(db, "Cloud SQL MySQL", "Existing Snowman database")
    }
    Rel(admin, ingress, "HTTPS, Cloud Run audience ID token and separate Snowman bearer token")
    Rel(ingress, app, "HTTP on application port after IAM; Snowman bearer passed through")
    Rel(prober, app, "HTTP on application port from approved local or platform path; no Snowman token")
    Rel(app, probes, "In-process dispatch; only three exact GETs bypass app token verification")
    Rel(app, docs, "In-process dispatch after verified Snowman administrator token")
    Rel(app, keys, "Existing HTTPS certificate lookup; no caller token forwarded")
    Rel(probes, db, "Existing JDBC health check; private MySQL TLS and app DB identity in pilot; no liveness query")
```

The diagram distinguishes a platform-local probe from an ingress request. Any
probe routed via Cloud Run ingress still needs to satisfy the service's existing
network and IAM checks. Under a database outage, health and readiness return
DOWN/503 while liveness remains UP/200; the overall health response includes
only status and the two public group names.

## Non-functional requirements

No production NFR targets are asserted by this ADR. The existing private
Cloud Run and single-application model are unchanged.

| Requirement | Target or sizing assumption |
| --- | --- |
| Availability SLO | TBD — owner to confirm before ARB |
| Latency target for probes and OpenAPI generation | TBD — owner to confirm before ARB |
| Recovery point objective and recovery time objective | TBD — owner to confirm before ARB |
| Expected peak application load and probe frequency | TBD — owner to confirm before ARB |
| Scaling limits and capacity assumptions | TBD — owner to confirm before ARB |

## Security & compliance

- **Data classification:** Probe output contains operational status and public
  group names, not credentials, database details, or business records. Treat
  the OpenAPI contract as internal; it exposes API shapes, not live data.
- **AuthN / AuthZ:** Only the three exact probe GETs bypass the application
  bearer check. The existing operator/administrator split on legacy endpoints
  remains in force. Only verified administrators can read the OpenAPI
  document. There is no new unauthenticated Cloud Run invoker grant.
- **Encryption, secrets, and residency:** The private ingress, least-privilege
  identities, HTTPS, database TLS, encryption at rest, and Secret Manager
  design described in [ADR 0001's security section](0001-private-gcp-synthetic-pilot.md#security--compliance)
  and [ADR 0003](0003-identity-based-pilot-access.md) are inherited, not
  reconfigured or attested here. No new stored data, secret, egress destination,
  region, or residency commitment is introduced. Existing GCP policy approvals
  remain tracked in ADR 0001.
- **Audit logging:** The filter keeps action, verified subject, outcome and
  status for privileged attempts, including documentation requests, without
  credentials or payloads. Successful anonymous probes are not included in
  the application's access audit; failed probes are logged without credentials
  or payloads.
- **Inherited guidance:** The [AB-660 staging runbook](../migration/ab-660-access-verification.md)
  currently advises against HTTP probe bypasses. This proposal is a narrow
  exception to that application guidance for the three status-only GETs, not
  a relaxation of ingress controls or an approval to deploy. Reconcile the
  runbook and agree the probe caller path before enabling platform HTTP probes.

## Cost

Monthly incremental estimate: **TBD — owner to confirm before ARB**. No new
provisioned resource is requested. The estimate must account for probe interval
and replica count, SQL checks on overall health and readiness, first-request
OpenAPI generation, and request/audit log volume. Whether this exceeds the
org's $2,000/month review threshold is not yet assessed.

## Operations

- **Owning team and on-call:** Snowman application owner, with Cloud Platform
  for the caller path and rollout; named ownership and on-call rotation:
  TBD — owner to confirm before ARB.
- **Runbook and verification:** Use the [staging access runbook](../migration/ab-660-access-verification.md)
  for ingress and role checks and the [packaged container smoke script](../../scripts/container-smoke.sh)
  for probe exposure, database-outage behavior, and OpenAPI authorization.
  Local smoke passed; it does not verify Google IAM or staging ingress.
- **Dashboards and alarms:** Monitor liveness separately from readiness and
  correlate readiness failures with database health; monitor unexpected
  privileged requests. Dashboard, thresholds, destinations and escalation
  path: TBD — owner to confirm before ARB.
- **Rollback:** First revert any later platform configuration that depends on
  the new endpoints, then roll back to the last approved immutable application
  image. Existing authenticated status checks remain available. No schema
  rollback or Liquibase rerun is needed for this change.

## Policy exceptions requested

None. This ADR requests review of a new application authentication boundary;
it neither introduces infrastructure nor waives any existing GCP policy gate.

## Consequences

Callers on an approved path can check process liveness without depending on
SQL or token verification. Health and readiness add read traffic to the
existing database in proportion to probe volume. Administrators can use
generated API documentation without deploying a separate UI. Narrowing later
access to these routes or enabling other Actuator endpoints requires an
explicit configuration and authorization review.

## Open questions

- What availability SLO, probe and documentation latency targets, and
  RPO/RTO apply to the pilot?
- What peak application traffic, probe cadence, replica count, and scaling
  caps should Platform use to estimate SQL and application load?
- What is the incremental monthly estimate, including database checks,
  runtime headroom, and logging?
- Who owns probe configuration and the on-call rotation, and what dashboard,
  alert thresholds, destinations, and escalation path should be used?
- Which approved platform-local or ingress-authenticated probe path will
  be validated at Checkpoint 4, and when will the staging runbook be updated?

## Architecture review

- ADR: `docs/adr/0004-actuator-probes-and-openapi.md`
- ARB ticket: TO BE CREATED
- Triage: ARB_REQUIRED — T6
- Summary: Add three app-token-free, status-only Actuator GETs and publish
  OpenAPI 3 only to app administrators; keep private ingress and existing
  contracts, authorization and schema unchanged.
- Exceptions requested: none
- Reviewers needed: Security and Cloud Platform
