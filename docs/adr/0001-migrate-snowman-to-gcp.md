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
        Container(sm, "Secret Manager", "", "DC MySQL, DMS forward and Cloud SQL reverse-replication passwords; broker credentials")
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
| Scaling model | Horizontal once Quartz uses the clustered JDBC JobStore and `clientFindCache` is registered as a no-op cache that stores no entries | Both land in the cloud-ready ticket, before any scale-out. With Quartz enabled, allocate CPU outside requests and keep at least one minimum instance. |
| Data retention | Same as DC; 7-day PITR, 30-day backups | Cloud SQL backup policy |

## Security & compliance

- **Data classification:** Internal; `user` table holds credentials and emails (PII).
- **Encryption at rest:** Google-managed keys by default; CMEK if required by policy.
- **Encryption in transit:** TLS at the LB; Cloud SQL connector (TLS); HA VPN (IPsec) to the DC.
- **AuthN / AuthZ:** The API has none today. Cloud Run uses `internal-and-cloud-load-balancing` ingress to block direct public traffic and disables the default `run.app` URL to prevent an internal bypass. Grant `roles/run.invoker` to `allUsers` for the unauthenticated uptime probe and retain the IAP service agent grant. Only exact `/health` on the primary API hostname uses an IAP-disabled backend; API traffic uses IAP-protected backends. Apply a Cloud Armor rate-limit rule to `/health` on the IAP-disabled backend. IAP group membership is the only gate for `/client` and `/project` for now; `/user` gets per-account authorization by matching the verified IAP assertion's `sub` to `user.iap_subject` and stops returning stored passwords before prod. Use `iap_access_members` for ordinary callers on the Cloud Run API and `google_compute_backend_service.dc_api`; use `dc_verification_iap_members` for designated operators and test callers on `google_compute_backend_service.dc_verification`. Grant `roles/iap.httpsResourceAccessor` separately on each backend. The dedicated `iap_synthetic_probe_service_account_email` has exact `/app/info` IAP grants on the Cloud Run API, DC verification, and DC API backends; the separate DC API grant (`google_iap_web_backend_service_iam_member.dc_api_synthetic_probe`) is provisioned before cutover, even when `dc_failback.route_api = false`. Set Cloud Run `IAP_AUDIENCE` from `iap_audience`; set DC `IAP_AUDIENCE` from `dc_app_iap_audience` and record that value in `dc_failback.configured_iap_audience`. The DC output is a comma-separated allowlist of the distinct Cloud Run API, DC verification, and DC API assertion audiences, in that order. Google-signed service-caller ID tokens use the shared `iap_programmatic_client_id` OAuth audience on all three backends, not a backend assertion audience. Use `dc_verification_endpoint` for the separate verification hostname's DNS A record and managed TLS certificate. For the DC API, verification, and health backends, set backend TLS SNI and the required certificate DNS SAN to `dc_failback.verification_domain` and validate the DC certificate chain against public roots via `google_network_security_backend_authentication_config.dc_verification`. Least-privilege service accounts.
- **Secrets:** Snowman and the Cloud Run Liquibase job use IAM database auth via the Cloud SQL connector and their own runtime service accounts, not a Cloud SQL password secret. The app's `JDBC_PASSWORD` is empty and the job's `LIQUIBASE_COMMAND_PASSWORD` is unset. Keep database password secrets only for DC MySQL accounts, DMS forward replication, and the Cloud SQL built-in reverse-replication account, and remove plaintext credentials from `application.properties` and `db/liquibase.properties`. Local and Compose MySQL use env-supplied username and password; local Maven Liquibase uses the same `JDBC_USERNAME` and `JDBC_PASSWORD` as the local app, as documented in the README's Database Migration section.
- **Audit logging:** Cloud Audit Logs (admin + data access on Cloud SQL and Secret Manager).
- **Data residency / regions:** `us-central1` proposed; confirm.
- **Policy sections satisfied:** none directly; policy is AWS-only (see exceptions).
- **Threats considered:** public exposure of an unauthenticated API; credential leakage; VPN as lateral path into the DC.

## Cost

| Item | Assumption | Monthly estimate |
| --- | --- | --- |
| Cloud SQL | HA, 2 vCPU / 7.5 GB, 50 GB SSD, per env | TBD (~$250-350) |
| Cloud Run | 1 minimum instance with always-allocated CPU for Quartz; includes idle-time billing | TBD (~$40-70) |
| LB + Cloud Armor | 1 forwarding rule | TBD (~$20-30) |
| HA VPN | 2 tunnels | TBD (~$75) |
| **Total** | staging + prod | TBD — below the $2k/mo threshold expected |

## Operations

- **On-call rotation:** TBD; Devin GCP on-call bot triages Cloud Monitoring alerts in Slack.
- **Runbook:** `docs/migration/cutover-runbook.md` (to be written in the cutover ticket).
- **Dashboards / alarms:** Cloud Monitoring `/health` uptime check, authenticated IAP synthetic read check (with an alert on IAP rejection), SLO burn, error rate, Cloud SQL replication lag. The dedicated paging probe uses exact `GET /app/info` on the primary hostname; probe DC on the separate verification hostname before switching API traffic, not on the Cloud Run maintenance revision. Once `dc_failback.route_api = true`, the paging probe can call that same exact method and path on the primary hostname via the DC API backend, where Cloud Armor denies non-GET methods on `/app/info`. `google_monitoring_alert_policy.app_backend_5xx` watches only the Cloud Run API backend and is unchanged by routing. `google_monitoring_alert_policy.dc_api_backend_5xx` is a separate policy that watches the DC API 5xx ratio while `dc_failback.route_api = true`.
- **Rollback plan:** Immediately after promoting Cloud SQL, verify or provision the built-in reverse-replication account with `REPLICATION SLAVE` and `REPLICATION CLIENT`. After promotion and before starting the reverse stream, verify that `require_cloud_sql_connector = false` and repeat the verified TLS connection check. If a mode change is needed after promotion, budget for the restart in the write freeze and use a separate, planned database-only Terraform apply. Wait for recovery and check IAM-authenticated connector connectivity and verified replica TLS before starting replication. Set up DC MySQL as its external replica using the account's Secret Manager password as DC's `SOURCE_PASSWORD`. For the DC replica, use the verified private DNS name as `SOURCE_HOST`, `SOURCE_SSL=1`, `SOURCE_SSL_CA` pointing to the installed server CA PEM, `SOURCE_SSL_VERIFY_SERVER_CERT=1`, and the dedicated client certificate and key (`SOURCE_SSL_CERT` and `SOURCE_SSL_KEY`). Stop if server verification fails. Keep writes frozen until a controlled canary write on Cloud SQL appears on DC MySQL and the Quartz `QRTZ_*` tables exist there. If the cutover rollback window closes without failback, remove the reverse-replication channel and restore connector enforcement in the same separate database-only restart procedure; schedule this outside the cutover write freeze and verify app connector connectivity after recovery. At initial cutover and the start of its rollback window, publish only to ActiveMQ over VPN. Keep ActiveMQ running and payroll, invoice, and notification consumers subscribed to JMS through both rollback windows because the failback build publishes only over JMS. Deploy `MESSAGING_PROVIDER=both` later in phase 2 and keep it through phase 2's rollback window and until the cutover rollback window closes if the windows overlap. ActiveMQ publishes first; failure there fails the call and skips Pub/Sub. A Pub/Sub-only failure is logged without failing the call. After both windows have closed, switch to `MESSAGING_PROVIDER=pubsub`, then complete ticket 10's queue-drain and publisher checks before retiring ActiveMQ. In the staging failback rehearsal, set `dc_failback.route_api = true` and confirm that the paging probe's exact `GET /app/info` on the primary hostname returns HTTP 200 from the DC API backend; then revert staging to `dc_failback.route_api = false`. For failback: Before freezing writes, confirm that the dedicated probe's exact `/app/info` IAP grants are applied and that `iap_programmatic_client_id` is registered on all three IAP backends, including DC API, without enabling DC API routing. Do not freeze writes if any prerequisite is missing. For a planned failback, start a time-bounded Cloud Monitoring snooze only for `google_monitoring_alert_policy.app_backend_5xx` as Cloud Run enters maintenance to avoid paging on the expected HTTP 503s. Keep `/health` uptime paging active throughout and leave the separate DC API 5xx policy unsnoozed when routing enables it. Deploy a Cloud Run revision with `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false`, then move 100% of Cloud Run traffic to it. This temporarily blocks API requests, including writes, with HTTP 503 while `/health` stays available. Leave the LB routes on Cloud Run for now. Remove traffic and tagged URLs from every older Cloud Run revision so none can bypass maintenance, wait for in-flight requests and writes to finish, verify older revisions have zero running instances, and confirm there are no new Cloud Run `reportingSnapshotJob` fires in logs. Pause production Liquibase executions against Cloud SQL, including CI and manual runs, and confirm any in-flight executions have finished before recording the final GTID. Keep the production Cloud Run Liquibase job disabled while DC is authoritative; run any subsequent production migrations against DC MySQL only. Wait for reverse replication to catch up: DC `gtid_executed` must contain Cloud SQL's final GTID. Any stranded Cloud Run `QRTZ_FIRED_TRIGGERS` rows belong to dead schedulers and replicate to DC MySQL; they do not block failback. Once the final GTID has been applied, stop and remove the reverse-replication channel from Cloud SQL on DC MySQL (`STOP REPLICA; RESET REPLICA ALL`). Only then set DC MySQL `read_only=OFF` and start or restart the hardened DC app with `MAINTENANCE_MODE=false`, `QUARTZ_ENABLED=true`, and `USER_OWNERSHIP_ENFORCED=true` behind the same LB/IAP via a hybrid NEG, so `/user` ownership is enforced before the signed-in IAP canary. Verify that DC Quartz releases the stranded triggers without replaying their lost ticks (`requestsRecovery=false`), that the stranded rows are gone, and that the DC scheduler records a new `reportingSnapshotJob` fire. Do not require observing `WAITING`, since DC Quartz can reacquire the trigger immediately. Keep direct ops-host access limited to exact `/health` during the failback window, with all other DC Jetty access restricted to the LB/hybrid NEG source ranges over the VPN. Verify DC `/health` from the ops host. Through the dedicated IAP-protected DC verification hostname from `dc_verification_endpoint`, after verifying its DNS and managed TLS certificate, run the signed-in DC canary write and browser `GET /user/{userId}` for a permitted account, and separately verify a successful service-caller request with a Google-signed OIDC ID token whose audience is `iap_programmatic_client_id`. Only then set `dc_failback.route_health = true` with `dc_failback.route_api = false` to move only exact `/health` on the primary hostname to the IAP-disabled DC health backend, retaining its Cloud Armor rate limit. Confirm that the public uptime probe reaches DC before setting `dc_failback.route_api = true` to switch the primary hostname and all retained API hostnames (`additional_certificate_domains`) together to the DC API backend. After the switch, verify authenticated API calls on those hostnames and a successful exact `GET /app/info` from the paging probe on the primary hostname. After `dc_failback.route_api` moves traffic, confirm that post-switch traffic metrics are healthy under `google_monitoring_alert_policy.dc_api_backend_5xx`; then lift the planned Cloud Run API 5xx snooze. Leave Cloud Run in maintenance mode during and after the shift so callers still reaching it cannot write to Cloud SQL. Only after API traffic is on DC and the DC API 5xx policy is healthy, restore connector enforcement with `require_cloud_sql_connector = true` and clear `reverse_replication_host = null` in a separate, planned database-only cleanup apply. Keep `dc_failback.route_health = true` and `dc_failback.route_api = true` throughout the restart so `/health` and API traffic stay on DC. Wait for Cloud SQL to recover and verify an IAM-authenticated connector connection after the restart.
- **Migration / cut-over plan:** see the plan's phases 6-9. Lower the API DNS TTL at least one pre-change TTL before moving DNS. Before rehearsing failback, provision a TLS listener on the DC hybrid NEG endpoint at `dc_failback.tls_port`. Use a TLS-terminating reverse proxy in front of HTTP Jetty or configure Jetty HTTPS, with a publicly trusted certificate whose DNS SAN matches `dc_failback.verification_domain`. Verify the LB-to-DC HTTPS hop through the staging DC verification backend before proceeding; checking only the LB's frontend certificate is insufficient. Before cutover, rehearse the hardened ticket 2 DC build in staging. The same hardened image honors `MAINTENANCE_MODE` on DC and Cloud Run: exact `/health` retains its normal response and every other request returns HTTP 503. Deploy the same hardened image to staging Cloud Run with `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false`. Verify through the load balancer that exact `/health` retains its normal response and that authenticated API reads and writes return HTTP 503 without changing data before rehearsing failback. Before ticket 6 sign-off, apply `snowman:006-quartz-jobstore`, `snowman:007-user-iap-subject`, and `snowman:008-validate-quartz-jobstore` (including any earlier pending prerequisites) with Liquibase on DC MySQL. Changeset 008 validates that the Quartz tables have the required columns and `SCHED_NAME`-leading primary keys. Before the DC backfill, grant every existing caller IAP access on staging and require a successful staging IAP call from each caller. Verify browser sign-in for people and, separately, Google-signed OIDC ID tokens for service callers with the custom OAuth client ID from ticket 4's `iap_programmatic_client_id` output as the audience. Collect each caller's `sub` from their verified staging IAP assertion and use it to populate `user.iap_subject` on the corresponding DC MySQL row before deploying the hardened DC build. Before deploying the hardened DC Jetty build, identify and notify callers that read the `password` field from `/user` responses. In the staging rehearsal, require each of those callers to run its integration against the hardened build and confirm it works without `password` before deploying the build to DC Jetty. The hardened build omits `password` from `/user` responses as a security fix regardless of the ownership flag. Set `USER_OWNERSHIP_ENFORCED=false` explicitly on the pre-cutover hardened DC Jetty deployment. With the flag off, unauthenticated `/user` GETs return HTTP 401; only writes (create, update, and delete) keep legacy behavior. No caller depends on unauthenticated reads because they failed before #89's `secondname` fix. Verify DMS replicated the Quartz tables, the nullable `user.iap_subject` column and its populated mappings, and all three corresponding `DATABASECHANGELOG` entries to Cloud SQL. Before the write freeze, prepare the dedicated replica client certificate and key and install the Cloud SQL server CA PEM on DC. Changing `require_cloud_sql_connector` switches Cloud SQL MySQL 8.0 between `ENCRYPTED_ONLY` with connector enforcement (`true`) and `TRUSTED_CLIENT_CERTIFICATE_REQUIRED` for direct connections (`false`). Entering or leaving client-certificate mode restarts Cloud SQL. Schedule each restart as a separate database-only Terraform apply, outside the write freeze where possible. Reject any plan that also changes health or API routing, wait for Cloud SQL to recover, and verify IAM-authenticated app connector connectivity and the DMS or replica connections that should still be active before proceeding. Ticket 4 must provision staging and production reverse-replication targets with `server_ca_mode` set to `GOOGLE_MANAGED_CAS_CA` (shared CA) or `CUSTOMER_MANAGED_CAS_CA` (customer-managed CA), not the per-instance CA. Publish the Cloud SQL server certificate's DNS SAN as a private DNS name that resolves from DC to the instance's private IP, and use that name, not the IP, as DC's `SOURCE_HOST`. In the staging rehearsal and again from DC against the production target before the write freeze, test a TLS connection using the reverse replica's `SOURCE_HOST`, server CA, and client certificate and key with hostname verification enabled. Run the production test without starting replication. If the test requires enabling client-certificate mode, schedule the database-only restart before the freeze and recheck DMS and IAM connector connectivity; do not freeze writes if the destination cannot be prepared or the test fails. Before freezing writes, confirm that the dedicated probe's exact `/app/info` IAP grants are applied and that `iap_programmatic_client_id` is registered on all three IAP backends, including DC API, without enabling DC API routing. Do not freeze writes if any prerequisite is missing. Before draining DMS, freeze application writes, set `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false` on DC Jetty (API requests return HTTP 503 and `/health` stays available), and confirm Quartz jobs have drained. Keep DC Jetty up in maintenance mode with Quartz disabled until the old DNS TTL has elapsed after the switch. On promoted Cloud SQL, verify `cloudsql_iam_authentication=on` before Liquibase or Snowman connects; enable it after promotion if deferred. Confirm both workload IAM database users and their ticket 4 SQL grants (Liquibase migration privileges and app DML). Point the Liquibase job at the promoted instance using its IAM-authenticated connector URL, with no password. Preserve the DC `DATABASECHANGELOG.FILENAME` values in the Liquibase changelog paths or set `logicalFilePath` to match. Confirm all 14 changesets are recorded in `DATABASECHANGELOG` on the promoted instance and run `liquibase status` to verify zero pending changesets. Stop cutover if either check fails; no `liquibase update` or initial `user.iap_subject` backfill is expected at cutover. Before unfreezing writes, run the `sqlCheck` queries from `008_Validate_Quartz_JobStore.xml` directly against the Snowman database on promoted Cloud SQL. Require every required-column probe to succeed with result `0` and the `information_schema.STATISTICS` check to return `11` for the `SCHED_NAME`-leading primary keys. Stop cutover if any check fails: the replicated `DATABASECHANGELOG` records only that 008 passed on DC. Re-check the replicated `user.iap_subject` mappings on the promoted database before testing `/user` ownership. Keep `USER_OWNERSHIP_ENFORCED` on in Cloud Run; Cloud Run refuses to start with it set to `false`. Verify `/user` ownership against the new Cloud Run revision after it connects to promoted Cloud SQL using IAM database auth and before moving DNS. Before switching DNS, grant every existing caller (people and services) `roles/iap.httpsResourceAccessor` on the production Cloud Run API and DC API backends through `iap_access_members` so access survives failback; grant verification access separately through `dc_verification_iap_members` only to designated operators and test callers. Require a successful read-only call from each caller through the production main IAP backend before switching DNS: browser sign-in for people and a Google-signed OIDC ID token with the production backend's registered OAuth client ID as its audience for services.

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
