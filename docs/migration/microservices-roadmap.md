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
| AB-673 | Default-to-monolith gateway with monolith-delegated auth (ADR 0007), local Compose and CI smoke | Verify default parity, opt into AppInfo only, then switch the route back and verify parity again. |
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

## Run the stack locally

`docker-compose.yml` runs MySQL, ActiveMQ, a one-shot monolith migration
(`migrate --local-demo`), a one-shot SELECT-only grant for AppInfo, the
monolith, `app-info-service` (its own Liquibase disabled), the three
health-only services and `gateway-service`. Ports are published on
`127.0.0.1` only. The monolith runs with the test-only smoke access fixture,
so use bearer tokens `local.synthetic.operator` and `local.synthetic.admin`.
See [ADR 0007](../adr/0007-edge-gateway-default-to-monolith.md).

Requires JDK 21, Docker with Compose v2, `curl`, `jq` and `openssl`. From the
repository root:

```sh
bash scripts/compose-build-images.sh local     # jars + images, mirror.gcr.io fallback
export SNOWMAN_DB_ROOT_PASSWORD=$(openssl rand -hex 12) \
       SNOWMAN_DB_PASSWORD=$(openssl rand -hex 12) \
       APP_INFO_DB_PASSWORD=$(openssl rand -hex 12)
docker compose up -d --wait
curl -H 'Authorization: Bearer local.synthetic.operator' http://127.0.0.1:8080/app/info
```

MySQL keeps the passwords it was first started with. Reuse the same values
while the database volume exists, or run `docker compose down -v` before
exporting new ones.

If Docker Hub rate-limits MySQL or ActiveMQ, export
`MYSQL_IMAGE=mirror.gcr.io/library/mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b`
and
`BROKER_IMAGE=mirror.gcr.io/apache/activemq-classic:5.18.7@sha256:65814d0a18a16bef9096ce7829fcb27e501e281e0ef1064857b9eded4927508c`
before `docker compose up`.

| Port | Container |
| --- | --- |
| 8080 / 8081 | Gateway traffic / gateway actuator |
| 8090 | Monolith (direct, for parity checks) |
| 8091–8094 | AppInfo, User, Workforce, Client-Project |

Override a host port with `GATEWAY_PORT`, `MONOLITH_PORT`, `APP_INFO_PORT`
and so on. Stop with `docker compose down -v`.

## AppInfo cutover and rollback rehearsal

Every path goes to the monolith while `APP_INFO_ROUTE_ENABLED=false` (the
default). To send `GET /app/info` to AppInfo, confirm AppInfo is ready, then
recreate only the gateway and check that an authorized read through it
matches the monolith. The gateway's own health check does not cover AppInfo,
so a successful `up` alone does not prove the cutover, and a matching read
alone does not prove the route is on (the monolith serves it otherwise):

```sh
docker compose up -d --wait app-info-service
APP_INFO_ROUTE_ENABLED=true docker compose up -d --wait --no-deps gateway
[ "$(docker compose exec -T gateway printenv APP_INFO_ROUTE_ENABLED)" = true ] &&
auth='Authorization: Bearer local.synthetic.operator' &&
direct=$(curl -fsS -H "$auth" http://127.0.0.1:${MONOLITH_PORT:-8090}/app/info) &&
  routed=$(curl -fsS -H "$auth" http://127.0.0.1:${GATEWAY_PORT:-8080}/app/info) &&
  [ "$direct" = "$routed" ] && echo "cutover OK"
```

Both services cache `app_info` at startup, so anything other than
`cutover OK` (a failed read or a different body) means AppInfo is stale or
down: roll back as below.

The gateway first replays the caller's `Authorization` header to the
monolith's `GET /app/info`; only a 2xx answer reaches AppInfo, and a 401,
403 or 406 is returned unchanged. To roll back, recreate the gateway with
`APP_INFO_ROUTE_ENABLED=false`. No database or broker rollback is needed for
this read-only route. Stop AppInfo only after traffic has moved back.

`scripts/compose-smoke.sh <tag>` rehearses this end to end on an isolated
project with random credentials and ports. For each state (default, enabled,
rolled back) it compares status, `Content-Type`, `Cache-Control`,
`X-Content-Type-Options`, `WWW-Authenticate` and body for control requests
through the gateway and directly against the monolith. It also proves that
unauthenticated and forged `/app/info` calls are rejected while AppInfo is
routed, that stopping AppInfo breaks `/app/info` only while the route is
enabled, and that Liquibase history is unchanged. CI runs it in
`.github/workflows/compose-smoke.yml`.
