# 0001. Migrate Snowman from the legacy data center to GCP

- **Status:** Proposed
- **Date:** 2026-11-30
- **ARB ticket:** TO BE CREATED
- **Authors:** Devin (for Abhay Aggarwal)
- **Owning team:** TBD — owner to confirm before ARB
- **Related ADRs:** none
- **Plan:** [GCP migration plan](../migration/gcp-migration-plan.md)

## Context

Snowman (this repo) runs in a legacy data center as an embedded-Jetty fat JAR with a local MySQL 8
database, an ActiveMQ 5.10 broker, an in-process Quartz scheduler, and an outbound REST call to the
DC-hosted client-system. Its build is not reproducible (open dependency ranges, Java 7 target) and
it has no CI. The goal is to run it on GCP with managed services and retire the DC footprint.

ARB triggers: T1 (new deployable service on Cloud Run + Liquibase job), T2 (data store moves to Cloud
SQL), T4 (JMS contract to payroll/invoice moves to Pub/Sub in phase 2), T5 (GCP is not in
`approved-infra.yaml`), T6 (new public ingress, VPC, HA VPN to the DC, new IAM trust via Workload
Identity Federation), T7 (Java 7 to 17, Spring 4 to 6.2, Jetty 12), T8 (payroll/invoice/client-system owners).

## Decision

We will rehost Snowman on Cloud Run (Java 17 container) backed by Cloud SQL for MySQL 8, move data with
Database Migration Service, keep ActiveMQ over HA VPN during a hybrid phase and then replace it with
Pub/Sub adapters behind the existing messaging ports, provision everything with Terraform, and deploy
through GitHub Actions with Workload Identity Federation.

## Alternatives considered

| Alternative | Pros | Cons | Why rejected |
| --- | --- | --- | --- |
| Do nothing | No migration cost | DC exit not met; unreproducible build stays | Goal is DC exit |
| GCE managed instance group (pure lift-and-shift) | Least code change | VM patching, no scale-to-demand, same ops burden | Cloud Run gives the same runtime with far less ops |
| GKE Autopilot | Flexible, sidecars, stateful sets | Cluster ops and cost for one service | Overkill for a single stateless JAR |
| Rewrite to Spring Boot microservices first | Modern stack | Large scope before any move | Move first, modernize in place after |

## Architecture

```mermaid
C4Container
    title Snowman on GCP
    Person(user, "API client")
    System_Boundary(b, "GCP project") {
        Container(lb, "HTTPS Load Balancer", "Cloud LB + Cloud Armor + IAP", "Edge, authn")
        Container(svc, "snowman", "Cloud Run, Java 17, Jetty", "REST API, Quartz reporting job")
        Container(job, "liquibase", "Cloud Run job", "Schema migrations")
        ContainerDb(db, "snowman DB", "Cloud SQL MySQL 8", "Employees, clients, projects, users")
        Container(ps, "Pub/Sub", "phase 2", "payroll, invoice, notification topics")
        Container(sm, "Secret Manager", "", "DC MySQL and DMS replication passwords; broker credentials")
    }
    System_Ext(amq, "ActiveMQ (DC)", "phase 1 broker")
    System_Ext(cs, "client-system (DC)", "Project lookup")
    System_Ext(pay, "Payroll / Invoice systems (DC)", "Consumers")
    Rel(user, lb, "HTTPS / IAP")
    Rel(lb, svc, "HTTPS / serverless NEG")
    Rel(svc, db, "Cloud SQL connector / IAM DB auth")
    Rel(job, db, "Cloud SQL connector / IAM DB auth")
    Rel(svc, sm, "Secret env vars / service account")
    Rel(svc, amq, "OpenWire over HA VPN / broker creds")
    Rel(svc, ps, "gRPC / service account")
    Rel(svc, cs, "HTTPS over HA VPN")
    Rel(amq, pay, "JMS")
```

## Non-functional requirements

| NFR | Target | How met |
| --- | --- | --- |
| Availability SLO | 99.5% (proposed) | Cloud Run regional, Cloud SQL HA |
| p95 latency | TBD — owner to confirm before ARB | Uptime check + latency alert |
| RPO / RTO | RPO 5 min / RTO 1 h (proposed) | Cloud SQL PITR; switch the load balancer's API backend from Cloud Run back to the DC backend during the rollback window |
| Peak load | TBD — owner to confirm before ARB | Cloud Run autoscaling (Quartz clustered JobStore) |
| Scaling model | Horizontal once Quartz uses the clustered JDBC JobStore and `clientFindCache` is disabled | Both land in the cloud-ready ticket, before any scale-out |
| Data retention | Same as DC; 7-day PITR, 30-day backups | Cloud SQL backup policy |

## Security & compliance

- **Data classification:** Internal; `user` table holds credentials and emails (PII).
- **Encryption at rest:** Google-managed keys by default; CMEK if required by policy.
- **Encryption in transit:** TLS at the LB; Cloud SQL connector (TLS); HA VPN (IPsec) to the DC.
- **AuthN / AuthZ:** The API has none today. Cloud Run uses `internal-and-cloud-load-balancing` ingress to block direct public traffic and disables the default `run.app` URL to prevent an internal bypass. Grant `roles/run.invoker` to `allUsers` for the unauthenticated uptime probe and retain the IAP service agent grant. The LB path matcher sends only exact `/health` to the IAP-disabled backend and every other path to the IAP-protected backend. Apply a Cloud Armor rate-limit rule to `/health` on the IAP-disabled backend. IAP group membership is the only gate for `/client` and `/project` for now; `/user` gets per-account authorization by matching the verified IAP assertion's `sub` to `user.iap_subject` and stops returning stored passwords before prod. Least-privilege service accounts.
- **Secrets:** Snowman and the Cloud Run Liquibase job use IAM database auth via the Cloud SQL connector and their own runtime service accounts, not a Cloud SQL password secret. The app's `JDBC_PASSWORD` is empty and the job's `LIQUIBASE_COMMAND_PASSWORD` is unset. Keep database password secrets only for DC MySQL and DMS replication users, and remove plaintext credentials from `application.properties` and `db/liquibase.properties`. Local and Compose MySQL use env-supplied username and password; local Maven Liquibase uses the same `JDBC_USERNAME` and `JDBC_PASSWORD` as the local app, as documented in the README's Database Migration section.
- **Audit logging:** Cloud Audit Logs (admin + data access on Cloud SQL and Secret Manager).
- **Data residency / regions:** `us-central1` proposed; confirm.
- **Policy sections satisfied:** none directly; policy is AWS-only (see exceptions).
- **Threats considered:** public exposure of an unauthenticated API; credential leakage; VPN as lateral path into the DC.

## Cost

| Item | Assumption | Monthly estimate |
| --- | --- | --- |
| Cloud SQL | HA, 2 vCPU / 7.5 GB, 50 GB SSD, per env | TBD (~$250-350) |
| Cloud Run | 1 min instance, always-on CPU | TBD (~$40-70) |
| LB + Cloud Armor | 1 forwarding rule | TBD (~$20-30) |
| HA VPN | 2 tunnels | TBD (~$75) |
| **Total** | staging + prod | TBD — below the $2k/mo threshold expected |

## Operations

- **On-call rotation:** TBD; Devin GCP on-call bot triages Cloud Monitoring alerts in Slack.
- **Runbook:** `docs/migration/cutover-runbook.md` (to be written in the cutover ticket).
- **Dashboards / alarms:** Cloud Monitoring `/health` uptime check, authenticated IAP synthetic read check (with an alert on IAP rejection), SLO burn, error rate, Cloud SQL replication lag.
- **Rollback plan:** Immediately after promoting Cloud SQL, set up DC MySQL as its external replica while application writes stay frozen; unfreeze only after a controlled canary write on Cloud SQL appears on DC MySQL and the Quartz `QRTZ_*` tables exist there. At initial cutover and the start of its rollback window, publish only to ActiveMQ over VPN. Keep ActiveMQ running and payroll, invoice, and notification consumers subscribed to JMS through both rollback windows because the failback build publishes only over JMS. Deploy `MESSAGING_PROVIDER=both` later in phase 2 and keep it through phase 2's rollback window and until the cutover rollback window closes if the windows overlap. ActiveMQ publishes first; failure there fails the call and skips Pub/Sub. A Pub/Sub-only failure is logged without failing the call. After both windows have closed, switch to `MESSAGING_PROVIDER=pubsub`, then complete ticket 10's queue-drain and publisher checks before retiring ActiveMQ. For failback, freeze application writes to Cloud SQL. Deploy a Cloud Run revision with the ticket 2 Quartz startup flag setting the scheduler factory's `autoStartup=false` and move 100% of Cloud Run traffic to it. Keep the LB `/health` route on Cloud Run, now serving the scheduler-off revision, until DC Jetty is running and its `/health` passes from the ops host. After moving traffic, verify zero running instances on every Cloud Run revision with Quartz enabled and no new Cloud Run `reportingSnapshotJob` fires in logs. Any remaining Cloud Run `QRTZ_FIRED_TRIGGERS` rows then belong to dead scheduler instances and do not block failback. Those rows replicate to DC MySQL; on startup, DC Quartz cluster recovery releases the stranded triggers, skipping the lost ticks rather than replaying them (`requestsRecovery=false`). Probe-started instances on the new revision cannot start Quartz, and Quartz locks do not coordinate across the two databases. Then check the DC has applied Cloud SQL's final GTID, turn off DC MySQL `read_only`, and start or restart the DC app (hardened build) with Quartz enabled and `MAINTENANCE_MODE=false`, behind the same LB/IAP via a hybrid NEG. After DC Quartz starts, verify in DC MySQL that any stranded Cloud Run `QRTZ_FIRED_TRIGGERS` rows are gone and verify that the DC scheduler records a new `reportingSnapshotJob` fire. Do not require observing `WAITING`, since DC Quartz can reacquire the trigger immediately. Keep the DC Jetty port restricted to LB/hybrid NEG source ranges over the VPN, with a temporary exception for a designated ops host during the failback window. Limit that exception to the DC app's exact `/health` path; enforce at the DC HTTP layer that the ops host cannot reach other paths or perform API writes. Use the dedicated IAP-protected LB host rule (e.g. `failback-check.<domain>`) routing to the DC backend. Before any failback, verify the hostname's DNS record resolves to the LB and the LB presents a valid managed TLS certificate for it. Verify DC Jetty is running and its `/health` passes from the ops host. Through the verification host, run the DC canary write, verify an IAP-authenticated browser `GET /user/{userId}` for a permitted account, and separately verify a successful service-caller request using a Google-signed OIDC ID token with `iap_programmatic_client_id` as its audience. Only after these checks pass, repoint the LB `/health` route to the IAP-disabled DC hybrid NEG backend service with the same Cloud Armor rate limit, then confirm the public uptime probe reaches the DC backend through the LB before shifting API traffic.
- **Migration / cut-over plan:** see the plan's phases 6-9. Lower the API DNS TTL at least one pre-change TTL before moving DNS. Before cutover, rehearse the hardened ticket 2 DC build in staging. Before deploying it to DC Jetty, apply Liquibase on DC MySQL through `snowman:006-quartz-jobstore`, leaving `iap_subject` pending, and verify DMS replicated the Quartz tables and their `DATABASECHANGELOG` entry to Cloud SQL. Before draining DMS, freeze application writes, set `MAINTENANCE_MODE=true` on DC Jetty (HTTP 503 for every route except exact `/health`), and disable DC Quartz and confirm its jobs have drained. Keep DC Jetty up in maintenance mode with Quartz disabled until the old DNS TTL has elapsed after the switch. Before moving DNS, require every existing caller to authenticate and make a successful call through IAP on staging as specified in ticket 9. On promoted Cloud SQL, verify `cloudsql_iam_authentication=on` before Liquibase or Snowman connects; enable it after promotion if deferred. Confirm both workload IAM database users and their ticket 4 SQL grants (Liquibase migration privileges and app DML). Point the Liquibase job at the promoted instance using its IAM-authenticated connector URL, with no password, then confirm `liquibase status` shows Quartz already applied and lists exactly the expected remaining changesets as pending, including `iap_subject`. Run `liquibase update` and verify with `liquibase status` that those changesets were applied before populating `user.iap_subject` for each owner with that caller's verified IAP `sub` then verify `/user` ownership against the new Cloud Run revision after it connects to promoted Cloud SQL using IAM database auth and before moving DNS.

## Policy exceptions requested

| Rule | Resource | Justification | Compensating control | Expiry |
| --- | --- | --- | --- | --- |
| allowed_services / allowed_regions (AWS-only) | All GCP resources (Cloud Run, Cloud SQL, Pub/Sub, VPC, LB, Secret Manager, Artifact Registry) | Target platform is GCP | Terraform plans reviewed in PR; least-privilege IAM; org policy constraints on the GCP project | Until a GCP section is added to the policy |

## Consequences

- Positive: DC exit, managed DB/backup, reproducible build and CI/CD, IaC.
- Negative / risks: hybrid network dependency on DC consumers; Java/Spring upgrade risk; Quartz must use a clustered JobStore to prevent concurrent execution of a tick across replicas, including overlapping revisions. Set `requestsRecovery=false`: skip a tick lost to worker failure and resume on the next scheduled 5-second tick after failover. A peer cannot distinguish a dead worker from one that lost DB connectivity, so recovery could overlap the original execution.
- Follow-ups: GCP section in `approved-infra.yaml`; Pub/Sub contract with payroll/invoice owners.

## Open questions

- Owning team and on-call.
- Region / residency.
- Latency and peak-load targets.
- Whether payroll/invoice consumers can accept JSON over Pub/Sub.
