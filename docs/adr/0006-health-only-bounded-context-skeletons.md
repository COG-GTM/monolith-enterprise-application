# 0006. Health-only bounded-context skeletons

- **Status:** Proposed
- **Date:** 2026-12-09
- **Work items:** AB-672, AB-669 (epic)
- **ARB ticket:** TO BE CREATED
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related ADR:** [0004](0004-strangler-fig-microservices-decomposition.md)

## Context

ADR 0004 defines the Users, Workforce and Client-Project boundaries. We
need to verify independent build and startup before moving domain logic or
traffic. Manual ARB triage: **ARB_REQUIRED** (T1: three new runnable services).

## Decision

We will build each context as a separate Boot application in the services
reactor. Each image exposes only internal health and probes. Each module
defines its own hexagonal package boundaries and tests that its Java code
does not depend on the monolith or another service implementation. Table
ownership remains a future boundary; the monolith retains all reads, writes,
migrations and sends.

## Alternatives considered

| Alternative | Why rejected |
| --- | --- |
| Do nothing until the first domain extraction | Defers validating builds, container startup, and boundaries until the first data or traffic change. |
| Build all context skeletons into one deployable | Does not demonstrate that each context can release or stop independently. |

## Architecture

```mermaid
C4Container
    Person(runner, "Developer / CI runner")
    System_Boundary(snowman, "Snowman scaffold") {
        Container(user, "User service", "Spring Boot / JDK 21", "Health only; proposed ownership: user")
        Container(workforce, "Workforce service", "Spring Boot / JDK 21", "Health only; proposed ownership: employee, employee_role, employee_project")
        Container(client, "Client-Project service", "Spring Boot / JDK 21", "Health only; proposed ownership: client, project")
    }
    Rel(runner, user, "Probes health", "HTTP / local loopback, no authentication")
    Rel(runner, workforce, "Probes health", "HTTP / local loopback, no authentication")
    Rel(runner, client, "Probes health", "HTTP / local loopback, no authentication")
```

All three use the existing parent and commons library at build time, with
no runtime service-to-service, database or broker connections. No gateway
route is registered.

## Non-functional requirements

- Availability and latency: no monolith regression; no user-facing SLO or
  latency budget for unrouted skeletons. CI checks startup and HTTP probes.
- RPO/RTO: no persisted state or traffic to recover; stop the affected
  container or revert the scaffold without touching the monolith.
- Peak load and scaling: local/CI probes only; no shared rollout or capacity
  targets. Each image can run independently.

## Security & compliance

Only a health status is returned; no business or credential data is read or
stored. No change to classification, retention, residency, or encryption at
rest. Unauthenticated HTTP is used only for local/CI probes published on
loopback. Shared ingress, transport encryption and access are out of scope,
subject to ADRs [0001](0001-private-gcp-synthetic-pilot.md) and
[0003](0003-identity-based-pilot-access.md). No runtime secrets are needed;
the shared correlation and structured logging conventions apply.

## Cost

No incremental cloud spend: existing CI and local Docker only. Shared rollout
cost is TBD before any deployment is proposed.

## Operations

Use the [roadmap](../migration/microservices-roadmap.md) and each module's
README to build and probe the containers. No shared environment, dashboards
or paging changes. On-call rotation, alert thresholds and capacity targets
are TBD before shared rollout. Roll back by stopping the skeletons or
reverting this change; existing traffic and data paths are untouched.

## Policy exceptions requested

None.
