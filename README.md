# Enterprise Application : Snowman

[![Build Status](https://travis-ci.org/colinbut/enterprise-application.svg?branch=master)](https://travis-ci.org/colinbut/enterprise-application)

## Table of Contents

- [Preamble](#preamble)
- [Pre-requisites](#prerequisites)
- [Simulate the data center locally](#simulate-the-data-center-locally)
- [Software Architecture](#architecture)
- [Database Design](#db-design)
- [Data Access](#data-access)
    - [Java - JDBC](#jdbc)
    - [Spring - JdbcTemplate](#jdbctemplate)
    - [Object Relational Mapping](#orm)
- [Messaging](#messaging)
- [Caching](#caching)
- [Uber Jar](#uber-jar)
- [Embedded Jetty](#embedded-jetty)
- [Database Migration](#database-migration)
- [Scalability](#scalability)
- [Clustering](#clustering)
- [Resiliency](#resiliency)

This project aims to provide a skeleton example of a common traditional (perhaps now viewed as legacy) enterprise
like application. 

This project's concepts are an extension of another demo project Sales-Order-System where it showcase more advanced common features that 
is normally seen in a traditional big-scale enterprise application.

_Note, this project is not a complete application and i have no intention of making it complete, it only serves the purpose of providing a variety of specific
demonstrations only._

### <a name="preamble"></a>Preamble

Snowman is an fictional enterprise scale/ready employee management system (EMS). This project uses Snowman to 
demonstrate the characteristics of a stereotypical backend enterprise application.
  
![Image of a Snowman](etc/snowman.jpeg)  
  
Snowman exposes its functionality via REST (-like) endpoints. Essentially this is a 
backend web service.

### <a name="prerequisites"></a>Pre - Requisites

- Java JDK 17
- Maven
- MySQL
 
 
1. On a private development machine, start local MySQL and use an
   administrative account to create the application database:
   `mysql -u root -p < src/main/resources/db/scripts/init-db.sql`.
   Never run this quickstart on a shared host or in a deployment.
2. In an administrative MySQL session, replace the placeholder below
   with a password that satisfies your server's password policy.
   Create only the loopback account you need and grant only the app and
   Liquibase privileges on `snowman`. If the account already exists,
   use `ALTER USER` instead of `CREATE USER` with the same
   `IDENTIFIED BY` clause and add `ACCOUNT UNLOCK` if it is locked.
   Rotate old quickstart passwords.

   ```sql
   CREATE USER 'username'@'localhost' IDENTIFIED BY '<your-policy-compliant-local-password>';
   GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES
       ON snowman.* TO 'username'@'localhost';
   ```

   Use `127.0.0.1` or `::1` instead of `localhost` in both statements
   and in the JDBC URL (bracket IPv6 as `[::1]`) if MySQL identifies
   your TCP connection by address, e.g. with `skip_name_resolve`.
   A connection forwarded into a MySQL container may not appear as
   loopback to the server. Export the corresponding settings for Maven
   and the app:

   ```bash
   export JDBC_URL='jdbc:mysql://localhost:3306/snowman'
   export JDBC_USERNAME=username
   IFS= read -rs -p 'Local MySQL password: ' JDBC_PASSWORD
   export JDBC_PASSWORD
   ```

3. Build the JAR with `mvn package -Dliquibase.should.run=false`.
4. Run `mvn compile liquibase:update` against that database (see [Database Migration](#database-migration)).
5. Start the app with `./run.sh`.

For local app runs, if `JDBC_URL` is unset, `run.sh` supplies the local URL and
fills in an unset username; it never supplies a password. An explicit URL,
including a Cloud SQL IAM URL, disables these defaults.
The packaged JAR does not supply defaults; containers launch Java directly.

### Simulate the data center locally

With Docker and the Compose plugin, start Snowman on Java 17 with MySQL 8,
ActiveMQ Classic 6.3.3, and a stub for the legacy client-system:

```sh
docker compose up --build --force-recreate -d
python3 scripts/dc/smoke.py
docker compose down
```

The capacity smoke holds four enrichments under one IAP subject to test
the global limit. Compose explicitly sets both
`CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER` and
`CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` to `0`; the smoke requires those
values in the running app. This is a disposable test setting, not a
recommendation to disable per-subject caps in staging or production.

The one-shot Liquibase service applies the repository changelog after MySQL is
ready; Snowman starts only after that service exits successfully and ActiveMQ
and the stub are ready. The one-shot certs service generates a local CA for
the HTTPS stub and MySQL on the Compose network. Snowman and Liquibase use
that CA to verify MySQL's identity.
ActiveMQ only listens for OpenWire on the Compose network; the web console and
Jolokia are disabled. Only Snowman is published to the host, at
`http://127.0.0.1:8090`. This simulator has no TLS listener; Jetty binds
inside the container so Docker can publish it on host loopback. Hardened DC
instead uses the same-host loopback bind and TLS listener described below.
The database credentials and seeded records are for
this disposable local setup only. On stack startup, the certs service renews
the certificates and Java truststore if any certificate expires within 24
hours. Use `--force-recreate` when bringing up an existing stack so MySQL,
the stub, and Snowman reload the renewed TLS files. This preserves MySQL data.
To remove the local MySQL data and TLS files, run `docker compose down --volumes`.

The smoke test waits for Snowman's database health check and exercises the
current HTTP endpoint baseline. Reads and writes on `/employee` and
`/client`, and writes on `/project`, require a verified IAP assertion
even with user ownership enforcement off. Smoke signs successful client
reads and checks HTTP 401 for unsigned, invalid, and wrong-audience reads.
In Compose's DC mode, a fifth concurrent unsigned `/project` or
`/app/info` read gets HTTP 503 with `Retry-After: 1` under default
settings. Signed `/app/info` and `/health` remain available. Compose health
has no revision.
The default mode also tests legacy direct `/user` writes;
it does not model hardened DC, which requires `USER_OWNERSHIP_ENFORCED=true`.
Only Compose uses the test app target: the certs service generates an ES256
signing key in local volumes, and the app receives only its public key.
The key is reused across restarts. To rotate or recover it, bring down the
stack without `--volumes` so Compose removes the containers but preserves MySQL
data. Then remove only the two IAP volumes for the current Compose project and
recreate the stack:

```sh
project=$(docker compose config --format json | python3 -c 'import json, sys; print(json.load(sys.stdin)["name"])')
docker compose down
docker volume rm "${project}_iap-private" "${project}_iap-public"
docker compose up --build --force-recreate -d
```

GitHub Actions also recreates just the app with `USER_OWNERSHIP_ENFORCED=true`
and runs `python3 scripts/dc/smoke.py --user-ownership` to verify that a
disposable user can be read by its signed IAP subject but not by another
subject or an unauthenticated caller. The full smoke verifies that seeded
client 6 and a newly created client, both without local projects, receive
distinct stub projects via their bound client-system paths.

### Cloud Run releases

Pull requests run `Maven verify` (JDK 17) and `Container build and simulated DC
smoke test` without Google Cloud credentials. Staging bootstrap ends at
Liquibase and health checks. Run normal-mode smoke only after staging data
migration and the reverse-replication zero-lag canary. With release
automation enabled, changes to `master` deploy to staging
after both checks pass. CI publishes the digest and stops; the named operator
runs the guarded Liquibase executor outside CI, then dispatches resume with
`liquibase_publication_run` (the successful run ID and attempt, e.g. `12345/2`)
and `liquibase_execution`. CI verifies the
execution before rolling out the app. Normal production releases require
manual dispatches from `master` with **promote_to_production** selected,
`staging_release_run` identifying a successful staging rollout of the exact
commit, and protected `production` environment approval. Production checks
both digests against that staging record and uses the exact tested image
archive it identifies. Production `update_dc_return`, `prepare_dc_return` and
`verify_dc_return_digest` dispatches
go to the same production approval after Maven and smoke, but skip the
staging rollout requirement and rely on the prior rehearsal and return
digest checks. The Compose-only `dc-app` image is used for smoke
tests and is never uploaded as a release artifact.

Before enabling deployment, add the `VARIABLE_SCOPE_AUDIT_TOKEN` secret
to each protected GitHub environment, `staging` and `production`, including
before the first staging bootstrap. Before enabling CI for bootstrap,
rehearse the image-only Liquibase drift guard on the Terraform-created
staging job and record the reviewed baseline and passing evidence in the
protected staging environment. Follow the [staging rollout sequence](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases)
and [release setup and token permissions](docs/migration/cloud-run-releases.md#github-and-gcp-configuration).

Before approving a normal production release, the approver must set
`APPROVED_LIQUIBASE_DIGEST` in the protected GitHub `production` environment
to the `sha256:…` value from the verified staging release summary for the
same commit. Use the same first-cutover, bootstrap or return mode at resume.
For the first cutover, select `first_cutover` with `promote_to_production`
in a new production publication dispatch before freezing writes. Set
`staging_release_run` to the successful staging resume for the same commit;
the staging run is evidence, not the dispatch to approve. Leave the
production job awaiting approval and use the verified staging Liquibase
digest for the cutover checks. If registries are isolated, follow the
[preapproval digest copy](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases)
before running the separate production status job. Approve only after the same digest passes
`liquibase status --verbose` against the promoted DMS database with no pending
changesets except repeatable Quartz validation (008), which is expected to be
listed. [#86 defines the fixed `snowman-liquibase-status` job](https://github.com/COG-GTM/monolith-enterprise-application/blob/1ea109fbf9647e1b5368d3a1f49c54a826f23f86/infra/gcp/run.tf).
Before freezing writes, pass the [live staging job and IAM gate](docs/migration/cloud-run-releases.md#liquibase-status-pre-freeze):
the cutover operator runs the staging status job at the approved digest
and reads its execution logs. Repeat against the promoted production instance.
Every production Terraform configuration requires at least one on-call
notification channel before the first production plan, including the
targeted DMS bootstrap plan. Also pass the
[production paging preflight](docs/migration/cloud-run-releases.md#production-paging-preflight)
by verifying live paging before the freeze.
The approved operator runs only the status job with job-scoped
`run.jobs.run`, without overrides, and reads execution logs through the
filtered `_Default` log view using a view-conditioned
`roles/logging.viewAccessor` grant. Only the separate operator-controlled
executor runs `update`; production CI cannot start either Liquibase job.
Use the [runbook's separate read-only execution-type check](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases)
to verify that 008 is recorded as `EXECUTED` or `RERAN` in
`DATABASECHANGELOG`. If either check fails, stop the cutover without running
`update`. Status does not validate the Quartz schema. This gate requires the #90
container changes carrying #89 `45938be`, which makes 008 run on every
`liquibase update`. After promotion, require the job's `update` to pass
before staging the normal-mode revision or unfreezing writes.

Set production `HEALTH_HOST` to Terraform's `predns_hostname` before
DNS cutover. Switch to Terraform's `domain` only after verifying primary
DNS points to the production load balancer. Both route exact
`/health` without IAP to the active health backend; other paths use IAP.
Do not use an `additional_certificate_domains` alias for this probe.
Arrange approved pre-cutover routing to Cloud Run before Liquibase. CI
requires the public HTTPS endpoint to report a serving Cloud Run revision.
For first cutover, verify before freezing writes that the named
maintenance pin is Ready at the exact-commit staging-verified production
image. CI also checks this pin and requires HTTP 200/UP naming it before
Liquibase; neither a placeholder page nor a status-only response passes.
Before the production write freeze, rehearse the
[first-cutover maintenance pin preflight](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases)
against a live Terraform-created staging revision. Record the revision,
100% named traffic pin, Ready status and digest, maintenance and Quartz
settings, Cloud SQL connector and database-user check results, and HTTP
200/UP naming the pin. CI covers the revision check only with mocked
`gcloud` output. Do not freeze if the rehearsal fails or evidence is missing.
Record staging's normal Quartz setting before the rehearsal. Whether it
passes or is aborted, keep staging releases paused while restoring normal
mode through Terraform. Verify
`MAINTENANCE_MODE=false` and the recorded Quartz setting in both the
template and the Ready normal revision. Pin it at 100% by name, verify
exact-revision health, then restore `LATEST` and confirm the normal
revision still serves 100% before the next staging release.

Set `GCP_DEPLOY_SERVICE_ACCOUNT` and [#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/pull/86)
input `ci_deploy_service_account_email` to the same ticket 0 deploy service
account email. Terraform grants that account `snowmanCiAppDeployer` on the
Snowman service (`google_cloud_run_v2_service_iam_member.app_ci`) and Service
Account User on the app runtime account (`google_service_account_iam_member.app_ci`).
When Liquibase is enabled, the operator's executor checks the live job
configuration. CI has no Liquibase job read grant or
`iam.serviceAccounts.actAs` on the Liquibase runtime account.
The separate [job-scoped execution-reader role](infra/gcp/identity.tf) grants
only `run.executions.get` and `run.executions.list` on the two Liquibase jobs.
Do not grant project-wide permissions or Liquibase job updates, execution,
overrides, or executor impersonation to CI.
#86's `google_artifact_registry_repository_iam_member.ci_writer` grants
`roles/artifactregistry.writer` on the Snowman image repository to the same
account so CI can push both release images.
Set `LIQUIBASE_JOB` and `CLOUD_SQL_INSTANCE_NAME` from #86's
`liquibase_job` and `cloud_sql_instance_name` outputs. Ticket 0 still owns the
deploy account and its WIF binding. The preflight reads the live project
number from the Cloud Run service's `metadata.namespace`.
[#86's `snowmanCiBackendReader`](https://github.com/COG-GTM/monolith-enterprise-application/blob/74497d691fa48f08874c0aa47488a651ab24cda4/infra/gcp/identity.tf)
grants CI only `compute.backendServices.get` on `snowman` and, when enabled,
`snowman-predns` for the live IAP backend ID checks.
[#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/blob/adbf46f/infra/gcp/run.tf)
sets `USER_OWNERSHIP_ENFORCED=true` on Cloud Run in normal and maintenance
modes, with no opt-out. CI checks the setting without writing it. The
hardened DC app also runs with `USER_OWNERSHIP_ENFORCED=true`.
See the [release setup and rollout checklist](docs/migration/cloud-run-releases.md).
Before production failback, pass the staging rehearsal in
[#95's failback runbook](https://github.com/COG-GTM/monolith-enterprise-application/blob/devin/task-8-observability-slos/infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic).
Follow its freeze snooze and paging-probe checks before the freeze, after
cutover, and after rollback.
Pause CI releases and manual Liquibase job executions against Cloud SQL during failback.
Enabling the DC verification hostname requires both Terraform inputs:
`iap_synthetic_probe_service_account_email` and `iap_programmatic_client_id`.
Before the write freeze, require HTTP 200 and app-info JSON from the
authenticated synthetic `GET /app/info` on both the live Cloud Run API host
and the read-only DC verification host. Do not target Cloud Run in maintenance.
Before Cloud Run enters maintenance, verify the private HTTPS listener,
health, and signed-in IAP reads while DC MySQL is still read-only.
Stop before freezing writes if any check fails.
For planned failback, verify and move public `/health` to read-only DC
before revoking Cloud SQL access. Match the public request to a fresh DC
listener access-log entry; leave health there while Cloud Run is fenced.
#86 pre-provisions normal IAP callers' access
on the DC API backend; this grant neither moves API routes nor
opens the DC verification hostname.
Before enabling the pre-DNS, DC verification, or temporary writer host
mapping, complete [#86's organization-scoped IAP inheritance preflight](https://github.com/COG-GTM/monolith-enterprise-application/blob/7d5618b57a43d298c15fac5728322dd8c6f53443/infra/gcp/README.md#iap-inheritance-preflight).
After that proof, follow the [release runbook](docs/migration/cloud-run-releases.md#dc-failback)
for the API switch and acceptance checks. Only after both routes are on DC
and those checks pass, restore connector enforcement in a separate
database-only apply and verify IAM connector access. While
`dc_failback.route_api` is on, #86's separate DC 5xx policy watches the DC
API backend. Follow the [return procedure](docs/migration/cloud-run-releases.md#dc-failback):
if the DC app still runs Quartz, use a read-only, Quartz-disabled replacement on a separate
loopback port on the TLS listener host with `HTTP_BIND_ADDRESS=127.0.0.1`.
Repeat the [bind and forwarded-header checks](docs/migration/cloud-run-releases.md#dc-jetty-listener-checks)
when switching to it. Keep Cloud Run traffic pinned to the exact
maintenance revision until the zero-traffic
revision passes #86's authenticated in-VPC `/health` and `/app/info` checks
and an operator verifies a fresh Quartz check-in. The temporary `return-check`
tag maps to the candidate at 0% with a revision-level minimum of one instance.
For return-target and PITR adoption, follow the three separate,
[reviewed saved-plan applies](docs/migration/cloud-run-releases.md#hand-off-the-cloud-run-api-fence):
restore workload IAM in maintenance with Quartz off and any forced deny
still live, before applying connector or revision changes. Use the
dedicated workload IAM saved-plan gate: allow missing bindings among the four workload grants
to be created and allow replacement only to change the condition's
instance name under the live forced deny (or the read-only deny
for PITR after DC retirement). The reverse-replication gate
still rejects replacement. Then install and verify the read-only
policy while the forced deny stays live. If active, remove only the forced deny and verify
the replacement is unchanged. In staging and production, once traffic
exercises the Cloud Run API policy and the verified non-maintenance
revision is serving, collect [priority-10 load-balancer log evidence](docs/migration/cloud-run-releases.md#priority-10-log-evidence)
for a signed project-delete GET and a signed non-GET/HEAD write. For
return from DC, check the primary and also pre-DNS if `predns_hostname`
is set. If pre-DNS was never configured or has been retired, skip its
probes and logging changes. For PITR, check the primary only.
Require an ordinary signed read to return
HTTP 200. Saved-plan review, not
Terraform, enforces the order.
After the temporary Cloud Run fence lifts, run the
[post-fence reader and writer checks](docs/migration/cloud-run-releases.md#post-fence-reader-and-writer-checks)
before resuming routine writes or CI after first cutover, return from DC,
or PITR. An authenticated migrated reader must still be able to read but
must be denied an otherwise valid disposable write without a database
change. An approved writer must succeed through the approved path and
verify the expected change and cleanup. Restore the fence if either
check fails or is inconclusive.
When [retiring the DC reverse replica](docs/migration/cloud-run-releases.md#retire-the-dc-reverse-replica),
clear `pitr_cloud_run_only` in the same saved plan that closes the rollback
window and attests retirement. Stop if it changes Cloud Run or the URL map.
Before preparing or verifying the candidate, run the fixed Liquibase
status job as the operator, then approve the separate `update_dc_return`
dispatch with the protected `APPROVED_LIQUIBASE_DIGEST`. The operator runs the
fixed update on the promoted instance, then submits its exact execution
to a second `update_dc_return` dispatch for verification. Keep the maintenance
pin, Quartz off and the live return write block in place throughout. Confirm changeset 008
passed before continuing; the later dispatches do not rerun it.
Before the freeze, verify the approved digest in the live Cloud Run
template and in a refreshed Terraform plan (evidence only). If needed,
stage it without traffic and with Quartz off; Terraform ignores changes
to the existing service image. Set `prepare_dc_return_digest` to the
already-rehearsed digest recorded in the protected target environment as
`APPROVED_RETURN_APP_DIGEST`. `prepare_dc_return` deploys that existing
registry image without rebuilding or shifting traffic. Configure the verifier
through Terraform for the live tag, then dispatch with `verify_dc_return_digest`
set to the approved digest. Keep the read-only DC app serving until Cloud Run
passes verification and routes switch. Remove the tag and disable the private
`run.app` URL before restoring the public health and API routes. Clear
`dc_failback.write_canary_verified` in the same interactive apply that
turns off both DC routes. The promotion helper requires the live Cloud
Armor read-only deny on both configured Cloud Run API backends: it blocks
non-GET/HEAD requests and blocks `/project/{id}/delete` on every method. Keep
`return_api_read_only` enabled until post-switch checks pass, the DC app
JVM has exited, and both marker GTIDs and row changes have replicated on
an in-window return. Within the
rollback window, [rebuild and verify DC reverse replication](docs/migration/cloud-run-releases.md#dc-failback)
from the consistent return seed before starting Cloud Run Quartz or
allowing Cloud Run writes; recheck zero lag and no errors before lifting
either deny. Require proof that Cloud SQL applied through the frozen
DC boundary before returning traffic; on an in-window return use the
runbook's insert/delete marker check before lifting the denies. Keep DC
write-fenced through the final app drain. Return uses a new continuous
DMS job against a fresh Cloud SQL destination, not the fenced former
primary. Drain DC Quartz before applying the DC MySQL fence; require
CDC with zero lag, no errors, full DC GTID containment and destination
applier progress through the final DC binlog position before promoting.
Recheck MySQL versions after promotion. Normal releases refuse while
maintenance serves traffic.

### <a name="architecture"></a>Software Architecture

Instead of using a Layered Architecture where you commonly have 3 layers with one directional flow, this project showcase
a Hexagonal Architecture (Ports and Adapters). The core domain comprises of the main business logic would be the inner and
the application infrastructure (Database, Message Queues, REST endpoints) would be the outer layers. 

![Image of a Hexagonal Architecture](etc/HexagonalArchitecture.png)  

This is how the system components fit together:

![Image of System Components](etc/SystemComponents.png)

### <a name="db-design"></a>Database Design

![Image of ER diagram](etc/entity-relationship.png)

Database table structure:

![Image of Table Diagram](etc/relation-table-schema.png)

### <a name="data-access"></a>Data Access

Rather than having a logical Data Access Layer within a 3 layered architecture, in a hexagonal architecture data access are
in an outer layer. 

#### <a name="jdbc"></a>Java - JDBC

One way of accessing the db from the application is using raw JDBC. This is quite low level. See ApplicationInfoDaoImpl.java

#### <a name="spring-jdbctemplate"></a>Spring - JDBC

The application framework in Spring provides a level of abstraction of data access by giving the usage of JdbcTemplate. This
class from Spring implements the GoF Template design pattern. By using this class, it relieves away a lot of the 'pain' of writing 
so called 'boilerplate' code in setting up db connections, exception handling etc. See UserDaoImpl.java

#### <a name="orm"></a>Object-Relational-Mapping(ORM)

Object Relational Mapping (ORM) is the mapping of relational database tables to objects and vice-versa. 
We use JPA standard along the the Hibernate implementation to achieve this. Model objects (Entities) are part of thus 'anemic'
data model. The DAOs encapsulates Hibernate EntityManager to do the basic CRUD operations.

### <a name="messaging"></a>Messaging

Communication to 3rd party external systems is primarily achieved via messaging using JMS & ActiveMQ as the 
implementing underlying Messaging System (Message Brokers, Message Queues, Topics).
 
Apache ActiveMQ is JMS compliant belonging to open source apache foundation. One of the commonly used MQ out there. 

### <a name="caching"></a>Caching

[TBD]

### <a name="uber-jar"></a>Uber Jar

As part of the deployment process, Application is packaged up in a "uber" runnable executable jar.
This jar contains all runtime dependencies. Before running it directly, export
`JDBC_URL`, `JDBC_USERNAME`, and `JDBC_PASSWORD` as shown in the
[local quickstart](#prerequisites), or use `./run.sh` for local defaults.

```bash
java -jar target/Snowman.jar
```

This whole process is achieved by the [Maven Shade Plugin](https://maven.apache.org/plugins/maven-shade-plugin/)

### <a name="embedded-jetty"></a>Embedded Jetty

Rather than deploying the application in either a full blown JavaEE application server (JBoss/Wildfly, Websphere, Weblogic, Geronimo etc)
or a Web/JSP Container (Tomcat, Jetty, UnderTow), we embed a HTTP listener into the application in the form of
"Embedded Jetty". 

All dependencies are bundled/packaged together in an Uber jar file so it works. This means it is therefore
wasn't necessary required to be provided with specific JavaEE dependencies from the JavaEE platform.

### <a name="database-migration"></a>Database Migration

Database updates are implemented using patches via changesets with a database migration tool in [liquibase](http://www.liquibase.org/)
to execute them in order to 'patch' up the database.

Compile first so the Maven Liquibase plugin can load the project's TLS-checking
JDBC driver. On a fresh checkout, both steps can be run together:

```bash
mvn compile liquibase:update
```

The Maven Liquibase plugin requires `JDBC_URL`, `JDBC_USERNAME`, and
`JDBC_PASSWORD`. The password may be unset or empty only for Cloud SQL IAM
socket-factory URLs. There are no local database defaults.
Do not embed credentials in the JDBC URL. Use a single `JDBC_PASSWORD` or
the Cloud SQL IAM socket factory. Multi-factor MySQL password authentication
is unsupported; `password1`, `password2`, and `password3` are not accepted
in the URL.
Explicit `-Dliquibase.url` and `-Dliquibase.username` take precedence.
Supply the URL and password through `JDBC_URL` and `JDBC_PASSWORD`: the
JDBC driver reads these directly at connect time. Do not set
`liquibase.password`, which Maven can log with `-X`.
The target URL selects the JDBC driver:
MySQL always goes through the same TLS check as the app, regardless of
`-Dliquibase.driver`. For other targets, such as `jdbc:h2:mem:snowman`, put a
JDBC service provider on the Maven classpath; no driver override is needed.

For Cloud SQL, use a reviewed forward changeset through the guarded fixed
Liquibase `update` job. If data was lost, use
[PITR during the rollback window](docs/migration/cloud-run-releases.md#pitr-during-the-rollback-window)
or [PITR after DC retirement](docs/migration/cloud-run-releases.md#pitr-after-dc-retirement).
Do not run `liquibase:rollback` against Cloud SQL.
For legacy DC production, use a reviewed forward changeset or restore
from backup, not Liquibase rollback: changeset 004's rollback truncates
the `user` table.

For local or disposable databases only, follow the [007 rollback procedure](#roll-back-changeset-007)
and confirm 008 and 007 are the two most recently applied changesets:

```bash
mvn compile liquibase:rollback -Dliquibase.rollbackCount=2
```

A count of one only runs 008's no-op rollback. Do not roll back through 004
on a live database.

### Runtime configuration

Use MySQL 8.0.17 or later, including current Cloud SQL for MySQL 8.0 versions.
The IAP subject column uses `utf8mb4_0900_bin` so comparisons are case-sensitive
and do not ignore trailing spaces. Apply Liquibase before starting the app;
startup requires the existing schema and MySQL Quartz tables. The app uses
environment variables with these local development defaults:

| Environment variable | Default |
| --- | --- |
| `PORT` | `8090` (legacy `-Dport` is a fallback) |
| `HTTP_BIND_ADDRESS` | Unset (all interfaces); bind hardened DC behind its same-host TLS listener to `127.0.0.1` |
| `JDBC_URL` | Required |
| `JDBC_DRIVER_CLASS_NAME` | `com.mysql.cj.jdbc.Driver` |
| `JDBC_USERNAME`, `JDBC_PASSWORD` | Required; password may be unset or empty for Cloud SQL IAM socket-factory URLs |
| `JDBC_MAXIMUM_POOL_SIZE`, `JDBC_CONNECTION_TIMEOUT_MS` | `10`, `3000` |
| `HIBERNATE_DIALECT`, `HIBERNATE_HBM2DDL_AUTO` | `org.hibernate.dialect.MySQLDialect`, `validate` |
| `JMS_BROKER_URL`, `JMS_USERNAME`, `JMS_PASSWORD` | `tcp://localhost:61616` for local development, unset username/password |
| `JMS_INVOICE_QUEUE`, `JMS_PAYROLL_QUEUE`, `JMS_NOTIFICATION_TOPIC` | `invoice-system-queue`, `payroll-system-queue`, `notification-topic` |
| `CLIENT_SYSTEM_PROJECTS_URL` | `http://localhost:8080/client-system/client/{clientId}/projects`; keep the `{clientId}` placeholder |
| `CLIENT_SYSTEM_CONNECT_TIMEOUT_MS`, `CLIENT_SYSTEM_READ_TIMEOUT_MS` | `2000`, `3000` |
| `CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS` | `4`; maximum concurrent upstream project enrichments per instance |
| `CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER` | `0` (global limits only); positive values cap concurrent project enrichments and shared-enrichment waiters separately per verified IAP subject per instance |
| `CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` | `0` (global limits only); a positive value caps the total running and queued client DB lookups per verified IAP subject per instance |
| `API_UNSIGNED_MAX_CONCURRENT_READS` | `4`; shared unsigned read limit for DC `/project` and `/app/info`, capped at one below the smaller of the JDBC pool and lookup worker counts. Falls back to `CLIENT_UNSIGNED_MAX_CONCURRENT_READS` if unset. |
| `QUARTZ_REPORTING_INTERVAL_MS`, `QUARTZ_REPORTING_START_DELAY_MS`, `QUARTZ_THREAD_COUNT` | `5000`, `1000`, `10` |
| `IAP_AUDIENCE`, `IAP_ADMIN_SUBJECTS` | Unset; operations requiring an IAP assertion fail closed without an audience, and no admins are granted by default |
| `ALLOWED_WRITE_ORIGINS` | Unset; optional comma-separated exact HTTPS origins without paths. Consulted only when `Sec-Fetch-Site` is absent; `same-site` and `cross-site` writes still return HTTP 403 even for an allowlisted origin. On Cloud Run, configure only through Terraform's `allowed_write_origins`. |
| `REQUEST_BODY_MAX_BYTES` | `65536`; body-consuming handlers reject larger bodies with HTTP 413. Cloud Run checks IAP before route and method matching; DC matches first. For matched `POST /client/new` and `POST /client/update` requests, IAP authentication runs before body validation and JSON conversion. Missing or invalid assertions return 401 even for form or plain-text bodies; a valid assertion with an unsupported media type returns 415 for an otherwise in-limit request. |
| `REQUEST_BODY_READ_TIMEOUT_MS` | `10000`; total read time for body-consuming handlers before HTTP 408, in addition to Jetty's idle timeout. Handlers that do not consume a body reject positive `Content-Length` or chunked requests immediately with HTTP 400 and close the connection without reading the body. `/health` and `/health/` are exempt. |
| `LOG_LEVEL` | `INFO`; application logs are JSON on stdout |

On `/user` routes, method, content-type or IAP checks may return HTTP 405,
415 or 401 before the body-size check returns 413.

Terraform pins the Cloud Run enrichment cap to `4` and the request-body
read timeout to `10000` ms. CI does not write either runtime setting.

For a direct non-loopback MySQL connection, `JDBC_URL` must explicitly set
`sslMode=VERIFY_IDENTITY`, which verifies both the CA and the hostname.
Configure Connector/J to trust the database CA. `VERIFY_CA` does not verify
the hostname, and `REQUIRED` does not verify the server certificate.
The local loopback default is unchanged. URLs using
`socketFactory=com.google.cloud.sql.mysql.SocketFactory` are exempt because
the Cloud SQL connector handles encryption and server authentication.

The application pool defaults to a 30-second Connector/J socket read timeout
for direct MySQL and Cloud SQL URLs, including connections used by Quartz.
To override it, set `socketTimeout` once in the `JDBC_URL` query string, for
example `?socketTimeout=5000`. Both the app and Maven Liquibase reject per-host
timeouts. Hikari uses one network timeout for the whole pool, and the 30-second
default applies only to that pool, not to Liquibase. The socket timeout limits
waiting for a database read, separate from pool acquisition.
The local Maven and Compose migration URLs omit `socketTimeout`.

Rolling back Liquibase changeset 006 intentionally leaves Quartz tables and
scheduler data intact: the migration cannot distinguish tables it created from
tables that already existed. To remove them manually, stop all schedulers using
the schema, back up the database, and have a DBA remove only tables confirmed
to be dedicated to Snowman, in foreign-key dependency order.

The six-second client lookup budget starts before the database read, so the
client-system call and any backoff use only the time left after the read.
To leave time for the database read, pool acquisition is capped at 3000 ms:
`JDBC_CONNECTION_TIMEOUT_MS` can set a shorter Hikari timeout (minimum
250 ms), but a higher value or zero uses the 3000 ms cap. Idle connection
validation is capped at the smaller of 1000 ms and the checkout timeout.
A checkout timeout fails the lookup
without calling client-system.
The caller also stops waiting at the six-second deadline, including if a
transaction stalls while starting or committing. The read-only lookup sets
a JDBC network timeout before transaction setup, capped at the remaining
budget plus 500 ms even if the URL sets `socketTimeout=0`. The pool restores
the normal timeout on reuse. Lookup workers are limited to the JDBC pool size,
up to 16. When workers are busy, at most four requests can queue until their
existing deadline. Further requests receive HTTP 503 immediately; admitted
requests also receive HTTP 503 if the database lookup does not finish in time.
When a verified IAP caller reads a client with no local projects, concurrent
lookups of the same client ID share one upstream enrichment slot. Each lookup has its own six-second
deadline; the shared call has its own six-second budget and is canceled if
no callers remain. If no slot is available for a new enrichment, the request
returns HTTP 503 without waiting, even after a successful database read.
At most eight requests, including the first caller, can wait on the same
client's shared enrichment. Further callers get HTTP 503 immediately.
By default, only the instance-wide and per-flight limits apply. Operators
can opt in to separate per-subject limits on starting and joining
enrichments, and to a combined per-subject limit on running and queued DB
lookups. An excess request receives HTTP 503 without changing authorization.
The connect timeout applies when establishing a new connection. The read timeout
caps each attempt's wait for response headers and, separately, the total time
to receive the complete response body after headers arrive. Both phases must
fit within the same six-second lookup budget.
At JVM startup the app sets `jdk.httpclient.disableRetryConnect=true` and
`jdk.httpclient.redirects.retrylimit=1` before the first JDK HTTP request. The
client-system loop then emits one `client_system_rest_retry` event per retry.
The image entrypoint must not override these JVM-wide settings or make a JDK
HTTP request before the app's main method runs.
`CLIENT_SYSTEM_PROJECTS_URL` is validated at startup. Use an absolute `https://`
URL for remote client systems; `http://` is allowed only on loopback (including
the local default). Redirects must stay on the configured scheme, host, and port.
Project responses larger than 1 MiB are cancelled without retry, leaving the
local client result unchanged.

On IAP-protected API hostnames, the approved IAP group is the access
gate for `/client`, `/project` and `/employee` in this rollout. In both
deployment modes, `/employee` reads require a verified assertion for a
configured audience, but no admin or additional role. `GET /client/{id}`
also requires a verified assertion in both modes. Missing, invalid, and
wrong-audience assertions get HTTP 401 before lookup, even for an unknown
ID. Verified callers get HTTP 200 for known IDs (with enrichment where
applicable) or HTTP 404 for unknown IDs. Protected reads and IAP denials
carry `Cache-Control: no-store`.
Every Cloud Run response to an IAP-verified request carries
`Cache-Control: no-store` and `Vary: X-Goog-IAP-JWT-Assertion`.

In either deployment mode, IAP-asserted requests other than GET or HEAD
return HTTP 403 if `Sec-Fetch-Site` is `cross-site` or `same-site`, even
for an allowlisted origin. Without `Sec-Fetch-Site`, a present `Origin` (or
`Referer` if `Origin` is absent) must match the request origin, an absolute
HTTP(S) `IAP_AUDIENCE` origin, or an origin in `ALLOWED_WRITE_ORIGINS`.
Backend resource-path audiences do not add an origin. Cloud Run uses the
GFE's forwarded HTTPS scheme and the request host, not
`X-Forwarded-Host`. DC trusts the forwarded scheme and host only when
Jetty binds to loopback and the immediate peer is loopback; the TLS listener
must overwrite both headers. Same-origin forms remain supported.
Programmatic IAP clients may omit all three browser headers.

For deployments that use a remote broker, set `JMS_BROKER_URL` to its TLS listener
(for example, `ssl://broker.example.com:61617`) and ensure the JVM trusts the
broker certificate. Keep broker credentials in `JMS_USERNAME` and `JMS_PASSWORD`,
not in `JMS_BROKER_URL` userinfo or query parameters.
When either credential is set, non-loopback endpoints must use `ssl://`.
Credentialed failover uses only its configured endpoint list and
ignores broker-pushed endpoint updates and reconnect commands.
Before allowing broker traffic over HA VPN, verify every DC broker runs
ActiveMQ Classic 5.19.11+ in 5.x or 6.3.2+ in 6.x and record the oldest
verified version in `dc_vpn.broker_version`. Follow the
[foundation's broker checks](infra/gcp/README.md) before opening access.
This revision uses ActiveMQ Classic client 6.3.3; changing the app client
does not patch a separate broker. Check each endpoint against the
[current broker advisories](https://activemq.apache.org/components/classic/security).
To test the packaged JAR on Java 17, run
`java -cp target/Snowman.jar src/test/scripts/ActiveMqCompatibilitySmoke.java /path/to/apache-activemq-6.3.3`.
Use a Classic 5.19.11 distribution for the mixed-version run. This tests
broker compatibility, not compatibility with deployed consumers.

MySQL health uses a dedicated one-connection pool with the same JDBC settings
as the application pool, so API pool saturation does not make the probe fail.
Allow for that extra connection per normal instance. Maintenance mode starts
only a health pool. At most one probe runs per instance, and its result is
shared for one second.
`/health` requests arriving during an active probe return the last result
without waiting, or HTTP 503 if no probe has finished yet.
`GET /health` returns HTTP 200 when the probe succeeds and HTTP 503 when it
fails. Locally, the JSON is `{"status":"UP"}` or `{"status":"DOWN"}`. On Cloud
Run it includes the revision from `K_REVISION`, for example
`{"status":"UP","revision":"snowman-00001-abc"}` or
`{"status":"DOWN","revision":"snowman-00001-abc"}`.

For Cloud SQL capacity planning, budget the application pool plus one
`/health` connection per normal instance, including overlapping revisions,
and one health connection per maintenance instance. Reserve capacity for
Liquibase, replication, and operators separately.

The server drains in-flight HTTP requests on SIGTERM, then closes the
application context, scheduler and connection pools.
Quartz does not wait for running jobs. If cleanup stalls, for example on an
unresponsive database, the JVM exits with status 1 after 8.5 seconds to stay
within Cloud Run's 10-second shutdown window.

Well before the cutover write freeze, verify the DC MySQL source is ready
for GTID replication:

```sql
SELECT @@GLOBAL.gtid_mode, @@GLOBAL.enforce_gtid_consistency;
```

Both values must be `ON`. If either is not, complete the MySQL GTID
transition and verify DMS is healthy before scheduling cutover. For the
reverse channel, confirm the promoted Cloud SQL instance will have GTIDs
and binary logging enabled, with retention long enough for DC to catch up.
Verify DC can reach Cloud SQL over TLS using the replication account and the
instance's private `*.sql-psa.goog` certificate name. Rehearse the
[authenticated reverse channel](#authenticated-reverse-channel) before the
production freeze; require `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'`.
Follow [#86's manual server-certificate rotation](https://github.com/COG-GTM/monolith-enterprise-application/blob/c48d0bda6e56578ee58371c1f2fffcd3f4899d90/infra/gcp/README.md#rotate-the-cloud-sql-shared-ca-server-certificate):
check expiry monthly and schedule rotation at least 60 days before expiry.
Verify the servers have distinct replication identities. Before using GTID
auto-positioning for DC, verify that its executed GTID set matches the
cutover baseline and that Cloud SQL retains any transactions DC needs.
Resolve any mismatch before allowing Cloud Run writes.

Before the DMS full dump starts and before deploying the hardened build on
DC, apply the Liquibase changesets on DC MySQL, including Quartz (006),
`user.iap_subject` (007), and Quartz schema validation (008). It validates the
eleven named Quartz JobStore base tables, including exact primary-key
columns and order, signed numeric types, string widths, BLOB capacity,
nullability, and extra required columns without defaults;
other `QRTZ_`-prefixed tables and views
do not block it. Resolve any incompatibilities in those JobStore tables.
Pass the [legacy user-delete block gate](#legacy-user-delete-block-gate)
before the `user.iap_subject` backfill and the hardened DC rollout. Backfill
only for existing `/user` callers with
verified owner mappings as described below. Notify callers that relied on `password` in
`/user` responses before the hardened DC deploy; responses never include it,
even when ownership enforcement is off. Identify callers that read `/user`
directly on DC Jetty before moving them behind IAP. Migrate legacy GET callers of
project create, update, and delete before that deploy. Those GET requests now
return HTTP 405. Use `POST /project/create`, `POST /project/update`, and
`DELETE /project/{id}/delete`, respectively, through IAP. Hardened
`/employee` and `/client` reads and writes, and `/project` writes require a
verified IAP JWT for a configured audience in every mode; missing, invalid,
or wrong-audience assertions return HTTP 401. A valid non-admin assertion
is sufficient. Legacy unauthenticated `/employee` readers will receive
HTTP 401 after the hardened DC switch, as will legacy unsigned client
readers. Move them to verified IAP-backed access or drain them before
switching. Unsigned `/project` and `/app/info` reads share a bounded
budget in DC mode. An unsigned `POST /user/update` returns an empty
HTTP 500 before lookup only with ownership enforcement off; hardened DC
returns HTTP 401. With ownership enforcement off, unsigned
`DELETE /user/{id}/delete` returns an empty HTTP 200 for bound, unbound,
and missing users. It never looks up or deletes a row or changes bindings.
Jetty intentionally returns an empty HTTP 405 for TRACE and TRACK before
IAP checks, password-query validation, or maintenance handling in every
mode. Neither method mutates state or echoes request headers.
On Cloud Run, every path except
exact `/health`, `/health/`, and `/app/info` requires a verified assertion,
including reads and requests to unmapped paths. Follow the [parallel DC rollout in
#89](https://github.com/COG-GTM/monolith-enterprise-application/blob/65d49164d7bee296b57f71ca6362d4724c4d420e/README.md):
run the hardened build behind the verification hostname alongside the
old listener. Keep existing routes on legacy Jetty except for the blocked
`/user` deletes. On the DC TLS listener host, set
`HTTP_BIND_ADDRESS=127.0.0.1` and forward to the Jetty loopback port.
The listener must overwrite `X-Forwarded-Proto` with `https` and
`X-Forwarded-Host` with the validated public authority, including any
non-default port. Before admitting traffic, verify the bind is loopback
only and client-supplied values do not reach Jetty, per the
[listener checks](docs/migration/cloud-run-releases.md#dc-jetty-listener-checks).
Use the exact production foundation `dc_app_iap_audience`
output and keep `QUARTZ_ENABLED=false` on hardened DC throughout cutover,
including through restarts. Before retiring the old listener,
require the signed-in owner/admin `GET /user/{id}` canary to return HTTP
200 and the expected record without a `password` field, then confirm the
migrated readers can read their authorized rows on the DC verification
hostname. Keep that hostname read-only during the parallel rollout.
Before retiring the old listener, verify that all client and project readers
have moved to an approved replacement serving their routes. Writes on the
hardened app do not invalidate the old JVM-local EhCache.
Before moving writers, the invoice-system and payroll-system owners must
each verify that their deployed consumer reads its fixture from the deployed
broker. Produce fixtures with Snowman's packaged 6.3.3 client, include nested
projects in both, and have each owner confirm the complete message body.
The local broker smoke does not satisfy this gate.
Before the production freeze, require the
[real-provider staging password recovery drill](infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance):
a partial reverse-replication password rotation, a fresh retry with a
bumped version, and a successful replica login with the latest secret
after the separate database-only TLS apply and connector check.
Early production writer handoff is not supported. Except for the
[legacy user-delete pause](#legacy-user-delete-block-gate), legacy writers
stay on the legacy DC app until the normal freeze, then drain there.
The freeze does not wait for an early production writer canary.
Before cutover, rehearse an IAP-backed replacement for each writer and
method/route on the matching staging API with the intended credentials and
disposable data; verify the expected database result. The DC verification
hostname is read-only, pre-DNS Cloud Run returns 503 while pinned to
maintenance, and `dc_writer_replacement` is a temporary canary route, not
a production handoff destination. Do not enable writes on the hardened app while
legacy writers still use the shared database, or reopen the legacy listener
as a fallback after the freeze. Keep hardened DC Quartz disabled before the
freeze; disable legacy automatic restart and verify the legacy JVMs have exited
at the freeze. Pre-DNS never takes writes. If the inventory includes
programmatic writers, stop before the freeze until a separate fail-closed
production write-canary path has been approved and rehearsed. Do not use
pre-DNS, the private tag, or lift the primary deny as a substitute.
Require the dedicated live IAP backend's exact assertion audience in the
serving revision's `IAP_AUDIENCE`. Verify it against that backend and
require an authenticated canary read before the freeze; recheck the
serving writable revision against the live backend before any approved
canary writes. Follow the [release runbook](docs/migration/cloud-run-releases.md)
for the protected `PROGRAMMATIC_WRITER_CANARY_BACKEND` and
`PROGRAMMATIC_WRITER_CANARY_IAP_AUDIENCE` values from #86's Terraform
output once available. This check does not authorize programmatic
production writes or allow reuse of the browser canary audience.
Run browser writer canaries on the final hostname
after DNS, under a verified principal-scoped write fence with routine
writes paused. Restore the full block if any check fails. Run browser writer
canaries from the real application origin with the browser-generated
`Sec-Fetch-Site` unchanged. A 403 or a canary requiring a different origin
or modified header blocks writer sign-off. Headerless CLI canaries count
only for programmatic writers. The hardened build with #89 `5479dc1`
rejects signed writes carrying `cross-site` or `same-site`.
Signed `/employee` create and update still return the pre-existing HTTP
500 seen on legacy main. Do not count either as a successful canary.

**Primary IAP writer pre-freeze gate:** In a separate interactive Terraform
apply, set `cutover_api_read_only = true` before writer sign-off. For every writer principal, use
its existing primary IAP grant and production identity to make a signed, read-only GET to a protected
route on the primary hostname. Pin the connection to the production load
balancer IP before DNS moves, retaining the primary hostname for TLS and
HTTP routing. Require the expected authenticated read response or, while
the backend is in maintenance, an authenticated 503 correlated with the
revision log. The latter proves primary IAP access, not route-level
authorization. Staging or pre-DNS canary credentials do not substitute
for this gate. Verify #86's effective primary backend IAP policy
(`iap_access_members` and inherited/group grants), `load_balancer_ip`, the
numeric `iap_audience`, and, for programmatic writers,
`iap_programmatic_client_id`. Stop before freeze if any principal cannot
prove primary access. Keep `cutover_api_read_only = true` and the isolated
browser listener closed during sign-off. Require a matching primary IAP
backend log and verify a disposable write probe receives HTTP 502 with
the matching enforced priority-10 deny log.

**Browser writer pre-freeze gate:** Verify each real application origin
(scheme, host, and effective port) equals the final primary API origin.
From the real browser and production IAP identity, send a signed read-only
GET directly to the primary API hostname, pinned to the primary load balancer
IP before DNS with TLS validation. Verify exactly one browser-generated
`Sec-Fetch-Site: same-origin`. Require the authorized read response or the
authenticated maintenance 503 correlated with the Cloud Run revision log.
Do not substitute a pre-DNS host, a CLI, or a modified header.
Separate-origin browser writes are unsupported and `ALLOWED_WRITE_ORIGINS`
does not override Fetch Metadata. If there are browser writers, require
#86's principal-scoped primary write fence to be rehearsed before freeze;
if the fence or any browser read cannot be verified, do not start cutover.

Announce the planned read outage to migrated DC verification-hostname
readers before the freeze. It starts when that endpoint enters maintenance
at the freeze and ends only after production DNS moves and affected readers
verify signed-in reads on the primary Cloud Run API, including a passing
authorized NAT64 read from every recorded DNS64 client network unless
"no DNS64 clients" was recorded. An IPv4 or proxied read does not satisfy
that NAT64 gate. At the DNS move,
replace the primary A record with Terraform's `load_balancer_ip` IPv4
and remove legacy AAAA records. Before sending IAP credentials to the
DNS-resolved primary hostname, require the load balancer's IPv4 as the
only A answer from both authoritative and client-side DNS, and no
authoritative AAAA answers. A client AAAA is acceptable only if it uses
the NAT64 prefix recorded for that resolver before the freeze and embeds
exactly that IPv4 per RFC 6052.
Any other AAAA answer blocks the IAP probe. Wait out cached legacy
answers and recheck. Before freezing production writes, record each
DNS64 resolver's NAT64 prefix and rehearse the DNS checks and a signed-in
staging read from a representative IPv6-only DNS64 network. Record the
DNS results, NAT64 peer address, and authorized response, or record
"no DNS64 clients" if none uses DNS64. After production DNS moves, require the authorized read
from each affected DNS64 client network over NAT64. Record HTTP 200
and the connected peer matching a validated synthesized AAAA answer
using the [runbook probe](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases).
Do not widen pre-DNS
access or lift a write fence to avoid the outage.

**Per-caller capacity gate:** Staging and production require positive
`CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER` and
`CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` values managed by Terraform. Zero is
for disposable Compose capacity smoke only. Follow the
[release runbook](docs/migration/cloud-run-releases.md#per-caller-capacity-gate)
for the ranges, staging rehearsal, and live revision checks before freezing
writes or shifting traffic to a replacement.

DMS copies the schema, Liquibase changelog, and
backfilled rows to Cloud SQL. Before the maintenance restart, run this
read-only check against the DC application schema. It must return one row:

```sql
SELECT COLUMN_NAME
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'user' AND COLUMN_NAME = 'iap_subject';
```

Before freezing writes, use the exact-commit staging resume selected by
`staging_release_run` in the production dispatch. Staging first publishes
the digest and stops; a separate staging dispatch resumes only after the
operator runs Liquibase. Use the verified execution ID from the staging
**resume** summary, not the publication or production run, to find the update logs. Require
those exact execution logs to show that repeatable Quartz schema
validation (008) ran and passed. A status or changelog comparison alone
does not execute 008. Verify that exact image against a staging or
DC-snapshot copy (only repeatable 008 may be pending), and compare
all 14 resolved changelog filenames with DC's `DATABASECHANGELOG` by changeset
ID and author. Use the [release runbook's comparison](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases).
For a release-container rehearsal using the Cloud SQL socket factory,
mount the migration identity's ADC file read-only for both status and
update, even when using a MySQL password. For Cloud SQL IAM database
authentication, use the socket factory and leave the database password
unset. See the [release-container procedure](infra/gcp/README.md#rehearse-the-liquibase-status-job-in-staging).

Before freezing writes, pass the [pre-DNS IAP isolation gate](docs/migration/cloud-run-releases.md#pre-dns-iap-isolation).
Use #86's dedicated `snowman-predns` backend on `predns_hostname`. Limit
`predns_iap_access_members` to approved programmatic read-probe principals
or vetted groups containing only those principals. Scope their grants to
`predns_hostname` and the exact fixtures in `predns_read_probe_paths`. If all writers are browser-only,
use one individually approved programmatic verifier as the sole member
for the maintenance and client-enrichment reads. Give it no app-admin
privileges and do not use it for writes. Do not add other read-only testers:
IAP grants are not method-scoped and Cloud Armor evaluates requests before
IAP, so an email header cannot be used to restrict writes. In addition,
a signed-in ordinary production user who is not approved for pre-DNS
probes must receive an IAP-generated 403 on both `/app/info` and the
exact listed fixture used by the approved probe.
Before freezing writes, rehearse the digest-only app copy in staging
between separate Artifact Registry repositories, then run the production
manifest check against the destination using the production deploy
identity. Record the repositories, identity, expected and computed
digests, and results. CI covers this check only with mocks; do not freeze
without passing live staging evidence. Follow the
[registry rehearsal gate](docs/migration/cloud-run-releases.md#pre-dns-iap-isolation).
For the actual cutover, if the registries are separate, have the release
operator copy the exact-commit staging-verified digest to production by
digest, without tagging. Verify that it resolves to the same digest in
production. Before publishing pre-DNS, stage that production image
reference with no traffic, maintenance on and Quartz off. Verify
the Ready revision, its resolved digest, mode flags, and `IAP_AUDIENCE`
against the exact primary
and pre-DNS assertion audiences (`iap_audience` and the
`predns_backend_iap_audience` output, which matches `predns_iap_audience`).
Then pin it by name, clear old tags and verify the live pin while
production DNS remains on DC.
Use a build containing [#89 `26433f5`](https://github.com/COG-GTM/monolith-enterprise-application/commit/26433f556d83ab6493f6bf4d84d2e20cd42e10fe) or equivalent
so app IAP verification runs before the drain. Require a signed-in
`GET /user/{userId}` from an approved programmatic read-probe principal (or
`GET /client/{id}` for the known enrichment fixture from the designated
browser-only verifier) to return HTTP 503
with `Retry-After: 60`, matching the revision's request log. This proves
assertion acceptance, not row access. In isolated Cloud Run staging, an
unsigned request on that protected path through the pre-DNS load balancer
must get an IAP-generated 401 or HTTP 302 to Google sign-in. Do not follow
redirects or enable the Cloud Run default URL to test it. The app-level
401 is covered by #89's maintenance tests.
Prove both JWT audiences before the freeze using
the approved production candidate digest in staging with maintenance
off and the exact staging backend audiences. Repeat with the exact
production audiences after production maintenance lifts and before
writer canaries or DNS cutover.

Before the initial DMS load, create `snowman_replication_probe.markers`
on DC outside the app schema and include it in the load and CDC. Keep it
outside reverse replication filters and do not grant app or Liquibase
access. Before the freeze, verify the table exists on both sides without
writing to the Cloud SQL destination, compare the numeric MySQL 8.0
versions (Cloud SQL must be no newer than DC), and verify the Cloud SQL
maintenance deny period covers cutover through the rollback window.
Recheck versions after maintenance.

Before freezing production writes, record the DC app and Liquibase accounts,
hosts and exact write privileges with `SHOW GRANTS`. Rehearse the exact
revokes, captured source GTID execution, and applied source binlog file
and position in staging as described in the
[release runbook](docs/migration/cloud-run-releases.md#pre-dns-iap-isolation).
Before freezing production writes for first cutover or return, follow
[#86's revision-aware health preflight](https://github.com/COG-GTM/monolith-enterprise-application/blob/e0b6c9cb54e240355fdb6a5a57344c9f83acbb68/infra/gcp/README.md#revision-aware-health-preflight).
Require staging HTTP 200, `UP`, and the serving revision for the exact
approved app digest. Repeat the rehearsal and do not freeze if the evidence
is missing or the digest changes.
Also pass the [API rate-limit preflight](docs/migration/cloud-run-releases.md#api-rate-limit-preflight):
record staging evidence that representative callers sharing a NAT receive
no HTTP 429s. Configure staging's own `api_rate_limit` and collect that
evidence before any staging apply that attests, fences, or routes the API
to DC. Verify the rehearsed per-source-IP threshold is live before
freezing writes. #86 blocks attestation, the write fences, and switching
the API to DC until a threshold is configured. DC verification reads
and the synthetic probe share that backend's optional per-source throttle.
Keep `api_rate_limit` configured in production after DC retirement,
even with every fence off.
Configure on-call notification channels before the first production
Terraform plan, including the targeted DMS bootstrap plan.
Verify live paging after confirming the named maintenance revision serves
100% of Cloud Run traffic and before the freeze, using the
[production paging preflight](docs/migration/cloud-run-releases.md#production-paging-preflight).
Use the runbook's source IP, count, interval, and below/above-threshold
HTTP results as DC switch evidence; DC API backend logging stays off.

The optional IAP-gated DC writer route may be prepared with the primary
priority-10 deny active. Keep it unused until legacy writers drain;
return and failback fences still block this pre-cutover route.
At the freeze, pause and drain legacy writers and Quartz, disable automatic
restart, and verify every writable legacy DC JVM has exited. Keep the
hardened endpoint in maintenance with Quartz off except for an optional
IAP writer canary after the drain, as described in the
[release runbook](docs/migration/cloud-run-releases.md#dc-writer-route-at-cutover).
Before fencing DC MySQL and capturing the DMS boundary, confirm any
temporary DC writer route has been drained and removed. The freeze does
not depend on running that canary. Revoke the recorded write
grants while preserving health reads, verify `super_read_only`, and drain
non-replication sessions except verified read-only health connections.
Leave DMS connected. Check
the process list and `information_schema.innodb_trx` to confirm no write
transactions remain before recording the GTID/binlog
boundary. Before promotion require fresh zero DMS lag and no errors,
destination-side evidence that DMS applied through the fenced position,
and proof that unpromoted Cloud SQL executed the captured DC GTID set.
On Cloud SQL require `GTID_SUBSET('<DC_BOUNDARY_GTID_SET>', @@GLOBAL.gtid_executed) = 1`.
The replication read position or lag alone does not prove application.
Verify the DC source GTID set remains unchanged using `GTID_SUBSET` in
both directions and record the DMS job, sample time, and applied-position evidence.
Before promotion, require only repeatable 008
to appear pending on a fresh DC snapshot with the same image, and compare
the final DC changelog with the pre-freeze manifest. Do not run Liquibase
on the unpromoted DMS destination.

<a id="retain-the-frozen-dc-changeset-manifest"></a>
While the DC write fence is still active and before promotion, export the
frozen DC changeset identities. Use the verified read-only `snowman-dc`
login path for `DC_SCHEMA`. Set `CUTOVER_RECORD_DIR` to an existing absolute
directory in the retained operator record, restricted to authorized
operators and accessible after promotion. Do not use the rehearsal's
temporary directory. Record the printed file path and SHA-256 in the
cutover record alongside the DMS boundary. Stop if export or retention fails.

```bash
set -euo pipefail
: "${DC_SCHEMA:?Set the frozen DC application schema}"
: "${CUTOVER_RECORD_DIR:?Set the restricted, retained operator record directory}"
[[ "$CUTOVER_RECORD_DIR" == /* && -d "$CUTOVER_RECORD_DIR" ]]
umask 077
manifest=$(mktemp "$CUTOVER_RECORD_DIR/dc-changelog-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX")
mysql --login-path=snowman-dc --database="$DC_SCHEMA" --batch --raw --skip-column-names \
  -e 'SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG' \
  | LC_ALL=C sort > "$manifest"
[[ $(wc -l < "$manifest") -eq 14 ]]
hash=$(sha256sum < "$manifest")
printf 'DC_CHANGESET_MANIFEST=%s\nDC_CHANGESET_SHA256=%s\n' "$manifest" "${hash%% *}"
```

Before promotion, inspect every Cloud Run revision that can reach the primary,
including tagged, prestarted, and min-instance revisions at zero traffic.
All that remain must have `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false`
until reverse replication is verified. Pin a safe revision, remove traffic
and tags from unsafe revisions, and delete them. A revision's minimum
instances cannot be changed in place. Before promoting, confirm the deleted
revisions are absent from the live revision list and no instances remain.
Verify that the named, Ready maintenance pin runs the exact staging-verified
image and that the live health response names that revision. Correlate it
with the Cloud Run request log. Require 200/UP if the destination app IAM
user is registered; otherwise expect 503/DOWN.
Record the exact pinned maintenance revision in the protected production
variable `CLOUD_RUN_CUTOVER_DRAIN_VERIFIED` only after the checks pass.
Clear the attestation if the inventory can no longer be verified.
CI checks that this attestation matches the live pin; the custom CI role
cannot list or delete revisions.
<a id="compare-the-promoted-changeset-manifest"></a>
After promotion and before switching DNS, recheck the exact MySQL
versions and keep writes frozen if Cloud SQL is newer than DC. Compare the
promoted database with the retained frozen DC manifest, not a new DC export.
Set `DC_CHANGESET_MANIFEST` and `DC_CHANGESET_SHA256` from the cutover record.
Use a verified read-only MySQL login path named `snowman-promoted` for
`PROMOTED_SCHEMA` on the promoted instance. Stop with writes frozen if the
manifest is missing or either check fails.

```bash
set -euo pipefail
: "${DC_CHANGESET_MANIFEST:?Set the retained DC manifest path from the cutover record}"
: "${DC_CHANGESET_SHA256:?Set its recorded SHA-256}"
: "${PROMOTED_SCHEMA:?Set the promoted application schema}"
hash=$(sha256sum < "$DC_CHANGESET_MANIFEST")
[[ "${hash%% *}" == "$DC_CHANGESET_SHA256" ]]
promoted=$(mysql --login-path=snowman-promoted --database="$PROMOTED_SCHEMA" --batch --raw --skip-column-names \
  -e 'SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG' | LC_ALL=C sort)
printf '%s\n' "$promoted" | diff -u "$DC_CHANGESET_MANIFEST" -
```

Set protected production's `CLOUD_SQL_INSTANCE_NAME` to the promoted
instance and `APPROVED_LIQUIBASE_DIGEST` to the Liquibase digest from the
successful same-commit staging resume. Use Terraform's `predns_hostname`
as production `HEALTH_HOST` until verifying primary DNS points to the
production load balancer, then switch it to Terraform's `domain`.
Follow the [release runbook](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases)
for the pre-freeze production dispatch, guard settings, pending-changeset
checks, and the named operator's required post-promotion Liquibase
`update` that validates Quartz while writes remain frozen.
Establish and verify DC reverse replication before switching DNS or allowing
Cloud Run writes, following the
[#86 Terraform runbook](https://github.com/COG-GTM/monolith-enterprise-application/blob/11e97b37e2dda46c97a483f08b34ea202311ae29/infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance),
including the system-schema filter before starting the reverse channel.
Prevent automatic replication startup on DC MySQL and verify the setting
after startup:

| DC MySQL version | Startup guard | Verification |
| --- | --- | --- |
| 8.0.17–8.0.23 | `skip-slave-start` | Check the effective MySQL server configuration or the running server's `--skip-slave-start` argument. These releases do not expose a system variable. |
| 8.0.24–8.0.25 | `skip-slave-start` | Require `SHOW GLOBAL VARIABLES LIKE 'skip_slave_start';` to return `ON` (or `SELECT @@skip_slave_start;` to return `1`). |
| 8.0.26 and later | `skip_replica_start=ON` | Require `SHOW GLOBAL VARIABLES LIKE 'skip_replica_start';` to return `ON`. |

<a id="mysql-replication-commands-by-version"></a>
<a id="authenticated-reverse-channel"></a>

Use the exact Cloud SQL certificate hostname as `SOURCE_HOST` (not an IP
or alias). Require `SOURCE_SSL=1`, `SOURCE_SSL_VERIFY_SERVER_CERT=1`, and
`SOURCE_SSL_CA` set to the absolute path of #86's pinned Cloud SQL server
CA bundle on DC. For `CHANGE MASTER TO`, use the matching `MASTER_HOST`,
`MASTER_SSL=1`, `MASTER_SSL_VERIFY_SERVER_CERT=1`, and `MASTER_SSL_CA`.
Use #86's dedicated replication client certificate and key as configured
for that account. Require the certificate hostname, private DNS mapping,
CA bundle, and channel setup for both cutover and in-window return.
Encryption without server identity verification is not sufficient.
Before configuring the staging rehearsal, promoted, or rebuilt return
channel, verify the SHA-256 of the installed pinned PEM against the
approved bundle. Record the certificate hostname, absolute file path,
and hash with the channel evidence.

Before starting the channel, require
`GTID_SUBSET('<SEED_EXECUTED_GTID_SET>', @@GLOBAL.gtid_executed) = 1`
on DC for the verified Cloud SQL seed. Use `SOURCE_AUTO_POSITION=1` on
MySQL 8.0.23 or later and `MASTER_AUTO_POSITION=1` on older supported
minors. Use the commands for the DC MySQL version:

| DC MySQL version | Configure | Filter before start | Start | Check | Stop | Remove |
| --- | --- | --- | --- | --- | --- | --- |
| 8.0.17–8.0.21 | `CHANGE MASTER TO` with `MASTER_*` options | `CHANGE REPLICATION FILTER` | `START SLAVE` | `SHOW SLAVE STATUS` | `STOP SLAVE` | `RESET SLAVE ALL` |
| 8.0.22 | `CHANGE MASTER TO` with `MASTER_*` options | `CHANGE REPLICATION FILTER` | `START REPLICA` | `SHOW REPLICA STATUS` | `STOP REPLICA` | `RESET REPLICA ALL` |
| 8.0.23 or later | `CHANGE REPLICATION SOURCE TO` with `SOURCE_*` options | `CHANGE REPLICATION FILTER` | `START REPLICA` | `SHOW REPLICA STATUS` | `STOP REPLICA` | `RESET REPLICA ALL` |

Use `FOR CHANNEL 'channel_name'` on each statement for a named channel.
On DC, verify the channel in the staging rehearsal, on the promoted source,
and again when rebuilding the return channel. Use the configured channel
name instead of `''` for a named channel:

```sql
SELECT CHANNEL_NAME, HOST, SSL_ALLOWED, SSL_CA_FILE, SSL_VERIFY_SERVER_CERTIFICATE
FROM performance_schema.replication_connection_configuration
WHERE CHANNEL_NAME = '';
```

Require exactly one row for the intended channel, the expected Cloud SQL
certificate hostname, `SSL_ALLOWED = 'Yes'`, the pinned CA file path,
and `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'`. In staging, prove both a
mismatched hostname and an unrelated CA fail to connect. Stop if
verification fails; never bypass server verification.

On the stopped channel, install the system-schema filter before startup,
including when recreating a reset channel or after a MySQL restart.
Use the configured channel name; `''` selects the default channel.

```sql
CHANGE REPLICATION FILTER
  REPLICATE_IGNORE_DB = (mysql, cloudsqladmin, information_schema, performance_schema, sys)
  FOR CHANNEL '';
```

Confirm any additional Cloud SQL-managed schemas with the DBA. Verify
that `Replicate_Ignore_DB` lists all intended exclusions before starting.
Verify both replication threads are running without errors and DC has
reached the recorded position.

After confirming the DC Quartz JVM has stopped and cannot restart, require
zero `SCHED_NAME = 'snowman'` rows with a check-in in the last 22.5 seconds
in the promoted primary's `QRTZ_SCHEDULER_STATE` before turning on Quartz
via Terraform. Leave stale DC
rows for Quartz to clean up. #86 defaults to maintenance on and Quartz off;
only set Terraform's `cutover_reverse_replication_verified` after the
approved post-promotion Liquibase update runs and passes repeatable 008,
reverse replication is verified, and both Quartz checks pass. Set
`cutover_reverse_replication_instance_name` to the active
`cloud_sql_instance_name`; clear both attestation inputs before a new
DMS promotion or PITR adoption. In both rollback-window PITR branches,
complete step 1 of the [API fence handoff](docs/migration/cloud-run-releases.md#hand-off-the-cloud-run-api-fence)
to restore workload IAM, then verify the maintenance pin and both
workload logins. Defer only handoff steps 2 and 3 to the applicable PITR
branch. For healthy-DC PITR,
install and verify the priority-10 write deny on the primary and any
configured pre-DNS Cloud Run API policies before rebuilding reverse
replication from the restored instance. Keep the priority-0 forced deny
live until re-attestation after the GTID, zero-lag and Quartz checks.
If DC cannot serve health, use the
[Cloud Run-only PITR branch](docs/migration/cloud-run-releases.md#recover-when-dc-cannot-serve-health):
keep the API on Cloud Run and move health, if it was on DC, before the
forced deny when possible. If the deny is already
live and the four former-primary workload IAM grant deletions are
pending, apply them separately first so the health plan changes only
the URL map. Apply only the reviewed, untargeted health plan and verify
the live URL map. Verify on the primary
hostname under the forced deny and skip private tag verification. Keep
the priority-0 forced deny through reconciliation and verification of the
pinned recovery revision. Before removing it, verify the template and
the 100% named pin against the approved digest, restored connector and
verified environment.
Reject a saved plan with any Cloud Run service or revision change.
DC failback stays unavailable until DC is repaired and reverse replication
is re-attested. Run [both timed staging PITR rehearsals](docs/migration/cloud-run-releases.md#timed-staging-pitr-rehearsals).
Inject the outage immediately after the final primary marker is acknowledged
and count the measured acknowledgement-to-outage delay in the rehearsal RPO.
The healthy-DC drill must recover the exact primary-only synthetic marker;
loss approval applies only to actual PITR data loss.
On either path, missing evidence, RPO over five minutes, or RTO over one
hour blocks production cutover. RTO ends when normal Cloud Run traffic
resumes after the canaries and `LATEST` rechecks.
Both rollback-window paths and [PITR after DC retirement](docs/migration/cloud-run-releases.md#pitr-after-dc-retirement)
require removing former-primary tags and
verifying the revision and scheduler drain before recording the final
commit boundary, reconciling, or enabling Quartz. If the former primary is
unreachable, record drain and no-connector evidence instead of live Quartz
table checks. Do not stage a Quartz-enabled recovery revision before
the verified drain, even with no traffic. Healthy-DC reconciliation
includes commits from the former primary's final post-drain GTID set,
not just those applied on DC. An unknown boundary or unreadable
post-restore transaction requires explicit, recorded data-owner approval
of the unknown loss.
If a PITR canary POST gets no response, restore the write deny, drain
in-flight writes, and rerun the exact-name lookup. Never retry the POST.
Keep production CI
blocked until the operator completes the checks in the release runbook and
sets the protected `CLOUD_RUN_CUTOVER_COMPLETE=true` variable.
Changing Cloud SQL client-certificate mode restarts the instance; pause
releases and use the runbook's separate database-only apply and connection
check, not a release or routing apply.
Before routing any Cloud Run traffic to the writable API revision, confirm
`cutover_api_read_only` remains enabled on the primary backend and verify the live
priority-10 Cloud Armor `deny(502)` for non-GET/HEAD requests and the
project delete path on every method.
Keep the dedicated pre-DNS backend's permanent priority-10 deny and IAP
grants restricted to the pre-DNS hostname and exact approved read-probe
paths, independent of the primary cutover and return flags. Stop with
Cloud Run pinned to maintenance if either policy cannot be verified.
Inventory employee readers alongside `/user` readers. Before moving
production DNS, route 100% of Cloud Run traffic to the exact
verified API revision. Before DNS, require HTTP 200 for an authorized
`GET /user/{userId}` on `predns_hostname` from an approved programmatic
read-probe principal; this verifies app acceptance of the assertion.
Use an approved read-probe principal or, for a browser-only
inventory, the designated verifier to read a known client without local
projects and require the expected upstream project ID in the response.
Repeat the [normal-mode paging probe GET and HEAD checks](infra/gcp/README.md#paging-probe-isolation-check)
on the serving revision before DNS. Also
require every production employee reader to use its own IAP credential
for a signed `GET /employee/{id}` through the primary hostname pinned to
the Terraform load balancer IP with `--resolve` and `--noproxy '*'`, with
TLS verification intact. Keep DNS
unchanged and the primary write deny active for these probes. Missing HTTP 200
with the expected record blocks DNS cutover and legacy listener retirement;
keep those readers out of the pre-DNS canary allowlist. The `/user`
canary and post-DNS reads do not substitute for this gate. After DNS,
switch the migrated readers to the primary Cloud Run IAP hostname and verify a signed-in
`GET /user/{id}` returns the expected authorized record there. At the same
cutover, move the verified writer replacements to the primary Cloud Run
IAP hostname. They need IAP credentials and any endpoint-specific
authorization.
Before DNS, require an approved pre-DNS principal to get HTTP 200 on a
listed read-probe path and an IAP denial on an unlisted numeric fixture
path. Repeat the ordinary user's IAP-generated 403 on both the exact
listed fixture and `/app/info`. A bodyless POST to a listed path must receive HTTP 502 from the
permanent priority-10 deny without reaching the app. Also require an ordinary
user's write and a signed project-delete GET through the primary load
balancer to return HTTP 502 with matching priority-10 deny logs. Verify
no matching Cloud SQL client row before or after the write. Record the
approved disposable name before the request and do not
retry an inconclusive POST. Follow the [primary write block checks and
exact-row cleanup](docs/migration/cloud-run-releases.md#primary-cutover-write-block).
On failure, re-pin maintenance and keep the write block, DNS and writes
frozen. Browser writers do not canary pre-DNS. After DNS, from their real
origins on the final hostname, require an authorized read and an HTTP 502
write-deny probe with unchanged `Sec-Fetch-Site`. With routine writers
still paused, open only the [isolated IAP browser listener](infra/gcp/README.md#isolated-final-hostname-browser-writer-canaries)
for approved profiles on the final hostname. Keep public DNS and the
ordinary priority-10 deny unchanged; prove HTTP 502 and a matching deny
log for ordinary traffic before and during the canaries. If there are no browser writers, keep the full fence
until the applicable post-DNS checks pass. A 403 blocks authorized-write
sign-off. If a browser check fails, close the canary listener, restore
and verify the full block, and keep routine writes and CI paused. Reconcile
disposable writes before following the failback runbook. Remove the temporary
fence only after all applicable gates pass and the isolated listener is closed.
Keep the private `return-check` tag until the API revision
has 100% traffic; after tag removal verify fresh serving Quartz check-ins
and keep the maintenance revision until all post-DNS checks, including
browser canaries, pass. See the [release runbook](docs/migration/cloud-run-releases.md#first-rollout-and-ongoing-releases).
Do not sign off on cutover until each caller has verified an authorized Cloud
Run IAP call with its production identity for every route it uses.
Pre-DNS read probes do not count as writer canaries or primary access.
Rehearse programmatic owner-only self-delete in isolated staging with an
approved disposable row bound to that writer. Do not grant admin for this
check. Self-update is not a pass criterion: `saveUser` is unimplemented.
Use gated saved plans for targeted reverse-replication database work and
its DB IAM dependencies, the [outage-forced API fence](docs/migration/cloud-run-releases.md#dc-failback),
the failed pre-maintenance DC health rollback and the two rollback-window PITR health-only handoffs
[to DC](docs/migration/cloud-run-releases.md#pitr-during-the-rollback-window)
or [back to Cloud Run](docs/migration/cloud-run-releases.md#recover-when-dc-cannot-serve-health),
and the [return API fence handoff](docs/migration/cloud-run-releases.md#hand-off-the-cloud-run-api-fence).
Review health-only saved plans without `-target`; compare the entire URL
map before and after. Only exact `/health` routing
and its URL-map tests may change. Use interactive applies for other Cloud Run or routing changes. For
database-only applies, keep CI paused from before planning until both live image
digests have been [checked after apply](docs/migration/cloud-run-releases.md#verify-digests-after-a-database-only-apply).
Before any routing change, verify each `iap_access_members` caller has
access on the production main and DC API IAP backends (not DC verification).
Require each reader to complete a read through production main IAP after DNS
moves. A pre-DNS canary read does not satisfy this main-backend check.
Migration through `iap_access_members` does not grant Cloud Run write
access; these reader identities stay read-only after the fence lifts.
Never delete a production writer's own row as a canary: this would remove
the writer's unique `iap_subject` binding.

Each browser admin uses
its real origin on the final primary hostname after the fence probe.
Each sends `DELETE /user/{id}/delete` for its own approved disposable
test row, not the row bound to the writer. Require HTTP 200 and confirm
deletion. For an owner-only browser writer, require a signed read of its
live row and a signed DELETE of a different disposable row. In the
browser inspector, verify the request went directly to the final primary
hostname with exactly one unmodified, browser-generated
`Sec-Fetch-Site: same-origin`. Require HTTP 403 from Cloud Run in the
matching load-balancer log (`statusDetails: response_sent_by_backend`)
and verify the row remains intact. A 403 alone does not pass.
Prove self-delete with a dedicated
non-admin browser identity bound to a disposable row in isolated staging.
For cross-user deletes, each writer's verified `sub` must
be in `IAP_ADMIN_SUBJECTS`; another writer's success does not count. User create
and update are not implemented in this build. Stop the handoff if a check fails.

Permanently retire the legacy listener only after the verified production
IAP writer switch and expiry of the old DNS TTL. Keep DC in maintenance and
listening until the old DNS TTL expires after the switch. For requests
without a password query parameter, Cloud Run maintenance checks IAP
before draining: protected paths return HTTP 401 without a valid
assertion. With a valid assertion, non-GET/HEAD requests with
`Sec-Fetch-Site: cross-site` or `same-site` return HTTP 403 before the
drain. Other authenticated requests, including the pre-DNS GET canary,
return HTTP 503 with `{"status":"DRAINED"}` and `Retry-After: 60`.
The exempt `/app/info` path returns that drain response without
an assertion. DC maintenance returns the drain response on non-health
paths without an assertion.
`GET /health` still uses the normal read-only database probe and returns 200
when it succeeds or 503 when it fails. Only the health context starts; the
application routes and Quartz are disabled, even if `QUARTZ_ENABLED=true`.
Do not run the separate Liquibase job as part of starting the drained app.
Unset `MAINTENANCE_MODE` or set it to `false` for normal startup; other values are invalid.

All `/user` reads require a verified Google-signed IAP assertion. With
`USER_OWNERSHIP_ENFORCED=true` (the default), writes also require that assertion
before request bodies are parsed. Hardened DC uses this setting: an
unsigned `DELETE /user/{id}/delete` returns HTTP 401 without looking up or
changing the row or its binding. On DC with enforcement disabled, an
unsigned, valid `POST /user/update` returns HTTP 500 without looking up
the user, matching the legacy status for both existing and missing IDs.
Unsigned deletes return an empty HTTP 200 whether the user is unbound,
bound, or missing. They do not look up or delete a row and never change bindings.
When enforcement applies, reads, updates,
and deletes compare the exact, case-sensitive
`sub` claim (for example, `accounts.google.com:1234`) with the row's `user.iap_subject`
or the comma-separated `IAP_ADMIN_SUBJECTS` allowlist. Email is not used to grant access.
For Cloud Run, Terraform sets the runtime `IAP_AUDIENCE` from its `iap_audience`
input and appends `predns_iap_audience` when `snowman-predns` is enabled.
The app accepts one or more
comma-separated backend service resource paths
(`/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID`), not OAuth
client IDs. Whitespace around entries is trimmed; empty list entries are rejected
at startup. Each assertion must match a configured audience exactly. With
`snowman-predns` enabled, configure both Terraform audiences. CI uses
#86's scoped `snowmanCiBackendReader` bindings to check the live backend
IDs; no GitHub audience variable is needed for pre-DNS. When the isolated
browser canary backend is configured, add its distinct audience in Terraform
and set `BROWSER_WRITER_CANARY_IAP_AUDIENCE` in the matching GitHub environment
to that exact value. Otherwise omit that audience. Never add the DC API or DC verification audiences
to Cloud Run. For failback, set the DC app's
`IAP_AUDIENCE` to Terraform's `dc_app_iap_audience` output, which lists the
Cloud Run API, DC verification, and DC API audiences in that order, followed
by the temporary DC writer audience when `dc_writer_replacement` is configured.
Before routing, compare each entry with its own live backend ID using [#86's operator
check](infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic). Follow the
[release runbook's failback guidance](docs/migration/cloud-run-releases.md#dc-failback)
before starting the DC app. Verify a signed-in `GET /user/{userId}` through the
IAP-protected DC verification backend before shifting API traffic. The same
verified subject owns the same user row regardless of backend.
Configure and allowlist a client for programmatic IAP access at
the edge before CLI use; the client presents its token to IAP, which issues the
separate assertion that this app verifies. Do not send an email header to substitute
for verification. User writes accept JSON request bodies; `POST /user/update` also
accepts legacy URL-encoded form bodies with the same ownership check. Send passwords
only in the request body. Every app route rejects `password`, `password1`,
`password2`, and `password3` query keys with HTTP 400 before routing, even
when the value is empty or omitted and regardless of case or percent encoding.
Clients must still keep passwords out of URLs because the edge can record the
URL before the app sees it. The existing persistence limitation in
`UserDaoImpl.saveUser` is unchanged.

<a name="password-query-log-exclusion"></a>
#86 enables primary load-balancer request logging on its first apply.
Before that apply, install and verify the `_Default` sink exclusion and
equivalent exclusions on any other sinks retaining these entries. If
needed, apply `google_logging_project_exclusion.password_query_requests`
first. Verify exclusions for both load-balancer and Cloud Run request
entries regardless of response status, including entries without a status.
Match request URLs at every method and Referer only for GET and HEAD.
Accepted risk: a caller-set Referer that matches the exclusion can
suppress a read request log.
A password-bearing Referer on a write can remain in the logs to preserve
the write audit trail. This is an accepted risk; callers should not send
password-bearing page URLs.
Before first apply, verify that `local.password_query_url_pattern` matches
non-empty `password`, `password1`, `password2`, and `password3` query values
case-insensitively after either of `PasswordQueryFilter`'s two decoding
passes. Preserve literal and
single-encoded alternatives; include mixed and second-pass encodings per
byte, including the existing UTF-8 long-s alternative (for example
`%2570assword`, `%25%37%30assword`, and `pass%2577ord`). Keep bare and
empty keys and key text inside other parameter values in the logs.
Do not proceed with the first backend apply while an applicable exclusion
still filters by HTTP status or misses a supported encoding.

#### Legacy user-delete block gate

After applying 007 and **before any production `iap_subject` backfill**,
deny the legacy `/user/{id}/delete` route at the DC TLS listener on all
methods and for every hostname that can reach legacy Jetty. Match the
normalized path, including any configured prefix or alternate form that
legacy would accept. Keep all other legacy writes on legacy Jetty until
the normal production freeze. If callers can reach the legacy Jetty port
without passing this policy, restrict direct access and route them through
the protected listener; do not backfill while a bypass remains.

Notify delete callers' owners before enabling the block. When it starts,
those callers must queue or defer deletes; they have no production delete
path until routine writes resume. Do not send deletes to the read-only
verification hostname or another production path. Resume only through
verified IAP-backed replacements after all applicable post-DNS checks pass,
the isolated listener is closed, and the temporary public write fence lifts.
Passing a delete caller's own canary does not release its queued deletes.

Once the block is installed, seed a disposable bound user in the DC
database and record its ID and subject. Without IAP credentials, send
`DELETE /user/{id}/delete` for that ID through the public DC hostname
over HTTPS. Require the listener's configured denial and a matching log
showing no dispatch to legacy Jetty. This denial is distinct from the
hardened app's HTTP 401 with `USER_OWNERSHIP_ENFORCED=true`; an empty HTTP
200 is not the hardened-mode expectation. Query DC MySQL by that exact ID and
verify the row and subject are unchanged. Repeat for any other ingress
to the legacy listener, confirm direct access cannot bypass the rule, and
remove the disposable row through an authorized DBA session. If any
result is missing or inconclusive, leave the deny in place and stop before
backfill. Do not reopen this route during a listener or application
rollback: keep the deny (or take the legacy listener offline) while
bindings exist. The 007 rollback can retain existing bindings.

Apply Liquibase changeset 007 before deploying this version. Existing rows start
unbound and are accessible only to allowlisted admins. To grant an owner access,
first pass the [legacy user-delete block gate](#legacy-user-delete-block-gate).
Then have a database operator verify the account-to-record mapping against a trusted
identity source and populate `user.iap_subject` for that record. Use the full
verified subject; do not infer the mapping from a current email address or
automatically bind on first login. Replace any email-based admin configuration
with the verified subjects of the intended admins; there is no email fallback.

#### Roll back changeset 007

This procedure applies only to local or disposable databases, not
legacy DC production or Cloud SQL.

Before rolling back changeset 007, stop application and operator writes and
stop or replace every upgraded app instance that can reach the database.
Pausing writes or serving maintenance alone is not enough: health checks
and `findUser` still read `user.iap_subject`. With writes frozen, record the
binding count with ``SELECT COUNT(iap_subject) FROM `user`;`` before rollback. If no
user has a subject binding, the rollback removes `user.iap_subject` and its
unique index, so the original 004 seed inserts can run again. If any binding
exists, 007 retains the column, index, and bindings; Liquibase marks 007 as ran
when reapplied to that retained schema. Verify the resulting schema and
that the binding count is unchanged if the column remains. If the column
was dropped, verify that the pre-rollback count was zero and reapply and
verify 007 before restarting the upgraded build. Both paths keep the wider
email column.
Do not roll back through the 004 seed migration on a live database: its rollback
truncates the user table, including all subject bindings. If you intentionally
roll back through 004 on a disposable database with bindings, roll back 007
first, then drop the retained `user.iap_subject` column and its unique index
before continuing through 004. Otherwise the original 004 inserts cannot run
again: they expect the table to have no subject column.

The packaged app includes the Cloud SQL Java connector used by the migration's
private-IP/IAM JDBC URL. Cloud Run requires the Cloud SQL socket factory
even if a database password is configured; it does not accept localhost
JDBC URLs. With `enableIamAuth=true` and the Cloud SQL socket factory,
omit `JDBC_PASSWORD` or set it to an empty string. IAM database authentication
uses the workload service account, not a database password.
[#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/blob/devin/task-3-terraform-gcp-foundation/infra/gcp/README.md#first-staging-rollout-after-arb-approval)
registers the app and Liquibase accounts with `google_sql_user.runtime`
during staging bootstrap and only after promotion on the DMS path. A DB
administrator applies and verifies both users' MySQL grants before any
Liquibase run.

<a name="liquibase-job"></a>
The separate Liquibase job image must include MySQL Connector/J and the same Cloud SQL
Java connector. Terraform owns the update job's command and args. CI pushes
the image to Artifact Registry and records its digest without updating the job. Then the named
operator uses [the guarded executor](docs/migration/cloud-run-releases.md#liquibase-publication-and-resume)
outside CI: it sets only the job image to the recorded digest, checks the
result with `infra/gcp/liquibase-job.jq`, runs with the checked etag and
without overrides, and polls the exact operation. Restore
drift through Terraform; CI does not repair drift or execute Liquibase.
Keep Liquibase releases disabled until the drift guard passes in staging.
Record the reviewed job baseline and staging evidence in the protected
environment as described in the [release runbook](docs/migration/cloud-run-releases.md#github-and-gcp-configuration).
Pin `LIQUIBASE_COMMAND_CHANGELOG_FILE` (or `--changelog-file`)
to `src/main/resources/db/liquibase-changelog-schema.xml` and set
`LIQUIBASE_SEARCH_PATH=/liquibase/changelog`. The image must preserve the
`src/main/resources/db/` directory and its `changelog/` subdirectory under
that search root. This preserves the same changeset filenames Maven records
in `DATABASECHANGELOG`: Maven's `liquibase.properties` uses the same root
changelog with a leading slash, which Liquibase normalizes away. Loading
the files relative to a different root (for example, `db/` on the classpath)
can make replicated changesets appear pending even if their IDs and authors match.
Provide `LIQUIBASE_COMMAND_URL` (with `enableIamAuth=true`) and
`LIQUIBASE_COMMAND_USERNAME` for the job's IAM database user. Leave
`LIQUIBASE_COMMAND_PASSWORD` unset: the connector's
[MySQL IAM integration test](https://github.com/GoogleCloudPlatform/cloud-sql-jdbc-socket-factory/blob/v1.31.1/jdbc/mysql-j-8/src/test/java/com/google/cloud/sql/mysql/JdbcMysqlJ8IamAuthIntegrationTests.java)
connects with no password property. Do not use the local Maven Liquibase credentials
in the job image. The Terraform job stays disabled by default until its image and IAM
connection can be verified. Cloud SQL and real IAP access require the migration's
approved infrastructure and are not needed to run the local MySQL check.

### <a name="scalability"></a>Scalability

1. Horizonantal Scalability
2. Vertical Scalability

#### Horizontal Scalability a.k.a "Scaling Out"

To support horizontal scalability you run multiple instances of the same application.

You can do this manually like:

```bash
PORT=8091 ./run.sh
```

Use an unused port for each instance. Client lookups no longer use a per-replica cache;
the client cache clear route currently reports that the cache is disabled.
Use `POST /cache/clientFindCache/clear` through IAP; only a verified subject in
`IAP_ADMIN_SUBJECTS` can call it. GET is not supported.

#### Veritcal Scalability a.k.a "Scaling Up"

This option is limited kind of a way. You can opt to run this application in a higher spec 
machine. Alternatively, you can give more memory to the JVM by tuning the min and max 
parameters like the following, after exporting the
[required JDBC settings](#prerequisites):

```bash
java -Xms256m -Xmx2048m -jar target/Snowman.jar
```

### <a name="clustering"></a>Clustering

Quartz instances sharing the same MySQL schema coordinate the reporting snapshot
through a clustered JDBC JobStore. Workers check in every 7.5 seconds.
A trigger at least 5 seconds late is treated as a misfire and advances to
the next scheduled time rather than replaying missed ticks. Existing trigger
settings are persisted; changing the interval or start delay in the environment
does not reschedule an already registered trigger.

`QUARTZ_ENABLED` defaults to `true` and accepts only `true` or `false`.
The flag is read when each instance starts; deploying a new revision does not
stop Quartz on older revisions. On Cloud Run, if `QUARTZ_ENABLED=true`, use
instance-based billing (CPU always allocated, `--no-cpu-throttling`) and
configure at least one minimum instance so jobs can run without HTTP traffic.

During failback:

Before production failback, pass the [staging rehearsals](docs/migration/cloud-run-releases.md#dc-failback).
For the read-only rehearsal, record the original staging routes, Cloud Run
traffic policy, image digest and normal Quartz setting before step 1. Keep
`dc_failback.api_read_only = true`, `dc_failback.write_canary_verified = false`
and `dc_writer_replacement = null`. Run only steps 1–3 of the
write-capable sequence below, then use this read-only route switch. Do not fence
Cloud SQL, stop or reset DC replication, restore DC write grants, lift either DC
MySQL read-only setting, or start Quartz on DC. With public health on DC
and Cloud Run pinned to maintenance with Quartz off, follow
[#86's step 6 route checks](infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
without its writer-canary checks. Match a fresh public health probe to
the DC listener log and verify the live priority-10 DC API write deny.
Then set `dc_failback.route_api = true` in a separate interactive Terraform
apply, keeping `dc_failback.route_health = true`. Verify the plan moves the
primary and retained API hostnames to DC without changing Cloud Run or
the read-only verification host. Require signed reads and the exact
paging probe to succeed, and a signed harmless non-GET/HEAD request to
receive Cloud Armor HTTP 502 on the primary and each retained API hostname.
Do not run the write canary. While `dc_failback.route_api` is on, record
that the DC API 5xx alert policy is active before restoring Cloud Run.

On success or abort, keep CI and writers paused. With maintenance pinned,
set `maintenance_mode = false` and restore the recorded normal
`quartz_enabled` setting in staging Terraform without changing the routes.
Verify and pin a Ready normal Cloud Run revision with the recorded digest
and Quartz setting before restoring
both routes to Cloud Run in a separate apply. Verify exact-revision health,
signed reads and the primary paging probe; confirm DC replication is still
running, both DC read-only settings are still on, and DC Quartz is off.
If staging originally followed `LATEST`, restore it only if both
`status.latestCreatedRevisionName` and `status.latestReadyRevisionName`
equal the verified revision. Otherwise keep the named pin and leave CI
and writers paused. After restoring `LATEST`, confirm the verified
revision still serves 100%. End both snoozes and
verify monitoring before resuming staging CI or writers. A failed rehearsal
blocks production failback; keep CI and writers paused if cleanup cannot be
verified. Steps 4 onward apply only to write-capable failback.

In the write-capable rehearsal, verify the Quartz-off
maintenance pin, remove old tags and verify the main service drains.
Record the exact Cloud SQL fired-trigger row, then use the specified
one-shot in-process halt in a private staging-only service. The hook is
not built; the drill cannot pass until it is available and exercised.
Require the exact row on DC
before revoking grants or removing the reverse channel. Rerun if it is
missing or differs. For the second kill, stop only a non-upstream DC
Quartz instance mid-execution. Public `/health`
must remain HTTP 200 `UP` while the peer clears the exact stranded row.
Prove no replay using the Quartz tables and DC binlog, not app logs.
Pause CI and manual Liquibase runs against Cloud SQL before starting and
keep them paused through the traffic shift.
Before deploying the Cloud Run maintenance revision, pass the
[read-only DC listener, health, and IAP read checks](docs/migration/cloud-run-releases.md#dc-failback).
Verify #86's dedicated paging probe account is outside every business-route
IAP group and caller list, including inherited grants. Keep its existing
IAP grant scoped to exact `/app/info` on the primary, DC verification, and
DC API backends; Cloud Armor allows only GET and HEAD there. Add no roles.
Follow [#86's paging probe isolation check](infra/gcp/README.md#paging-probe-isolation-check):
in normal mode verify GET and HEAD return HTTP 200, POST and
`GET /app/info/` are denied, and a
signed, Armor-permitted business GET is denied by IAP without reaching
the app or DC listener. On pinned Cloud Run maintenance before the first
cutover freeze, expect HTTP 503 with `Retry-After: 60` for both GET and HEAD,
with the drain JSON only on GET. On DC, prove listener logging with a
successful probe, then use the IAP denial marker and live Cloud Armor
policy to distinguish the denies; neither denied request may appear in
the listener log. Keep DC backend logging off. Stop before freezing
writes if isolation fails. Have #86
restore it or move the probe to public exact `GET /health` without IAP or
to a separate IAP backend or path, and align the failback checks before
retrying. With the isolated probe account, require signed exact
`GET /app/info` on the primary and read-only DC verification hostnames to
return HTTP 200 without redirects and JSON with an integer `id` and a
`version` that is a string or null. Use a Google-signed bearer ID token
including the account email and `iap_programmatic_client_id` audience.
Pass the [production paging preflight](docs/migration/cloud-run-releases.md#production-paging-preflight).
Before changing maintenance inputs, move public health to read-only DC in
its own reviewed interactive apply with no Cloud Run service or revision change.
Verify health on the primary and any pre-DNS hostname before fencing
either path. If it fails before maintenance or either fence, restore health
to Cloud Run using an untargeted health-only plan and verify the live URL
map. Before declaring rollback complete, send an unauthenticated HTTPS
`GET /health` without redirects on the primary hostname and on
`predns_hostname` whenever configured. Use `curl --noproxy '*'` and
`--resolve` to pin both hostnames to the same Terraform `load_balancer_ip`.
Use `--connect-timeout 10 --max-time 10` for both probes. Require trusted
TLS, HTTP 200, `status: UP`, and exactly one `X-Snowman-Health-Origin: cloud-run`
header. A revision-aware build must also name a revision serving live
traffic. Any failure, including a timeout on either required hostname,
leaves rollback incomplete.
Stop failback and investigate. Otherwise, start the time-bounded
Cloud Run API and signed-in IAP paging snoozes before applying maintenance;
leave public uptime and DC alerts active.

1. Deploy a Cloud Run revision with `MAINTENANCE_MODE=true` and
   `QUARTZ_ENABLED=false`. Health stays available, but ordinary API requests
   return 503, briefly blocking API writes.
2. Confirm the maintenance revision is the latest ready revision and pin
   100% of Cloud Run traffic to it by name. Remove every traffic tag
   pointing to an older revision; a tagged URL can bypass the write freeze
   even when its revision receives 0% of ordinary traffic:

   ```sh
   gcloud run services update-traffic SERVICE --region REGION --remove-tags OLD_TAG_1,OLD_TAG_2
   gcloud run services describe SERVICE --region REGION --format='yaml(status.traffic)'
   ```

   Use `--clear-tags` instead to remove all tags if none are needed. Confirm
   that only the maintenance revision is routable by percentage or tag, wait
   for in-flight writes to finish, and confirm that no older revision has
   running instances. If a revision's immutable minimum keeps it running,
   delete that revision after removing its traffic and tags and wait for its
   instances to stop.
3. After confirming the Cloud Run Quartz instances have stopped and cannot
   restart, run the query below on Cloud SQL. Do not start DC Quartz if it
   returns any Snowman rows that checked in within the last 22.5 seconds.
   Unrelated schedulers on the shared JobStore do not count toward these gates.
4. Keep Cloud Run in maintenance and DC MySQL read-only while Cloud Run
   writes drain, Cloud Run Quartz stops, and DC replication catches up through
   the last Cloud Run write. Keep verified public health on read-only DC
   while revoking Cloud SQL access. Record the exact Cloud SQL account grants,
   including host parts and effective roles, and revoke and verify write and
   DDL privileges on Cloud SQL, not DC. Audit the Cloud SQL GTID delta against
   those revocations. Follow the [release runbook's Cloud SQL
   fence and binlog audit](docs/migration/cloud-run-releases.md#dc-failback)
   before removing the reverse-replication channel or allowing DC writes.
   With `read_only = ON`, all non-DBA writers still blocked, and API
   routing and the canary off, briefly set `super_read_only = OFF` only
   to restore the app and Liquibase grants; MySQL rejects `GRANT` while it
   is on. Restore `super_read_only = ON` and compare both accounts'
   `SHOW GRANTS` to the original scopes. Leave the replication account
   unchanged. Reconfirm the Cloud SQL fence, unchanged GTIDs and sessions,
   and the stopped and reset DC channel. Only then clear both DC read-only
   flags, verify their global values are 0, and start Quartz or the canary.
   Keep the Quartz-disabled DC listener serving health while starting a
   replacement on a separate loopback port on the TLS listener host
   against writable DC MySQL with `HTTP_BIND_ADDRESS=127.0.0.1`, `MAINTENANCE_MODE=false`,
   `USER_OWNERSHIP_ENFORCED=true`,
   `IAP_AUDIENCE` set to the current `terraform output -raw dc_app_iap_audience`
   value (the comma-separated Cloud Run API, DC verification, and DC API
   audiences in order, plus the temporary DC writer audience last when
   `dc_writer_replacement` is configured),
   and `QUARTZ_ENABLED=true` to start the DC scheduler. Switch the existing
   listener only after the replacement is healthy and its loopback bind
   is verified. Recheck the forwarded-header overwrite and public health
   on DC before routing API traffic. Record the deployed
   audience list in `dc_failback.configured_iap_audience`; refresh both if any
   backend is replaced.
   Until those Quartz prerequisites are met, keep `QUARTZ_ENABLED=false` on DC.
   Its clustered JobStore releases stranded triggers; a lost tick is not
   replayed. Cloud SQL and DC MySQL do not share locks, so running Quartz on
   both can run reporting twice.
5. After the DC restart and listener switch, rerun the authenticated
   paging-identity `GET /app/info` against the DC verification hostname.
   Use the configured paging service account and IAP programmatic client;
   require HTTP 200 and app-info JSON without redirects. Correlate the
   request with a DC listener or load-balancer log that shows the
   replacement JVM's upstream port. A 200 or a probe timestamp alone does
   not identify the JVM while the old one can still serve requests. If
   upstream-port evidence is unavailable, remove the old JVM from the
   listener or stop it, then rerun the probe. Do not move API traffic if
   verification fails. Also verify a signed-in `GET /user/{userId}` through the
   IAP-protected DC verification backend. Keep that hostname read-only.
   Remove former reader grants in a separate apply and verify no
   inherited access remains. Before switching API traffic, verify each
   removed reader gets an IAP-generated HTTP 403 and an approved
   migration operator still gets HTTP 200.
6. Follow the [release runbook](docs/migration/cloud-run-releases.md#dc-failback)
   for DC access-log proof and the API switch acceptance checks. Verify
   the public DC API's read-only deny (including the project delete path on
   every method) and isolate the temporary writer
   backend to one dedicated IAP principal before switching the API to DC.
   Once the route is verified on DC, keep routine writers paused and
   run the [write canary and cleanup](docs/migration/cloud-run-releases.md#dc-failback-write-canary)
   only on the temporary writer hostname as that principal. Remove the
   backend and its grants after exact-row cleanup and verify the route
   is gone before lifting the public deny in a separate apply.
   If post-switch verification fails, remove the canary route, freeze DC
   writes and end any active failback snoozes before restoring the API
   route to Cloud Run. Confirm its API 5xx and main signed-in IAP paging
   policies are enabled and unsnoozed. Keep public health on DC and the
   Cloud SQL fence active.
   Leave Cloud Run in maintenance during and after the shift. Follow the
   runbook for the separate Cloud SQL restart apply after the checks pass.

```sql
SELECT INSTANCE_NAME, LAST_CHECKIN_TIME, CHECKIN_INTERVAL
FROM QRTZ_SCHEDULER_STATE
WHERE SCHED_NAME = 'snowman'
  AND LAST_CHECKIN_TIME >
      CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED) - 22500;
```

See [Scalability](#scalability) for more info.

### <a name="resiliency"></a>Resiliency / Fault Tolerance

1. Failover and Recovery
2. Disaster and Recovery

For the GCP deployment, the [operations runbook](infra/gcp/README.md)
covers Cloud SQL HA failover, point-in-time recovery (PITR), and controlled
failback to the legacy data center during the rollback window.

#### Failover and Recovery

The legacy standalone deployment has no built-in failover or recovery.
Run multiple instances against the same MySQL schema and route HTTP traffic
to healthy instances. If one instance stops, the surviving instances can
serve new requests; an in-flight request on the stopped instance is not replayed.

[Clustered Quartz](#clustering) uses the shared JDBC JobStore to detect failed
schedulers and continue firing the persisted reporting trigger on surviving
instances. The reporting job does not request Quartz recovery, so an interrupted
execution is not replayed. This does not replace database failover or backups.

#### Disaster and Recovery

The legacy standalone deployment requires manual intervention to restart
the application or group of applications.

To do Disaster Recovery a.k.a DR, you need to have the concept of a "Site". Commonly, use 
multiple sites. For simplicity, assume 2 sites - 1 Primary Site and the other is Standby Site.
Both sites would house the set of applications but only one site is up.

If Primary site considered fail (i.e. multiple failovers of one or more applications (or application components
if it is a Distributed Component Architecture)), then the Primary site should shutdown and thus Standby site
would be required to be started up. 

## Author

Colin But.
