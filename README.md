# Enterprise Application : Snowman

[![Build Status](https://travis-ci.org/colinbut/enterprise-application.svg?branch=master)](https://travis-ci.org/colinbut/enterprise-application)

## Table of Contents

- [Preamble](#preamble)
- [Pre-requisites](#prerequisites)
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

- Java JDK 7
- Maven
- MySQL
 
 
1. Start up MySQL Server 
2. run `run.sh` script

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
This jar contains all dependencies copied in. And can be easily run from a command line with:

```java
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

On the **legacy checkout**, use the standalone goal for a local or
disposable database only. First confirm that
`src/main/resources/db/liquibase.properties` points to that database:

```bash
mvn liquibase:update
```

With [#89’s configuration](https://github.com/COG-GTM/monolith-enterprise-application/blob/edbc4023ce717c673f4f37e277a970f0f8cfd320/README.md#database-migration),
set `JDBC_URL` and `JDBC_USERNAME` and supply the password only through
`JDBC_PASSWORD` before running local Maven Liquibase. Do not set
`liquibase.password`, which Maven can log with `-X`. The Maven Liquibase
driver uses the credential-free `jdbc:mysql://liquibase-env.invalid/snowman`
placeholder in the POM so Maven `-X` does not log the real JDBC URL. It reads
`JDBC_URL` and `JDBC_PASSWORD` directly at connect time. The packaged app reads
`JDBC_PASSWORD` and `JMS_PASSWORD` literally; values such as `${x}` are not
expanded as Spring placeholders.

On #89, Maven test forks exclude deployment JDBC and JMS variables. For the
disposable Liquibase password smoke, supply only synthetic values through
`FIXTURE_JDBC_URL`, `FIXTURE_JDBC_USERNAME`, and `FIXTURE_JDBC_PASSWORD`;
do not reuse deployed credentials.

The commands below require #89’s hardened POM. Do not use them on the
legacy POM: its `process-resources` phase runs Liquibase `update` using
`src/main/resources/db/liquibase.properties` before an explicit goal runs.

On the hardened build, compile first so Maven Liquibase can load the
project’s JDBC driver:

```bash
mvn compile liquibase:update
```

On a local or disposable database only, follow the
[#89 rollback procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/edbc4023ce717c673f4f37e277a970f0f8cfd320/README.md#roll-back-changeset-007).
Confirm that 008 and 007 are the two most recently applied changesets
before rolling back through 007:

```bash
mvn compile liquibase:rollback -Dliquibase.rollbackCount=2
```

A count of one at that release runs only 008's no-op rollback. Rolling back
through 004 truncates the entire `user` table, including users added after
seeding. Never run Liquibase rollback
against legacy DC production data; use a reviewed forward changeset or restore
from backup instead.

For Cloud SQL schema changes, ship a reviewed forward changeset. Do not use the
Liquibase update and executor steps until #86's `infra/gcp/liquibase-job.jq` and
executor identity and [#92's split workflow](https://github.com/COG-GTM/monolith-enterprise-application/blob/858b88d99d312ea775bf0568ccefd7db4b4bd28e/.github/workflows/cloud-run-deploy.yml) are merged.

For the [digest-pinned release-container rehearsal](https://github.com/COG-GTM/monolith-enterprise-application/blob/edbc4023ce717c673f4f37e277a970f0f8cfd320/README.md#L528-L653),
choose authentication per JDBC URL for both `status --verbose` and `update`.
For any Cloud SQL MySQL socket-factory URL, even with a MySQL password,
bind-mount only `LIQUIBASE_ADC_FILE` read-only and point
`GOOGLE_APPLICATION_CREDENTIALS` at that mount. For IAM database login
(`enableIamAuth=true`), require the socket factory and leave
`LIQUIBASE_COMMAND_PASSWORD` unset. Otherwise, pass the exported
`LIQUIBASE_COMMAND_PASSWORD` by name.

Before the first staging publication, rehearse the Liquibase drift guard with
CI disabled. Set `LIQUIBASE_GUARD_STAGING_VERIFIED=true` in the protected
`staging` GitHub environment only after reviewing passing rehearsal evidence.
Store the independently reviewed Cloud Run v2 update-job baseline there as
`LIQUIBASE_REVIEWED_JOB_JSON` as one compact JSON line. Omit password entries for IAM authentication;
any password entry must be a Secret Manager reference, never a literal.

Before approving production publication, set the same variables separately
in the protected `production` environment: record
`LIQUIBASE_GUARD_STAGING_VERIFIED=true` only after reviewing the passing
staging rehearsal, and set `LIQUIBASE_REVIEWED_JOB_JSON` to the independently
reviewed full v2 production update-job baseline as one compact JSON line.
Capture it after a no-drift Terraform plan with deployments paused. Do not
reuse the staging baseline or populate it from a live job during release.
The same password-entry rules apply.

CI publishes the reviewed image to Artifact Registry and records the digest
and environment, then stops without changing or running the job. The separate
executor rejects unfinished executions before changing the job image and checks fresh v2
job JSON against the independent baseline with `infra/gcp/liquibase-job.jq`,
updates only the image by digest, then re-reads and checks the stored job
against the baseline and full digest. It runs the checked job by its nonempty
v2 `etag` without overrides, stops on conflict and polls the exact execution
to success. The operator records the exact successful execution, digest and
environment outside CI's write access. On resume, a second CI dispatch uses
the separate job-scoped execution reader to verify the completion record.
CI does not read either live Liquibase job configuration; the executor
owns the live-job and idle-execution checks before updating the image.
It rejects an execution whose container environment differs from the reviewed
job baseline, including `LIQUIBASE_COMMAND_CHANGELOG_FILE`, or whose retry
limit differs from the reviewed zero. On the first live staging execution,
confirm the execution response explicitly reports `maxRetries: 0`; an omitted
field also blocks resume. Only then does the
app deployer roll out the app. The operator's Liquibase timeout does not count
against CI's rollout budget.

At the write freeze and before promotion, [export the frozen DC changeset
identities](https://github.com/COG-GTM/monolith-enterprise-application/blob/edbc4023ce717c673f4f37e277a970f0f8cfd320/README.md#L900-L922) (`ID`, `AUTHOR`, `FILENAME`) from `DATABASECHANGELOG`.
Record the retained manifest path and SHA-256 alongside the DMS boundary
in a record restricted to authorized operators.

At first cutover, promote Cloud SQL before registering the workload IAM
database users and applying and verifying their grants. Verify both IAM
logins before enabling the fixed Liquibase jobs on the promoted instance.
The scoped operator runs `snowman-liquibase-status` before production
publication is approved. Require repeatable 008 to be the only pending
changeset in the status output. Separately, use the verified read-only
`snowman-promoted` MySQL login to check `DATABASECHANGELOG.EXECTYPE` on the
promoted database for 008’s exact `ID`, `AUTHOR`, and `FILENAME`. Require
`EXECUTED` or `RERAN`; neither status nor the manifest identity comparison
checks the execution type. [Verify the retained manifest’s SHA-256 and compare
its identities with the promoted database](https://github.com/COG-GTM/monolith-enterprise-application/blob/edbc4023ce717c673f4f37e277a970f0f8cfd320/README.md#L954-L978).
If any status or manifest check fails, keep writes frozen; do not approve
publication or run the update. Production uses
the exact smoke-tested image archive attested by the successful same-commit
staging resume and checks both the app and Liquibase digests against that
attestation. For first cutover, CI verifies the live priority-10 denies on
both the primary backend and the dedicated pre-DNS backend, whose deny is
permanent. Before approving publication, set `CLOUD_SQL_INSTANCE_NAME` in the
protected `production` environment from the production workspace’s
`terraform output -raw cloud_sql_instance_name`. It must name the promoted
instance used by the live app connector and reviewed Liquibase job baseline.
After status and both manifest checks pass, set the protected production
`APPROVED_LIQUIBASE_DIGEST` to the tested digest from the same-commit staging
resume summary (`sha256:` plus 64 lowercase hex digits), then approve.
Once publication succeeds, the named operator
runs the guarded `snowman-liquibase` update and verifies that only the
already-recorded repeatable 008 reran. Pass the successful publication as
`run-ID/attempt` (for example, `12345/2`) in `liquibase_publication_run`
and the full update execution resource name in `liquibase_execution`. Use
the same `staging_release_run` as the production publication to stage the
app without shifting traffic. Resume rejects execution volumes,
mounts, environment, and other non-image container settings that differ
from the reviewed Liquibase job.

For data loss, follow the applicable point-in-time recovery procedure in the GCP
operations runbook linked below.

### <a name="scalability"></a>Scalability

1. Horizonantal Scalability
2. Vertical Scalability

#### Horizontal Scalability a.k.a "Scaling Out"

To support horizontal scalability you run multiple instances of the same application.

You can do this manually like:

```java
java -jar -Dport=[port number] target/Snowman.jar
```

where port number is an unused port

#### Veritcal Scalability a.k.a "Scaling Up"

This option is limited kind of a way. You can opt to run this application in a higher spec 
machine. Alternatively, you can give more memory to the JVM by tuning the min and max 
parameters like the following:

```java
java -jar -Xms256m -Xmx2048m target/Snowman.jar
```

### <a name="clustering"></a>Clustering

No clustering options. This application does not run in a managed cluster. Horizontal scalability
was chosen as demonstration in favour of running Cluster Servers to achieve Clustering.

See [Scalability](#scalability) for more info.

### <a name="resiliency"></a>Resiliency / Fault Tolerance

1. Failover and Recovery
2. Disaster and Recovery

For the GCP deployment, the [operations runbook](https://github.com/COG-GTM/monolith-enterprise-application/blob/608fc8bb5b5f902ea68cc38faa6d9e0c1bad0fec/infra/gcp/README.md)
covers Cloud SQL HA failover, point-in-time recovery (PITR), and controlled
failback to the legacy data center during the rollback window.

For post-DNS browser writer canaries, keep `cutover_api_read_only = true`:
ordinary writes via public DNS must still receive HTTP 502. After DNS and
public read checks pass, open only the isolated `snowman-browser-canary`
listener. Approved browser profiles use the final hostname with a local
override to `browser_writer_canary_endpoint.ip_address`; never publish that
IP in DNS. Before opening the listener, verify that the serving revision’s
`IAP_AUDIENCE` includes the exact `browser_writer_canary_endpoint.iap_audience`.
Before deploying, set Terraform’s `browser_writer_canary_iap_audience` and
the effective GitHub Actions `BROWSER_WRITER_CANARY_IAP_AUDIENCE` for the
target environment to that exact value.
Before lifting the public fence, close the isolated listener in a separate
apply (`browser_writer_canary_enabled = false`), verify the forwarding rule
is gone and the isolated policy denies all requests, then remove the browser
overrides and verify normal DNS.

The read-only staging failback rehearsal branches off before the Cloud SQL
database fence. Keep DC reverse replication running, both DC MySQL read-only
settings on, and DC Quartz off. Use a separate read-only API route switch
with public health on DC and the live DC API write deny verified. Do not
run the write canary. While the staging DC API route is active, verify and
record that its 5xx alert policy is active. On success or abort, restore
Cloud Run and the original staging routes in separate Terraform applies,
then verify the
staging routes, normal Cloud Run traffic, and monitoring before resuming CI
or writers. The database fence and later write steps are only for actual
failback, including a write-capable rehearsal.

During write-capable DC failback, use only the dedicated
`dc_writer_replacement` hostname and its approved programmatic IAP
principal for the canary write and API cleanup. Keep the primary DC API
and DC verification routes read-only. Remove the temporary canary route
and grants before lifting the public DC write deny.

#### Failover and Recovery

The legacy standalone deployment has no built-in failover or recovery.

You can failover the application easily (assuming you are running 
multiple instances to mimic multiple nodes servers). Just do a:

```bash
kill -9 [pid]
```

where pid is the process id of the particular application node server.

But there is no Recovery. Because no Clustering options. Refer to [Clustering](#clustering) section.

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
