# Snowman: legacy data center to GCP migration plan

Status: **Proposed** (scoping). Execution follows in separate tickets, one PR each.
Architecture decision: [ADR 0001](../adr/0001-migrate-snowman-to-gcp.md).

## 1. What runs in the data center today

| Component | Where it is configured | Today | Migration concern |
| --- | --- | --- | --- |
| App runtime | `EnterpriseApplication.java`, `pom.xml` | Embedded Jetty on port 8090 (`-Dport`); the shade config sets `finalName` to `Snowman` with classifier `jar-with-dependencies`, and the README runs `target/Snowman.jar` | Port must come from `$PORT`; ticket 1 confirms the actual shaded artifact name for `run.sh` and the Dockerfile |
| Build | `pom.xml`, `.travis.yml` | Java 7 target, open version ranges (`spring [4.3.18,)`, `jetty [9.4.11,)`), Travis CI (dead) | Not reproducible; verified: JDK 21 build fails with "Source option 7 is no longer supported"; ranges resolve to Spring 7.1.0 / Jetty 12.1.15 (need Java 17+) |
| Database | `application.properties`, `application-context-db.xml`, `db/liquibase.properties` | MySQL 8 on `localhost:3306/snowman`, plaintext `username`/`password`, `DriverManagerDataSource` (no pool) | Cloud SQL target; credentials to Secret Manager; add a pool (HikariCP) |
| Schema | `db/changelog/*.xml` (Liquibase 3.0.5, runs in `process-resources`) | Migrations run from the developer's Maven build | Run Liquibase as a one-off Cloud Run job, not at build time |
| ORM config | `application-context-db.xml`, `AbstractHibernateDao.java` | `orm.hibernate4.*` beans against `hibernate-core 5.4.24`; Client/Project/Employee DAOs rely on `SessionFactory.getCurrentSession()` | Move to Hibernate 6 via JPA (`LocalContainerEntityManagerFactoryBean`) and replace `AbstractHibernateDao`'s `SessionFactory.getCurrentSession()` with an injected `EntityManager`, or keep native `orm.hibernate5` only if ticket 1 configures a Spring session context and proves the DAOs work |
| Messaging | `application-context-messaging.xml`, `*SystemAdapter.java` | ActiveMQ 5.10 at `tcp://localhost:61616`; `payroll-system-queue`, `invoice-system-queue`, `notification-topic`; Java-serialized `ObjectMessage` DTOs | Payroll/Invoice consumers are external DC systems: contract (T4) and network dependency |
| Outbound REST | `ClientServiceImpl.java:33` | Hard-coded `http://localhost:8080/client-system/...` with 3 retries | Externalize URL; reachable from GCP over hybrid network until client-system moves |
| Scheduler | `application-context-scheduling.xml` | In-process Quartz, RAM store, every 5 s | Must run exactly once per tick across instances and overlapping revisions |
| Cache | `application-context-cache.xml`, `WEB-INF/ehcache.xml` | Local EhCache 2 (`clientFindCache`), disk spill to `java.io.tmpdir` | Evictions are per instance: a deleted client can be served by another replica once scaled out |
| API surface | `infrastructure/rest/endpoint/*` | 25 unauthenticated REST mappings on `/` | Must not become a public unauthenticated endpoint (T6) |
| Tests | `src/test/java` | 17 unit test classes, no integration tests | Need a container smoke test before cutover |

## 2. Target architecture on GCP

```mermaid
flowchart LR
  C[API clients] -->|HTTPS| LB[External HTTPS LB + Cloud Armor / IAP]
  LB --> CR[Cloud Run: snowman<br/>Java 17 container]
  CR -->|Cloud SQL connector, IAM| SQL[(Cloud SQL for MySQL 8<br/>private IP, HA)]
  CR -->|Secret Manager| SM[Secrets]
  CR -->|phase 1: JMS over VPN| AMQ[ActiveMQ<br/>DC, then GCE]
  CR -->|phase 2| PS[Pub/Sub topics]
  CR -->|HTTPS over HA VPN| CS[client-system in DC]
  JOB[Cloud Run job: Liquibase] --> SQL
  DMS[Database Migration Service] -->|continuous replication| SQL
  DCDB[(DC MySQL)] --> DMS
  AR[Artifact Registry] --> CR
  GH[GitHub Actions + Workload Identity Federation] --> AR
```

| Concern | Choice | Why |
| --- | --- | --- |
| Compute | Cloud Run service, `min-instances=1`, CPU always allocated | Fat JAR already self-hosts Jetty; no cluster to run. Quartz needs an always-on instance |
| Scheduler | Quartz clustered JDBC JobStore in Cloud SQL (`isClustered=true`), keeping the 5 s trigger | Row locks give one run per tick across replicas and during rollouts where old and new revisions overlap; a tick lost to an instance dying mid-run is acceptable because the job is a read-only snapshot (`requestsRecovery=true` reruns it); Cloud Scheduler is rejected because its 1-minute minimum breaks the 5 s cadence |
| Database | Cloud SQL for MySQL 8.0, private IP, regional HA, PITR | Same engine as today; no SQL changes |
| Data move | Database Migration Service (continuous MySQL replication), then cutover | Near-zero-downtime cutover with a rollback window |
| Schema | Liquibase as a Cloud Run job per release | Decouples schema from `mvn` builds |
| Messaging | Phase 1: keep ActiveMQ (reached over HA VPN, later rehosted on GCE); phase 2: Pub/Sub adapters behind the existing `PayrollSystemPort` / invoice port, JSON payloads | Payroll/Invoice consumers stay in the DC; the hexagonal ports let us swap adapters behind a flag |
| Secrets/config | Secret Manager mounted as env vars; Spring placeholders read env | Removes plaintext credentials from the repo |
| Network | Custom VPC, Direct VPC egress from Cloud Run, HA VPN to the DC, Cloud NAT | DC systems (client-system, ActiveMQ consumers, source MySQL) stay reachable during the hybrid period |
| Ingress | External HTTPS LB + Cloud Armor; Cloud Run `ingress=internal-and-cloud-load-balancing` blocks direct public traffic, and the default `run.app` URL is disabled to prevent an internal bypass. Grant `roles/run.invoker` to `allUsers` for the unauthenticated uptime probe and retain the grant to the IAP service agent. The LB path matcher sends only exact `/health` to the IAP-disabled backend and every other path to the IAP-protected backend (no API-key path). Apply a Cloud Armor rate-limit rule to `/health` on the IAP-disabled backend. IAP group membership is the only gate for `/client` and `/project` for now; for `/user` ownership checks the app matches the verified IAP assertion's `sub` to `user.iap_subject` | The API has no auth today |
| IaC | Terraform (`infra/gcp/`), remote state in GCS | Org policy tooling already reads Terraform plans; CDK is AWS-only |
| CI/CD | GitHub Actions, Workload Identity Federation (no keys), build with Jib or Dockerfile, push to Artifact Registry, deploy staging then prod | Replaces dead Travis CI |
| Observability | Cloud Logging (JSON logs), Cloud Monitoring uptime check + SLO alerts, Error Reporting | On-call bot hooks into these alerts |
| Region | `us-central1` (default; confirm) | Change before Terraform lands if data residency needs Canada (`northamerica-northeast2`) |

## 3. Phases and execution tickets

Each row is one ticket and one PR. Order is the dependency order.

| # | Ticket | Scope | Done when |
| --- | --- | --- | --- |
| 0 | Provide GCP project and access | Project + billing, Terraform state bucket, Workload Identity pool for GitHub, a deployer identity Devin can use; create the GitHub Actions WIF deploy service account and grant it `run.jobs.run` and `run.executions.get` so CI can run the Liquibase Cloud Run job and poll its execution, plus `resourcemanager.projects.get` on the project for the workflow's `gcloud projects describe` check | `gcloud projects describe` works from a Devin session using the deployer identity; a GitHub Actions run authenticates via WIF as the deploy service account and verifies it with `gcloud auth list` and `gcloud projects describe` |
| 0b | File ARB exception for GCP | GCP is not in `approved-infra.yaml` (AWS-only), so the whole move needs ARB + a T5 exception; ADR 0001 is the submission | ARB ticket approved |
| 1 | Modernize build to Java 17 | Pin every version, Spring 6.2, Hibernate 6.6, Jetty 12 (javax → jakarta; Spring 5.3 and Jetty 10 are out of OSS support); compile with `-parameters` in `maven-compiler-plugin` (since Spring 6.1, debug info no longer supplies names for unnamed `@PathVariable` in Employee/Project/User/Cache endpoints); configure Spring MVC to use `AntPathMatcher` with trailing-slash matching to preserve existing routes: Spring 6 defaults to `PathPatternParser`, which rejects `ProjectRestEndpoint`'s `@RequestMapping("/update}")`, and trailing-slash matching is off by default (e.g. `/app/info/` no longer matches `/app/info`); use an injected `EntityManager` in `AbstractHibernateDao` instead of `SessionFactory.getCurrentSession()` on the JPA path, with `JpaTransactionManager` and `@Transactional` service-layer write boundaries (e.g. `EmployeeServiceImpl`) and `@Transactional(readOnly = true)` boundaries on service reads that touch lazy associations (e.g. `ClientServiceImpl.getClient` reading `Client.projects`), or configure a Spring session context if keeping native Hibernate; ActiveMQ client 5.18+ (`activemq-client-jakarta`), `hibernate.dialect=MySQLDialect` (`MySQL5Dialect` is gone in 6.x), `@GeneratedValue(strategy = IDENTITY)` on `Employee`/`Project`/`Client` (Hibernate 6's `AUTO` wants `*_SEQ` tables the schema lacks) plus a Liquibase changeset adding `AUTO_INCREMENT` to any of their `id` columns that lack it (e.g. `client.id`), Ehcache 2 → JCache/Ehcache 3 (Spring 6 dropped the Ehcache 2 cache manager), `mysql-connector-j`, Mockito 4 (drop PowerMock), confirm the actual shaded artifact name and point `run.sh` and the ticket 3 Dockerfile at it | `mvn clean verify -Dliquibase.should.run=false` green on JDK 17, and `liquibase update` (incl. the `AUTO_INCREMENT` changeset, with the `project` FK in place) applied to a MySQL 8 container; verify a write through a Hibernate DAO commits by reading it back in a separate transaction against that container |
| 2 | Make the app cloud-ready | Port from `$PORT`; all config from env with current values as defaults, including `AbstractJDBCDao` (raw JDBC, used by `DBHealthCheck` and `ApplicationInfoDaoImpl`), not only the Spring pool; Quartz JDBC JobStore (clustered) + its Liquibase tables, with `ReportingSnapshotTask` injected via `SpringBeanJobFactory` instead of the non-serializable `jobDataAsMap`; `clientFindCache` disabled before scale-out (evictions and `/cache` clears are per replica); client-system URL configurable and `makeRequest` binding `{clientId}` (today it is never expanded); `/user` responses stop returning `password` and `/user` reads, updates and deletes require the caller to own the account or be admin; validate the signed `x-goog-iap-jwt-assertion` for `/user` against a configurable audience allowlist containing the expected audiences for both the Cloud Run and DC IAP backends, using only Google's IAP JWKS in production; match the verified `sub` to `user.iap_subject` for ownership checks; HikariCP; `/health` returns 503 when `HealthCheck` reports `DOWN`, including when `AbstractJDBCDao.getConnection()` fails (`DBHealthCheck` currently dereferences the null connection, resulting in HTTP 500); have `DBHealthCheck` use `rs.next()` instead of `rs.first()`, which Connector/J 8.x rejects on forward-only result sets; `ClientServiceImpl.processResponse` attaches client-system projects (today they are dropped); JSON logging; graceful shutdown on SIGTERM | Unit tests green (including updated `UserResourceMapperUTest` expectations for response mapping); an HTTP-level test asserts `/user` response JSON has no `password` field; apply Liquibase to a standalone MySQL 8 container (e.g. using Testcontainers; Compose arrives in ticket 3) so `app_info` exists for `DBHealthCheck`; assert `/health` returns HTTP 200 with `UP`, then stop MySQL and assert HTTP 503; app boots with env-only config |
| 3 | Containerize and simulate the DC locally | Dockerfile (Temurin 17 JRE), `docker-compose` with MySQL 8 + ActiveMQ + a stub client-system as the "legacy DC"; Liquibase container; smoke test hitting every endpoint against the simulated DC; for a client with no local projects, assert ticket 2 behavior: the stub receives the bound `{clientId}` and its projects are attached to the client response. For the local Compose smoke test, seed a `user` row with `iap_subject` equal to the test caller's `sub`. A test-only entry point injects the public key generated at startup into ticket 2's verifier; the smoke test sends an `x-goog-iap-jwt-assertion` signed with the corresponding private key and carrying the test audience. Verify `/user` succeeds for the caller's own account and denies access to another user's account. Keep the current-build baseline for other endpoints (several CRUD paths are broken today, e.g. `saveUser`, `retrieveEmployee`, `createClient`) | `docker compose up` + smoke test pass locally; ticket 5 runs it in CI |
| 4 | Terraform GCP foundation | VPC, subnets, NAT, Artifact Registry, Cloud SQL (private IP, HA, PITR), Secret Manager, service accounts with least privilege, Cloud Run service and Liquibase job created with a placeholder bootstrap image (e.g. `us-docker.pkg.dev/cloudrun/container/hello`), with Terraform lifecycle `ignore_changes` on both container image fields so ticket 5 CI owns real image rollout; LB + Cloud Armor; Cloud Run `ingress=internal-and-cloud-load-balancing` with the default `run.app` URL disabled; grant `roles/run.invoker` to `allUsers` for the unauthenticated probe and retain the IAP service agent grant; the LB path matcher sends only exact `/health` to the IAP-disabled backend, with every other path on the IAP-protected backend; apply a Cloud Armor rate-limit rule to `/health` on the IAP-disabled backend; HA VPN to the DC up and routing to DC MySQL, ActiveMQ and client-system (needed by ticket 6) | `terraform plan` clean; apply to staging |
| 5 | CI/CD to Cloud Run | GitHub Actions: test, build, container smoke test, push, run Liquibase job, deploy staging, manual gate to prod; WIF auth | Merge to `master` deploys staging automatically; CI uses the deploy identity to execute the staging Liquibase job and polls it to successful completion |
| 6 | Data migration | DMS job from DC MySQL to a fresh, empty Cloud SQL instance (not the Liquibase-seeded staging DB from ticket 5; DMS needs an empty destination); parity check script (row counts + checksums per table) | Replication lag ~0 and parity check green; run `liquibase status` against DMS-replicated Cloud SQL with the cutover Liquibase container and confirm only the expected new changesets are pending |
| 7 | Messaging, phase 1 | Point JMS at the DC broker over VPN (or ActiveMQ on GCE). No app code calls `sendEmployeeInfo`/`sendProjectInfo` today, so verify with an integration test that invokes both adapters against the broker, and confirm with payroll/invoice owners which publisher they rely on | Messages reach DC consumers from Cloud Run |
| 8 | Observability and SLOs | Uptime check on `/health`, served by a second LB backend service with IAP off (the rest stays behind IAP), 99.5% availability SLO, p95 latency alert, error-rate alert, log-based metrics for JMS/REST retries | Alerts fire into Slack in a staged failure |
| 9 | Cutover | Runbook: grant IAP access to every existing caller; freeze application writes, drain DMS and stop the DC app (its local Quartz would otherwise keep firing); promote Cloud SQL, then immediately set up DC MySQL as an external replica of Cloud SQL (reverse stream), keeping application writes frozen. The Liquibase container must use changelog paths matching DC MySQL's recorded `DATABASECHANGELOG.FILENAME` values, or set `logicalFilePath` to those values, to avoid replaying previously applied changesets, including those in `001_Create_Schema.xml`. Repeat `liquibase status` against promoted Cloud SQL and confirm that only the expected new changesets are pending before running the Liquibase update job (adds the Quartz tables DMS did not copy and the `iap_subject` column). Populate `user.iap_subject` on each owner's row with that caller's verified IAP `sub`. Before unfreezing writes, verify the reverse stream is active, a controlled canary write on Cloud SQL appears on DC MySQL, and the Quartz `QRTZ_*` tables exist on DC MySQL. Point Cloud Run's DB secret at Cloud SQL and deploy a new revision so instances pick it up; keep the DC app stopped so only one scheduler runs against live data. After the new Cloud Run revision is connected to the promoted Cloud SQL instance, verify `/user` ownership against that revision before switching DNS. Switch DNS and smoke test (incl. a client with no local projects, so the client-system call over VPN is exercised); rollback = stop writes on Cloud SQL, confirm DC `gtid_executed` contains Cloud SQL's final GTID, start the DC app on the ticket 2 build behind the same LB/IAP via a hybrid NEG after setting DC MySQL `read_only=OFF` (Quartz writes at startup). Keep the DC Jetty port restricted to LB/hybrid NEG source ranges over the VPN, with a temporary exception for a designated ops host during the failback window. Limit that exception to the DC app's exact `/health` path; enforce at the DC HTTP layer that the ops host cannot reach other paths or perform API writes. Add a dedicated IAP-protected LB host rule (e.g. `failback-check.<domain>`) routing to the DC backend. Check `/health` from the ops host and use the verification host to run the DC canary write and an IAP-authenticated `GET /user/{userId}` for a permitted account. Only after these checks pass, repoint the LB `/health` route to the IAP-disabled DC hybrid NEG backend service with the same Cloud Armor rate limit, then confirm the public uptime probe reaches the DC backend through the LB before shifting API traffic | Prod traffic on GCP; staging rehearsal proves writes acknowledged on GCP survive failback |
| 10 | Messaging, phase 2 | Pub/Sub adapters behind ports, JSON payloads, feature flag; carry today's `JMSCorrelationID` (`EmployeeId-`/`ClientID-`) and payroll's `pristine` flag as message attributes; coordinate consumer change | Flag on in prod; `NotificationAdapter` (`notification-topic`) moved to its Pub/Sub topic; identify `notification-topic` subscribers, explicitly send a test event through the Pub/Sub `NotificationAdapter` (nothing calls `broadcastUpdates` today), and confirm each identified subscriber receives it; `payroll-system-queue` and `invoice-system-queue` depth 0 before the broker stops; payroll/invoice consumers confirm they read the correlation ID and `pristine` attributes; review the broker's producer/connection list and observe broker enqueue activity over a full publishing cycle on `payroll-system-queue`, `invoice-system-queue`, and `notification-topic`; require payroll, invoice, and notification owners to sign off that no publisher other than Snowman still sends to those destinations; retire ActiveMQ only after the cutover rollback window closes, because the failback build still publishes over JMS |
| 11 | Decommission DC | Stop the DC app/DB after the rollback window; retire ActiveMQ only once that window closes, because the failback build still publishes over JMS; archive final backup. Gate: client-system (called by `ClientServiceImpl.getClient`) migrated or its route kept | DC resources off; lookup of a client with no local projects (the only path that calls client-system) returns client-system's projects |

## 4. Supporting bots

| Bot | Trigger | What it does |
| --- | --- | --- |
| Migration tracker | Schedule (daily) | Reads the migration board and open PRs, posts a short status and blockers to Slack, keeps ticket statuses honest |
| CI/deploy fixer | GitHub Actions failure on `master` or a migration PR | Triages the failed job, pushes a fix to the PR or opens one |
| Data parity checker | Schedule (hourly) during phase 6-9 | Runs the parity script against DC MySQL and Cloud SQL; alerts on drift or replication lag |
| Infra drift and cost | Schedule (daily) | `terraform plan` for drift, billing export check against budget; opens a PR or alerts |
| GCP on-call | Cloud Monitoring alert to Slack | Triages from Cloud Logging/Monitoring, opens a fix PR, posts findings in the alert thread |

These are set up as Devin automations once their inputs exist (bots 2, 4 after ticket 5; bot 3 after ticket 6; bot 5 after ticket 8). Bot 1 can start now.

## 5. Decisions (defaults taken unless changed)

| Decision | Default | Alternative |
| --- | --- | --- |
| Compute | Cloud Run | GKE Autopilot (more ops, needed only if we add sidecars/stateful pieces) or GCE MIG lift-and-shift |
| Region | `us-central1` | `northamerica-northeast2` for Canadian residency |
| Messaging end state | Pub/Sub | Keep ActiveMQ on GCE long-term |
| IaC | Terraform | Pulumi / Config Connector |
| Legacy DC for the demo | Simulated with `docker-compose` (ticket 3) as the source system | A real VM-hosted "DC" (e.g. GCE VMs in a separate project) for a more realistic DMS run |

## 6. Blockers and risks

- **No GCP access in Devin sessions yet.** Tickets 4-11 need ticket 0 (project, billing, WIF/deployer identity).
- **Org policy is AWS-only.** Every GCP resource is outside `approved-infra.yaml`; ARB exception (ticket 0b) gates merging infra.
- **Build is broken/non-reproducible today** (open ranges + Java 7 target); ticket 1 comes first.
- **Hibernate 4 Spring beans with Hibernate 5 core** will likely fail at runtime; no integration test covers it.
- **External DC consumers** (payroll, invoice, client-system) keep a hybrid network dependency until they move or switch to Pub/Sub.
- **Quartz duplication** if the clustered JobStore is not in place before Cloud Run runs more than one instance or revision.
- **Unauthenticated API**: must sit behind IAP at the LB.

## 7. Cost (staging + prod, rough, list price)

`TBD — confirm with GCP pricing calculator once region/sizing is fixed.` Expected order of magnitude: Cloud SQL HA `db-custom-2-7680` dominates (~$250-350/mo per env), Cloud Run with 1 min instance (~$40-70/mo), LB (~$20/mo), VPN (~$75/mo per tunnel pair). Well under the $2k/mo ARB cost threshold.
