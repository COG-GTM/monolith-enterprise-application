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

- Java JDK 8 or later (the Maven source and target level is Java 8)
- Maven
- MySQL and ActiveMQ, or Docker for the disposable local demo

### Run locally

**Without GCP credentials:** Run the [disposable local demo harness](docs/migration/ab-658-baseline-inventory.md#repeat-the-isolated-baseline)
with a current JDK 8 installation, Docker, curl and jq:

```bash
JAVA_HOME=/path/to/jdk8 bash scripts/baseline/run.sh
```

It starts its own MySQL and ActiveMQ, installs demo fixtures, and runs
authenticated HTTP probes using a synthetic verifier mounted only into the
temporary probe container. It stops the containers and prints the evidence
directory when finished. The synthetic token is not accepted by the normal JAR.

**With an approved Google service account:** Start a disposable MySQL
`snowman` database on `localhost:3306` using the legacy local credentials
in [`application.properties`](src/main/resources/application.properties)
(the raw JDBC health check requires those defaults). Start ActiveMQ on
`localhost:61616`, or pass `-Djms.brokerUrl=tcp://HOST:PORT` to Java. Apply
the [database migration](#database-migration), then build the shaded JAR
with the baseline compatibility options:

```bash
mvn -DskipTests -Dspring.version=4.3.30.RELEASE \
  -Djetty.version=9.4.57.v20241219 -Djackson.databind.version=2.13.5 \
  -Dhibernate.core.version=4.3.11.Final package
```

Set `SNOWMAN_TOKEN_AUDIENCE` to a distinct HTTPS identifier for the local
instance. Configure at least one caller role via `SNOWMAN_OPERATOR_SUBJECTS`
(only `GET /health` and `GET /app/info`) or `SNOWMAN_ADMIN_SUBJECTS` (also
allows application routes). Use disjoint comma-separated numeric service
account IDs, not emails; look up an ID with
`gcloud iam service-accounts describe ACCOUNT --format='value(uniqueId)'`.
For example, in the app's shell:

```bash
export SNOWMAN_TOKEN_AUDIENCE=https://snowman-local.example.invalid
export SNOWMAN_OPERATOR_SUBJECTS=REPLACE_WITH_NUMERIC_SERVICE_ACCOUNT_ID
java -Dport=8090 -jar target/Snowman.jar
```

In another shell, use the same audience and an existing account you are
authorized to impersonate. Direct local requests need only the application
token, not the Cloud Run token. Without it, even `/health` returns 401.

```bash
set +x
app_token=$(gcloud auth print-identity-token \
  --impersonate-service-account=ACCOUNT_EMAIL \
  --audiences=https://snowman-local.example.invalid) &&
  printf 'Authorization: Bearer %s\n' "$app_token" |
    curl -q --fail --silent --show-error -H @- http://localhost:8090/health
unset app_token
```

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

Running shared schema updates (no demo accounts or sample business data):

```xml
mvn liquibase:update
```

For a disposable local database only, explicitly select
`-Dliquibase.changeLogFile=src/main/resources/db/liquibase-changelog-local-demo.xml`
to include the legacy fixtures. Do not use this changelog in staging or pilot.

The servlet requires authenticated, role-authorized requests. See the
[pilot access runbook](docs/migration/ab-660-access-verification.md) for caller
roles, user response changes, and how to validate private ingress.

To roll back the most recent patch, use the same changelog used for the
update. For shared schema updates:

```xml
mvn liquibase:rollback -Dliquibase.rollbackCount=1
```

For a disposable database initialized with the local-demo changelog:

```bash
mvn liquibase:rollback -Dliquibase.rollbackCount=1 \
  -Dliquibase.changeLogFile=src/main/resources/db/liquibase-changelog-local-demo.xml
```

Do not use the shared rollback command on a demo database: it does not see
the demo changesets and can roll back the shared app version instead.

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
