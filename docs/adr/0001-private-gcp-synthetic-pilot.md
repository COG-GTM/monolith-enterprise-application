# 0001. Private Google Cloud synthetic pilot for Snowman

- **Status:** Proposed
- **Date:** 2026-11-30
- **ARB ticket:** TO BE CREATED
- **Authors:** AB-658 migration workstream
- **Owning team:** Snowman application owner — TBD-owner-confirm
- **Related ADRs:** None on the baseline branch; epic AB-657

## Context

Snowman is a reference Java monolith with Jetty, three database access paths,
JMS producers, an incomplete Client System adapter and an in-process Quartz job.
No live deployment, real consumers or traffic are established by discovery.
No GCP project or credentials are available. See the
[source inventory](../migration/ab-658-baseline-inventory.md) for baseline gaps.

ARB triggers: T1, T2, T3, T4, T5, T6, T7, T8 (see Architecture review).

## Decision

We will package one JDK 21 monolith image and promote its digest through private
staging and synthetic pilot. We will use Cloud Run for the API and first validate
instance-based Cloud Run for a separate, single-active Quartz role. We will use
private Cloud SQL for MySQL 8.0, preserve ActiveMQ Classic/OpenWire, and use
private protocol-compatible substitutes until real downstream owners and
environments are identified and approved. No production cutover is in scope.

## Alternatives considered

| Alternative | Pros | Cons | Why rejected |
| --- | --- | --- | --- |
| Do nothing | No new cost or permission boundary | No parity, recovery or migration evidence | Does not meet AB-657 |
| Cloud Run (selected, subject to gates) | Managed revisions, on-demand API and same digest for API/worker | Restarts and revision overlap; worker needs always-allocated CPU, listener and durable coordination | Preferred, but a single steady replica alone is not sufficient |
| GKE Autopilot | Separate workloads, rollout controls and private broker with persistent volumes | More cluster, manifest and on-call overhead; worker still needs a lease | Worker fallback if Cloud Run misses cadence/recovery gates |
| Compute Engine lift-and-shift | Closest to traditional always-on JVM, predictable process lifetime | Guest patching, capacity, HA and failover ownership | Not preferred for API/worker; candidate for isolated broker only with approval |

## Architecture

```mermaid
C4Container
    title Snowman private GCP pilot — context and containers
    Person(caller, "Pilot operator or test runner", "Approved private principal")
    System_Ext(ci, "GitHub Actions", "Build, test and scan one digest")
    System_Ext(client, "Client System contract stub", "Real endpoint and owner unknown")
    System_Ext(consumers, "Payroll, invoice and notification test consumers", "No production subscriptions")
    System_Boundary(pilot, "Private GCP pilot project and VPC") {
        Container(reg, "Artifact Registry", "OCI", "Scanned digest")
        Container(api, "Jetty API", "Cloud Run", "No scheduler; local client cache")
        Container(worker, "Quartz role", "Cloud Run instance-based", "Single lock holder and private listener")
        Container(migrate, "Migration runner", "Cloud Run job", "Explicit Liquibase step")
        ContainerDb(sql, "Cloud SQL", "Private MySQL 8.0", "Synthetic data and lease state")
        Container(broker, "Isolated broker", "ActiveMQ Classic", "Pilot queues and topic")
        Container(secrets, "Secret Manager and Cloud KMS", "IAM", "Secrets and encryption keys")
        Container(obs, "Cloud Logging and Monitoring", "IAM", "Redacted telemetry and audit")
    }
    Rel(ci, reg, "HTTPS / short-lived workload identity")
    Rel(reg, api, "Pull by digest / IAM")
    Rel(reg, worker, "Pull by digest / IAM")
    Rel(reg, migrate, "Pull by digest / IAM")
    Rel(caller, api, "Internal HTTPS / IAM ID token")
    Rel(api, sql, "MySQL TLS / scoped DB identity")
    Rel(worker, sql, "MySQL TLS / scoped DB identity")
    Rel(migrate, sql, "MySQL TLS / migration identity")
    Rel(api, broker, "OpenWire TLS / producer ACL")
    Rel(broker, consumers, "OpenWire TLS / consumer ACL")
    Rel(api, client, "Private HTTPS / service identity")
    Rel(api, secrets, "HTTPS / per-service IAM")
    Rel(worker, secrets, "HTTPS / per-service IAM")
    Rel(migrate, secrets, "HTTPS / migration IAM")
    Rel(api, obs, "Redacted telemetry / IAM")
    Rel(worker, obs, "Trigger and lease metrics / IAM")
    Rel(migrate, obs, "Migration status / IAM")
```

```mermaid
flowchart LR
    R[Authenticated private request] --> A[Jetty API]
    A -->|client by ID| C[Instance-local client cache]
    A -->|user JdbcTemplate and app info raw SQL| D[(Private Cloud SQL)]
    C -->|cache miss through Hibernate| D
    A -->|employee and project Hibernate| D
    A -.->|conditional projects GET| X[Client System stub]
    A -.->|JMS adapters when explicitly invoked| B[Isolated ActiveMQ]
    B -->|two queues and one topic| E[Contract test consumers]
    Q[Single-active Quartz role] -->|lease, fencing token and tick key| D
    L[Explicit Liquibase release step] -->|schema and synthetic seeds| D
    A -->|redacted| O[Telemetry]
    Q -->|ticks, lease losses and lag| O
```

The API has internal-only ingress, no anonymous invoker and private VPC egress.
Start at one instance while testing cache staleness across revisions; prove a
bound or bypass the cache before scale-out. Prefer an approved existing private
broker if one is identified. Otherwise, propose a pilot-only dedicated ActiveMQ
Classic VM with private address, TLS, persistent disk backups and no public
admin console, subject to an explicit exception. No single broker is production HA.

Disable Quartz in the API. Use a separate worker with 1 min/max steady replica,
instance-based CPU and an internal listener. Revisions can overlap: acquire and
renew a DB lease with server time and monotonic fencing tokens, stop on lease
loss and fence stale writers; key durable effects by logical tick to deduplicate.
On restart, resume after lease expiry; record missed ticks instead of replaying
unless the owner confirms a catch-up contract. The source trigger interval is
5 s (1 s initial delay); the business requirement and snapshot output are
**TBD-owner-confirm**. Log trigger attempts separately from successful effects.

## Non-functional requirements

**Proposed synthetic pilot gates, not agreed production or customer SLOs.**
The application, data and platform owners must sign off before shared acceptance.

| NFR | Proposed target | How met / measured |
| --- | --- | --- |
| Availability SLO | ≥99.5% successful eligible probes over 24 h | Authenticated `GET /health` must return HTTP 200 and JSON `status: "UP"`; it queries SQL on every call. Record auth/token and runner failures separately from application failures; exclude intentional negatives. `/app/info` uses a startup cache and does not measure SQL availability. |
| p95 latency | ≤500 ms warm supported local-data reads at 5 req/s for 10 min | In-region runner, cold starts reported separately |
| RPO / RTO | ≤5 min committed synthetic SQL data loss; ≤30 min to regain API and integration function | Isolated MySQL PITR restore and timestamped marker reconciliation; JMS data RPO TBD by consumers |
| Downtime | ≤5 min consecutive application failures per transition | One authenticated `/health` probe/second using the same success criteria before and during rollout and rollback; count only failures attributed to the application |
| Quartz | If cadence confirmed, ≥99% of healthy intervals within 4–6 s over 10 min, no duplicate durable effects, resume within 30 s after restart/rollout | Terminate worker, expire lease, run overlapping revisions; use GKE worker if Cloud Run misses gate |
| Peak load | 5 req/s sustained, 10 req/s burst, ≤1 GiB synthetic data | Planning assumptions, not discovered demand; record CPU, RSS and connections |
| Scaling model | API 0–2 instances, 1 vCPU/1 GiB, concurrency 8, max 1 until cache gate; worker 1 vCPU/512 MiB | Pool ≤10 SQL connections/API instance and ≤5/worker; reserve headroom for migrations/ops |
| Data retention | Seven-day PITR and 30-day application telemetry | Owners confirm retention, expiration and restore windows |

Additional gates: parity for supported routes and all three DB paths or signed
baseline exclusions; tested JMS send/receive for both queues and topic; Client
System stub validates interpolated ID, success and faults; zero unintended
anonymous invocations or sensitive user fields in evidence.

**Approved parity exception:** Remove `password` and other sensitive user
fields (such as email and names) from REST responses. Require their absence
in successful candidate responses and compare the remaining supported fields
with the baseline. This response-shape exception does not grant ARB approval.

## Security & compliance

- **Data classification:** Internal synthetic-only pilot. Real names/email
  would be personal data; passwords and DB/signing credentials are Restricted.
  Do not import them. Remove user secret fields from REST and redact logs first.
- **Encryption at rest:** Regional CMEKs for supported SQL, backups, broker
  disk, artifacts and secrets; key references and ownership TBD.
- **Encryption in transit:** HTTPS for API/Client System; private network plus
  TLS for Cloud SQL and ActiveMQ. No shared plaintext broker traffic.
- **AuthN / AuthZ:** No anonymous invoker; scoped Cloud Run identities, DB roles
  and broker producer/consumer ACLs, short-lived CI federation and separate
  Liquibase identity. Restrict management operations.
- **Secrets:** Version and rotate scoped Secret Manager references; no baked
  shared credentials. Remove hardcoded raw JDBC credentials and localhost.
- **Audit logging:** Record invocations/identity, deployment digest, secret/IAM
  changes, migration and lease state; scrub business payloads.
- **Data residency / regions:** Propose us-central1 for compute, data, backups
  and regional logging. The available policy approves no GCP region; explicitly
  pending ARB/residency confirmation.
- **Policy sections satisfied:** Design intends private DB, least privilege,
  encryption and bounded log retention. Available allowlists are AWS-only;
  no GCP compliance claim or IaC in this ticket.
- **Threats considered:** Anonymous access, credential disclosure, public
  broker admin exposure, unsafe ObjectMessage deserialization, unexpected
  egress, cache divergence and split-brain scheduler. Bind isolated identities
  and authorize only trusted DTOs on consumers.
- **Pre-existing dependency risk:** The app and local JMS probe use
  `activemq-client:5.10.0` (CVE-2023-46604). The probe connects only to the
  disposable local broker started by the harness. Upgrade and verify the
  client before shared staging; do not use the local probe against it.
  **2026-12-01 — superseded by AB-659 for the packaged app:** it pins
  `activemq-client:6.2.10` and exercises OpenWire against a disposable
  broker. The historical AB-658 harness still uses 5.10.0 and remains local-only.

## Cost

Indicative USD/month, 730 h/month, one low-traffic pilot, no HA, no reserved
capacity and no material cross-region egress. Platform must verify rates/quotas.

| Item | Assumption | Monthly estimate |
| --- | --- | --- |
| Cloud Run API | 20 compute-hours equivalent at ~$0.10/h | $2 |
| Cloud Run worker | 730 h × (1 vCPU × ~$0.065/h + 0.5 GiB × ~$0.007/h) | $50 |
| Cloud SQL | 1 vCPU/3.75 GiB at ~$0.07/h; 20 GiB disk/backups ~$9 | $60 |
| Broker | Shared-core VM at ~$0.025/h plus $7 disk/backups | $25 |
| Registry, logging, secrets, jobs and networking | Low-volume cost allowance | $25 |
| **Total** | Before temporary restore/staging overlap | **~$162** |

## Operations

- **On-call rotation:** Propose application duty for API/worker and Cloud
  Platform duty for networking, SQL and broker infrastructure. Names/support
  hours and downstream on-calls are TBD-owner-confirm.
- **Environments:** Local → private staging → separate private synthetic pilot.
  Staging and pilot use separate networks, identities and fixtures.
- **Cloud SQL prerequisite:** Hibernate implicitly maps `Client` while
  Liquibase creates `client`. The local baseline depends on
  `lower_case_table_names=1`. Set that flag at creation for every Snowman
  Cloud SQL MySQL instance, including staging, pilot and restore targets,
  and verify it before connecting workloads. Alternatively, correct the
  mapping and verify schema validation on case-sensitive MySQL first.
  **2026-12-01 — superseded by AB-659 for the packaged app:** its Hibernate
  mappings match the lowercase changelog tables and were verified on
  case-sensitive MySQL. `lower_case_table_names=1` remains a baseline
  requirement, not an AB-659 deployment prerequisite.
- **Runbook:** [Baseline and staging procedure](../migration/ab-658-baseline-inventory.md#staging-procedure-not-executed-requires-gcp-project).
- **Dashboards / alarms:** Auth denials, latency/errors, SQL connections and
  backup age, broker backlog or rejects, missed/duplicate Quartz ticks and lease
  loss. Alert before exceeding the recovery budget.
- **Release owner:** Proposed Snowman release lead, TBD-owner-confirm; signs
  parity and promotes digest after Platform readiness and data-owner DB approval.
- **Rollback plan:** Proposed Cloud Platform duty lead, TBD-owner-confirm,
  executes rollback; release lead declares go/no-go and data owner signs
  reconciliation. Fence the new worker and pause affected API traffic. If
  the schema is incompatible with the prior digest, roll back the schema or
  restore SQL to an isolated instance first; verify schema compatibility and
  reconcile data before reactivating either workload. Then route API traffic
  back to the prior approved digest. Confirm the outgoing worker is stopped
  and no active lease holder remains. Start the rollback worker, then
  verify it acquired the lease and is the sole active holder. Verify the
  private API and integration contracts.
- **Migration / cut-over plan:** Explicit Liquibase step and snapshot checkpoint
  before promotion. Rehearse cutover/rollback with synthetic requests only.
  **No live cutover, real data, consumer switch or legacy retirement.**
- **Dependencies:** JDK 21/config modernization, immutable promotion pipeline,
  approved region and policy, private SQL/restore, approved broker and Client
  System stubs, security remediation and named owners.

## Policy exceptions requested

| Rule | Resource | Justification | Compensating control | Expiry |
| --- | --- | --- | --- | --- |
| Service, region and Terraform allowlists | Proposed us-central1; Cloud Run, SQL, Artifact Registry, Secret Manager/KMS, Logging/Monitoring, IAM/VPC; Compute Engine and broker disk if required | Enterprise fallback policy lists only AWS resource types/prefixes and regions | No apply until approval; private access, synthetic data, owner/cost/retention tags and audited least privilege | TBD by ARB, pilot only |

## Consequences

- Positive: Managed API releases, measurable recovery and no live data or
  consumer risk during the pilot.
- Negative / risks: Extra worker/lease logic, legacy JMS and cache gaps,
  single-zone pilot dependencies and unresolved GCP policy/ownership.
- Follow-ups: Obtain approvals, confirm cadence/output and run staging, restore
  and rollback gates on the approved digest.

## Open questions

- Who owns the app, release, rollback, platform and downstream contracts?
- Is 5 s required, and should missed ticks be recovered? What is a successful snapshot?
- Confirm region, private broker, approved SLO/RPO/RTO/downtime, retention, peak
  capacity and estimated costs.
- Does any live deployment exist outside repository evidence? If yes, reopen
  scope and obtain a signed migration decision before considering real cutover.

## Architecture review

**Disposition: Pending. ARB ticket: TO BE CREATED. No approval granted.**

**ARB triage: ARB_REQUIRED** for the epic proposal (manual evaluation:
T1, T2, T3, T4, T5, T6, T7, T8). AB-658
itself does not provision resources or change production code.

| Trigger | Result and evidence |
| --- | --- |
| T1 | Yes — separately deployable scheduler and migration job |
| T2 | Yes — Cloud SQL and durable scheduling state |
| T3 | Yes — managed GCP provider/services new to the app |
| T4 | Yes — removing password and sensitive personal fields changes the user REST response contract; approved parity exception. JMS contracts are otherwise held to baseline parity. |
| T5 | Yes — GCP region/resources not on the available allowlist |
| T6 | Yes — private ingress/egress, CI federation and service identities |
| T7 | Yes — JDK 21 modernization planned from the JDK 8-era runtime |
| T8 | Yes — application, Cloud Platform and integration ownership boundaries |
| T9 | No — ~$162/month and no reserved capacity |

**Next steps:** Data, Security and Platform review; name owners, approve
targets and resolve policy exceptions. Reference the ARB ticket before merging
the final epic PR to master.
