# 0007. Edge gateway that defaults to the monolith

- **Status:** Proposed
- **Date:** 2026-12-09
- **Work items:** AB-673, AB-669 (epic)
- **ARB ticket:** TO BE CREATED
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related ADRs:** [0003](0003-identity-based-pilot-access.md), [0004](0004-strangler-fig-microservices-decomposition.md), [0005](0005-app-info-read-only-extraction.md), [0006](0006-health-only-bounded-context-skeletons.md)

## Context

ADR 0004 moves traffic one route at a time behind a gateway that defaults to
the monolith. AppInfo (ADR 0005) is ready to serve `GET /app/info` but has no
operator authentication; the monolith authenticates every caller with a
bearer token and role sets (ADR 0003, `SnowmanAccessFilter`). Opening a route
to a new service must never widen access. Manual ARB triage:
**ARB_REQUIRED** (T1 new deployable gateway; T6 new network entry point and
authorization path; T4 new runtime call from the gateway to the monolith).

## Decision

We will add `gateway-service`, a Spring Cloud Gateway Server MVC application
in the services reactor:

- Every request goes to the monolith unchanged unless an enabled service
  route matches. With all routes disabled the gateway is a pass-through.
- Service routes are configuration only
  (`snowman.gateway.routes.<id>.enabled|path|uri|auth-check-path`). They
  match one literal path and `GET` only; `HEAD`, other methods and
  sub-paths stay on the monolith. AppInfo is the only route defined and is
  off by default (`APP_INFO_ROUTE_ENABLED=false`).
- Before a service route is proxied, the gateway replays the caller's
  `Authorization` header as `GET <auth-check-path>` on the monolith. Only a
  2xx answer proxies the request; a monolith 401, 403 or 406 (authorized,
  but the `Accept` header cannot be met) is relayed verbatim; any other answer, timeout (5 s) or connection failure returns 503. The
  monolith therefore stays the single verifier of identity and roles.
- The gateway strips `Authorization` before calling the service and adds
  `X-Content-Type-Options: nosniff` to service responses to keep header
  parity with the monolith. `X-Correlation-Id` is propagated.
- Rollback is a configuration flip: set the route to `false` and recreate the
  gateway (`docker compose up -d --no-deps gateway`; `restart` keeps the old
  environment). No data, schema or broker change is involved.

## Alternatives considered

| Alternative | Why rejected |
| --- | --- |
| Do nothing; clients call AppInfo directly | Exposes an unauthenticated service and gives no rollback switch. |
| Add bearer verification to each service | Duplicates identity logic and role lists per service before identity is extracted; drift would widen or narrow access. |
| Verify Google ID tokens in the gateway | Second copy of the verifier and role configuration; deferred until identity has its own ADR. |
| Nginx/Envoy edge proxy | Needs an auth subrequest module and new tooling; Spring keeps the gateway in the existing reactor, tests and CI. |

## Architecture

```mermaid
flowchart LR
    caller["Operator client"]
    gateway["gateway-service (Spring Cloud Gateway MVC)"]
    monolith["Snowman monolith (unchanged)"]
    appinfo["app-info-service (no operator auth)"]
    db[("Shared MySQL")]
    mq[["ActiveMQ (unchanged)"]]
    caller -->|"HTTP, bearer token"| gateway
    gateway -->|"all paths (default)"| monolith
    gateway -->|"GET /app/info auth check, caller's token"| monolith
    gateway -->|"GET /app/info when enabled and authorized, no token"| appinfo
    monolith --> db
    monolith --> mq
    appinfo -->|"SELECT-only on app_info"| db
```

## Non-functional requirements

- Availability: the gateway adds one hop to every request; monolith failure
  modes are unchanged. An enabled AppInfo route depends on both the monolith
  (authorization) and AppInfo; either being unavailable fails the request
  closed. Rollback restores the monolith-only path.
- Latency: an enabled route costs one extra monolith call per request.
  Budget and SLOs are TBD before shared rollout.
- RPO/RTO: no persisted state. Route rollback RTO is one gateway recreate;
  a shared-environment target is TBD.
- Peak load and scaling: the gateway is stateless; capacity targets are TBD
  before shared rollout.

## Security & compliance

The gateway does not verify tokens or hold role lists; it never grants access
the monolith would refuse for the same path. Tokens are not logged or sent to
services. Proxied redirects are not followed. The compose stack publishes
ports on loopback only and runs the monolith with the existing test-only
access fixture (`SmokeAccessFixture`), so it must not be used outside a
developer machine or CI. Shared ingress, TLS and identity provider settings
remain governed by ADRs 0001 and 0003. No data classification change.

## Cost

No cloud spend: local Docker and existing GitHub Actions only.

## Operations

Run and roll back locally with `docker compose` as described in the
[roadmap](../migration/microservices-roadmap.md). The gateway logs each route
at startup (`event=gateway_route`) and each denial or failure
(`event=gateway_access`). Actuator health is on management port 8081, not
on the traffic port. Dashboards, alerting and on-call are TBD before any
shared deployment.

## Policy exceptions requested

None.
