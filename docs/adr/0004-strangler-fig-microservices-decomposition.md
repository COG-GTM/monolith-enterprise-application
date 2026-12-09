# 0004. Strangler-fig microservices decomposition

- **Status:** Proposed
- **Date:** 2026-12-09
- **ARB ticket:** TO BE CREATED
- **Work items:** AB-669 (epic), AB-670 (foundation)
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related ADRs:** [0001](0001-private-gcp-synthetic-pilot.md), [0002](0002-jdk21-container-build.md), [0003](0003-identity-based-pilot-access.md)

## Context

Snowman is an employee-management monolith with a shared MySQL schema, an
existing ActiveMQ broker and a scheduled reporting job. We want to prove that
a single slice can be extracted and rolled back without changing the behavior
of remaining routes. The JDK 21 monolith build, its migrations, the broker
contracts and the deployment model remain unchanged. No database split, cloud
rollout or credential migration is part of this epic.

Manual ARB triage: **ARB_REQUIRED**. AB-670 introduces Spring Boot 3 (T7) and a
shared service platform (T8); the epic also proposes new deployable services
and an edge gateway (T1). T1 does not apply to the AB-670 library on its own.

## Decision

We will use a strangler fig: keep the monolith as the default backend, add
independently buildable services under a separate Maven reactor, and opt in
one gateway route at a time only after contract parity and rollback are proven.
AppInfo is the first read-only slice. Logical table ownership sets the future
write boundaries without changing physical storage or write authority during
scaffolding.

## Alternatives considered

| Alternative | Benefit | Why rejected |
| --- | --- | --- |
| Do nothing | No new runtime or maintenance burden | Does not validate independent delivery or a reversible migration. |
| Rebuild and switch all routes at once | Removes coexistence once complete | Too many behavior and data changes to attribute a fault or roll back safely. |
| Split schemas before starting | Stronger isolation | Requires resolving data relationships, migrations and write ownership before proving any route can move. |

## Architecture

AB-670 creates the independent Maven reactor and shared library only. The
diagram shows the later local target; dashed links indicate opt-in or future
paths. No new production ingress or identity flows are authorized by this ADR.

```mermaid
flowchart LR
    Caller -->|"Local HTTP; shared rollout subject to ADR 0003"| Gateway
    Gateway -->|"Local HTTP; default"| Monolith
    Gateway -. "Local HTTP; AppInfo route opt-in" .-> AppInfo
    Monolith -->|"JDBC; existing runtime DB identity"| MySQL[(Existing MySQL)]
    AppInfo -->|"JDBC; read-only access to app_info"| MySQL
    Monolith -->|"JMS/OpenWire; existing destinations and access policy"| ActiveMQ
    subgraph "No traffic or domain writes in this epic"
        Users
        Workforce
        ClientProject["Client-Project"]
    end
    Reporting["Reporting read-model worker (later)"]
    Commons["Boot parent + service-commons (build dependency)"]
    Commons --- AppInfo
    Commons --- Users
    Commons --- Workforce
    Commons --- ClientProject
```

### Bounded contexts and table ownership

Ownership below is the proposed authority after extraction, not a grant to
change the current schema or write path. The monolith remains responsible for
the shared schema during this epic.

| Context | Owned tables | Boundary and adapters |
| --- | --- | --- |
| AppInfo | `app_info` | Application/version metadata; first read-only slice. |
| Users | `user` | User records; credentials remain in the monolith for this epic. |
| Workforce | `employee`, `employee_role`, `employee_project` | Employee roles and assignments; future owner of the payroll adapter. Assignment project IDs refer to Client-Project; Workforce owns the assignment, not the project. |
| Client-Project | `client`, `project` | Client and project lifecycle; future owner of the invoice adapter. The `project.client_id → client.id` foreign key (with cascade delete) keeps the two tables together. |
| Reporting | None in this epic | Later read-model worker, built from explicit source contracts. It does not own or write domain tables. The existing Quartz job stays in the monolith. |

No service may write another context's tables or depend on another service's
Java implementation. Payroll and invoice sends remain in the monolith until
a separate adapter cutover is approved; do not run duplicate senders.

## Non-functional requirements

| NFR | Target and validation |
| --- | --- |
| Availability SLO | No regression to the monolith. Service-specific SLOs TBD before shared rollout; route only after health and contract checks are green. |
| p95 latency | Measure the monolith-vs-gateway and AppInfo route under the same workload; acceptable budget TBD before shared rollout. |
| RPO / RTO | No new write path or data store in this epic. Rehearse route rollback without restore or schema rollback; future targets TBD with the owners. |
| Peak load and scaling | Local synthetic tests only; peak traffic targets, replica counts and capacity limits TBD with the owners. |
| Data retention | No extra persistent copy in this epic; any future reporting retention needs approval. |

## Security & compliance

- **Data classification and residency:** Use synthetic data only for this
  scaffold. AppInfo contains version metadata. Users holds credential fields
  and personal data, and Workforce and Client-Project may contain employee
  and customer data outside the synthetic environment; do not move or expose
  these data in this epic. Residency and retention decisions are unchanged.
- **Encryption and access:** No cloud storage or network changes. Any future
  shared environment must meet the private access and transport requirements
  in ADRs 0001 and 0003 and use least-privilege database identities. AppInfo
  runtime access is read-only. Do not expose actuator endpoints through the
  public route table or treat correlation IDs as identity.
- **Secrets and audit:** No credentials in source, fixtures, images, HTTP
  errors or logs. Supply secrets only via the environment's approved mechanism.
  Use structured logs and correlation IDs to link requests and record
  route changes; log neither credential data nor response bodies.
- **Policy:** No new infrastructure, data residency decision or policy
  exception is requested. Shared ingress, identity and retention approval
  remains outside this epic.

## Cost

No incremental cloud cost is incurred by this repository-only scaffold.
Local developer containers and existing CI runners are used. Deployment
costs, including traffic and resource assumptions, are TBD before shared
rollout; there is no spend approval in this ADR.

## Operations

- **Ownership and on-call:** The Snowman application owner coordinates
  release and rollback; domain, Platform and on-call owners must be named
  before any shared rollout.
- **Runbook:** [Microservices roadmap](../migration/microservices-roadmap.md).
  Compare HTTP status, payload contract, latency and error rate with the
  monolith and use actuator readiness and correlated logs to investigate.
  Alert thresholds and dashboard ownership are TBD before shared rollout.
- **Sequencing:** AB-670 lands the build platform. AB-671 proves the AppInfo
  read contract against the monolith and containerizes it. AB-672 adds
  unrouted, health-only service skeletons. AB-673 adds the default-to-monolith
  gateway, local Compose and route smoke tests. Reporting and all write paths
  are deferred.
- **Rollback:** Remove or disable the explicit AppInfo route and restore the
  default monolith route. Verify the affected path and a control monolith
  route, then stop the new service if necessary. The monolith still reads
  the same source of truth, so no dual writes, restoration or schema reversal
  are needed for AppInfo rollback. Do not cut over a writer until rollback
  and data compatibility have a separately reviewed plan.

## Policy exceptions requested

None.

## Consequences

- Each slice can be built, tested and deployed independently while preserving
  the default monolith route.
- The shared database and existing broker retain runtime coupling. Per-route
  parity tests and consistent observability are required while both backends
  exist.
- Future write cutovers, cross-context contracts and a Reporting read model
  require explicit design and owner sign-off.

## Open questions

- Confirm service owners, on-call rotation and rollout thresholds before ARB
  approval of shared deployment.
- Settle the AppInfo parity fixture and schema-change coordination in AB-671;
  do not let an AppInfo migration race the monolith's Liquibase migration.
- Select Reporting's supported source contracts and retention before designing
  its read model.
