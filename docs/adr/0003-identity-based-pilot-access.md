# 0003. Identity-based Snowman pilot access and safe user data

- **Status:** Proposed
- **Date:** 2026-12-01
- **ARB ticket:** TO BE CREATED
- **Authors:** AB-660 migration workstream
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related:** [ADR 0001](0001-private-gcp-synthetic-pilot.md), AB-657, AB-660

## Context

Snowman is a reference app with no known live deployments or REST consumers.
Its Jetty servlet had no access control; the user mapper included credentials
and personal data, and the reporting task attempted to log entire records.
The private GCP pilot must not contain existing account data. This ticket does
not provision or deploy and no project is available to verify ingress.

## Decision

We will require private Cloud Run ingress and IAM invocation plus a separately
verified, environment-audience-bound Google workload ID token at Jetty, authorize
verified subjects as status operators or app administrators, and audit
privileged operations without payloads. We will restrict user responses to ID
and username, log only reporting metadata, and isolate legacy demo seeds.

## Alternatives considered

| Alternative | Why not |
| --- | --- |
| Do nothing | Leaves unauthenticated private access and personal data exposure. |
| IAM invoker only | A single service invoker grant cannot distinguish status probes from administrator mutations. |
| Trust forwarded identity/name headers | A header is not a verified end-user or workload identity at the application boundary. |
| Split admin API into another deployment | Adds process, rollout and networking complexity for a synthetic pilot and changes the proposed monolith topology. |

## Architecture

```mermaid
C4Container
    title AB-660 private pilot request and audit boundaries
    Person(caller, "Approved test runner or operator", "Acts via a scoped service account")
    System_Ext(keys, "Google Accounts", "Published Google ID token certificates")
    System_Boundary(pilot, "Private Cloud Run staging (ADR 0001)") {
        Container(iam, "Cloud Run ingress and IAM", "Internal-only, service-level invoker role")
        Container(jetty, "Snowman Jetty API", "Google Java token verifier and subject allowlists")
        ContainerDb(db, "Cloud SQL MySQL", "Existing pilot design; synthetic data only")
        Container(logs, "Cloud Logging", "Restricted IAM, sanitized audit metadata")
    }
    Rel(caller, iam, "Internal HTTPS, Cloud Run audience token")
    Rel(iam, jetty, "Verified invocation, independent application-audience bearer passed through")
    Rel(jetty, keys, "HTTPS, cached public certificates")
    Rel(jetty, db, "Private MySQL TLS, runtime DB identity")
    Rel(jetty, logs, "Cloud Run stdout/stderr collection; no request payloads")
```

## Non-functional requirements

Availability, latency, recoverability, peak load and scaling targets inherit the
proposed gates in ADR 0001; these are not production SLOs. Warm-path verification
uses cached Google keys; measure cold certificate-fetch latency and recovery in
staging. Missing/expired keys plus failed refresh deny access. No new durable
data, replica state, recovery objective or capacity assumption is introduced.

## Security and compliance

Treat tokens and DB credentials as restricted, synthetic fixture fields as
internal, and verified subject IDs as access-restricted audit metadata. Use
HTTPS, approved private connectivity and encryption, distinct DB identities and
secret references as specified in ADR 0001. Workload access requires verified
issuer, RS256 signature, time and audience plus a configured subject grant;
IAM service and network checks are separate. Room for historic demo seeds is
limited to local disposable DBs. No new residency commitment; GCP region and
policy approval remain dependencies of ADR 0001. No secrets are needed for this
change's application-role configuration, only scoped identity identifiers.

## Cost

No incremental provisioned resource requested. Certificate lookups and log
storage use the pilot egress and log budgets in ADR 0001; measure volumes in
staging, with no claim about incremental billing until owner confirmation.

## Operations

Application, Security and Cloud Platform owners/on-call contacts remain
TBD-owner-confirm. Use the [staging verification runbook](../migration/ab-660-access-verification.md)
to check ingress, app roles, sanitized audit and disabled public invoker. Alert
on sustained auth infrastructure failures and unexpected privileged activity;
thresholds and destinations are owner-confirmed staging gates. Rollback is
revoke invoker grants or take the service offline; never expose the old
data-leaking contract.

## Policy exceptions requested

None for AB-660. Any GCP resource/region exceptions are tracked at the epic
level in ADR 0001, not waived by this decision.

## Architecture review

**ARB ticket: TO BE CREATED.**

ARB triage: ARB_REQUIRED

Triggers:

- T3 External dependency: the pinned Google Java API client validates ID
  tokens against Google's HTTPS certificate endpoint.
- T4 Contract/data boundary: `GET /user/{id}` removes credential and personal
  fields and enforces role checks; demo seeds are isolated from shared databases.
- T6 Authentication boundary: Cloud Run IAM and a new servlet-layer token and
  role policy jointly gate requests; privileged requests have a scrubbed audit.

Not triggered for this ticket: T1, T2, T5, T7 major, T8, T9. The Jetty filter
is in-process; this change adds no infrastructure, datastore, reserved capacity
or cross-team integration beyond ADR 0001. Java source compatibility moves
from 7 to 8 (the SSO library's minimum); the epic separately tracks runtime
modernization to JDK 21.

Required next steps: Security, Data and Platform review; create an ARB ticket,
confirm owners/allowlists and inherited operational gates, and capture staging
evidence before final epic approval. Approval is not implied by integration.
