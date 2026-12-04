# Enterprise Application : Snowman

[![Build Status](https://travis-ci.org/colinbut/enterprise-application.svg?branch=master)](https://travis-ci.org/colinbut/enterprise-application)

## Table of Contents

- [Preamble](#preamble)
- [Pre-requisites](#prerequisites)
- [Build, Run and Test](#build-run-test)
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

- Java JDK 8
- Maven
- MySQL
 
 
1. Start up MySQL Server 
2. run `java -jar target/Snowman.jar` (see [Build, Run and Test](#build-run-test))

### <a name="build-run-test"></a>Build, Run and Test

#### Prerequisites

- JDK 8 (verified with OpenJDK 8 and Maven 3.9)
- Maven 3
- MySQL 8.0 on `localhost:3306` with database `snowman` and user `username` / `password`
  (see `src/main/resources/application.properties` and `src/main/resources/db/liquibase.properties`).
  On Linux, start MySQL with `lower_case_table_names=1`: Hibernate uses capitalised table names such as `Client`.
  MySQL only accepts this setting on a fresh data directory, so set it when the server is first initialised.
- An ActiveMQ broker on `tcp://localhost:61616` (`jms.brokerUrl`)

#### Setup

Start MySQL and ActiveMQ, for example with Docker:

```
docker run -d --name snowman-mysql -p 127.0.0.1:3306:3306 -e MYSQL_ROOT_PASSWORD=root -e MYSQL_DATABASE=snowman -e MYSQL_USER=username -e MYSQL_PASSWORD=password mysql:8.0 --lower-case-table-names=1
docker run -d --name snowman-activemq -p 127.0.0.1:61616:61616 apache/activemq-classic:5.18.7
```

The ports are bound to localhost only. Wait until MySQL accepts TCP connections before running Liquibase:

```
until docker exec snowman-mysql mysql -h127.0.0.1 -uusername -ppassword -e 'select 1' snowman >/dev/null 2>&1; do sleep 2; done
```

Several versions in `pom.xml` are open ranges (for example `spring.version` is `[4.3.18,)`). They now resolve to
Spring 7 / Jetty 12, which this code does not compile against. Until the versions are pinned, pass the last compatible
versions on the command line, as every command below does.

Create the schema with Liquibase:

```
mvn liquibase:update -Dspring.version=4.3.30.RELEASE -Djetty.version=9.4.58.v20250814 -Djackson.databind.version=2.12.7.2
```

#### Build

```
mvn clean package -DskipTests -Dliquibase.should.run=false -Dspring.version=4.3.30.RELEASE -Djetty.version=9.4.58.v20250814 -Djackson.databind.version=2.12.7.2
```

This produces the uber jar `target/Snowman.jar`. `-Dliquibase.should.run=false` skips the Liquibase update that is
bound to the build; leave it out to migrate the database as part of the build (MySQL must be running).

#### Run

```
java -jar target/Snowman.jar
```

Embedded Jetty listens on port 8090 (override with `-Dport=<port>`). Note that `run.sh` starts the thin jar
`enterprise-application-1.0-SNAPSHOT.jar`, which does not contain the dependencies; use `Snowman.jar`.

Known issue: Jetty starts, but the Spring context currently fails Hibernate schema validation against the Liquibase
schema (`missing table [hibernate_sequence]`), so the endpoints answer `503`.

#### Test

```
mvn test -Dliquibase.should.run=false -Dspring.version=4.3.30.RELEASE -Djetty.version=9.4.58.v20250814 -Djackson.databind.version=2.12.7.2
```

The unit tests need no database or broker. 56 tests run; 16 of them currently fail (4 failures, 12 errors).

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
