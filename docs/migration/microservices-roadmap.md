# Snowman microservices migration roadmap

See [ADR 0004](../adr/0004-strangler-fig-microservices-decomposition.md)
for the decision, table ownership and architecture review. The integration
branch is `devin/ab-microservices-scaffold`. The root reactor continues to
build and ship only the existing monolith.

| Ticket | Deliverable | Gate |
| --- | --- | --- |
| AB-670 | Separate Maven reactor, Boot 3/JDK 21 parent, shared health and HTTP conventions | Both reactors verify and the existing monolith container smoke still passes. |
| AB-671 | AppInfo read-only service using `app_info`, its own Liquibase changelog and container | Establish the monolith reference contract, prove response parity and run container smoke. Coordinate migration ordering against the shared database; do not split it. |
| AB-672 | Users, Workforce and Client-Project health-only skeletons | Boot, test and containerize independently; enforce no cross-service Java dependencies; route no traffic to them. |
| AB-673 | Default-to-monolith gateway, local Compose and CI smoke | Verify default parity, opt into AppInfo only, then switch the route back and verify parity again. |
| Later | Context writes, adapter handoffs, Reporting read model | Require approved contracts, a single writer per table, and a rehearsed rollback before changing live traffic. |

## Add a service module

1. Create `services/<name>-service/pom.xml` and add the module to
   `services/pom.xml`. Use the shared parent and commons dependency:

   ```xml
   <parent>
       <groupId>com.mycompany.entapp.snowman</groupId>
       <artifactId>service-parent</artifactId>
       <version>0.1.0-SNAPSHOT</version>
       <relativePath>../service-parent/pom.xml</relativePath>
   </parent>
   <artifactId>example-service</artifactId>
   <!-- Inside <dependencies> -->
   <dependency>
       <groupId>com.mycompany.entapp.snowman</groupId>
       <artifactId>service-commons</artifactId>
       <version>${project.version}</version>
   </dependency>
   ```

2. Add `spring-boot-starter-web` for a servlet service (managed by the parent),
   a service-local `@SpringBootApplication` and
   `spring.application.name=<name>-service`. Declare
   `org.springframework.boot:spring-boot-maven-plugin` in the module's build
   plugins to enable executable-JAR repackaging. Keep domain ports and adapters
   under the service's own package; do not depend on the monolith or siblings.
3. For servlet apps, commons auto-configures actuator health and probes
   (`/actuator/health`, `/actuator/health/liveness` and
   `/actuator/health/readiness`), MVC `application/problem+json` responses and
   correlation propagation. Use the injected Boot `RestClient.Builder` or
   `RestTemplateBuilder` so outbound calls on the request thread send the same
   `X-Correlation-Id`. Logs on that thread include MDC `correlationId` in
   default Logstash JSON console output. Any setting can be overridden by
   service configuration. Reactive filters and propagation across async
   executors are not supplied by this library.
4. Add service-specific tests and a container smoke check when the module
   has a runnable app. Keep management endpoints internal. Register routes
   only in the gateway work, behind an explicit per-route opt-in.

Run from the repository root with JDK 21:

```sh
mvn clean verify
mvn -f services/pom.xml clean verify
mvn -f services/pom.xml -pl <name>-service -am clean verify
```

## AppInfo cutover and rollback rehearsal

With the local gateway in default mode, record the monolith responses through
the gateway for the AppInfo contract and a control route. Confirm AppInfo
readiness and compare status, body and headers used by clients. Enable only
the AppInfo route and repeat both checks. If parity, readiness or latency
regresses, revert the route configuration to the monolith, apply it and repeat
both requests. Stop the new app only after confirming traffic has moved back.
No database or broker rollback is needed for this read-only route.
