# 0008. Snowman probe and API documentation access

- **Status:** Proposed
- **Date:** 2026-12-16
- **ARB ticket:** [AB-714](https://cog-gtm.atlassian.net/browse/AB-714)
- **Authors:** AB-711 migration workstream
- **Owning team:** Snowman application owner — TBD, owner to confirm
- **Related ADRs:** [0001](0001-private-gcp-synthetic-pilot.md), [0003](0003-identity-based-pilot-access.md); AB-706, AB-711

## Context

The existing authenticated `/health` reports SQL health. Platform probes need
to distinguish an unhealthy process from an unavailable database, and REST
consumers need a machine-readable contract. The existing application filter
requires an app-audience token for all existing paths. Allowing specific new
GET routes without that token changes the application authentication boundary
(T6); it does not change Cloud Run ingress or IAM.

## Decision

We will serve two status-only Spring Boot Actuator probes and a local
springdoc OpenAPI 3 specification and Swagger UI from the existing monolith.
The access filter will exempt only the exact GET paths listed in
`SnowmanAccessFilter`, including the UI's configuration and asset paths.
Liveness uses Boot's in-process state; readiness uses Boot's readiness state
and the same SQL check as `/health`. The readiness indicator coalesces concurrent
checks and caches UP or DOWN for five seconds by default
(`snowman.readiness.cache-ttl-ms`; zero disables caching). Authenticated
`/health` still checks SQL on each request. Existing routes retain their app-token
and role requirements. Use in a shared environment requires Platform and
Security approval of the probe and documentation exposure.

## Alternatives considered

| Alternative | Why rejected |
| --- | --- |
| Do nothing | Authenticated SQL health alone cannot serve as SQL-independent liveness; no generated contract exists. |
| Require an app token for all new routes | Would require platform probes and UI asset loads to supply the separate Snowman token; probe and browser access would need additional platform design. |
| Expose a separate management port or service | Introduces a new listener or deployment boundary; not needed for two probes and static documentation on the existing private service. |

## Architecture

```mermaid
C4Container
    title AB-711 probes and OpenAPI on the private Snowman service
    Person(reader, "Approved internal API consumer")
    System_Ext(platform, "Platform probe runner", "Platform-managed direct probing, subject to approval")
    System_Boundary(pilot, "Private Snowman pilot (ADR 0001)") {
        Container(ingress, "Cloud Run ingress and IAM", "Existing private invocation boundary")
        Container(app, "Snowman", "Spring Boot 3 / Jetty", "Existing REST and filter; Actuator probes and springdoc spec/UI")
        ContainerDb(db, "Snowman MySQL", "Existing datastore", "Existing schema; synthetic data only in pilot")
    }
    Rel(reader, ingress, "Internal HTTPS, Cloud Run IAM")
    Rel(ingress, app, "Existing ingress; REST still requires an app token, exact probe/docs GETs do not")
    Rel(platform, app, "Platform-managed HTTP GET probes, no app token")
    Rel(app, db, "Existing MySQL connection and runtime DB identity; readiness and authenticated health only")
```

## Non-functional requirements

| NFR | Target | How met |
| --- | --- | --- |
| Availability SLO | Inherit proposed pilot gates in ADR 0001 | Readiness reflects SQL outages after at most the configured cache TTL plus the next SQL check; liveness is unchanged. |
| p95 latency | TBD — owner to confirm before ARB | Liveness stays in-process. Readiness uses existing JDBC connection/socket and query timeouts. |
| RPO / RTO | No new recovery or durability requirements | No writes, schema changes or new datastore. |
| Peak load | TBD — owner to confirm before ARB | Readiness runs at most one SQL check concurrently per instance; the TTL bounds the refresh rate. |
| Scaling model | Existing service scaling | No separate service or management port. |
| Data retention | No new durable data | Probes and docs are generated or bundled. Existing logging policy applies. |

## Security & compliance

- **Data classification:** Internal API paths and schemas, and status-only probe results; no database rows or health component details are returned by the new paths.
- **Encryption at rest:** No new storage; inherit ADR 0001.
- **Encryption in transit:** Keep the existing HTTPS ingress and database transport policy. The platform-owned direct probe transport is subject to sign-off.
- **AuthN / AuthZ:** Preserve private ingress and IAM invocation per ADR 0003. Only the exact listed GET paths bypass Snowman's app token; all existing REST and authenticated health access rules remain unchanged.
- **Secrets:** No new secrets or token flows.
- **Audit logging:** Existing REST access audit is unchanged. Successful public reads are not added to the application audit stream; ingress logging remains under the existing policy.
- **Data residency / regions:** No new region or data flow outside the service and its existing database.
- **Policy sections satisfied:** No infrastructure policy scope change. ADR 0001 pilot restrictions still apply; this proposal amends the application probe exception to ADR 0003 only if approved.
- **Threats considered:** API route/schema disclosure and frequent readiness polling. Keep docs within approved ingress and have Platform approve routing and probe cadence. Swagger assets ship locally and the default external sample spec is disabled.

## Cost

| Item | Assumption | Monthly estimate |
| --- | --- | --- |
| Provisioned resources | Same service and database; no new resources or vendor API | $0 incremental provisioned cost |
| Usage | Additional HTTP and readiness SQL traffic depends on caller volume and cadence | TBD — owner to confirm before ARB |
| **Total** | Incremental usage to be measured in staging | TBD |

## Operations

- **On-call rotation:** Existing application and platform owners; contacts TBD, owner to confirm.
- **Runbook:** [Container startup](../migration/ab-659-container-build.md), [pilot access verification](../migration/ab-660-access-verification.md), and the README's probe paths.
- **Dashboards / alarms:** Use separate liveness and readiness signals so SQL failures do not drive restarts. Thresholds TBD, owner to confirm.
- **Rollback plan:** Restore the previous image and restore the previous probe configuration (TCP startup and authenticated `/health`) together. No schema rollback.
- **Migration / cut-over:** No deployment changes in AB-711. Platform and Security must approve reachability and probe settings before a shared rollout; preserve the current settings until then.

## Policy exceptions requested

None. Existing pilot ARB decisions and sign-off gates are not waived.

## Consequences

- Positive: SQL failures remove readiness without causing liveness failures; API consumers can inspect the same generated specification from JSON or Swagger UI.
- Risks: Internal API metadata is visible to callers admitted by ingress without an app token; caching delays readiness changes by up to the configured TTL.
- Follow-ups: Validate reachability and probe cadence in private staging after approval.

## Known pre-existing behavior (unchanged)

- The legacy `/project` and `/cache` handlers declare no HTTP method
  constraint, and generated OpenAPI operations include OPTIONS. This PR does
  not restrict verbs or change the filter rules for those routes.
- `ProjectResource` still binds form fields to `java.util.Date` without an
  explicit ISO date binding rule. The legacy update route remains the literal
  `/project/update}` spelling.
- Generated response documentation defaults to 200 for these unannotated
  operations. That is a documentation limitation, not a change to the
  status codes returned by the existing handlers or filter.

## Open questions

- Platform and Security to confirm the probe transport and ingress route policy for documentation; the owner to confirm latency target, peak probe load, usage cost, and on-call/alert settings before ARB.
