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

To roll back through 007 on a database at this release, first follow the
[007 rollback procedure](#roll-back-changeset-007) below. Confirm that 008
and 007 are the two most recently applied changesets before running:

```bash
mvn compile liquibase:rollback -Dliquibase.rollbackCount=2
```

A count of one runs only 008's no-op rollback (`SELECT 1`). Do not use a
larger count to roll back through 004 on a live database.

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
| `MESSAGING_PROVIDER` | `activemq`; set `pubsub` to publish through Google Cloud Pub/Sub instead, or `both` to publish to ActiveMQ and Pub/Sub during the rollback window |
| `JMS_BROKER_URL`, `JMS_USERNAME`, `JMS_PASSWORD` | `tcp://localhost:61616` for local development, unset username/password |
| `JMS_INVOICE_QUEUE`, `JMS_PAYROLL_QUEUE`, `JMS_NOTIFICATION_TOPIC` | `invoice-system-queue`, `payroll-system-queue`, `notification-topic` |
| `PUBSUB_PROJECT_ID` | `GOOGLE_CLOUD_PROJECT`; required when `MESSAGING_PROVIDER` is `pubsub` or `both` |
| `PUBSUB_PAYROLL_TOPIC`, `PUBSUB_INVOICE_TOPIC`, `PUBSUB_NOTIFICATION_TOPIC` | `payroll-system`, `invoice-system`, `notification` |
| `PUBSUB_EMULATOR_HOST`, `PUBSUB_PUBLISH_TIMEOUT_MS` | Unset (use Application Default Credentials), `5000` |
| `CLIENT_SYSTEM_PROJECTS_URL` | `http://localhost:8080/client-system/client/{clientId}/projects`; keep the `{clientId}` placeholder |
| `CLIENT_SYSTEM_CONNECT_TIMEOUT_MS`, `CLIENT_SYSTEM_READ_TIMEOUT_MS` | `2000`, `3000` |
| `CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS` | `4`; maximum concurrent upstream project enrichments per instance |
| `CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER` | `0` (global limits only); positive values cap concurrent project enrichments and shared-enrichment waiters separately per verified IAP subject per instance |
| `CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` | `0` (global limits only); a positive value below the worker count caps the total running and queued client DB lookups per verified IAP subject per instance |
| `API_UNSIGNED_MAX_CONCURRENT_READS` | `4`; shared limit for unsigned DC project and app-info reads, capped to one below the smaller of the JDBC pool and client lookup worker counts. Falls back to `CLIENT_UNSIGNED_MAX_CONCURRENT_READS` if unset. |
| `QUARTZ_REPORTING_INTERVAL_MS`, `QUARTZ_REPORTING_START_DELAY_MS`, `QUARTZ_THREAD_COUNT` | `5000`, `1000`, `10` |
| `IAP_AUDIENCE`, `IAP_ADMIN_SUBJECTS` | Unset; operations requiring an IAP assertion fail closed without an audience, and no admins are granted by default |
| `ALLOWED_WRITE_ORIGINS` | Unset; optional comma-separated exact HTTPS origins without paths, consulted only when `Sec-Fetch-Site` is absent |
| `REQUEST_BODY_MAX_BYTES` | `65536`; body-consuming handlers reject larger bodies with HTTP 413. Cloud Run checks IAP before Spring MVC route and method matching (including 405); DC matches first. On matched `POST /client/new` and `POST /client/update` requests, IAP authentication runs before body validation and JSON conversion: a missing or invalid assertion returns 401 even for form or plain-text bodies; with a valid assertion, an unsupported media type returns 415 for an otherwise in-limit request. |
| `REQUEST_BODY_READ_TIMEOUT_MS` | `10000`; total read time for body-consuming handlers before HTTP 408, in addition to Jetty's idle timeout. Handlers that do not consume a body reject positive `Content-Length` or chunked requests immediately with HTTP 400 and close the connection without reading the body. `/health` and `/health/` are exempt. |
| `LOG_LEVEL` | `INFO`; application logs are JSON on stdout |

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
Unsigned DC project and app-info reads share one budget so they
cannot occupy every API DB connection. Excess unsigned
reads get HTTP 503 with `Retry-After: 1`. Verified IAP reads, Cloud Run
`/app/info`, and `/health` do not use this budget. With a one-connection API
pool, the budget admits none of those unsigned DC reads.
When a verified IAP caller reads a client with no local projects, upstream
enrichment has its own limit
(`CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS`, default four per instance).
Concurrent lookups of the same client ID share an in-flight upstream
enrichment and use one slot; each request still has its own six-second
deadline. The shared call gets its own six-second budget and is canceled
only when no callers are still waiting. A new enrichment returns HTTP 503
immediately if no slot is available, even after a successful database read.
At most eight requests can wait on the same client's shared enrichment,
including the first caller. Further callers receive HTTP 503 immediately.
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

On IAP-protected API hostnames, the approved IAP group is the only access
gate for `/client`, `/project` and `/employee` in this rollout. In all deployment
modes, `/employee` and `/client` reads and writes and `/project` writes require a
verified `X-Goog-IAP-JWT-Assertion` for one of the comma-separated
`IAP_AUDIENCE` values, including each configured cutover canary
backend's distinct audience. Missing, invalid, and wrong-audience
assertions return HTTP 401. No owner, admin, or additional role is required.
Jetty intentionally returns an empty HTTP 405 for TRACE and TRACK before
IAP checks, password-query validation, or maintenance handling in every
mode. Neither method mutates state or echoes request headers.
On Cloud Run (`K_SERVICE` set), every path except exact `/health`,
`/health/` and `/app/info` requires a verified IAP assertion, including
reads and even requests to unmapped paths. On DC, `GET` and `HEAD`
on `/client/{id}` return HTTP 401 without a verified IAP JWT, whether or
not the client has local projects. A verified caller gets HTTP 404 for an
unknown client. Verified callers can receive client-system enrichment, which can include
projects that the local `GET /project/{id}` cannot return. Other DC reads
retain their existing authentication rules.
Every Cloud Run response to an IAP-verified request carries
`Cache-Control: no-store` and `Vary: X-Goog-IAP-JWT-Assertion`.

In either deployment mode, IAP-asserted requests other than GET or HEAD
return HTTP 403 when browser `Sec-Fetch-Site` is `cross-site` or
`same-site` (different origin). Without `Sec-Fetch-Site`, a present
`Origin` (or `Referer` if `Origin` is absent) must match the request's
scheme, host, and port or the origin of an absolute HTTP(S) `IAP_AUDIENCE`
entry. Google backend resource paths contain no host and do not add an
allowed origin. Programmatic clients can omit all three headers.
Cloud Run uses the GFE's `X-Forwarded-Proto: https` and the request host
for the public origin, not `X-Forwarded-Host`. On DC, Jetty accepts the
forwarded HTTPS scheme and host only if bound to loopback and the immediate
peer is loopback. The TLS listener must overwrite both headers with the
validated public authority and HTTPS scheme; it must not relay client values.
For older or programmatic clients that send `Origin` or `Referer` without
`Sec-Fetch-Site`, `ALLOWED_WRITE_ORIGINS` can list additional trusted origins
(for example, `https://api.example.com,https://predns.example.com`).
Separate-origin browser writes are unsupported: `Sec-Fetch-Site: same-site`
or `cross-site` always returns 403 for IAP-asserted writes, even for an
allowlisted origin.

For deployments that use a remote broker, set `JMS_BROKER_URL` to its TLS listener
(for example, `ssl://broker.example.com:61617`) and ensure the JVM trusts the
broker certificate. Keep broker credentials in `JMS_USERNAME` and `JMS_PASSWORD`.
When either credential is set, non-loopback endpoints must use `ssl://`.
Credentialed failover uses only its configured endpoint list and
ignores broker-pushed endpoint updates and reconnect commands.
Snowman uses ActiveMQ Classic client 6.3.3. The
[Apache ActiveMQ Classic advisories](https://activemq.apache.org/components/classic/security)
include OpenWire fixes in 6.2.7 and a broker fix for CVE-2026-74761 in
6.3.2 and 5.19.11. Use at least 6.3.2 on 6.x or 5.19.11 on 5.x,
and verify each deployed broker and failover endpoint
against the current advisories before rollout. The client upgrade does
not patch a separate broker.

On Java 17, test the packaged JAR with
`java -cp target/Snowman.jar src/test/scripts/ActiveMqCompatibilitySmoke.java /path/to/apache-activemq-6.3.3`.
Use a Classic 5.19.11 distribution for the mixed-version run.
The smoke reads both messages with Snowman's client and DTOs; it verifies
broker compatibility, not compatibility with the deployed consumers.

With `MESSAGING_PROVIDER=pubsub`, the same messaging ports publish JSON payloads
to existing Pub/Sub topics (the app does not create them) and wait for each
publish to be acknowledged. Every message has a `contentType=application/json`
attribute. Payroll messages also carry `correlationId=EmployeeId-<id>` and
`pristine=true`, invoice messages carry `correlationId=ClientID-<id>`, and
notifications carry `payloadType`. No JMS beans are created in this mode.

With `MESSAGING_PROVIDER=both`, each port publishes to ActiveMQ first, exactly as
in `activemq` mode, then sends the same message to Pub/Sub. Use this mode during the
rollback window, while payroll, invoice and notification consumers stay subscribed
on JMS. If ActiveMQ fails, the error propagates and nothing is sent to Pub/Sub. If
Pub/Sub fails or does not confirm in time after ActiveMQ accepted the message, the
app logs an error and the call still succeeds, so a Pub/Sub failure never makes the
caller retry and resend the JMS message. A caller that gives up during the Pub/Sub wait
(up to `PUBSUB_PUBLISH_TIMEOUT_MS`) and retries still sends it to ActiveMQ again. A timed-out publish may still reach Pub/Sub later, and a subscription check
cannot rule that out, so any replay can deliver it twice. `correlationId` names the
employee or client, not the message, so it cannot de-duplicate: Pub/Sub consumers
must tolerate receiving the same update twice.
Every Pub/Sub copy that is not confirmed after ActiveMQ accepted the message is logged
once at ERROR on the dedicated logger
`com.mycompany.entapp.snowman.messaging.DualPublishUnconfirmed`, with `port`
(`payroll`, `invoice` or `notification`) and `correlationId` key-value pairs and a
message containing "delivered to ActiveMQ but not confirmed by Pub/Sub". This
covers exceptions and errors thrown by the Pub/Sub path. Only a `VirtualMachineError`
such as `OutOfMemoryError` still propagates, and it is logged first. On Cloud Run, count these for the rehearsal's
zero-failure gate with a log-based metric on
`jsonPayload.loggerName="com.mycompany.entapp.snowman.messaging.DualPublishUnconfirmed" AND severity=ERROR`.
Every confirmed copy is logged once at INFO on
`com.mycompany.entapp.snowman.messaging.DualPublishConfirmed`, with the same key-value pairs and a
message containing "delivered to ActiveMQ and confirmed by Pub/Sub". Both loggers keep their levels
even when `LOG_LEVEL` lowers or turns off the root logger.
No production code path calls the payroll, invoice or notification ports, so a deployed
revision never dual-publishes; during the rehearsal these failures are logged by the JVM that
runs `MessagingHarnessITest`, which uses the same `logback.xml` and JSON encoder. The harness sends
only payroll and invoice fixtures, so the gate covers those two ports; it does not publish to the
notification topic, whose third-party subscribers have no test-message agreement, and a zero count
says nothing about the notification topic. Run the harness
where its stdout is ingested into the rehearsal project's Cloud Logging (for example a Cloud Run
job with `--max-retries=0`, so a failed run is never retried and resent, or a VM with the Ops
Agent parsing JSON), and point the metric at those logs. Zero counts as a
pass only after a positive control in that same setup: one harness run with `MESSAGING_PROVIDER=both`
and a `PUBSUB_INVOICE_TOPIC` that does not exist must raise the metric by exactly one before the
rehearsal starts. Zero unconfirmed copies alone does not pass, since a run with
`MESSAGING_PROVIDER` unset or `activemq` never attempts Pub/Sub and a missing
`HARNESS_JMS_BROKER_URL` skips the harness: the rehearsal passes only when every payroll and
invoice message the harness printed has exactly one matching `DualPublishConfirmed` entry
(same `port` and `correlationId`) and the `DualPublishUnconfirmed` count is zero.
Count both within the rehearsal's window only, from the start of its first harness run to the end of
its last, and give the positive control its own disposable IDs so its entries can't be mistaken for
rehearsal ones. A rehearsal run counts only if it printed `Pub/Sub target: Google Cloud project
<rehearsal project>, payroll topic <topic>, invoice topic <topic>`, each topic being the one its
consumers subscribe to (a swapped pair still logs confirmations), and both fixtures; a run against the emulator, a JMS-only run, or a run that
printed no fixture (for example a skipped harness) does not count.

**Pre-switch publisher gate.** Snowman is not the only publisher to the payroll and invoice
queues, and a consumer moved to Pub/Sub never sees a message that another publisher still sends
only over JMS. Before any payroll or invoice consumer switches to Pub/Sub, inventory every
external publisher to the payroll and invoice queues those consumers actually read (the deployed
`JMS_PAYROLL_QUEUE` and `JMS_INVOICE_QUEUE`, `payroll-system-queue` and `invoice-system-queue`
by default) (from the producer connections on every broker serving those queues, the DC broker
and any GCE rehost alike, and from the queue owners, not only Snowman's configuration). Each must be
confirmed, with its owner, as publishing the same message to the matching Pub/Sub topic or
covered by a JMS-to-Pub/Sub bridge, and must show a confirmed delivery on the topic. A bridge
must read its own copy of each send (for example an ActiveMQ composite queue that forwards every
send to both the live queue and a bridge queue), never the live queue itself while any JMS consumer
still reads it: consumers of one queue compete, so each message the bridge takes is one the live
consumer never gets, and it waits in Pub/Sub until that consumer switches. For each
bridged publisher, the production consumer of that queue must also decode a message that came
through the bridge and match its full body to what the publisher sent over JMS, and the bridged
message must carry the publisher's `JMSCorrelationID` as the `correlationId` attribute and each JMS
property it set (such as payroll's `pristine`) as an attribute of the same name. A publisher
that is missing from the inventory or not yet confirmed blocks every consumer switch on that
queue; checking publishers after consumers switch does not count. Each deployed payroll and invoice
consumer must also, before it switches, pull the rehearsal harness message from its own Pub/Sub
subscription (one per consumer application: instances that share a JMS queue to divide its work
share one subscription, since every subscription receives every publish; created before the harness run and before any bridge or direct publisher first publishes to the topic; a
subscription created afterward never receives those messages, and seeking cannot recover them), decode the JSON body and match every field of the printed fixture (nested projects
and dates included) plus the `correlationId` attribute, and `pristine=true` for payroll; a
confirmed publish or Snowman's own decoding in tests does not count. The last JMS consumer of a
queue switches only once both of these hold: (1) every JMS send to that queue (Snowman's own `both`
dual-publish included, which stops when Snowman runs `MESSAGING_PROVIDER=pubsub`) is stopped or
bridged to the topic, and (2) checked only after that last consumer has stopped reading JMS and
no bridged send still copies to the live queue, the queue is empty on every broker serving it or
its remaining messages are bridged to the topic. An empty-queue check made while the consumer still
reads does not count: a send arriving after it could stay unread on the queue while the seek
acknowledges its bridged copy. Stop copying bridged sends to the live queue only after that
consumer has stopped reading JMS, never before: a send that reached only the bridge queue while the
consumer still read JMS was never read there, and the seek to the JMS stop would acknowledge its
Pub/Sub copy unread. No broker serving these queues retires until every JMS send to them has
stopped (a bridged publisher still fills its bridge queue) and, checked after that, the live queue
and every bridge copy queue are empty on it, along with every dead-letter queue (`ActiveMQ.DLQ` or
a per-queue DLQ) holding messages from these queues, each emptied by its queue owner handling it or
republishing it to the topic after the consumer's JMS stop; a message left in a copy or dead-letter
queue has no other route to the topic.
Bridging the backlog means publishing each message left on the live queue to the topic after
the consumer's JMS stop, even if the bridge already published a copy of it earlier: the seek
acknowledges that earlier copy, so a backlog message counts as bridged only through a publish after
the seek time. Bridging the backlog does not replace (1); a message left on the
queue with no Pub/Sub copy is never read. While publishers send to both, each consumer's
subscription also collects Pub/Sub copies of messages the consumer already processed over JMS, so
when a consumer switches it first seeks its subscription to the time it stopped reading JMS
(`gcloud pubsub subscriptions seek <subscription> --time=<time>`), which acknowledges those older
copies. Seek no later than the earlier of when the consumer stopped reading JMS and the first
publish to the topic by any publisher sending straight to Pub/Sub. A bridge reads a copy of each
send, so until the consumer stopped reading JMS its bridged messages are, like Snowman's
dual-publish copies, ones the consumer already processed, and the backlog is bridged only after it
stopped. No consumer read direct-only messages over JMS, so seeking past them would acknowledge
them unread. Copies
published after the seek time arrive again, which consumers already tolerate. The seek can only
replay messages the subscription still retains, so each consumer subscription must retain
messages from that earliest time until the consumer switches: create it with
`--message-retention-duration` at least the planned gap from that seek bound (the earlier of the
consumer's JMS stop and the first direct publish) to the consumer's switch, plus the longest delay a cutover may slip, and with
`--expiration-period=never`, since by default a subscription with no subscriber activity for 31
days is deleted with everything it buffered, and with
`--retain-acked-messages` if anything acknowledges messages on it before the switch (such as
pulling the harness fixture or a bridged message for the checks above). The default is 7 days and
the maximum 31; if the gap may exceed 31 days, the consumer must not wait that long to switch.
Before seeking, confirm with `gcloud pubsub subscriptions describe <subscription>` that
`messageRetentionDuration` reaches back past the seek time, `expirationPolicy` never expires and, where needed,
`retainAckedMessages` is true; if not, the consumer does not switch.

`PUBSUB_EMULATOR_HOST` connects in plaintext without credentials, so point it
only at a local emulator. Integration tests in `MessagingProvidersITest` run against a Pub/Sub emulator
when `PUBSUB_EMULATOR_HOST` is set and against ActiveMQ when
`IT_ACTIVEMQ_BROKER_URL` is set:

```
docker run -d -p 127.0.0.1:8085:8085 gcr.io/google.com/cloudsdktool/google-cloud-cli:emulators \
  gcloud beta emulators pubsub start --host-port=0.0.0.0:8085
# No apache/activemq-classic image is published for 6.3.3; run the Apache distribution
# (verify the download against its .sha512 file).
# The stock config listens on all interfaces with no authentication; bind it to loopback.
sed -i 's#://0.0.0.0:#://127.0.0.1:#' apache-activemq-6.3.3/conf/activemq.xml
apache-activemq-6.3.3/bin/activemq start
PUBSUB_EMULATOR_HOST=localhost:8085 IT_ACTIVEMQ_BROKER_URL=tcp://localhost:61616 mvn verify
```

`MessagingHarnessITest` is the send-only harness for the migration plan's consumer
checks. It sends one payroll and one invoice fixture, with nested projects, through
the adapters to `HARNESS_JMS_BROKER_URL`. For phase 1 this is the DC broker over the
HA VPN, on the real `payroll-system-queue` and `invoice-system-queue`. It never
consumes, so the real payroll and invoice consumers receive the messages, and it
prints their correlation IDs (`EmployeeId-<HARNESS_EMPLOYEE_ID>`,
`ClientID-<HARNESS_CLIENT_ID>`) and the expected fixtures as JSON, each line only after
its send succeeds. If a run fails partway, rerun with a new `HARNESS_EMPLOYEE_ID` and a new
`HARNESS_CLIENT_ID`: every run sends both fixtures, and a run stopped while waiting on Pub/Sub may already
have delivered a message it never printed, so reusing either ID resends a message the queue already has.
Tell the consumer owners which IDs the failed run used. Use disposable IDs
agreed with the consumer owners. A successful run is a send only and does not pass,
and neither does a matching correlation ID alone. The check passes only when payroll
and invoice each consume their message from that broker, match its correlation ID,
deserialize the `ObjectMessage` body and match every field of the printed fixture:
payroll the full `EmployeeDTO` plus the `pristine=true` property, invoice the full
`ClientDTO`, nested projects and dates included. Project dates are `java.sql.Date`, as
in database-loaded projects, so consumers must accept that class. `HARNESS_JMS_USERNAME`, `HARNESS_JMS_PASSWORD` (Surefire strips
`JMS_USERNAME` and `JMS_PASSWORD` from the test JVM), the queue names and, with
`MESSAGING_PROVIDER=both`, the `PUBSUB_*` settings (project ID falling back to
`GOOGLE_CLOUD_PROJECT`) are read from the environment; `pubsub` alone is rejected
because it sends nothing to the DC broker.
Run the same harness, pointed at the deployed broker, to produce the fixtures for the
owner-run live gate; it must pass before writers move at the single production freeze, the only writer move: it sends through Snowman's 6.3.3 client,
with nested projects in both fixtures.
Credentialed non-loopback brokers must use `ssl://`, and the test JVM must trust the
broker certificate:

Read the password without echoing it so it stays out of shell history:

```
read -rs HARNESS_JMS_PASSWORD && export HARNESS_JMS_PASSWORD
HARNESS_JMS_BROKER_URL=ssl://<dc-broker>:61617 HARNESS_EMPLOYEE_ID=<id> HARNESS_CLIENT_ID=<id> \
  HARNESS_JMS_USERNAME=... mvn test -Dtest=MessagingHarnessITest -Dharness.send=true -Dliquibase.should.run=false
```

MySQL health uses a dedicated one-connection pool with the same JDBC settings
as the application pool, so API pool saturation does not make the probe fail.
Allow for that extra connection per normal instance. Maintenance mode starts
only a health pool. At most one probe runs per instance, and its result is
shared for one second.
`/health` requests arriving during an active probe return the last result
without waiting, or HTTP 503 if no probe has finished yet.
`GET /health` and `GET /health/` return HTTP 200 with `"status":"UP"` when the
probe succeeds and HTTP 503 with `"status":"DOWN"` when it fails. In normal
and maintenance modes, both responses include `"revision"` set to the exact
`K_REVISION` value only when both `K_SERVICE` and `K_REVISION` are set and
nonblank. Otherwise the field is omitted. The server drains
in-flight HTTP requests on SIGTERM, then closes the application context, scheduler and connection
pools. Quartz does not wait for running jobs. If cleanup stalls, for example
on an unresponsive database, the JVM exits with status 1 after 8.5 seconds to
stay within Cloud Run's 10-second shutdown window.

Well before the cutover write freeze, verify the DC MySQL source is ready
for GTID replication:

```sql
SELECT @@GLOBAL.gtid_mode, @@GLOBAL.enforce_gtid_consistency;
```

Both values must be `ON`. If either is not, complete the MySQL GTID
transition and verify DMS is healthy before scheduling cutover. For the
reverse channel, confirm the promoted Cloud SQL instance will have GTIDs
and binary logging enabled, with retention long enough for DC to catch up.
Rehearse the [authenticated reverse channel](#authenticated-reverse-channel)
in staging before the production freeze. From DC, verify Cloud SQL's
certificate chain and hostname with the dedicated replication account;
confirm the channel metadata shows `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'`
and that the servers have distinct replication identities. Before using GTID
auto-positioning for DC, verify that its executed GTID set matches the
cutover baseline and that Cloud SQL retains any transactions DC needs.
Resolve any mismatch before allowing Cloud Run writes.

Before deploying the hardened build on DC, apply the Liquibase changesets on
DC MySQL, including Quartz (006), `user.iap_subject` (007), and the Quartz
schema validation (008). It validates the eleven named Quartz JobStore
base tables, including signed numeric types, string widths, and BLOB capacity;
other `QRTZ_`-prefixed tables and views do not block it.
Resolve any incompatibilities in those JobStore tables before proceeding.
Pass the [legacy user-delete block gate](#legacy-user-delete-block-gate)
before backfilling `user.iap_subject` for verified owner mappings and
before deploying the hardened build for the parallel rollout. Identify callers that read `password` from any `/user`
response and notify them before the hardened DC deploy: `/user` responses
never include `password`, even when ownership enforcement is disabled.
Before deploying, inventory and notify all callers of the old DC Jetty
listener, including each reader's and writer's methods, routes, and intended
replacement credentials. Keep the existing listener running through the
parallel rollout. At the production freeze, stop legacy Jetty only after
each writer's IAP-backed replacement passes pre-freeze verification and
legacy writes have drained. Production writer canary calls follow
promotion, but any programmatic writer also requires a separately
approved and rehearsed production write-canary path before the freeze.
Also migrate legacy GET callers of project create, update, and delete before
that deploy. Those GET requests now return HTTP 405. Use
`POST /project/create`, `POST /project/update`, and
`DELETE /project/{id}/delete`, respectively.
On the **same host as the DC TLS listener**, start the hardened build on
a different port using the same DC MySQL database. Set
`HTTP_BIND_ADDRESS=127.0.0.1` and point the TLS listener at
`http://127.0.0.1:<upstream-port>` for the verification hostname. Do not
use an unencrypted cross-host hop or expose the upstream port on the network.
Keep existing legacy routes on legacy Jetty except for the blocked
`/user` deletes. #86's DC backends share one NEG endpoint,
so make the change at the DC TLS listener, not by adding a second NEG
endpoint. Keep `dc_failback.route_health` and `dc_failback.route_api` off.
Do not enable the dedicated failback canary during the parallel run.
Set `QUARTZ_ENABLED=false` in the
hardened instance's service configuration for the entire parallel run,
including any restarts. The old instance is the only scheduler during
this period; its RAMJobStore does not coordinate with the hardened build's
clustered JDBC JobStore.

Set `USER_OWNERSHIP_ENFORCED=true` explicitly on hardened DC so `/user`
reads and writes require verified IAP assertions, with owner-or-admin
checks where applicable. Set the hardened instance's
`IAP_AUDIENCE` from
`terraform output -raw dc_app_iap_audience` in
#86's `infra/gcp`. It contains the Cloud Run API, DC verification, and DC API
backend audiences in that order. Use the DC verification hostname to make a
signed-in `GET /user/{id}` as the owner (or an allowed admin) with an IAP
grant on that backend. Require HTTP 200 and the expected user row without a
`password` field. After it passes, move the notified readers to the IAP
path and confirm they can read their authorized rows. Keep the DC
verification hostname read-only; do not enable the failback write canary
or use that hostname to migrate writers during the parallel run.

Inventory employee readers alongside `/user` readers. Once the Cloud Run
API revision is serving and before changing production DNS, require each
employee reader to use its own production IAP credential for a signed
`GET /employee/{id}` on the primary API hostname. As in the primary fence
probe below, pin the connection to the production load balancer IP while
DNS still points to DC, retaining the primary hostname for TLS and HTTP
routing. Require HTTP 200 and the expected employee row. Do not grant
ordinary readers access to the canary-only pre-DNS backend. The `/user`
canary does not qualify an employee read. An unverified employee reader
blocks the DNS switch and legacy configuration retirement; post-DNS
checks are not a fallback for this gate.

Before moving any client or project writer or sending a client or project
canary write to a hardened instance that shares its database, move all
client and project readers off the old listener. Verify their reads on
an approved replacement that serves those routes; the DC verification
hostname is not a general API. The old JVM's EhCache `clientFindCache`
can still serve stale clients and their projects after writes on the
hardened JVM, where the cache is a no-op. Block the writer switch until
these readers have moved.

**Owner-run live gate before moving writers:** The invoice-system and
payroll-system owners must each verify their deployed consumer reads its
fixture from the deployed broker. Produce the fixtures with Snowman's
6.3.3 client, include nested projects in both, and require each consumer
to confirm the complete message body. The local broker smoke does not
satisfy this gate.

Except for the [legacy user-delete pause](#legacy-user-delete-block-gate),
keep unauthenticated legacy writers writing on the legacy DC app until
the production freeze, then drain them there. Do not send any
unauthenticated writer to hardened DC, including `/user` writers. Before
the switch, verify an IAP-backed replacement for every writer and
method/route in the inventory. Check production IAP access and audience
with read-only requests or rehearse the matching path on the IAP-protected
staging API. Use the writer's intended credentials, including a programmatic
IAP client for noninteractive writers. Use disposable staging data to verify
that missing or invalid assertions cannot write on protected routes and
valid calls produce the expected database result. Verify reader replacements
too, including the signed employee reader evidence before DNS changes. Keep the
production canary requirements below. If any caller has no
verified replacement, block the switch.

Verification does not move writers or enable production writes. Start
the writer switch only at the normal production freeze. Pause and drain
legacy writes and stop legacy Jetty before promotion; keep routine
writers paused until the applicable production canary gates pass. The
read-only DC verification hostname is not a writer destination.

The legacy app remains the only Quartz scheduler before the production
freeze. Keep hardened DC Quartz disabled during the parallel rollout.
At the freeze, disable automatic restart and verify the legacy JVMs
have exited; the Quartz table cannot confirm that a RAMJobStore
scheduler has stopped.
Cloud Run must leave ownership enforcement unset or set it to `true`.
Set its `IAP_AUDIENCE` to the exact primary Cloud Run API backend audience
plus the exact pre-DNS, isolated browser writer-canary, and separate
programmatic write-canary backend assertion audiences, as applicable
while those backends are in use. Separate values with commas and verify
the serving revision against the live backend IDs. Do not add either DC
backend audience or an OAuth client ID.
DMS copies the schema, Liquibase changelog, and backfilled
rows from DC MySQL to Cloud SQL. Before the maintenance restart, confirm the
DC schema is ready with this read-only check. It must return one row:

```sql
SELECT COLUMN_NAME
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'user' AND COLUMN_NAME = 'iap_subject';
```

**Before the write freeze**, run `status --verbose` from the digest-pinned
Liquibase release image against a staging database or a restored DC snapshot,
not production. Require no pending changesets other than the already-recorded
repeatable 008, then run `update` and verify a fresh execution of 008 there.
To verify the filenames resolved by the image, run the status
command against an empty disposable schema so that it lists all changesets,
then compare each `(ID, AUTHOR, FILENAME)` tuple with the actual DC records.
For example, in Bash, set `LIQUIBASE_IMAGE` to the release image's immutable
`image@sha256:...` reference. Set `STAGING_JDBC_URL` and `EMPTY_JDBC_URL` to
the two test schemas and export credentials that can reach both from the
container. Set `DC_SCHEMA` to the DC schema name and configure the
`snowman-dc` read-only MySQL login path. Set `STAGING_SCHEMA` and configure
the read-only `snowman-staging` login path for the **same** staging database
as `STAGING_JDBC_URL`. Use a dedicated rehearsal database, with no concurrent
Liquibase runs and synchronized MySQL and Liquibase clocks in UTC.
Both test schemas must be reachable from Docker's default network. For
Cloud SQL socket-factory URLs, Google credentials are required for the
connector even with a MySQL password. For IAM database authentication,
use the socket-factory URL and omit the password for that URL as described
in the [Liquibase job setup](#liquibase-job). Set `LIQUIBASE_ADC_FILE` to the
absolute path to an ADC file for the rehearsal migration identity (for
example, ADC created with service-account impersonation). It must be
readable by the release container user and usable inside the container
without referring to host-only paths. The snippet mounts only this file,
read-only, so both `status` and `update` use the same ADC. Do not bake
credentials into the image or pass a credential value on the command line.

```bash
set -euo pipefail
: "${LIQUIBASE_IMAGE:?Set the digest-pinned Liquibase release image}"
: "${STAGING_JDBC_URL:?Set the staging or restored snapshot JDBC URL}"
: "${EMPTY_JDBC_URL:?Set the empty disposable schema JDBC URL}"
: "${LIQUIBASE_COMMAND_USERNAME:?Export the username for both test schemas}"
: "${DC_SCHEMA:?Set the DC schema name for the snowman-dc login path}"
: "${STAGING_SCHEMA:?Set the staging schema name for the snowman-staging login path}"
[[ "$LIQUIBASE_IMAGE" =~ @sha256:[0-9a-f]{64}$ ]]
adc_args=()
if [[ -n ${LIQUIBASE_ADC_FILE:-} ]]; then
  [[ "$LIQUIBASE_ADC_FILE" == /* && -r "$LIQUIBASE_ADC_FILE" ]]
  adc_args=(--mount "type=bind,source=$LIQUIBASE_ADC_FILE,target=/run/liquibase-adc.json,readonly"
    -e GOOGLE_APPLICATION_CREDENTIALS=/run/liquibase-adc.json)
fi
work=$(mktemp -d)
trap 'rm -f "$work"/{staging.log,empty.log,staging.tsv,image.tsv,dc.tsv,repeatable.tsv,checksum.log}; rmdir "$work"' EXIT
release_liquibase() (
  local url=$1
  local -a auth_args=()
  shift
  shopt -s nocasematch
  local cloud_sql_socket='[?&]socketFactory=com\.google\.cloud\.sql\.mysql\.SocketFactory(&|$)'
  if [[ "$url" =~ $cloud_sql_socket ]]; then
    : "${LIQUIBASE_ADC_FILE:?Set the rehearsal ADC file for the Cloud SQL connector}"
    auth_args+=("${adc_args[@]}")
  fi
  if [[ "$url" =~ [\?\&]enableIamAuth=true(\&|$) ]]; then
    if [[ ! "$url" =~ $cloud_sql_socket ]]; then
      echo 'Cloud SQL IAM authentication requires the Cloud SQL socket factory' >&2
      return 1
    fi
    unset LIQUIBASE_COMMAND_PASSWORD
  else
    : "${LIQUIBASE_COMMAND_PASSWORD:?Export the rehearsal database password}"
    auth_args+=(-e LIQUIBASE_COMMAND_PASSWORD)
  fi
  docker run --rm "${auth_args[@]}" -e "LIQUIBASE_COMMAND_URL=$url" \
    -e LIQUIBASE_COMMAND_USERNAME \
    -e LIQUIBASE_SEARCH_PATH=/liquibase/changelog \
    -e LIQUIBASE_COMMAND_CHANGELOG_FILE=src/main/resources/db/liquibase-changelog-schema.xml \
    "$LIQUIBASE_IMAGE" "$@"
)
staging_sql() {
  mysql --login-path=snowman-staging --database="$STAGING_SCHEMA" --batch --raw --skip-column-names -e "$1"
}
changesets() {
  awk -F '::' '/^[[:space:]]+[^:]+::[^:]+::[^:]+$/ {
    sub(/^[[:space:]]+/, "", $1)
    sub(/[[:space:]]+$/, "", $3)
    print $2 "\t" $3 "\t" $1
  }' "$1" | LC_ALL=C sort
}
release_liquibase "$STAGING_JDBC_URL" status --verbose > "$work/staging.log" 2>&1 || { cat "$work/staging.log" >&2; exit 1; }
release_liquibase "$EMPTY_JDBC_URL" status --verbose > "$work/empty.log" 2>&1 || { cat "$work/empty.log" >&2; exit 1; }
changesets "$work/staging.log" > "$work/staging.tsv"
changesets "$work/empty.log" > "$work/image.tsv"
test "$(wc -l < "$work/image.tsv")" -eq 14
awk -F '\t' '$1 == "008-validate-quartz-jobstore"' "$work/image.tsv" > "$work/repeatable.tsv"
test "$(wc -l < "$work/repeatable.tsv")" -eq 1
diff -u "$work/repeatable.tsv" "$work/staging.tsv"

mysql --login-path=snowman-dc --database="$DC_SCHEMA" --batch --raw --skip-column-names \
  -e 'SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG' \
  | LC_ALL=C sort > "$work/dc.tsv"
diff -u "$work/dc.tsv" "$work/image.tsv"

id=008-validate-quartz-jobstore
author=snowman
filename=src/main/resources/db/changelog/008_Validate_Quartz_JobStore.xml
printf '%s\t%s\t%s\n' "$id" "$author" "$filename" | diff -u "$work/repeatable.tsv" -
identity="ID='$id' AND AUTHOR='$author' AND FILENAME='$filename'"
previous=$(staging_sql "SELECT COALESCE(DEPLOYMENT_ID, 'none') FROM DATABASECHANGELOG WHERE $identity")
[[ "$previous" =~ ^([0-9]+|none)$ ]]
started=$(staging_sql 'SELECT CURRENT_TIMESTAMP()')
[[ "$started" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}\ [0-9]{2}:[0-9]{2}:[0-9]{2}$ ]]
release_liquibase "$STAGING_JDBC_URL" update
# Calculate after update so Liquibase uses the rehearsal row's new checksum
# version rather than the restored snapshot's old version.
release_liquibase "$STAGING_JDBC_URL" calculate-checksum \
  --changeset-identifier="$filename::$id::$author" > "$work/checksum.log" 2>&1 \
  || { cat "$work/checksum.log" >&2; exit 1; }
expected_md5=$(grep -Ei '^[[:space:]]*[0-9]+:[0-9a-f]{32}[[:space:]]*$' "$work/checksum.log" | tr -d '[:space:]')
[[ "$expected_md5" =~ ^[0-9]+:[0-9a-fA-F]{32}$ ]]
execution=$(staging_sql "SELECT DEPLOYMENT_ID FROM DATABASECHANGELOG WHERE $identity
  AND DATEEXECUTED >= '$started' AND EXECTYPE IN ('EXECUTED', 'RERAN')
  AND (MD5SUM IS NULL OR MD5SUM = '$expected_md5')")
if [[ ! "$execution" =~ ^[0-9]+$ || "$execution" == "$previous" ]]; then
  echo 'Staging changeset 008 did not record a fresh successful execution' >&2
  exit 1
fi
printf 'Staging changeset 008 executed in deployment %s\n' "$execution"
```

Use the DC login path for a read-only query. Stop and resolve any pending
changeset other than 008, any missing record, any filename mismatch, or a
missing fresh execution (including a checksum mismatch if populated) before
freezing writes. This check does not replace the Cloud SQL check after DMS
catches up.

**Before the write freeze**, provision a separate pre-cutover HTTPS
hostname for the production Cloud Run service. Use #86's `predns_hostname`
input, not `additional_certificate_domains`; point its DNS A record at the
production `load_balancer_ip` and leave `domain` and live production DNS
unchanged. The hostname's API paths must route to a dedicated IAP-enabled
backend serving the same Cloud Run service, not to the primary `snowman`
backend or DC. Do not proceed until #86 provides that separate backend
and IAP policy; a distinct hostname or URL-map matcher alone is not
isolation. #86 provides this backend as `snowman-predns`.

Set `predns_iap_access_members` to the approved programmatic writer-canary
identities plus the individually approved read-only verifier.
In a browser-only inventory, include only the verifier;
no programmatic write-canary identity is required. These grants are for
reads only; primary grants do not carry over, and pre-DNS cannot be used
for writes. Set `predns_read_probe_paths` to the exact numeric fixture
paths, including the `/user/{userId}` used below. Verify #86's IAP
condition restricts the host and exact paths, and require a pre-DNS
permanent priority-10 Cloud Armor rule that permits only GET on those
exact business routes. Do not use an email header as a substitute:
Cloud Armor runs before IAP. Exclude the
verifier from primary backend IAP access and app-admin privileges. Check
effective grants (including groups and inheritance) on both backends
using [#86's IAP inheritance preflight](https://github.com/COG-GTM/monolith-enterprise-application/blob/f4c62396935c0ef847ad2d0f95c137e52de9d67d/infra/gcp/README.md#iap-inheritance-preflight);
do not copy the primary policy or add ordinary readers.
Wait for the certificate to become `ACTIVE` and verify HTTPS hostname
validation, the live URL map, and the effective IAP policy. Verify the
live revision's `IAP_AUDIENCE` contains the exact primary and pre-DNS
backend assertion audiences from production Terraform state
(`iap_audience` and `predns_backend_iap_audience`, the latter matching
`predns_iap_audience`), plus the isolated browser audience if configured
as described in the browser writer gate. Verify programmatic IAP access using the OAuth
client ID registered on the canary backend for caller tokens. Do not send
browser credentials, cookies, or `Sec-Fetch-Site` in approved canary requests.
Using a signed-in ordinary production user who is allowed on the primary
backend but not approved for canaries, require an **IAP HTTP 403** on the
pre-DNS hostname's GET of a listed fixture path; do not follow redirects or count an
application-level denial. As an approved programmatic probe principal
(the designated read-only verifier for a browser-only inventory), send
a programmatically authenticated `GET /user/{userId}` to the pre-DNS hostname.
Require HTTP 503
with `Retry-After: 60` from the Cloud Run maintenance revision and
correlate it with that revision's request log. A request that reaches
that revision without a valid IAP assertion returns 401 instead. The 503
proves routing and acceptance of the assertion, not authorization for the
user row or a successful API read. Record hostname, TLS, routing, audience and
allow/deny evidence. #86 must enable request logging with
`log_config.enable = true` and `sample_rate = 1.0` on
`google_compute_backend_service.predns` after verifying the
[password-query log exclusions](#password-query-log-exclusion).
The pre-DNS gate is blocked until live logging is enabled at that rate.
Before the freeze, use the verifier to send a valid
write with disposable fixture data and an off-path business GET on pre-DNS.
Require the logged Cloud Armor deny for the write, HEAD of an
allowed fixture path, and the off-path GET. Cloud Armor evaluates the
path before IAP; verify the IAP host/path condition separately. Do not
count a maintenance or application error. Verify the verifier also
gets an IAP denial on the primary business endpoint. Do not freeze
writes until these checks pass.

Before the initial DMS load, have the DBA create
`snowman_replication_probe.markers` on DC outside the app schema and
include it in the DMS load and CDC. Keep it outside reverse replication
filters, and do not grant the app or Liquibase access. Before freezing
production writes, verify the table exists on both sides without writing
to the Cloud SQL destination. Record `SELECT VERSION()` on both and compare
the numeric major, minor, and patch components, ignoring vendor suffixes.
Require the rehearsed MySQL 8.0 pair with Cloud SQL no newer than DC.
Verify the Cloud SQL maintenance deny period covers cutover and the rollback
window, with scheduled maintenance outside that period. Do not start the
freeze if any check fails; if maintenance occurs, recheck both versions.

Before freezing production writes, record the DC app and Liquibase
accounts, hosts and original write privileges at their exact scopes
using `SHOW GRANTS`. Rehearse the exact forward grant revokes with
equivalent accounts and the same DMS configuration in staging. Record
their source binlog positions and GTIDs and verify DMS either applies the
statements or filters them as configured while still advancing to the
recorded boundary. Rehearse both destination checks below: require the
complete captured source GTID set to have executed on the destination and
destination-side evidence of application through the captured source
binlog file and position. Stop if either check cannot be verified.

**Primary IAP writer pre-freeze gate:** In a separate interactive
Terraform apply, set `cutover_api_read_only = true` before writer sign-off.
Verify the enforced priority-10 Cloud Armor deny on the production
primary backend. With maintenance still enabled and the isolated browser
listener closed, send a signed disposable write to the primary hostname
pinned to the production load balancer IP. Require HTTP 502 and the
matching priority-10 Cloud Armor deny log, and record the evidence before
freezing writes. Keep this fence active through promotion and the canaries.
For every writer principal, use
its production identity to make a signed, read-only GET to a protected
route on the primary hostname. As for employee readers, pin the
connection to the production load balancer IP before DNS moves, retaining
the primary hostname for TLS and HTTP routing. Require the expected
authenticated read response, or, while the backend is in maintenance,
its authenticated 503 correlated with the revision's log. The latter
proves primary IAP access, not route-level authorization. Staging or
pre-DNS canary credentials do not substitute for this gate. #86 must
expose the primary backend's effective IAP policy (`iap_access_members`
and inherited/group grants), `load_balancer_ip`, and the numeric backend
audience configured as `iap_audience`, plus `iap_programmatic_client_id`
for programmatic writers. Stop before freeze
if any principal cannot prove primary access.

**Browser writer pre-freeze gate:** For each browser writer, verify from
its deployed configuration or inventory that the real application origin
(scheme, host, and effective port) equals the final primary API origin.
From that application, use the real browser and production IAP identity
to send a signed, read-only GET to a protected route directly on the
primary API hostname.
Use the primary load balancer IP before DNS moves, preserving the HTTPS
origin and TLS validation. Verify in the browser's network inspector
that the GET carries exactly one browser-generated
`Sec-Fetch-Site: same-origin` value. Require the expected authenticated
read response, or, if the Cloud Run backend is still in maintenance, its
authenticated 503 drain response correlated with the revision's log.
Do not substitute the pre-DNS hostname, a CLI, or a modified header.
If this gate fails for any writer, stop before freeze until its
replacement passes. Separate-origin browser writes are unsupported;
`ALLOWED_WRITE_ORIGINS` does not override browser Fetch Metadata checks.
If headerless clients require trusted origins, set Terraform's
`allowed_write_origins` before staging the revision and verify the
serving environment has the reviewed value (or omits it for an empty
list). Do not edit it on the live revision by hand.

If there are browser writers, provision and rehearse #86's isolated browser
canary path before production freeze. Provision the `snowman-browser-canary`
backend for only the approved `browser_writer_canary_members`, with
`browser_writer_canary_enabled = false`. Verify effective IAP access, including
inherited grants. Read the isolated IP and distinct backend assertion
audience from Terraform output `browser_writer_canary_endpoint`
(`ip_address` and `iap_audience`). Verify the latter against the live backend's
numeric `/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID`
resource path. Set `browser_writer_canary_iap_audience` in Terraform and
`BROWSER_WRITER_CANARY_IAP_AUDIENCE` in the target GitHub Actions environment
(or repository variables if not overridden in that environment) to that
exact value before deploying. The deploy workflow verifies the audience
against the live backend; setting Terraform alone does not update GitHub.
Verify it is in the serving revision's `IAP_AUDIENCE` alongside the
primary and configured pre-DNS audiences before opening the listener.
If the control cannot be verified, do not start cutover.

**Per-subject capacity gate (staging and production):** Code defaults
both caps to `0` (off); deployment requires positive values on both
environments. Set `CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER` to an
integer from 1 to one less than the smaller of the global enrichment
limit (`CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS`, default 4) and the
shared waiter limit (8 per project flight). This single value caps
enrichments and shared waiters separately; waiters have no third knob.
Set `CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` to an integer from 1 through
`min(JDBC_MAXIMUM_POOL_SIZE, 16) - 1`. Running and queued lookups both
consume the per-subject cap, but the four shared queue slots do not
increase its allowed maximum. Startup rejects a positive cap at or above
the worker count. With defaults the ranges are 1–3 for projects and
1–9 for lookups; 2 is an example for both. Zero disables only the
per-subject cap, not the shared limits.
Set #86's Terraform inputs `client_system_max_project_slots_per_caller`
and `client_max_lookup_slots_per_caller`. Cutover is blocked until #86's
`google_cloud_run_v2_service.app` sets both environment variables from
those inputs. Do not set the env manually; the next Terraform apply can
remove it.
Before the freeze, record both values and the shared limits from the
actual serving revision in each environment (identify it from traffic,
then inspect its container env with `gcloud run revisions describe`).
Recheck before shifting traffic to any replacement revision. Fail the
gate on missing or out-of-range values. Do not load-test production.
In isolated staging, if you can control concurrent requests on one
instance, hold requests up to each
per-subject cap, confirm the next read from that signed subject gets a
503 before taking another slot, and confirm another approved subject
is admitted while shared capacity remains and succeeds when released.
Record results or why the probe was not feasible.

The #90 and #92 `check_project_enrichment_capacity` smokes test the
global four-enrichment limit with one subject. Set
`CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER=0` and
`CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER=0` explicitly in their disposable
app processes, not in staging or production deployment configuration.

**DNS readiness before freeze:** Inventory the DNS64 client networks and
record each resolver's NAT64 prefix, or record that there are no DNS64 clients.
Rehearse the signed read over NAT64 from a representative IPv6-only
network against staging when DNS64 clients are in scope.

**Production freeze (stop legacy Jetty):** Before freezing, require every
writer principal to pass the primary-host production IAP gate above.
Use IAP-protected staging to rehearse writes where applicable; neither
staging nor a pre-DNS canary replaces primary-host production proof.
Pause writers, drain writes and Quartz on all writable DC instances, stop those JVMs, and disable
automatic restart. Confirm legacy Jetty has exited and takes no traffic;
the legacy RAMJobStore has no scheduler row to verify. Leave the legacy
listener, DNS and firewall configuration in place for legacy configuration
retirement below. Keep the separate hardened DC maintenance endpoint
listening with `MAINTENANCE_MODE=true` and Quartz off. Confirm there are no
writes in flight and the DC endpoint now rejects application writes before
stopping DMS replication, promoting Cloud SQL, or changing DNS.
Before capturing the final DC GTID and binlog
position, have the DBA revoke the recorded DC app and Liquibase write
privileges, preserving the read access needed for health, and terminate
sessions with open write transactions. Set and verify
`@@GLOBAL.super_read_only = ON` on DC MySQL to fence operator and other
writes. Inspect the process list and `information_schema.innodb_trx` and
verify no write transactions remain. Keep the hardened DC maintenance
process and its health probes running. Identify its read-only health
connections by the configured database account and maintenance instance
source, and verify that account's write grants were revoked. Those
connections may stay open; the gate is no write transactions, not zero
sessions. Do not interrupt replication. Stop if the fence or drain
cannot be verified. With the fence still active, record the final DC
GTID set and binlog file and position. Immediately
before promotion, verify the correct DMS job is in CDC with fresh zero
lag and no replication errors. Require both destination checks from the
staging rehearsal:

- On the unpromoted Cloud SQL destination, require
  `GTID_SUBSET('<DC_BOUNDARY_GTID_SET>', @@GLOBAL.gtid_executed) = 1`.
  Cloud SQL can have its own GTIDs, so do not require set equality there.
- Obtain destination-side evidence that DMS applied events through the
  captured DC binlog file and position. The source coordinates,
  replication read position, or zero DMS lag alone do not prove application.

Separately reread the DC GTID set and require exact equality with the
captured set using `GTID_SUBSET` in both directions. Record the DMS job,
sample time, applied binlog position evidence and GTID check results.
Keep the fence in place and stop before promotion if either destination
check fails or cannot be verified, if the source boundary changed, or
if DMS shows errors or lacks fresh zero lag.

While the DC write fence is still active and before promotion, export the
frozen DC changeset identities. Use the verified read-only `snowman-dc`
login path for `DC_SCHEMA`. Set `CUTOVER_RECORD_DIR` to an existing absolute
directory in the retained operator record, restricted to authorized
operators and accessible after promotion. Do not use the rehearsal's
temporary directory. Run this gate and record the printed file path and
SHA-256 in the cutover record alongside the DMS boundary. Stop if the
export or retention check fails.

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

Before promotion, inventory every Cloud Run revision that can reach the
primary. Until reverse replication to DC is verified, every such revision
must run with both `QUARTZ_ENABLED=false` and `MAINTENANCE_MODE=true`.
This includes prestarted revisions and any reached by traffic tags or
kept warm by minimum instances, even at 0% of ordinary traffic. A revision's
minimum cannot be changed in place; changing the template creates a new
revision. Deploy a safe replacement first. Remove all traffic and tags
from unsafe revisions, then delete those revisions. Verify the live
revision list and instance counts show no unsafe revision or running
instance remains. Verify the exact-commit staging-verified image on the
named, Ready maintenance pin. Check the live Cloud Run health route and
correlate the response naming that revision with its request log.
Expect 503/DOWN if the destination app IAM user is not registered yet;
otherwise require 200/UP. Record the pin in the protected production
environment's `CLOUD_RUN_CUTOVER_DRAIN_VERIFIED` and clear it if the
inventory becomes unverified. Only then complete the migration and
promote Cloud SQL. Use an authorized operator, not CI, to list or delete
revisions; CI verifies the pin but does not promote DMS.

Once the promoted Cloud SQL primary is writable, but before reopening
application traffic, recheck the exact MySQL versions; keep writes frozen
if Cloud SQL is newer than DC. Use [#86's post-promotion procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/608fc8bb5b5f902ea68cc38faa6d9e0c1bad0fec/infra/gcp/README.md#first-production-liquibase-execution)
in the DMS destination's Terraform state. Set `register_iam_db_users = true`
in the targeted post-promotion apply, then have the DBA apply and verify the
runtime DML and Liquibase DDL/DML grants on the promoted database. Verify
workload IAM login before enabling the fixed jobs with
`enable_liquibase_job = true`. Verify both jobs target the promoted instance
and use the reviewed baseline and approved Liquibase image digest as
specified by #86.

The scoped status operator runs `snowman-liquibase-status` with its fixed
`status --verbose` command and no overrides. Record the execution and
compare the promoted `DATABASECHANGELOG` with the retained DC manifest
from the freeze, not a newly exported DC copy. Set
`DC_CHANGESET_MANIFEST` and `DC_CHANGESET_SHA256` from the cutover record.
Use a verified read-only MySQL login path named `snowman-promoted` for
`PROMOTED_SCHEMA` on the promoted instance. Require both the checksum and
the exact identity comparison to pass:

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

Require only repeatable 008 in status and confirm it was already recorded
as `EXECUTED` or `RERAN`; status does not execute the checks. Stop with
writes frozen if the manifest is missing or differs, status fails, or any
other changeset is pending.

Follow [#92's publication and resume procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/4ed361653ed2ce8ff60ceae4884fe24104b4ee8c/docs/migration/cloud-run-releases.md#liquibase-publication-and-resume).
Set protected production's `CLOUD_SQL_INSTANCE_NAME` to the promoted
instance and `APPROVED_LIQUIBASE_DIGEST` to the digest from the verified
same-commit staging resume summary. Follow #92's guard settings for
`LIQUIBASE_GUARD_STAGING_VERIFIED` and `LIQUIBASE_REVIEWED_JOB_JSON`.
Use `predns_hostname` as production `HEALTH_HOST` until verifying
primary DNS points to the production load balancer, then switch it to
Terraform's `domain`. Before Liquibase the health probe must reach Cloud Run.
Start the production publication dispatch before the freeze with
`promote_to_production`, `first_cutover` and the successful same-commit
`staging_release_run`; leave it awaiting approval. Approve it after the
status gate. The named operator runs
`scripts/cloud-run-execute-liquibase.sh` against the fixed
`snowman-liquibase` update job with the independently reviewed baseline
and the published digest. Require the guarded execution to succeed and
its logs to show only 008 reran and validated Quartz JobStore. Stop on
failure; do not apply unexpected pending changesets. Record the digest,
publication run ID/attempt and full execution resource name. Resume the
same commit, target and mode using `liquibase_publication_run` and
`liquibase_execution` to stage the app without shifting traffic.
A Maven update is not acceptable release evidence.

<a name="authenticated-reverse-channel"></a>
Before switching DNS or allowing Cloud Run to take writes, establish reverse
replication: configure DC MySQL as an external replica of the promoted Cloud
SQL instance. Verify binary logging is enabled on Cloud SQL and that the
dedicated replication user can connect from DC with authenticated TLS.
Use the exact Cloud SQL certificate hostname as `SOURCE_HOST` (not an
IP or alias). Require `SOURCE_SSL=1`, `SOURCE_SSL_VERIFY_SERVER_CERT=1`,
and `SOURCE_SSL_CA` set to the absolute path of #86's pinned Cloud SQL
server CA bundle on DC. For `CHANGE MASTER TO`, use the corresponding
`MASTER_HOST`, `MASTER_SSL=1`, `MASTER_SSL_VERIFY_SERVER_CERT=1`, and
`MASTER_SSL_CA` options. Use #86's dedicated replication client
certificate and key as configured for that account. #86 must provide
the certificate hostname, private DNS mapping, CA bundle, and channel
setup for both cutover and in-window return. Encryption without server
identity verification is not sufficient.

Configure the DC
channel at the Cloud SQL GTID or binlog position that matches the final
cutover state; do not skip or reapply writes. Use the statement names for
the DC MySQL version:

| DC MySQL version | Configure | Start | Check |
| --- | --- | --- | --- |
| 8.0.17–8.0.21 | `CHANGE MASTER TO` with `MASTER_*` options | `START SLAVE` | `SHOW SLAVE STATUS` |
| 8.0.22 | `CHANGE MASTER TO` with `MASTER_*` options | `START REPLICA` | `SHOW REPLICA STATUS` |
| 8.0.23 or later | `CHANGE REPLICATION SOURCE TO` with `SOURCE_*` options | `START REPLICA` | `SHOW REPLICA STATUS` |

Use `FOR CHANNEL 'channel_name'` on each statement if the Cloud SQL channel
is named. On DC, run this check for the staged pre-freeze rehearsal,
the promoted source, and the rebuilt return channel. Use the configured
channel name instead of `''` for a named channel:

```sql
SELECT CHANNEL_NAME, HOST, SSL_ALLOWED, SSL_CA_FILE, SSL_VERIFY_SERVER_CERTIFICATE
FROM performance_schema.replication_connection_configuration
WHERE CHANNEL_NAME = '';
```

Require exactly one row for the intended channel, the expected Cloud SQL
certificate hostname, `SSL_ALLOWED = 'Yes'`, the pinned CA file path,
and `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'`. In staging, confirm a mismatched
hostname and an unrelated CA both fail to connect. Stop on any
verification failure; never bypass server verification. Verify the I/O and SQL threads are both
running, there are no replication errors, and DC has reached the recorded
Cloud SQL position. Keep this channel running until the failback catch-up and
channel removal below.

Before enabling Cloud Run Quartz, confirm every DC JVM that ran Quartz has
exited and cannot restart with Quartz enabled. If hardened DC Quartz ran,
record its `INSTANCE_NAME` from the DC startup logs or the scheduler table's
`SCHED_NAME = 'snowman'` rows. The legacy RAMJobStore has no row; use
its JVM exit and disabled restart as evidence. After reverse replication is verified, query
the promoted primary for fresh Snowman scheduler rows:

```sql
SELECT SCHED_NAME, INSTANCE_NAME, LAST_CHECKIN_TIME, CHECKIN_INTERVAL
FROM QRTZ_SCHEDULER_STATE
WHERE SCHED_NAME = 'snowman'
  AND LAST_CHECKIN_TIME >
      CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED)
        - (2 * CHECKIN_INTERVAL + 7500);
```

Require zero rows from this query: a row is fresh if its last check-in is
newer than two check-in intervals plus a 7.5-second margin. Stale DC rows
can have replicated even after a clean stop and do not block startup.
Do not clear them manually; Cloud Run Quartz's cluster recovery removes
stale DC scheduler state after it starts. A stale row is not a substitute
for confirming the DC JVM exited.

Pin 100% of Cloud Run traffic to the named maintenance revision, not
`LATEST`. In the Terraform apply that creates the API revision, set
`maintenance_mode = false` and `quartz_enabled = true` with
`cutover_reverse_replication_verified = true` and
`cutover_reverse_replication_instance_name` set to the active
`cloud_sql_instance_name` whose live reverse channel passed the gate.
Use CPU always allocated and a **revision-level**
minimum of one instance. A service-level minimum does not keep a
zero-traffic revision running. For service YAML set
`run.googleapis.com/minScale: "1"` on the revision template, not the service;
if managing the service with gcloud instead of Terraform, the equivalent is
`gcloud run services update SERVICE --min-instances=1`, which creates a
revision. #86 already sets `template.scaling.min_instance_count = 1` and
`cpu_idle = false` in `infra/gcp/run.tf`.

Following #86's private tag verification procedure in `infra/gcp/README.md`,
temporarily tag the exact ready API revision (`API_REVISION`) with
`return-check` (the tag expected by #86's verifier) without giving
it any production traffic. Keep internal/load-balancer ingress and restrict
direct tag invocation to an approved authenticated in-VPC verifier. Do not
route any public load-balancer hostname to the tag. The verifier uses only
`GET /health` and `GET /app/info`; it does not get writer or IAP group access.
Other paths return HTTP 401 without a verified IAP assertion. In maintenance
mode, `/app/info` still returns HTTP 503 and authenticated API calls are
still drained.
Use the IAP-protected backend, not the tag, for signed-in writer canaries.
Cloud Run invocation credentials alone are not an IAP assertion.

```sh
gcloud run services update-traffic SERVICE --project=PROJECT_ID --region=REGION \
  --update-tags="return-check=${API_REVISION}"
gcloud run services describe SERVICE --project=PROJECT_ID --region=REGION \
  --format='yaml(status.traffic)'
```

Confirm the tag resolves to the intended revision at 0% and the named
maintenance revision still has 100%. With the tag in place, confirm at least
one instance is running and verify that only the running Quartz-enabled
Cloud Run instances have fresh `snowman` rows, one per instance. Match
`INSTANCE_NAME` to the Quartz instance IDs in the Cloud Run startup logs
and use the freshness query above. If hardened DC Quartz ran, confirm its
recorded row is gone: keep `SCHED_NAME = 'snowman'` and replace only the
freshness condition with a match on the recorded DC `INSTANCE_NAME`;
require zero rows.
On failure, clean up the tag and verifier access using #86's procedure,
leave traffic pinned to maintenance, and do not switch DNS. On success,
keep the private tag and revision-level minimum in place until production
traffic is on that exact API revision.

After Quartz verification succeeds and before changing DNS, verify the
named `API_REVISION` is still the exact ready revision from the preflight
and has `MAINTENANCE_MODE=false`. Before moving any Cloud Run traffic to
that writable revision, verify the pre-freeze `cutover_api_read_only`
fence is still enabled. Verify the live primary Cloud Run
API backend (`snowman`) has the non-preview priority-10 Cloud Armor
`deny(502)` for every method except GET and HEAD. This must also protect
the retained API hostnames and URL-map default when they route to
`snowman`. The dedicated canary backend must not inherit this temporary
write block; it must retain its canary-only IAP policy and normal WAF
controls. Leave `return_api_read_only = false` during cutover; enabling
it would block writes on both Cloud Run API backends. Stop while Cloud
Run is still pinned to maintenance if the two
backends cannot be fenced independently. Do not rely on unchanged DNS or
on the canary's IAP restrictions to protect the primary backend.

With the primary write block verified, assign 100% of Cloud Run service
traffic to the candidate revision, not to `LATEST`:

```sh
gcloud run services update-traffic SERVICE --project=PROJECT_ID --region=REGION \
  --to-revisions="${API_REVISION}=100"
gcloud run services describe SERVICE --project=PROJECT_ID --region=REGION \
  --format='yaml(status.traffic)'
```

Confirm the live traffic allocation shows that exact API revision at 100%
and `return-check` still points to it. Remove the temporary verification
job and IAM grants using #86's cleanup procedure, then remove the tag:

```sh
gcloud run services update-traffic SERVICE --project=PROJECT_ID --region=REGION \
  --remove-tags=return-check
gcloud run services describe SERVICE --project=PROJECT_ID --region=REGION \
  --format='yaml(status.traffic)'
```

Finish #86's cleanup of direct tag access, then confirm the tag is gone
and the same revision still has 100%. Only then record the promoted
database's current time in epoch milliseconds:

```sql
SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED) AS handoff_ms;
```

Verify health and, now that Cloud SQL is promoted and the API revision
is out of maintenance, require HTTP 200 on a programmatically authenticated
`GET /user/{userId}` for an authorized row through the pre-DNS hostname.
Use the approved programmatic read-probe principal, including the
designated read-only verifier for a browser-only inventory. The 200
proves the app accepts the pre-DNS assertion and authorizes the fixture read.
Also read the approved exact `/client/{id}` fixture with no local
projects and require the expected upstream project ID. Recheck the
path-scoped IAP and permanent Cloud Armor denial after promotion.
Poll the freshness query against `QRTZ_SCHEDULER_STATE` for up to
20 seconds (two 7.5-second check-in intervals plus a 5-second margin).
Require exactly one fresh `snowman` row per serving Quartz-enabled
instance, with `LAST_CHECKIN_TIME > handoff_ms` using the recorded value,
not the current time. Match the instance IDs in the `API_REVISION`
startup logs and require no unexpected fresh Snowman rows. Do not fail
the Quartz gate on the first query; if the expected evidence still has
not appeared by the end of the polling window, pin traffic back to the
named maintenance revision, leave DNS unchanged and keep routine writes
frozen. Complete the programmatic writer canary gate below before moving
DNS. Keep routine writes paused and retain the maintenance revision until the
post-DNS checks pass.

For the pre-cutover rollout, migrated `GET /user/{id}` readers use #86's
DC IAP verification hostname. At the DNS move, switch those readers to
the primary IAP-protected API hostname that now routes to Cloud Run. Use
the same IAP sign-in and ensure those readers have access on the Cloud Run
API backend before the switch. The Cloud Run API audience is already in
the hardened DC app's allowlist. Readers not approved for write canaries
use the primary hostname, not the pre-DNS hostname, for Cloud Run checks.
Employee readers must pass the primary-hostname gate above before DNS moves.
The DC verification hostname is not a fallback for reads while DC is in maintenance.

After DNS and the signed-in read checks pass, release the named revision pin.
Terraform retains the live traffic assignment, so leaving it pinned
would prevent later rollouts (including `IAP_AUDIENCE` changes) from
taking traffic. Keep CI and other revision changes paused. Verify
`status.latestCreatedRevisionName` and `status.latestReadyRevisionName`
both equal the verified `API_REVISION`. If either differs, retain the pin
and stop to verify the intended revision.

```sh
gcloud run services describe SERVICE --project=PROJECT_ID --region=REGION \
  --format='yaml(status.latestCreatedRevisionName,status.latestReadyRevisionName,status.traffic)'
gcloud run services update-traffic SERVICE --project=PROJECT_ID --region=REGION \
  --to-latest
gcloud run services describe SERVICE --project=PROJECT_ID --region=REGION \
  --format='yaml(status.latestCreatedRevisionName,status.latestReadyRevisionName,status.traffic)'
```

Run the update only if the first check passes. Recheck both revision fields
and require a single 100%
traffic target with `latestRevision: true` resolving to `API_REVISION`,
then recheck health and a signed-in read on the primary hostname. Keep
the primary write block in place through these checks and the post-tag
Quartz check. Keep routine writes and CI paused and retain the
maintenance revision until the post-DNS browser writer gate below passes.

**Programmatic writer canary gate (after promotion, before DNS):**
Inventory every writer and method/route, including non-`/user` routes.
If there are programmatic writers, stop before the freeze unless a
separate, fail-closed production write-canary path has been approved
and rehearsed. Pre-DNS, the DC verification hostname, the private
`return-check` tag, and lifting the primary deny are not substitutes.
Require its dedicated IAP backend's exact assertion audience
(`/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID`)
in the serving revision's `IAP_AUDIENCE`, and verify it against the
live backend and an authenticated canary read before the freeze.
Recheck the writable revision before canary writes. #92 at `4ed3616`
requires this separate path but does not name or configure a backend or
an audience variable for it. Before cutover, #86 must expose the
approved backend and wire its distinct audience into the service
template, and #92 must verify and accept it in the release workflow.
The browser canary's audience does not substitute for it.
Run the approved programmatic canaries once the writable API is serving
on that separate path. Keep routine writers paused and DC in maintenance.
Browser writers wait for the isolated final-hostname listener after DNS.
Before any writer canary, recheck the pre-DNS path-scoped read-only
policy and the ordinary production user's IAP 403. Keep that policy
read-only after routine writes resume. If a gate fails, follow the
production cutover abort below; after DNS, use failback.

After the writable revision gets traffic but **before any writer
canary**, have an ordinary signed-in production user who is allowed on
the primary backend and is not approved for canaries send a write to the
primary API hostname. If public DNS still points to DC, pin the
connection to the production load balancer IP while retaining the
primary hostname for TLS and HTTP routing. Confirm a signed-in read
works on that same endpoint first. Generate and record an approved,
run-specific disposable client name (at most 30 characters) before the
request, and confirm zero exact matches in Cloud SQL. Use that name in a
valid `POST /client/new` with `clientId: 0` and an empty projects list.
Require HTTP 502 from the primary
Cloud Armor rule, not an IAP denial, DC maintenance response, or
application error. Correlate the request with the load balancer's
Cloud Armor deny log, and
verify that the disposable name has zero matching rows in Cloud SQL
both before and after the probe. A failed or inconclusive check blocks
writer canaries.

On any non-502 result or any matching row, including when the response
is lost and the outcome is unknown, do not retry the POST. Keep writes
frozen and the primary block enabled, and pin Cloud Run back to the
named maintenance revision. After the probe has drained, have the Cloud
SQL DBA look up the exact recorded name with
`SELECT id FROM client WHERE client_name = ?`. If exactly one row exists,
verify it is the disposable client and no projects reference it; delete
only that row by its verified ID and name. If multiple rows match, stop
and reconcile them rather than deleting by name. Repeat the lookup and
require zero matches before retrying the gate.

Each programmatic writer must use its own production IAP client
credential on the separately approved write-canary path, without browser
cookies or `Sec-Fetch-Site`. Verify an authorized call for each route it uses.
For separately approved pre-DNS fixture reads, the writer's identity
must also be in `predns_iap_access_members`; those grants never allow writes.
For both canary gates, use approved disposable data for writes and
confirm the expected result in Cloud SQL. A direct `return-check`
invocation does not prove production IAP access.

- For each migrated `/user` writer that deletes other users' rows, verify
  its own IAP `sub` is in `IAP_ADMIN_SUBJECTS` on the destination. Have it send
  `DELETE /user/{id}/delete` for a separate approved disposable user not
  bound to that writer. Require HTTP 200 and verify the row was deleted.
- For each owner-only `/user` writer, use its signed-in production
  credential for both checks: `GET /user/{id}` must return HTTP 200 and its
  own row, and a valid `POST /user/update` targeting another user's ID must
  return HTTP 403. The denied update proves the ownership check runs
  before persistence. An update of the writer's own row still fails with
  the same unimplemented `saveUser` error as on the base branch; it is not
  a pass criterion. Never delete the writer's live row; it holds the
  unique `iap_subject` binding. Rehearse the self-delete only in isolated
  Cloud Run staging using the writer's own IAP identity and an approved
  disposable row bound to it. Require HTTP 200 and confirm the disposable
  row was deleted; do not grant admin access for this check.

**Production cutover abort:** If the pre-cutover endpoint or either write fence check fails, routine
traffic cannot be kept paused, or any writer's check fails, stop the
cutover. Keep the primary write block enabled, routine writes frozen,
and DNS unchanged; pin Cloud Run traffic back to the named
maintenance revision if already switched, and keep DC in maintenance. Do
not reopen the legacy listener for writes as a fallback. Resolve the
failure and pass the checks before moving DNS or resuming routine writes.

At the DNS move, set the primary A record to Terraform's
`load_balancer_ip` and remove legacy AAAA records. Check authoritative
and affected client resolvers before sending IAP credentials to the
DNS-resolved hostname. Require that IP as the only A answer and no
authoritative AAAA answers. Accept a client AAAA record only if it
embeds that IPv4 address in the recorded DNS64 resolver's NAT64 prefix
as specified by RFC 6052. Wait out stale answers and repeat the check.
Require an authorized signed NAT64 read from each affected network with
trusted TLS, no redirects or proxy, and a peer IP matching a verified
synthesized AAAA answer (`curl --ipv6 --noproxy '*'`, no `--resolve`).
Then switch callers to the primary Cloud Run IAP API hostname,
including readers and callers of non-`/user` routes. Keep routine writers
paused. Before cutover sign-off, verify
that every caller has completed an authorized Cloud Run IAP call with its
production identity for every route it uses. Programmatic write canaries
on the approved separate path count as route evidence only for writers
that separately passed the primary IAP pre-freeze gate. Pre-DNS reads
and `predns_iap_access_members` prove no primary access or write access.
For an owner-only delete
writer, accept the same signed-in production checks (`GET` of its own
row returns HTTP 200 and `POST /user/update` targeting another user's ID
returns HTTP 403) plus the staging-only self-delete rehearsal. No live
self-delete or successful self-update is required. An unverified caller or route
blocks cutover sign-off.

**Browser writer canary gate (after DNS, before routine writes):** If
there are no browser writers, keep the full fence until the applicable
post-DNS checks pass and skip the isolated listener steps. Otherwise, use
each writer's actual browser, real application origin, and production IAP
identity on the final primary hostname. Check the actual write request in
the browser's network inspector: it must go directly to that hostname
with a browser-generated `Sec-Fetch-Site: same-origin`. Do not override
the header, change the origin, or substitute a CLI. Record only non-secret
metadata. With the primary block still enabled, verify an authorized read
and require a disposable write probe to receive Cloud Armor HTTP 502
with no data change.

Keep `cutover_api_read_only = true` and public DNS pointing at the ordinary
load balancer throughout the canaries. Recheck that the serving revision
accepts the isolated listener's distinct IAP assertion audience.

After DNS and public read checks pass, open only the isolated HTTPS listener
with `browser_writer_canary_enabled = true`. Keep routine writes, CI, public
policy, WAF controls and pre-DNS isolation unchanged. In approved browser
profiles only, override resolution of the final primary hostname to the
isolated IP, bypassing proxies and DNS-over-HTTPS. Verify the connected IP
without changing the URL, TLS validation, or real origin. Never publish the
isolated IP in DNS. Its separate IAP backend, not the IP or a caller-supplied
header, restricts access to approved principals.

Repeat the ordinary-user write fence probe via normal public DNS before
opening the listener and again while it is open, before and during approved
browser writes. Check retained hostnames and the default route cannot reach
the isolated backend. For each public probe,
probe, use a fresh disposable name, require HTTP 502 with the matching
Cloud Armor deny log, and verify zero exact matches in Cloud SQL before
and after. Through the isolated listener, require an IAP denial with matching
edge evidence and no row change for an unapproved authenticated user, and
verify a non-primary hostname is denied. A failed or inconclusive probe stops
the gate.

Verify every browser writer's supported operations using the same
browser, origin, and identity, and
the disposable-data and route checks above. HTTP 403 is not a pass for
an authorized write. For owner-only browser deletes, also require an
actual same-origin DELETE of a different disposable row to receive HTTP
403 from the Cloud Run backend (not the load balancer or CSRF check), and
confirm the row remains. Correlate the 403 with the matching load balancer
log (`statusDetails: response_sent_by_backend`). Keep the staging-only
self-delete rehearsal; do not delete the writer's live row.

If any post-DNS browser check fails, close the isolated listener, verify the
full primary write block remains active, drain canaries, and keep routine writes and CI
paused. Reconcile any disposable writes and follow the existing failback
procedure; do not reopen legacy Jetty. Lift the temporary write fence for
all authorized users only after all browser canaries and post-DNS checks
pass. Before lifting it, set `browser_writer_canary_enabled = false` in a
separate apply, verify the forwarding rule is gone and the isolated policy
denies all requests, and remove browser overrides and verify normal DNS.
Verify the lift preserves normal WAF controls and pre-DNS isolation.
Then remove remaining maintenance revision tags, wait for in-flight requests
to drain, delete the maintenance revision and confirm it is gone. After
cutover sign-off, set `CLOUD_RUN_CUTOVER_COMPLETE=true` in the protected
production GitHub Actions environment before resuming CI. Resume routine
writes only through the verified IAP-backed paths.

**Legacy configuration retirement:** After all callers have verified the
Cloud Run IAP path and the old DNS TTL has expired, remove the legacy
listener, DNS and firewall entries. Legacy Jetty already stopped at the
production freeze; do not restart it as a fallback. Keep the separate
hardened DC maintenance endpoint listening through the old DNS TTL so
cached-DNS clients cannot write to DC. For requests without a password
query parameter, Cloud Run maintenance checks IAP first: protected paths
return HTTP 401 without a valid assertion. With a valid assertion, non-GET/HEAD
requests with `Sec-Fetch-Site: cross-site` or `same-site` return HTTP 403
before the drain handler. Other authenticated requests, including the pre-DNS
GET canary, return HTTP 503 with `{"status":"DRAINED"}` and `Retry-After: 60`.
`/app/info` is exempt from IAP and returns the drain response without an
assertion. DC maintenance returns the drain response on all non-health
paths without requiring IAP.
`GET /health` still uses the normal read-only database probe and returns 200
when it succeeds or 503 when it fails. Only the health context starts; the
application routes and Quartz are disabled, even if `QUARTZ_ENABLED=true`.
Do not run the separate Liquibase job as part of starting the drained app.
Unset `MAINTENANCE_MODE` or set it to `false` for normal startup; other values are invalid.

All `/user` reads require a verified Google-signed IAP assertion. With
`USER_OWNERSHIP_ENFORCED=true` (the default), writes also require that assertion
before request bodies are parsed. Hardened DC explicitly runs with this
setting: an unsigned `DELETE /user/{id}/delete` returns HTTP 401 without
looking up or changing the row or its binding. On DC with enforcement
disabled, an unsigned, valid `POST /user/update` returns HTTP 500 without
looking up the user, matching the legacy status for both existing and missing IDs.
In that compatibility mode, unsigned deletes return an empty HTTP 200
for bound, unbound, and missing IDs without looking up or deleting a row.
When enforcement applies, reads, updates,
and deletes compare the exact, case-sensitive
`sub` claim (for example, `accounts.google.com:1234`) with the row's `user.iap_subject`
or the comma-separated `IAP_ADMIN_SUBJECTS` allowlist. Email is not used to grant access.
Set `IAP_AUDIENCE` to one or more comma-separated backend service resource paths
(`/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID`), not OAuth
client IDs. Whitespace around entries is trimmed; empty list entries are rejected
at startup. Each assertion must match a configured audience exactly. During
failback, use the DC restart and signed-in canary steps below before shifting
traffic. The same verified subject owns the same user
row through any authorized backend. Configure and allowlist a client for programmatic IAP access at
the edge before CLI use; the client presents its token to IAP, which issues the
separate assertion that this app verifies. Do not send an email header to substitute
for verification. User writes accept JSON request bodies; `POST /user/update` also
accepts legacy URL-encoded form bodies with the same ownership check. Send passwords
only in the request body. Every app route rejects a `password` query parameter
with HTTP 400 before routing, including case and percent-encoded variants.
Clients must still keep passwords out of URLs because the edge can record the
URL before the app sees it. The existing persistence limitation in
`UserDaoImpl.saveUser` is unchanged.

<a name="password-query-log-exclusion"></a>

#86 enables primary load-balancer request logging on its first apply.
Before that apply, install and verify the `_Default` sink exclusion and
equivalent exclusions on any other sinks that retain these entries.
Use the same checks before enabling pre-DNS backend request logging.
Apply `google_logging_project_exclusion.password_query_requests` separately
first if needed. Verify the exclusion on both load-balancer and Cloud Run
request entries. Match Snowman request URLs with a non-empty
`password`, `password1`, `password2`, or `password3` query value when the key
matches case-insensitively after either of `PasswordQueryFilter`'s two
decoding passes. In #86, verify `local.password_query_url_pattern`
covers literal, single-encoded, and second-pass alternatives for each encoded byte in
the key (including the existing UTF-8 long-s alternative). For example,
`%70` can arrive as `%2570` or `%25%37%30`; match these per byte, not
just when the whole key is encoded. Verify mixed encodings such as
`%2570assword` and `pass%2577ord` as well as ordinary literal and
single-encoded keys. Apply the same per-byte alternatives to each optional
digit suffix (1, 2, or 3); for example, `PassWord%2532` must match `password2`.
Keep the query-key boundaries and non-empty value
check: bare keys, empty values, and appearances of the key text inside
another value must not suppress logs. Exclude matching entries regardless
of HTTP status, including entries without a status. Do not proceed with
the first backend apply if any applicable exclusion still filters by
response status.

#### Legacy user-delete block gate

After applying 007 and **before any production `iap_subject` backfill**,
deny the legacy `/user/{id}/delete` route at the DC TLS listener on all
methods and for every hostname that can reach legacy Jetty. Match the
normalized path, including any configured prefix or alternate form that
legacy would accept. Keep all other legacy writes on legacy Jetty until
the normal production freeze. If callers can reach the legacy Jetty port
without passing this policy, restrict direct access and route them through
the protected listener; do not backfill while a bypass remains.

Notify the delete callers' owners before enabling the block. When it
starts, those callers must pause: they have no routine production delete
path until the cutover release gate above. Queue or defer deletes; do not send
them to the read-only verification hostname or another production path.
Resume only through verified IAP-backed replacements when routine writes
resume, after all post-DNS checks pass and the temporary write fence lifts.
Passing a delete caller's own canary does not release its queued deletes.

Once the block is installed, seed a disposable bound user in the DC
database and record its ID and subject. Without IAP credentials, send
`DELETE /user/{id}/delete` for that ID through the public DC hostname
over HTTPS. Require the listener's configured denial and a matching log
showing no dispatch to legacy Jetty. This listener denial is distinct from
the hardened DC app's HTTP 401 when an unsigned delete reaches it with
`USER_OWNERSHIP_ENFORCED=true`; an empty HTTP 200 is not the hardened-mode
expectation. Query DC MySQL by that exact ID and verify the row and
subject are unchanged. Repeat for any other ingress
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

1. Freeze application and operator writes and let in-flight requests finish.
   Stop all upgraded instances against this database, replace them with the
   pre-007 build while keeping writes frozen, or restart them with
   `MAINTENANCE_MODE=true` and confirm no upgraded normal-mode instance
   remains. Pausing writes alone is not enough: both the upgraded
   `findUser` and the database-backed health probe read `user.iap_subject`.
2. With writes still frozen, record the binding count before rolling back:

   ```sql
   SELECT COUNT(iap_subject) AS binding_count FROM `user`;
   ```

   Then roll back 007 using the command in [Database Migration](#database-migration)
   if 008 and 007 are the two most recently applied changesets. If the count
   is zero, the rollback removes
   `user.iap_subject` and its unique index. If any binding exists, 007 retains the column,
   index, and bindings; Liquibase marks 007 as ran when reapplied to that
   retained schema. Both paths keep the wider email column.
3. Verify the resulting schema and unchanged binding count before reopening
   traffic. If the column remains, rerun the count and compare it to the
   recorded value. If the column is absent, confirm the original count was
   zero and the unique index is also absent. If the column was
   removed, an upgraded instance left in maintenance still rejects
   application requests and its `/health` and `/health/` are expected to
   return 503 after the one-second health cache expires. Reopen only on a
   build compatible with the rolled-back schema; reapply and verify 007
   before returning the upgraded build to normal mode.

Do not roll back through the 004 seed migration on a live database: its rollback
truncates the user table, including all subject bindings. If you intentionally
roll back through 004 on a disposable database with bindings, roll back 007
first, then drop the retained `user.iap_subject` column and its unique index
before continuing through 004. Otherwise the original 004 inserts cannot run
again: they expect the table to have no subject column.

The packaged app includes the Cloud SQL Java connector used by the migration's
private-IP/IAM JDBC URL. With `enableIamAuth=true` and the Cloud SQL socket factory,
omit `JDBC_PASSWORD` or set it to an empty string. IAM database authentication
uses the workload service account, not a database password.

<a name="liquibase-job"></a>
The separate Liquibase job image must include MySQL Connector/J and the same Cloud SQL
Java connector. Pin `LIQUIBASE_COMMAND_CHANGELOG_FILE` (or `--changelog-file`)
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

Pause CI deploys and all Liquibase runs against Cloud SQL before starting
failback, and keep them paused through the traffic shift. Keep DC MySQL
read-only until the database fence, catch-up, and audit below pass. Rehearse
these controls and the binlog audit in staging before production.

For a read-only staging routing rehearsal, record the original staging
routes, Cloud Run traffic policy, image digest and normal Quartz setting
before step 1.
Keep `dc_failback.api_read_only = true`,
`dc_failback.write_canary_verified = false` and `dc_writer_replacement = null`.

1. Prepare the DC TLS listener with a verified read-serving DC instance
   (`MAINTENANCE_MODE=false`, `QUARTZ_ENABLED=false`,
   `USER_OWNERSHIP_ENFORCED=true`, `HTTP_BIND_ADDRESS=127.0.0.1`)
   on the TLS listener's host against read-only, still-replicating DC
   MySQL. Keep both public routes on Cloud Run and the DC verification
   write canary off. Before maintenance, verify #86's dedicated paging
   probe account is outside every business-route IAP group and caller
   list, including inherited grants. Keep its existing IAP grant scoped
   to exact `/app/info` on the primary, DC verification and DC API
   backends; add no roles. Verify a signed GET to a protected business
   route using that identity gets an IAP HTTP 403, not an app response,
   wherever that backend serves. If isolation fails, stop before freezing
   writes. Have #86 restore it or move the paging probe to public exact
   `GET /health` without IAP, or to a separate IAP backend or path, and
   align the failback checks before retrying.
   Use the isolated paging probe account on the live Cloud Run primary
   hostname and the read-only DC verification hostname. Send exact
   `GET /app/info` with a Google-signed
   bearer ID token that includes the account email and uses
   `iap_programmatic_client_id` as its audience. On each host require HTTP
   200, without following redirects, and JSON with an integer `id` and a
   `version` field whose value is a string or null. Stop before freezing
   writes if either probe fails.
   With DC MySQL still read-only and DC Quartz off, move public health
   to DC before deploying or switching to the maintenance revision. In a
   separate interactive Terraform apply, set only
   `dc_failback.route_health = true` and leave `dc_failback.route_api = false`.
   Approve only the exact `/health` routing and corresponding URL-map
   tests. On the primary hostname and any configured pre-DNS hostname,
   require an unauthenticated `GET /health` to return HTTP 200 and
   `{"status":"UP"}`; match the Host, path and a unique non-secret
   User-Agent in the DC listener log. If this fails, stop before the drain
   or fence and restore the previous health route if needed. Keep public
   health on DC throughout the drain, fence and API shift.
   Before deploying Cloud Run maintenance, start time-bounded
   snoozes for the Cloud Run API backend 5xx alert and the main signed-in
   IAP synthetic paging alert. Keep public health checks and DC alerts
   active. Announce the freeze and pause writers, then deploy a Cloud Run
   revision with `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false`.
   If traffic follows latest, deployment can start serving API 503s.
2. Route 100% of Cloud Run traffic to that revision. Remove every traffic tag
   pointing to any older revision; a tagged URL can bypass the write freeze
   or start Quartz even when its revision receives 0% of ordinary traffic:

   ```sh
   gcloud run services update-traffic SERVICE --region REGION --remove-tags OLD_TAG_1,OLD_TAG_2
   gcloud run services describe SERVICE --region REGION --format='yaml(status.traffic)'
   ```

   Use `--clear-tags` instead to remove all tags if none are needed. Confirm
   that only the maintenance revision is routable by percentage or tag. Wait
   for in-flight requests and writes to finish, delete the older unsafe
   revisions, and confirm none is still running. A revision's minimum
   instance setting cannot be changed in place.
3. On Cloud SQL, run the Snowman scheduler query below. Do not start DC
   Quartz if it returns any rows. Each Snowman row is treated as live until
   its last check-in is older than its check-in interval plus a 7.5-second
   margin. Scope all Quartz runtime row checks to `SCHED_NAME = 'snowman'`;
   unrelated schedulers on the shared JobStore do not count toward the gates.
   Confirm public health is still serving from DC before fencing Cloud SQL.

   **Read-only staging branch — stop before step 4.** Do not apply the
   Cloud SQL database fence, stop or reset DC replication, restore DC write
   grants, or lift either DC MySQL read-only setting. Verify the reverse
   channel is still running, `super_read_only = ON`, `read_only = ON`, and
   the serving DC process has `QUARTZ_ENABLED=false`. With public health on
   DC and Cloud Run still pinned to maintenance, verify the live DC API
   write deny before setting `dc_failback.route_api = true` in staging.
   Require signed reads and the exact paging probe to succeed on the DC API,
   and a signed harmless non-GET/HEAD request on the primary and each retained
   API hostname to return Cloud Armor HTTP 502. Do not run the write canary.
   While `dc_failback.route_api` is on, verify the DC API 5xx alert policy
   is active and record that evidence before restoring Cloud Run.

   On success or abort, keep writers and CI paused. With maintenance still
   pinned, set `maintenance_mode = false` and restore the recorded normal
   `quartz_enabled` setting in the staging Terraform inputs. Apply without
   changing routes and verify the new normal Cloud Run revision is Ready
   and uses the recorded image digest and Quartz setting. Pin traffic to
   that verified revision, then restore the original staging health and API routes to
   Cloud Run in a separate apply (`dc_failback.route_health = false` and
   `dc_failback.route_api = false`). Verify public health is UP on that
   revision, signed reads and the primary paging probe pass through Cloud
   Run, and DC replication, both read-only settings and disabled Quartz
   are unchanged. If staging originally followed latest, restore that
   traffic policy only if both `status.latestCreatedRevisionName` and
   `status.latestReadyRevisionName` equal the verified normal revision.
   If either differs, keep the named revision pinned and leave staging CI
   and writers paused. After restoring LATEST, verify it still resolves to
   that revision with 100% of traffic.
   End both rehearsal snoozes and verify monitoring is active
   before resuming staging CI or writers. If cleanup cannot be verified,
   keep them paused. This branch ends here; a failed rehearsal blocks
   production failback.

   **Steps 4–7 are only for an actual failback, including a write-capable
   failback rehearsal.**

4. Apply the Cloud SQL database fence and binlog audit even during planned
   failback; application maintenance is not a database fence. Follow the
   shared [#86 Cloud SQL database fence procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/123e401b95cf8531734ddeb5885224db3a0db86f/infra/gcp/README.md#cloud-sql-database-fence-for-both-failback-paths).
   Keep the maintenance revision pinned and use
   `cloud_sql_failback_fence = true` with `forced_failback_fence = false`
   throughout planned failback. The former removes workload IAM access
   without changing Cloud Armor. The latter flag would also install a
   blanket Cloud Run API deny returning HTTP 502; reserve it for
   outage-forced failback.

   - Use a targeted `terraform apply -target=google_project_iam_member.cloud_sql`
     to remove `roles/cloudsql.client` and `roles/cloudsql.instanceUser`
     from the app and Liquibase service accounts. Wait for IAM
     propagation and rule out equivalent direct or inherited access.
     Cloud Run maintenance health uses the app's DB identity. After IAM
     propagation and connection drain, expect `/health` and `/health/`
     on Cloud Run itself to return 503 once the health cache expires.
     That is not a rollback signal: keep public exact `/health` and its
     uptime checks on DC, and require the DC listener to remain healthy.
     On Cloud SQL, record `SHOW GRANTS` for the exact app and Liquibase
     database accounts, including their host parts and any effective role
     grants, for restoration.
     Fence direct operator and other database writers, terminate workload
     and operator sessions (including idle ones), and confirm only
     replication and approved fence or audit sessions remain, with no
     unresolved transactions.
   - Capture the candidate application-data boundary (Cloud SQL executed
     GTID set and binlog position). Wait for DC to contain it. Identify the
     DC MySQL version with `SELECT VERSION();` and confirm replication
     cannot auto-start after a restart:

     | DC MySQL version | Startup setting and verification |
     | --- | --- |
     | 8.0.17–8.0.23 | Verify `skip-slave-start` in the running server's effective startup configuration or `--skip-slave-start` in its launch arguments. These versions do not expose it as a system variable. |
     | 8.0.24–8.0.25 | Set `skip_slave_start=ON` at startup; require `SHOW GLOBAL VARIABLES LIKE 'skip_slave_start';` to return `ON`. |
     | 8.0.26 or later | Set `skip_replica_start=ON` at startup; require `SHOW GLOBAL VARIABLES LIKE 'skip_replica_start';` to return `ON`. |

     Rehearse restarting DC MySQL with the setting in staging; do not
     restart the production server at this step. Stop only the inbound
     Cloud SQL replication channel with `STOP SLAVE` on 8.0.17–8.0.21
     or `STOP REPLICA` on 8.0.22 or later. Do not reset it yet. Use
     `SHOW SLAVE STATUS` or `SHOW REPLICA STATUS` on the same version
     ranges to verify both channel threads are stopped. Recheck that
     the source boundary is unchanged and no workload sessions have
     reappeared.
   - With DC still read-only and the channel stopped, connect as the
     approved DBA to **Cloud SQL**, the database still authoritative at
     this point. On Cloud SQL, revoke the app's database write privileges
     and Liquibase's write and schema-change privileges at their recorded
     scopes. Do not run these revokes on DC or change the reverse-replication
     account, sessions, or secret. On Cloud SQL, rerun `SHOW GRANTS` for
     both accounts and relevant roles and verify no effective write or DDL
     capability remains. Recheck sessions and transactions, then record the
     final Cloud SQL GTID set and binlog position. Decode the complete
     Cloud SQL binlog interval from the candidate boundary and use
     `verify-fence-gtids.py` to require the entire Cloud SQL GTID delta to
     match only the independently audited Cloud SQL revoke transactions.
     If any late write, unexplained GTID, or missing evidence remains,
     leave DC read-only and the stopped channel intact for reconciliation.

   Recheck that the live source GTID set still equals the audited final
   set and no workload connections remain. Only then reset the stopped
   Cloud SQL channel:

   MySQL 8.0.17–8.0.21:

   ```sql
   RESET SLAVE ALL;
   ```

   MySQL 8.0.22 or later:

   ```sql
   RESET REPLICA ALL;
   ```

   These statements assume a single replication channel. If DC uses named
   channels, use `FOR CHANNEL 'channel_name'` when stopping and when
   resetting, to affect only the Cloud SQL channel. Confirm the channel
   is gone. Keep the Cloud SQL fence in place while DC is authoritative.
   With DC API routing and the verification write canary off, keep
   `read_only = ON` and all non-DBA writers blocked and drained. MySQL
   rejects `GRANT` under `super_read_only`; turn it off temporarily only for
   the DBA to restore the recorded DC app and Liquibase grants to the same
   accounts at their original scopes, then turn it back on. Do not change
   the replication account or its grants. Compare `SHOW GRANTS` for both
   accounts with the cutover record and stop if any grant is missing or
   broader than recorded. Before reopening DC writes, confirm the Cloud
   SQL fence still holds, the source GTID set and workload sessions
   remain unchanged, and the DC reverse channel is stopped and reset.
   Only then set both `super_read_only` and `read_only` to OFF and verify
   both global values are 0 before starting Quartz or enabling the write
   canary. Keep Liquibase execution paused. Keep the
   Quartz-disabled DC instance serving public health while starting the
   replacement on a separate loopback port on the same TLS listener host.
   Start the replacement
   against writable DC MySQL with `MAINTENANCE_MODE=false`,
   `USER_OWNERSHIP_ENFORCED=true`, `HTTP_BIND_ADDRESS=127.0.0.1`,
   `IAP_AUDIENCE` set to the current `terraform output -raw dc_app_iap_audience`
   value (Cloud Run API, DC verification, DC API, and the configured
   temporary DC writer backend, comma-separated),
   and `QUARTZ_ENABLED=true` to start the DC scheduler. Switch the existing
   TLS listener to `http://127.0.0.1:<replacement-port>` only after the
   replacement's health passes; keep the
   NEG unchanged and verify public health on DC again. Record the deployed
   audience list in `dc_failback.configured_iap_audience`; refresh both if any
   backend is replaced.
   Until those Quartz prerequisites are met, keep `QUARTZ_ENABLED=false` on DC.
   Its clustered JobStore releases stranded triggers; a lost tick is not
   replayed. Cloud SQL and DC MySQL do not share locks, so running Quartz on
   both can run reporting twice.
5. After the DC restart, verify a signed-in `GET /user/{userId}` through the
   separate IAP-protected DC verification hostname before shifting traffic.
   Repeat the exact `GET /app/info` preflight probe there after DC reopens
   and on the primary host after the API route moves, using the same
   account, audience, and HTTP/JSON checks. Use the Terraform
   `iap_programmatic_client_id` output, not a backend audience from
   `IAP_AUDIENCE`. `/app/info` is not subject to
   user ownership enforcement but returns HTTP 503 in maintenance mode.
   Keep the verification hostname read-only. For the write-capable rehearsal
   and production failback, prepare #86's dedicated canary before the
   failback window: set `dc_failback.api_read_only = true` and
   `dc_failback.write_canary_verified = false`; configure
   `dc_writer_replacement` with a distinct hostname, `failback_canary = true`
   and exactly one approved programmatic IAP principal in `iap_members`.
   Use `dc_writer_replacement_endpoint` for DNS, certificate and the canary
   assertion audience. Verify TLS, effective IAP access including inherited
   grants, and that the running DC app accepts the updated
   `dc_app_iap_audience`; do not add the canary audience to Cloud Run.

   Before moving API traffic, set
   `dc_verification_reader_iap_members = []`, remove any former reader grants
   still in `dc_verification_iap_members`, and apply the removals separately.
   Verify the live IAP policy allows only approved migration operators
   and the dedicated read probe, which remains limited to exact
   `/app/info`. Rule out inherited access for former readers.
   For the write-capable rehearsal and production failback, require a
   signed read from the canary principal and an IAP-generated 403 for an
   ordinary signed-in API caller on the dedicated canary host.
6. Only after the applicable pre-switch gates pass, reconfirm public exact `/health` is
   healthy and served by DC using the listener log. Keep that health route
   in place. Enable
   `dc_failback.route_api` to move the primary and all retained API hostnames
   to the DC API backend, keeping its priority-10 write deny in place.
   Verify signed-in API traffic through that
   backend and the paging probe's exact `GET /app/info` on the primary host.
   Confirm the DC API 5xx alert is active while `route_api` is on, then end
   the Cloud Run API 5xx snooze. End the synthetic paging snooze after a
   fresh passing main-host probe through DC. If post-switch verification
   fails, freeze DC writes and set `dc_failback.route_api = false` while
   keeping public health on DC and the Cloud SQL fence active. Clear
   `dc_failback.write_canary_verified` and remove the temporary canary route.
   As part of
   that rollback, end both failback snoozes if still active, before applying
   the API route change. Confirm in Cloud Monitoring that the Cloud Run API
   backend 5xx and main signed-in IAP synthetic paging policies are both
   enabled and no longer snoozed, so the restored API route is covered. Do not
   restore health routing to a fenced Cloud Run workload or reopen Cloud
   Run writes. Leave Cloud Run in maintenance during and after the shift
   so callers still reaching
   it cannot write to Cloud SQL. Keep `cloud_sql_failback_fence = true` and
   `forced_failback_fence = false` in the Terraform inputs for the API route
   apply and subsequent applies while DC is authoritative. Reject plans
   that restore either workload grant or add the forced API deny. Restore
   Cloud SQL access only during the separate return to Cloud Run.
7. Once the primary API route is verified on DC, keep routine writers
   paused. Require signed reads to succeed and a signed harmless write to
   receive Cloud Armor HTTP 502 on the primary and every retained API host.
   Recheck IAP denial for an ordinary caller on the dedicated canary host.
   Use only that hostname and its approved programmatic IAP principal for
   both the write and cleanup, never the primary or read-only verification host.
   Generate and record an approved run-specific client name of at most 30
   characters. Verify it is absent in DC MySQL, then send one
   `POST /client/new` with `Content-Type: application/json` and that name:

   ```json
   {"clientId":0,"clientName":"failback-20261201T120000Z","projects":[]}
   ```

   Require HTTP 200 and exactly one matching row in DC MySQL and record
   its generated ID. If the response is lost or a check fails, do not retry
   the POST. Roll back the API route as above, verify the canary route is
   gone and writes have drained, and use the DBA cleanup below.
   Do not use `POST /project/create`: it leaves the required
   `project.client_id` unset.
   Check that the recorded ID still identifies the disposable client
   by name and that no projects reference it; client deletion cascades to
   projects. Send `DELETE /client/{id}` for that ID, require HTTP 200,
   and verify that the row is gone in DC MySQL. If the response was lost,
   failback was aborted, or API cleanup is unavailable, have the DC DBA
   look up the recorded name with `SELECT id FROM client WHERE client_name = ?`,
   binding the exact name recorded before the POST. If one row is found,
   verify no projects reference it and delete only that row by its
   verified ID and name. If multiple rows match, stop and reconcile them
   rather than deleting by name. Repeat the lookup and require zero rows.
   After both the authenticated write and cleanup pass, clear
   `dc_writer_replacement` in a separate apply with the public DC deny
   still active. Verify the canary route and grants are gone and remove its
   audience from the DC app and recorded configuration. Only then apply
   `dc_failback.api_read_only = false` and
   `dc_failback.write_canary_verified = true` separately from routing
   changes. Verify the live policy and signed reads before resuming writers.

For the separate [return to Cloud Run](https://github.com/COG-GTM/monolith-enterprise-application/blob/65c69bcd/infra/gcp/README.md#return-traffic-to-cloud-run),
use `return_api_read_only = true` after verifying the pinned Cloud Run
maintenance revision and before restoring public routes to Cloud Run.
Verify that both the primary and, if configured, pre-DNS Cloud Run API
backends deny non-GET/HEAD requests with HTTP 502. It is not the primary-only
`cutover_api_read_only` fence used for initial cutover. Keep both return
denies active through the route shift and post-switch verification.

The Cloud SQL-to-DC channel was reset during failback; it cannot carry
later DC writes back to Cloud SQL. Rehearse a forward DMS migration
from DC MySQL to Cloud SQL before production return. With DC
authoritative and Cloud SQL app and Liquibase writes fenced, create a new
DMS job with DC as the source and a fresh Cloud SQL target for a full
load plus CDC, including the probe schema. Before the return freeze,
verify the probe table on both databases and repeat the version and
maintenance-window checks above for the new target. Do not reuse stale
Cloud SQL data as a seed or mark unreplayed GTIDs as executed.

Before reconciliation or moving either public route, pause routine
writers and Liquibase and block direct DC writers. Stop and drain DC
Quartz and verify it is off before fencing DC MySQL or capturing the
boundary. Then fence DC MySQL writes with `read_only = ON` and
`super_read_only = ON`. Confirm the global settings and drain in-flight
writes and transactions. Keep only a verified read-only DC
app serving health and reads while the DC routes are still in use.
After the fence and drain are verified, capture the complete
`@@GLOBAL.gtid_executed` set and current binlog file and position on DC.
Keep the DC write fence in place through the return, including the final
app drain.

After the final DC fence and drain, let forward CDC apply through the
captured boundary. Before taking a
Cloud SQL seed, rebuilding DC reverse replication, or returning traffic,
prove both of the following against that recorded DC boundary:

- On Cloud SQL, run
  `SELECT GTID_SUBSET('<FINAL_DC_GTID_SET>', @@GLOBAL.gtid_executed);`
  and require 1. Additional Cloud SQL GTIDs are allowed.
- Require Cloud SQL applier evidence of application through the
  captured DC source binlog file and position. A source position, a read
  position, zero lag, or GTID containment alone is not proof of application
  through those coordinates.

Require the new DMS job to be in CDC with fresh zero lag and no replication
errors. Record these results and recheck that the DC boundary has not moved
before completing the forward migration and promoting Cloud SQL.
Recheck the captured boundary and exact MySQL version on the promoted destination before
using it as a seed or serving traffic. If either check fails, the evidence
is unavailable, or the DC boundary changed, keep writes frozen and do
not proceed.

If returning within the rollback window, rebuild DC reverse replication
from Cloud SQL before starting Cloud Run Quartz or permitting Cloud Run
writes. Recreate the dedicated Cloud SQL replication account and secret and
record the Cloud SQL GTID set for the consistent application-data seed.
Use DC data verified against that seed and GTID boundary, not the old
cutover set. Reuse the version-specific channel setup and GTID
auto-positioning. Require `SOURCE_SSL=1`, `SOURCE_SSL_VERIFY_SERVER_CERT=1`,
and the pinned Cloud SQL `SOURCE_SSL_CA` (or the `MASTER_*` equivalents).
Recheck the exact return channel in
`performance_schema.replication_connection_configuration` as above,
including `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'`. Start the channel and verify
it applies through the return boundary before clearing the return fence.

If the rollback window is closed and the DC reverse replica has been
retired, do not rebuild it for this return. The final DC-to-Cloud SQL
GTID and applied-position checks still gate Cloud Run Quartz and the
return fence lift, along with all other applicable return checks. Skip
only the DC reverse channel, zero-lag, and marker checks below.

Before clearing `return_api_read_only` on an in-window return, have the DBA
prove that the rebuilt channel applies new writes. Use the unfiltered
`snowman_replication_probe.markers` table. Confirm a run-specific marker is absent
on both databases, insert it on Cloud SQL in one committed transaction,
and record that transaction's GTID. On DC, require
`GTID_SUBSET('<INSERT_GTID>', @@GLOBAL.gtid_executed) = 1` and the exact
marker row. Delete only that marker on Cloud SQL in a separate committed
transaction and record its GTID. On DC, require
`GTID_SUBSET('<DELETE_GTID>', @@GLOBAL.gtid_executed) = 1`, and confirm the
marker is gone on both databases. Recheck both replication threads, zero
lag and no replication errors.

If any return check fails, including either marker check, keep the
denies active and routine writes frozen and follow #86's rollback steps.
After the routes are on Cloud Run, verify that DC MySQL is still
write-fenced while the read-only DC app remains available for rollback.
Only after that check passes, drain and stop the DC app and confirm its
JVM has exited. If a later check fails, do not restore routes to a stopped
app: restart and verify the read-only DC app with Quartz off before any
DC route rollback, keeping both write fences in place. Require the recorded final
DC boundary and both Cloud SQL application checks before clearing
`return_api_read_only`. Verify the lift on both configured Cloud Run API
backends before resuming writes and CI.

When the rollback window closes with Cloud Run authoritative, retire
any active DC reverse replica before permanent DC shutdown, including a
replica rebuilt after a return. Use the version-specific stop and reset
commands above on only the channel that uses `snowman_reverse_replica`
(its configured name, or the default channel if configured that way).
Verify the channel and its channel-specific filters are gone and that
they will not be recreated on restart.

```sql
SELECT INSTANCE_NAME, LAST_CHECKIN_TIME, CHECKIN_INTERVAL
FROM QRTZ_SCHEDULER_STATE
WHERE SCHED_NAME = 'snowman'
  AND CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED)
      <= LAST_CHECKIN_TIME + CHECKIN_INTERVAL + 7500;
```

See [Scalability](#scalability) for more info.

### <a name="resiliency"></a>Resiliency / Fault Tolerance

1. Failover and Recovery
2. Disaster and Recovery

#### Failover and Recovery

Run multiple instances against the same MySQL schema and route HTTP traffic
to healthy instances. If one instance stops, the surviving instances can
serve new requests; an in-flight request on the stopped instance is not replayed.

[Clustered Quartz](#clustering) uses the shared JDBC JobStore to detect failed
schedulers and continue firing the persisted reporting trigger on surviving
instances. The reporting job does not request Quartz recovery, so an interrupted
execution is not replayed. This does not replace database failover or backups.

#### Disaster and Recovery

Although not specifically supported here, you can achieve this also. Manual intervention is required 
though in order to start up the application (or group of applications) together. 

To do Disaster Recovery a.k.a DR, you need to have the concept of a "Site". Commonly, use 
multiple sites. For simplicity, assume 2 sites - 1 Primary Site and the other is Standby Site.
Both sites would house the set of applications but only one site is up.

If Primary site considered fail (i.e. multiple failovers of one or more applications (or application components
if it is a Distributed Component Architecture)), then the Primary site should shutdown and thus Standby site
would be required to be started up. 

## Author

Colin But.
