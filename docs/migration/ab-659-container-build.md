# AB-659: Snowman container build and release

Snowman is a reference application. The [AB-658 inventory](ab-658-baseline-inventory.md)
identified no live workload, real traffic or deployment endpoints. Build and test for the
private synthetic pilot only; this image by itself does not make Snowman suitable for real data.
The historical AB-658 harness targets its recorded baseline revision, not the JDK 21 source tree.

## Build and verify locally

```bash
mvn -B -ntp clean verify
docker buildx create --name snowman-builder --driver docker-container # one-time setup
docker buildx build --builder snowman-builder --provenance=false --output=type=docker,rewrite-timestamp=true \
  --build-arg SOURCE_DATE_EPOCH=1795996800 -t snowman:local .
bash scripts/container-smoke.sh snowman:local
```

Maven runs the MockMvc integration tests and creates the executable Spring Boot
JAR at `target/Snowman.jar` without a database or broker. The Docker build
copies only the packaged JAR into a digest-pinned Temurin Java 21 image; it does not run
a build or migration. The Docker user is numeric UID/GID 10001. The BuildKit
exporter uses the same containerized builder driver as CI and rewrites image timestamps using the same instant as Maven's
`project.build.outputTimestamp`. The local build disables embedded provenance
so its manifest can be compared across clean builds; registry promotion and its
attestation/scanning requirements are separate epic work. Use BuildKit 0.13+
and add `--platform linux/amd64` when building a Cloud Run artifact on ARM.

The smoke test creates a temporary local Docker network, MySQL 8.0 database and
ActiveMQ Classic broker. It injects a generated synthetic database password, validates
the missing-config and invalid-port exits, confirms the API does not initialize a blank
schema, checks fresh and legacy migration history, and exercises supported REST
endpoints, a transactional Hibernate read and ActiveMQ notification, payroll and
invoice contracts. With the Hibernate 6 upgrade it also checks authenticated
employee, project and client reads, a client update and cache refresh, and
delete operations with MySQL checks for assignment cleanup. It tests
`PORT=8085`, default port 8090, a SQL outage, and
SIGTERM under Docker. It checks that the shipped launcher denies unauthenticated
health, then mounts a verifier from Maven's test classes to check authorized
HTTP behavior without Google credentials. The verifier is not in the image.
The smoke does not exercise user creation, employee or project creation or
update, or a live Client System; see [baseline results](ab-658-baseline-inventory.md#observed-locally).
The ClientService test for creating a missing client remains skipped because
the create path dereferences the missing client. Deleting a missing client is
covered by an enabled test that expects `SnowmanException`.
The supported [AB-658 route inventory](ab-658-baseline-inventory.md#jetty-and-database-access)
lists unsuffixed routes. Spring 6 intentionally no longer exposes implicit
`.json` suffix aliases such as `/app/info.json` and `/health.json`; use
`/app/info` and `/health` with `Accept: application/json`.
The SQL and broker fixtures are local only. If Docker Hub rate-limits the fixture pull,
set `MYSQL_IMAGE=mirror.gcr.io/library/mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b`
after confirming the mirror has that digest.

### Historical local verification before the AB-660 integration merge (JDK 21.0.13.1)

See the [AB-657 verification record](ab-657-epic-verification.md) for Spring Boot
verification commands and separately labeled pre-AB-710 baseline results. The
digests below predate Spring Boot packaging.

- `mvn -B -ntp clean verify`: **60 tests, 0 failures, 0 errors, 2 skipped**.
  A second clean package produced the same executable JAR SHA-256.
- Two no-cache builds produced the same linux/amd64 image manifest digest:
  `sha256:2e3a96725bd856c5a3b3ebdabf254d9de7f0c9f32962996e78d5e81614124642`.
  Docker reported 795,373,474 bytes and UID/GID 10001:10001.
- The container smoke passed against MySQL 8.0 and ActiveMQ Classic. It verified
  blank-schema startup refusal, 10 changesets applied only by `migrate` and
  none on retry, REST/JDBC and transactional Hibernate reads, and an OpenWire
  notification. `/health` returned 200/UP at port 8085 and at default port
  8090, then 503/DOWN when MySQL stopped. Both shutdowns closed Jetty and
  Spring, with exit 143 in 158 ms and 174 ms respectively.

## Runtime settings

| Environment variable | Required | Purpose / local default |
| --- | --- | --- |
| `JDBC_URL` | API and migrate | MySQL JDBC URL, e.g. `jdbc:mysql://localhost:3306/snowman` for a local fixture. Configure TLS for non-local endpoints. The API datasource defaults to `connectTimeout=2000` and `socketTimeout=3000` (milliseconds); explicit URL options override these defaults. Set bounded timeouts in the URL for the migration command if needed. |
| `JDBC_USERNAME`, `JDBC_PASSWORD` | API and migrate | Inject application credentials at runtime; use a separate release identity for `migrate`. No defaults. Do not place credentials inside the URL. |
| `JMS_BROKER_URL` | API | ActiveMQ OpenWire URL: `tcp`, `ssl`, `nio`, `nio+ssl`, or `failover` over those transports. Use `tcp://localhost:61616` only for an isolated local fixture. |
| `JMS_USERNAME`, `JMS_PASSWORD` | If broker requires credentials | Inject through runtime configuration; never bake into a Dockerfile or pass as build arguments. |
| `CLIENT_SYSTEM_URL` | API | HTTP(S) base URL including the service's base path, e.g. `http://localhost:8080/client-system`. Snowman appends `/client/{clientId}/projects`. The smoke test does not exercise a live Client System. |
| `CLIENT_SYSTEM_CONNECT_TIMEOUT_MS`, `CLIENT_SYSTEM_READ_TIMEOUT_MS` | API, optional | Positive timeouts in milliseconds. Defaults: 2000 for connection establishment and 5000 for reads. |
| `PORT` | Supplied in Cloud Run | Integer 1–65535. Precedence: environment `PORT`, local JVM `-Dport=<port>`, then 8090. Jetty binds to `0.0.0.0`. |
| `SNOWMAN_SCHEDULER_ENABLED` | Set to `false` on the API service | Defaults to `true` to keep standalone local behavior. The separate single-active worker and its durable lock are epic follow-up work; this is not a worker deployment. |
| `SNOWMAN_TOKEN_AUDIENCE`, `SNOWMAN_OPERATOR_SUBJECTS`, `SNOWMAN_ADMIN_SUBJECTS` | API callers | Configure the audience and approved numeric service account IDs. See [AB-660 pilot access](ab-660-access-verification.md). Unconfigured roles grant no access. |

The Hibernate mappings use the lowercase table names in the changesets. The
smoke test uses MySQL's default case-sensitive names and exercises the ADR 0001
alternative to setting `lower_case_table_names=1`.
Missing or malformed required settings produce exit 2 before binding, with the
setting name rather than its value. Runtime only validates the Hibernate schema.
Use a platform TCP startup probe and authenticated `GET /actuator/health/readiness`
to check whether the app accepts traffic and can query MySQL. The probe returns
200/UP, 503/OUT_OF_SERVICE when refusing traffic, or 503/DOWN when SQL fails,
without connection or error details. The existing `GET /health` checks SQL only.
Use authenticated `GET /actuator/health/liveness` for liveness; a SQL outage is
not a reason to restart the API. On SIGTERM, Boot's embedded Jetty stops accepting new connections
and drains in-flight requests for up to 7 seconds. It then stops its workers
before Spring closes the application context. Allow 10 seconds for termination.

## Explicit release step

On a disposable database, after exporting the JDBC variables above:

```bash
docker run --rm --network <sql-network> \
  -e JDBC_URL -e JDBC_USERNAME -e JDBC_PASSWORD snowman:local migrate
```

Use the **same** immutable image digest as the API release. Run `migrate` with
DDL permissions, then start the API with its narrower runtime identity; migration
success is required before deployment. The default changelog has four shared
changesets and does not seed demo users or business data. For a disposable local
database only, append `--local-demo` to include the six fixture changesets.
Preserve the changelog
paths and use a database snapshot or restore rehearsal for incompatible rollbacks.
See ADR 0001 for go/no-go, retention and restore ownership.

For the AB-658 baseline, Liquibase Maven plugin 3.0.5 stores changeset filenames
under `src/main/resources/db/changelog/` and version 7 checksums. A local
upgrade of a MySQL database populated by that plugin preserved all 10 changeset
IDs, authors, and filenames. Liquibase 4.33 accepted the old history, reported
0 changesets run and 10 previously run, and rewrote the stored checksums to
version 9. The smoke test seeds the checksums captured from that plugin into its
disposable database and checks the same transition using `migrate --local-demo`,
whose changelog includes all the legacy changesets. Do not run the fixture
against a deployed database.

### Rollback to Liquibase 3.0.5

Initialize rollback-capable staging MySQL databases with
`lower_case_table_names=1`; this setting cannot be changed after
initialization. AB-659 uses lowercase table mappings, but the legacy app
depends on case-insensitive lookup for its `Client` mapping against
the `client` table.

Use this procedure only for an already-migrated, schema-compatible database.
Verify that all four shared changesets are recorded in `DATABASECHANGELOG`;
if any are missing, stop and use the approved restore procedure instead.
Do not run the legacy build lifecycle or point `update` at the unmodified
AB-658 changelog: both can apply demo fixtures.

After taking the rollback snapshot and confirming schema compatibility, use
a private, disposable checkout of the legacy release under JDK 8. Restrict
`src/main/resources/db/liquibase.properties` to owner-only access
(`chmod 600`). Set that file's `url` to the intended rollback database and
its `username` and `password` to the release identity; do not put credentials
on the command line or commit the file. Set `changeLogFile` to the relative
path below and confirm the database in `url`. In that disposable checkout,
edit `src/main/resources/db/liquibase-changelog-schema.xml` to keep only the
`001_Create_Schema.xml` and `003_Insert_App_Info.xml` includes. Remove the
`002_Insert_Initial_Data.xml` and `004_Insert_Dummy_Users.xml` includes; do not
move or rename the changelog files. Then invoke the plugin goal directly:

```bash
mvn -B -ntp org.liquibase:liquibase-maven-plugin:3.0.5:update \
  -Dliquibase.promptOnNonLocalDatabase=false \
  -Dliquibase.changeLogFile=src/main/resources/db/liquibase-changelog-schema.xml
```

No `clearCheckSums` step is required. In disposable MySQL, this restricted
Liquibase 3.0.5 `update` rewrote the four checksums from v9 to v7 without
running changesets or adding demo data. Verify that only checksums changed
in the migration history and no fixture changesets ran. Dispose of the
credential-bearing checkout after the operation.

## Cloud Run validation (not executed: requires GCP project)

1. After region/resource approval and private SQL, broker, stub and identities are
   available, use the approved registry digest for the release job. Configure its
   command arguments as `migrate` and inject the three JDBC settings using its
   release identity and Secret Manager. Execute once and record the exit status
   and changeset totals; rerun to verify no pending changes. Do not continue
   on a failed job. The operational rollout/restore procedure lives in
   [AB-658](ab-658-baseline-inventory.md#staging-procedure-not-executed-requires-gcp-project).
2. On the private staging service, select the same digest, set the platform port
   to 8080, configure the API settings above with the application identity and
   `SNOWMAN_SCHEDULER_ENABLED=false` and the AB-660 audience and caller roles.
   Configure a TCP startup probe on that port (e.g. one-second timeout,
   five-second period and twelve failures maximum). Deploy the candidate
   with no traffic and keep it off normal service traffic until the TCP startup
   probe and authenticated Actuator readiness check pass. On the dedicated
   staging service, assign a revision tag
   (`--set-tags` replaces existing tags; preserve any other required tags):

   ```bash
   gcloud run services update-traffic "$SERVICE" --region="$REGION" \
     --set-tags="candidate=$CANDIDATE_REVISION"
   service_json=$(gcloud run services describe "$SERVICE" --region="$REGION" --format=json)
   service_url=$(jq -er '.status.url' <<<"$service_json")
   candidate_url=$(jq -er --arg revision "$CANDIDATE_REVISION" \
     '.status.traffic[] | select(.tag == "candidate" and .revisionName == $revision) | .url' \
     <<<"$service_json")
   ```

   From an authorized in-network runner with shell tracing disabled, mint
   both AB-660 tokens: use `$service_url` as the Cloud Run IAM token audience
   and `SNOWMAN_TOKEN_AUDIENCE` as the application token audience. Send
   `X-Serverless-Authorization: Bearer <IAM token>` and
   `Authorization: Bearer <app token>` to
   `GET "$candidate_url/actuator/health/readiness"`.
   Require HTTP 200 and `{"status":"UP"}`; record status and body only. Do
   not probe the untagged service URL, which can still route to the old revision.
3. In a disposable staging revision, repeat with invalid SQL configuration and
   verify the readiness check never passes. Keep liveness independent of SQL
   availability. Roll back to the last approved digest and observe the outgoing
   revision's stop behavior in platform logs. Capture timings and failed requests;
   no production cutover is in scope.
