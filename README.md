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

To run, execute the maven liquibase plugin by...

Running update patches:

```xml
mvn liquibase:update
```

And to rollback those particular patches:

```xml
mvn liquibase:rollback -Dliquibase.rollbackCount=1
```

#### MySQL → Cloud SQL data parity

Use the read-only checker for ticket 6 of the [GCP migration plan](https://github.com/COG-GTM/monolith-enterprise-application/pull/85).
The pinned connector requires Python 3.10 or newer. Install it in a virtual environment:

```sh
python -m pip install -r scripts/migration/requirements.txt
python scripts/migration/mysql_parity.py --json --max-lag-seconds 0
```

Set `SOURCE_MYSQL_*` (DC) and `TARGET_MYSQL_*` (Cloud SQL) independently:
`USER` and `PASSWORD` are required; `HOST`, `PORT`, and `DATABASE` default to
`127.0.0.1`, `3306`, and `snowman`. Inject passwords from the scheduler's secret store.

When using Cloud SQL Auth Proxy, run the checker and proxy on the same dedicated host
with no untrusted local users. Bind the proxy to `127.0.0.1` and point the checker at
that address and the proxy's local port. The proxy encrypts its connection to Cloud SQL;
without a CA, the checker relies on the dedicated host to protect the local connection.

For extra hardening on either endpoint, set `SOURCE_MYSQL_SSL_CA` or
`TARGET_MYSQL_SSL_CA` to a PEM CA file for MySQL TLS. When set, the checker verifies
both the server certificate and its identity, even on loopback. The certificate
must match the configured host and chain to the supplied bundle, not the system
trust store. A CA is optional for literal loopback addresses
(`127.0.0.0/8` or `::1`). Other hosts, including `localhost`, require a CA unless their
`ALLOW_INSECURE` is explicitly set to `1` (unverified connection; not for cutover).
Grant schema-wide `SELECT` on both databases. Also grant the target account
`REPLICATION CLIENT`, even on a standalone target: without replica status the checker
cannot distinguish a standalone server from a replica and will not confirm a mismatch.
For DMS, grant the source account `REPLICATION CLIENT` to read its binlog position.

The checker streams every visible base table, including tables without primary keys.
It counts rows and sums length-framed SHA-256 row hashes modulo 2²⁵⁶, so row order does
not matter and duplicates still contribute. It reports missing tables, column-name
differences, and data drift; it does not compare DDL or publish row values. Use
`--exclude-table NAME` (repeatable) only for tables explicitly left out of migration.
Omit `--json` for the human-readable report.

During replication the checker captures a source binlog position with the first
source snapshot. On a mismatch it waits for the target channel from that source
to **apply** through that position, not just receive it. It then rechecks all
selected tables using fresh snapshots, so it never mixes old and new results.
A mismatch first seen on the recheck is `UNCONFIRMED`, not drift.
Set `--catch-up-timeout-seconds`
to change the 30-second wait, including the catch-up connection setup
(0 makes one poll without waiting for replica apply). If a repeated
mismatch cannot be attributed to the captured position because the source advanced
before the fresh snapshots aligned, the report marks it `UNCONFIRMED`, not drift.
The source must have `gtid_mode=ON` to confirm drift during replication. A binlog
position can advance before a commit becomes visible to a source snapshot. If
the checker cannot verify that no GTIDs are still owned before the recheck, a
remaining mismatch is `UNCONFIRMED` even when the binlog position did not change.
A positively identified standalone target is compared without this wait.

Exit codes are **0** for match (including any lag gate), **1** for confirmed drift,
**2** for an unconfirmed mismatch (including catch-up timeout or unavailable
position) or a failed lag gate without confirmed drift, and **3** for an execution
or usage error. Confirmed drift takes precedence over a failed lag gate; the report
shows both. With a lag limit,
missing permissions, an unhealthy replica, or a standalone target fails the gate;
omit the limit to compare data on two standalone databases. The tool reads MySQL's
`Seconds_Behind_Source` (the maximum over channels from the configured source)
before and after the scans, with
UTC timestamps. Both samples must be available and within any configured limit.
Lag and binlog metadata use separate connections so a failed metadata query does
not interrupt table scans. The checker verifies that each metadata connection
reaches the same MySQL server UUID as its scan connection. Lag from a different
replica fails the check even without a lag limit.
This is not a DMS or end-to-end heartbeat metric. Confirm the managed target exposes
its source UUID and applied binlog position as well as the lag metric before
configuring the bot.
Snapshots are consistent per InnoDB database, not across servers: ongoing writes
can produce transient drift. The scan holds metadata locks until its transactions
end, so run during the schema freeze, with no Liquibase changes mid-scan. Freeze
writes and drain DMS before using this as a cutover gate. Full scans are best run
in a low-traffic window.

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

#### Failover and Recovery

No F&R is supported. 

You can failover the application easily (assuming you are running 
multiple instances to mimic multiple nodes servers). Just do a:

```bash
kill -9 [pid]
```

where pid is the process id of the particular application node server.

But there is no Recovery. Because no Clustering options. Refer to [Clustering](#clustering) section.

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
