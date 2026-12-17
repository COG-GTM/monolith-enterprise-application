# Enterprise Application : Snowman

[![Build Status](https://travis-ci.org/colinbut/enterprise-application.svg?branch=master)](https://travis-ci.org/colinbut/enterprise-application)

## Table of Contents

- [Preamble](#preamble)
- [Pre-requisites](#prerequisites)
- [Getting Started](#getting-started)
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

- Java JDK 17+
- Maven
- MySQL
 
 
1. Start up MySQL Server 
2. run `run.sh` script

### <a name="getting-started"></a>Getting Started

#### Prerequisites

- JDK 17+ (the code targets Java 17 / Jakarta EE: Spring 7, Jetty 12 (EE 11), Hibernate ORM 7)
- Maven 3.6.3+
- MySQL 8 on `localhost:3306` with database `snowman`, started with `lower_case_table_names=1`
  (the Liquibase schema creates lower-case tables such as `employee`)
- ActiveMQ on `localhost:61616`

Use the database account from `src/main/resources/db/liquibase.properties` (user `username`). The same credentials
are also set in `src/main/resources/application.properties` and hard-coded in `AbstractJDBCDao`, so a different
account would require changing all three.

For a local setup with Docker (ports bound to localhost only):

```bash
docker run -d --name snowman-mysql -p 127.0.0.1:3306:3306 \
  -e MYSQL_ROOT_PASSWORD=root -e MYSQL_DATABASE=snowman \
  -e MYSQL_USER=username -e MYSQL_PASSWORD=password \
  mysql:8.0 --lower-case-table-names=1
docker run -d --name snowman-activemq -p 127.0.0.1:61616:61616 apache/activemq-classic:5.18.7

# wait until MySQL accepts connections
until docker exec snowman-mysql mysql -h127.0.0.1 -uusername -ppassword -e 'select 1' snowman >/dev/null 2>&1; do sleep 2; done
```

#### Set up the database

Apply the Liquibase migrations (schema and seed data):

```bash
mvn liquibase:update
```

Liquibase `update` is also bound to the `process-resources` phase, so `package` and `test` need MySQL running too.

##### Bootstrapping an existing MySQL server

The Docker setup above needs no script. For an existing server, run `init-db.sql` as an administrator:

This script requires MySQL 5.7.6+ or MariaDB 10.2+. Re-running it resets both accounts to the supplied passwords,
including replacing the old script's fixed `username` password. Enable `sql_log_off` before setting passwords to keep
them out of the general query log:

```sql
SET SESSION sql_log_off = ON;
SET @app_password = '<app password>', @migration_password = '<migration password>';
SOURCE src/main/resources/db/scripts/init-db.sql
```

This creates `snowman`, the application account `username` (SELECT/INSERT/UPDATE/DELETE on `snowman.*`) and
the migration account `snowman_migrator` (DDL on `snowman.*`), each for local socket and `127.0.0.1` TCP
connections. Run migrations as the migration account:

```bash
mvn liquibase:update -Dliquibase.username=snowman_migrator -Dliquibase.password='<migration password>'
```

The application password must match `jdbc.password` in `application.properties`, `password` in
`db/liquibase.properties` (used by the Liquibase step bound to `process-resources` in normal builds), and the
password in `AbstractJDBCDao`.

If an older version of this script ran, check for its password-less, globally privileged account:

```sql
SELECT user, host FROM mysql.user WHERE user = 'user';
DROP USER 'user'@'localhost';
```

Drop the account only if nothing else uses it.

#### Build

```bash
mvn -DskipTests clean package
```

This produces the executable uber jar `target/Snowman.jar` and the thin jar `target/enterprise-application-1.0-SNAPSHOT.jar`.

#### Run

```bash
java -jar target/Snowman.jar              # listens on port 8090
java -Dport=9090 -jar target/Snowman.jar  # custom port
```

Use `Snowman.jar`: `run.sh` launches the thin jar, which has no `Main-Class`.

Known issue: with `hibernate.hbm2ddl.auto=validate`, startup currently fails with
`Schema-validation: missing table [hibernate_sequence]` because the Liquibase changelog does not create that table.

#### Test

```bash
mvn test
```

Some existing unit tests currently fail (4 failures and 9 errors out of 56 tests, e.g. in `ClientServiceImplUTest`).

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
