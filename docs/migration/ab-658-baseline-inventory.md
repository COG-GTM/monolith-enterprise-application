# AB-658: Snowman source and deployment baseline

## Scope and discovery

Inspected default branch and initial AB-657 integration baseline at
`49a4a5d726d1bdc979ca6b7f5ba6a547b729b991`. The branch had no previous
migration ADRs. The README calls Snowman a skeleton example; the tracked
branch has a local launch script, Travis build configuration and synthetic
Liquibase fixtures, but no deployment manifest, endpoint inventory or
production telemetry. No deployed environment or approved GCP access was
provided. The GitHub Deployments and Environments APIs returned zero
deployment records and zero environments for this repository.
**Finding: no live deployment, caller, consumer, usage or traffic
has been identified; existence outside this evidence is unverified, not
ruled out.** Use synthetic data and private pilot traffic only. If discovery
later identifies a live workload, stop and re-scope before any cutover.

## Build and dependencies

- `pom.xml`: compiler source/target **Java 7**, compiler plugin 3.1;
  legacy `.travis.yml` selects Oracle JDK 8. There is no GitHub Actions
  workflow or release Dockerfile on the inspected branch.
- Maven Shade 3.1.0 uses `EnterpriseApplication` as the entry point and
  produces `target/Snowman.jar`. Liquibase Maven 3.0.5 runs `update` at
  `process-resources`; it is not part of ordinary JAR startup.
- Open Maven ranges for Spring `[4.3.18,)`, Jetty
  `[9.4.11.v20180605,)` and Jackson Databind `[2.8.11.1,)`
  are lower bounds, not installed versions. Do not mistake resolution on a
  later day for the original build. The fixed POM inputs include Hibernate
  Core 5.4.24.Final with 4.3.10.Final EntityManager/C3P0 dependencies,
  MySQL Connector/J 8.0.16, ActiveMQ 5.10.0, Quartz 2.3.2 and Ehcache 2.9.1.
- The [default-branch resolved dependency tree](ab-658-default-dependencies.txt)
  is a snapshot, not a lockfile. With Maven 3.9.11 on JDK 21, the unmodified
  POM resolved Spring 7.1.0, Jetty server 12.1.15 / servlet 11.0.26 /
  webapp 11.0.25, and Jackson Databind 2.23.0. The Jetty modules are
  not on a common release; those resolved versions are not the runtime
  used by the baseline harness. To refresh:
  `mvn -B -Daether.dependencyCollector.impl=bf org.apache.maven.plugins:maven-dependency-plugin:3.6.1:tree -DoutputFile=default-dependencies.txt`
  (use Maven 3.9.x for the breadth-first resolver).
- The [compatibility dependency tree](ab-658-compat-dependencies.txt) is
  from the actual local runnable harness, not a lockfile or production
  recommendation. The harness uses JDK 8, Spring 4.3.30.RELEASE, Jetty
  9.4.57.v20241219, Jackson 2.13.5 and Hibernate 4.3.11.Final to match the
  Spring XML's Hibernate 4 integration. No application source, POM or
  shipped runtime resources are changed.

## Jetty and database access

`EnterpriseApplication` reads JVM `-Dport` (default 8090), not
`PORT`; `web.xml` maps the Spring dispatcher at root. The routes below
are declared mappings, not promises that they work. There is no route-level
authorization in the inspected dispatcher or in `deleteUser` and
`clearClientCache`. Cloud Run IAM authorizes invocation of the whole service
and does not implement read-only access to selected routes.

| Controller | Declared routes | Backing path and known limitations |
| --- | --- | --- |
| Health | GET /health | `DBHealthCheck` uses raw JDBC; always HTTP 200 if the handler returns, with UP/DOWN in the payload. The default statement is forward-only but code calls `ResultSet.first()`; inspect payload, not just HTTP status. |
| App info | GET /app/info | `ApplicationInfoRepositoryImpl` loads `app_info` via raw JDBC once at startup and serves an in-memory map. This route can still return 200 after SQL becomes unavailable; it is not a database availability probe. Both raw JDBC paths use `AbstractJDBCDao`, which opens its own DriverManager connection to localhost:3306/snowman with embedded credentials rather than using Spring configuration. |
| User | GET /user/{id}; POST /user/create and /user/update; DELETE /user/{id}/delete | `UserDaoImpl` uses Spring JdbcTemplate. GET asks for `lastname` but schema has `secondname`. `saveUser` throws Not Yet Implemented on both writes. Delete issues a parameterized SQL delete. |
| Employee | GET /employee/{id}; POST /employee/create and /employee/update; DELETE /employee/{id}/delete | Hibernate DAO; retrieval returns null and save needs a current session. Update/delete check existence first. |
| Client | GET /client/{id}; POST /client/new and /client/update (JSON); DELETE /client/{id} | Hibernate DAO + local cache. Service checks existing client before writes and can dereference null. Client System is conditional. |
| Project | /project/{id}, /project/create, /project/{id}/delete, /project/update} | Hibernate DAO; no HTTP method restrictions in controller. Update mapping actually has a trailing brace, not a normal /project/update route. DAO calls current session; delete passes the ID rather than a loaded entity. |
| Cache | /cache/{cacheName}/clear | No HTTP method restriction; handler clears the client cache regardless of name. |

Spring XML uses a **non-pooled** `DriverManagerDataSource` for both
JdbcTemplate and Hibernate SessionFactory. A transaction manager bean exists
but no transaction advice or annotations bind sessions in the main source.
Client/Project Hibernate reads rely on `SessionFactory.getCurrentSession()`;
do not assume those API routes work because Hibernate starts or validates.

The master changelog includes 001–004. `001_Create_Schema.xml` creates
`employee_role`, `employee` (FK to role), `client`, `project` (FK to
client), `employee_project` (composite key), `user` and `app_info`;
`user`/ `app_info` lack declared primary keys. Files 002–004 seed demo
records. MySQL 8.0.46 local migration applied ten changesets: 32 roles, four
employees, six clients, five projects, five employee/project links, four
users and one app-info row. MySQL estimated 180,224 allocated schema bytes
(includes Liquibase metadata and InnoDB allocation; not payload size).
Live schema/data volume is unknown and not assumed zero. On a case-sensitive
MySQL server, the compatibility build failed validation: Hibernate uses
the implicit table name `Client` from the `@Entity` without a `@Table`,
while Liquibase creates lowercase `client`. The controlled fixture uses
`lower_case_table_names=1` at database initialization.

**2026-12-01 — superseded by AB-659 for the packaged app:** its Hibernate
mappings match the lowercase changelog tables and were verified on case-sensitive
MySQL. AB-659 itself does not require the flag. For any staging database
that must support legacy rollback, keep `lower_case_table_names=1`: the
legacy app maps `Client` to the lowercase `client` table through
case-insensitive lookup. Set the flag at initialization; it cannot be changed later.

## Integrations and state

| Destination | Producer and intent | Ownership and discovery |
| --- | --- | --- |
| `payroll-system-queue` | `PayrollSystemAdapter`: serialized EmployeeDTO via default converter; EmployeeId correlation, pristine=true; adapter attempts non-persistent priority 1 and 5 s expiry headers | Payroll and broker owners unknown; verify wire QoS, do not assume producer setters control the broker headers |
| `invoice-system-queue` | `InvoiceSystemAdapter`: ClientDTO ObjectMessage, ClientID correlation | Invoice owner unknown |
| `notification-topic` | `NotificationAdapter`: converts arbitrary supplied payload to a topic message | Subscriber inventory and owner unknown |
| Client System | `ClientServiceImpl` intends GET `http://localhost:8080/client-system/client/{clientId}/projects` when the client has no projects | Owner and real endpoint unknown. The call passes no URI variable, the non-200 retry loop does not catch transport/HTTP exceptions, and parsed projects are never attached to the client. |

JMS configuration defaults to `tcp://localhost:61616`. No application
service calls the three outbound ports in this baseline; successful direct
adapter sends do not imply any HTTP request sends an event. No real broker,
consumer processing, or downstream deliveries are verified by a local broker.
Both resolved dependency trees include `activemq-client:5.10.0` via
`activemq-spring`, a pre-existing dependency affected by CVE-2023-46604.
`JmsProbe.java` connects only to the disposable local broker the harness
starts, not to a staging or shared broker. Upgrade and verify the client
before shared staging; the application POM is unchanged here.

**2026-12-01 — superseded by AB-659 for the packaged app:** it pins
`activemq-client:6.2.10` and exercises OpenWire against a disposable broker.
The historical harness still uses 5.10.0 and must not target shared brokers.

Quartz uses a 1 s initial delay and 5 s repeat interval via
`application-context-scheduling.xml`; default in-process RAM job store.
`ReportingServiceImpl.retrieveReportingData()` returns null, so a fired
job is not a successful snapshot. `ReportingSnapshotTask` would log the
entire snapshot string: it includes users and `User.toString()` includes
password, email and names. This is a source-level exposure risk, not evidence
that the stub currently emits real user data. The REST mapper also copies the
password and personal fields into `UserResource`; the broken JDBC read
does not remove the need to fix the response contract before shared deployment.

`clientFindCache` is process-local Ehcache 2.9.1: 10,000 heap entries,
1,000 local temp-disk entries, LFU, 300 s idle, 600 s TTL, non-transactional.
`ClientRepositoryImpl` caches get by ID, attempts a put on a void update
using `#client.clientId` (domain exposes `id`, not `clientId`) and
evicts on delete; create does not fill it. The management route clears local
state only. There is no cross-instance invalidation or durable cache state.

## Repeat the isolated baseline

Use Docker, Docker BuildKit, Curl, jq, Maven and a current JDK 8. Use a clean
worktree of the AB-658 merge commit so the harness builds the legacy POM and
Java sources, not the current Java 21 application. The local JMS probe requires
Java 8 serialization filtering:
only the application's messaging DTO package, `ArrayList` and `HashSet`
and their required backing-array checks, and `java.util.Date` are allowed
for object deserialization in the probe JVM. The synthetic project fixture
checks IDs, titles and both project dates.
The script builds the executable shaded archive, resolves its dependencies,
starts disposable MySQL/ActiveMQ, runs Liquibase, and builds a local-only Docker
image. The pinned AB-658 revision predates AB-660 authorization. To exercise
current authorization with disposable services and no Google credentials,
use the [container smoke test](ab-659-container-build.md#build-and-verify-locally).
The baseline harness tests loopback-published HTTP routes and deliberate
synthetic error cases, runs a test producer/consumer on the isolated broker
and captures status codes (not user payloads). It does not use any existing
database/broker or GCP credentials. Each invocation uses a fresh private
temporary directory for response scratch space, logs and the build tree.
On exit it removes the work tree and publishes the results, logs and
dependency tree together by renaming one staged directory to `<out>/<run_id>/`.
Use the printed evidence path; each run has its own directory, and both
`results.txt` and `compat-dependency-tree.txt` carry the run ID. If the
tree was not generated, the results say it is absent. The harness refuses
to replace an existing evidence target, including a symlink, and retains
the private run directory if export fails. Do not commit raw logs.

```bash
git fetch origin devin/ab-657-snowman-gcp-migration
git worktree add --detach ../snowman-ab658-baseline c0e36f93eb81e4c83d8b25c439caaee81feb87cc
(
  cd ../snowman-ab658-baseline
  JAVA_HOME=/path/to/jdk8 bash scripts/baseline/run.sh target/ab-658-baseline
)
```

Optional `BASELINE_M2` points at a clean Maven repository if the environment's
cache is corrupt. The harness records the Git revision and whether the
worktree is clean. It refuses staged, unstaged or untracked changes unless
`BASELINE_ALLOW_DIRTY=1` is explicitly set; those runs are labelled dirty.
Override `MYSQL_IMAGE`, `BROKER_IMAGE` and `JRE_IMAGE` to
replay the digests in the [captured results](ab-658-baseline-results.txt). If
Docker Hub rate-limits MySQL, try `MYSQL_IMAGE=mirror.gcr.io/library/mysql:8.0`.
The application container shares only the disposable DB network namespace so
legacy raw JDBC can reach port 3306 on localhost. Its listener is published on
a random loopback port, and the broker publishes no host ports. This image is
not for any shared deployment.

### Observed locally

- JDK 21 cannot compile the configured release. A clean Maven 3.9.11
  `verify` on the default POM reached the compiler and failed with
  `Source option 7 is no longer supported. Use 8 or later.` and the same
  diagnostic for the target option. JDK 8 packaged the shaded JAR with
  `-Dliquibase.should.run=false -DskipTests package`. A separate JDK 8
  `verify` with the compatibility inputs ran the existing suite:
  **56 tests, 4 failures, 12 errors, 0 skipped**. For example,
  `ProjectResourceMapperUTest` raises `AssertionError: To be Implemented`,
  and `ClientServiceImplUTest.testUpdateClient` raises
  `NullPointerException`. These results predate the harness and do not
  demonstrate a green application test suite.
- Docker build and run, Liquibase update, raw app-info read (seed version
  1.0.0), raw health (UP in this fixture), cache-clear dispatch and JdbcTemplate
  user deletion all succeeded. User read and saves returned HTTP 500 as
  expected. Hibernate-backed HTTP operations fail in the baseline; the
  separate probe supplies an explicit Spring transaction and verifies real
  `ClientDao` and `ProjectDao` reads against the same database.
- **Pre-existing user-read gap:** On the local MySQL baseline with the seeded
  user, `GET /user/1` returned the following (selected headers and HTML
  fields; stack trace omitted and HTML entities decoded):

  ```text
  HTTP/1.1 500 Server Error
  Content-Type: text/html;charset=iso-8859-1
  URI: /user/1
  STATUS: 500
  CAUSED BY: java.sql.SQLException: Column 'lastname' not found.
  ```

  `UserDaoImpl.findUser` runs `SELECT * FROM user where id = ?` and its
  row mapper calls `getString("lastname")`; the Liquibase `user` table
  defines `secondname`, not `lastname`. No user DTO was returned.
- An isolated subscriber received the notification, and isolated queue
  consumers deserialized and verified the converter-built `EmployeeDTO`
  and `ClientDTO` bodies, including a project in each collection, and checked
  the expected correlation IDs. Payroll's
  observed wire headers were persistent (2), priority 4, no expiry (0),
  not the adapter's attempted non-persistent/priority 1/5 s settings.
  That difference is a contract finding, not a correction in this ticket.
- The three observed Quartz starts were approximately five seconds apart. The
  job threw on null reporting data; no completed snapshot or scheduler
  restart/rollout behavior was verified locally.
- No Client System endpoint was provided; the affected route already fails
  acquiring a Hibernate session before it reaches the outbound branch.
  No real payroll, invoice or notification consumers were available.

## Staging procedure (not executed: requires GCP project)

ADR 0001 records `ARB_REQUIRED` for T1, T2, T3, T4, T5, T6, T7 and T8.

1. Get ARB region/resource approval, named owners and signed gates from
   [ADR 0001](../adr/0001-private-gcp-synthetic-pilot.md). Obtain access to an
   approved private staging project and a test principal with access to the
   internal ingress. For the current mappings, set the Cloud SQL MySQL flag
   `lower_case_table_names=1` at creation for every Snowman Cloud SQL instance,
   including staging, pilot and restore targets; it cannot be changed after
   initialization. Verify it before connecting workloads. Alternatively,
   correct the Hibernate naming and verify schema validation on case-sensitive
   MySQL before using the corrected mapping on any instance without the flag.
   **2026-12-01 — superseded by AB-659:** when staging the AB-659 image,
   its lowercase mappings do not require the flag, but keep
   `lower_case_table_names=1` at initialization for any database that must
   support legacy rollback.
   Promote the CI-scanned digest; back up the isolated schema
   and run the release Liquibase job once using a migration principal.
2. From an approved in-VPC runner, set `BASE_URL` to the specific private
   target service URL and `INVOKER_SERVICE_ACCOUNT` to the approved invoker
   identity the runner can impersonate. Mint a target-specific identity token
   with that URL (no path or trailing slash) as its audience; never reuse a
   token for another target or invoker. Mint once before starting a probe
   series and refresh outside the 1 Hz sampling loop before expiry (schedule
   renewal at least five minutes before the token's `exp`). On refresh
   failure, record a token-issuance error separately and use the cached token
   only until its `exp`. A sample without a valid token, or with HTTP 401/403
   while issuance is failing, is an auth/token failure, not downtime. Other
   HTTP 401/403 responses require auth/configuration investigation, not an
   automatic downtime count.
   The sampler returns 0 for healthy, 1 for application failure, 2 for
   auth/token failure, and 3 for an unattributed HTTP or transport failure.
   Capture the code on each 1 Hz tick as shown below. Count code 1 as
   downtime and investigate code 3 before attributing it to the application.
   Do not sign off a window with gaps that prevent evaluating the gate.
   Set `SNOWMAN_TOKEN_AUDIENCE` to the distinct application audience
   configured on that same service, as described in
   [ADR 0003's access runbook](ab-660-access-verification.md). Send both
   bearer headers over stdin so they never appear in curl arguments.
   `staging_curl METHOD URL` only sends them to the Cloud Run service URL or a
   path on that origin. It does not follow redirects. Run from Bash with
   tracing disabled:

   ```bash
   set -o pipefail
   staging_token_expiry() {
       jq -Rer '
           split(".") | select(length == 3) | .[1] |
           gsub("-"; "+") | gsub("_"; "/") | @base64d | fromjson |
           .exp | select(type == "number" and . > 0 and floor == .)
       '
   }
   refresh_staging_token() {
       local platform app platform_expires app_expires now
       STAGING_ISSUER_FAILED=1
       [[ -n "${SNOWMAN_TOKEN_AUDIENCE:-}" && "$SNOWMAN_TOKEN_AUDIENCE" != "$BASE_URL" ]] || return 1
       platform=$(gcloud auth print-identity-token \
           --impersonate-service-account="$INVOKER_SERVICE_ACCOUNT" \
           --audiences="$BASE_URL") || return 1
       app=$(gcloud auth print-identity-token \
           --impersonate-service-account="$INVOKER_SERVICE_ACCOUNT" \
           --audiences="$SNOWMAN_TOKEN_AUDIENCE") || return 1
       platform_expires=$(printf '%s\n' "$platform" | staging_token_expiry) || return 1
       app_expires=$(printf '%s\n' "$app" | staging_token_expiry) || return 1
       now=$(date +%s) || return 1
       (( platform_expires > now && app_expires > now )) || return 1
       STAGING_PLATFORM_TOKEN=$platform
       STAGING_APP_TOKEN=$app
       STAGING_TOKEN_EXP=$((platform_expires < app_expires ? platform_expires : app_expires))
       STAGING_TOKEN_URL=$BASE_URL
       STAGING_APP_AUDIENCE=$SNOWMAN_TOKEN_AUDIENCE
       STAGING_TOKEN_INVOKER=$INVOKER_SERVICE_ACCOUNT
       STAGING_ISSUER_FAILED=0
   }
   staging_curl() {
       local method=$1 url=$2 now
       local -a method_args
       [[ $# == 2 ]] || return 125
       [[ ${STAGING_TOKEN_URL:-} == "$BASE_URL" && -n "${SNOWMAN_TOKEN_AUDIENCE:-}" &&
          ${STAGING_APP_AUDIENCE:-} == "$SNOWMAN_TOKEN_AUDIENCE" &&
          ${STAGING_TOKEN_INVOKER:-} == "$INVOKER_SERVICE_ACCOUNT" ]] || return 125
       if [[ "$url" != "$STAGING_TOKEN_URL" && "$url" != "$STAGING_TOKEN_URL/"* ]]; then
           echo 'Refusing to send a staging token outside its audience' >&2
           return 125
       fi
       now=$(date +%s) || return 125
       (( STAGING_TOKEN_EXP > now )) || return 125
       if [[ "$method" == HEAD ]]; then
           method_args=(--head)
       else
           method_args=(--request "$method")
       fi
       printf 'X-Serverless-Authorization: Bearer %s\nAuthorization: Bearer %s\n' \
           "$STAGING_PLATFORM_TOKEN" "$STAGING_APP_TOKEN" |
           curl -q --silent --show-error --globoff --max-time 5 -H @- \
               --write-out '\n%{http_code}' "${method_args[@]}" -- "$url"
   }
   staging_health_sample() {
       local response rc status
       if response=$(staging_curl GET "$BASE_URL/health"); then
           status=${response##*$'\n'}
           case "$status" in
               401|403)
                   if [[ ${STAGING_ISSUER_FAILED:-0} == 1 ]]; then
                       echo "auth/token failure: HTTP $status while issuance is failing"
                   else
                       echo "auth/configuration failure: HTTP $status"
                   fi
                   return 2 ;;
               200)
                   if printf '%s\n' "${response%$'\n'*}" |
                       jq -es 'length == 1 and .[0].status == "UP"' >/dev/null 2>&1; then
                       echo 'app up'
                       return 0
                   else
                       echo 'app failure: expected health status UP'
                       return 1
                   fi ;;
               503)
                   if printf '%s\n' "${response%$'\n'*}" |
                       jq -es 'length == 1 and .[0].status == "DOWN"' >/dev/null 2>&1; then
                       echo 'app failure: SQL dependency down'
                       return 1
                   fi
                   echo "probe failed: HTTP $status; attribute before counting downtime"
                   return 3 ;;
               *)
                   echo "probe failed: HTTP $status; attribute before counting downtime"
                   return 3 ;;
           esac
       else
           rc=$?
           if [[ "$rc" == 125 ]]; then
               echo 'auth/token failure: token unavailable or request refused'
               return 2
           else
               echo "probe failed: curl exit $rc; attribute before counting downtime"
               return 3
           fi
       fi
   }
   refresh_staging_token || echo 'auth/token failure: token issuance failed' >&2
   # Once per 1 Hz tick:
   sample_rc=0
   staging_health_sample || sample_rc=$?
   case "$sample_rc" in
       0) sample_class=healthy ;;
       1) sample_class=app_failure ;;
       2) sample_class=auth_token_failure ;;
       3) sample_class=unattributed_failure ;;
   esac
   printf 'availability sample: %s (exit %s)\n' "$sample_class" "$sample_rc"
   ```

   Repeat without tokens using `curl -q` (must be denied). Set
   `INVOKER_SERVICE_ACCOUNT` to the approved read-only invoker, mint its tokens
   with `refresh_staging_token`, and confirm it
   can still get `/health` before testing denials.
   `staging_curl DELETE "$BASE_URL/user/$TEST_USER_ID/delete"`
   must report HTTP 403 on its final output line. The `clearClientCache`
   mapping has no method restriction: use the helper to exercise
   `GET`, `HEAD`, `POST`, `PUT`, `PATCH`, `DELETE`,
   `OPTIONS`, `TRACE`, `CONNECT` and any extension methods admitted by the
   ingress against `/cache/clientFindCache/clear`. Require 403 for every method
   that can reach the handler. If a method is rejected or handled by the
   ingress or servlet without dispatch, verify it cannot invoke the handler;
   do not treat an automatic `OPTIONS` or `TRACE` response as a denial test
   for methods that do dispatch. Block untested methods at ingress. Use a
   disposable synthetic user ID and an isolated cache fixture; verify the row
   and cache fixture are unchanged after each request. Cloud Run IAM
   alone cannot pass this gate: if the routes remain accessible, block shared
   staging acceptance until a route-level authorization control is in place.
   Switch back to the approved test identity, mint its token, and exercise the route/method
   matrix above with seed IDs and equivalent synthetic fixtures. Compare
   status and sanitized contracts, recording known exclusions separately.
   **Approved parity exception:** Removing `password` and sensitive personal
   fields such as `email`, `firstName` and `secondName` from user REST
   responses is a deliberate response-shape change, not a parity failure.
   Require those fields to be absent in the candidate's successful user
   responses; compare the remaining supported fields with the baseline.
   Count an availability sample as successful only for HTTP 200 with
   JSON `status: "UP"`; HTTP 200 with `DOWN`, a timeout or a malformed
   response is a failed probe. Count only failures attributed to the
   application toward downtime; separate auth/token and runner failures.
   `DBHealthCheck` opens a raw JDBC connection
   and queries `app_info` on every request. Verify the gate by interrupting
   SQL in isolated staging after startup and observing failure, then recovery.
   Check the cached app-info version separately for route parity. AB-660
   closed the baseline user-read gap: HTTP 500 remains historical evidence,
   not an acceptable candidate result. Create the synthetic read fixture
   using the [AB-660 staging procedure](ab-660-access-verification.md#staging-ingress-and-logging--not-executed-requires-gcp-project).
   With the approved administrator, require HTTP 200 for
   `GET /user/$SNOWMAN_FIXTURE_ID` and a response containing only the
   matching `userId` and `username` (`SNOWMAN_FIXTURE_USERNAME`). Use
   `scripts/check-staging-access.sh` with the current target and fixture to
   verify the status and response shape without printing the body. Do not
   assume any seeded ID exists. Exercise the supported JdbcTemplate
   delete with SQL row reconciliation and Hibernate via a supported
   client/project read in a transaction. Treat user saves as unsupported
   unless separately implemented; keep legacy errors out of success counts.
   Test cache update/evict/clear and stale reads across revisions at one then
   two instances; disable it if bounded consistency cannot be shown.
3. Deploy a private Client System test double returning a synthetic
   `project` response for the exact client ID. Seed clients with and
   without DB projects; assert no stub request for the first and correct URI,
   data mapping and timeout/retry outcomes for the second. Include non-2xx
   and disconnect cases; record source gaps until separately fixed.
4. Use isolated queues/topic and test consumer identities, not any real payroll
   or invoice subscribers. After remediating the app's legacy client, reproduce
   the contract in `JmsProbe.java` with an approved, patched staging test client
   using the broker's private TLS endpoint and scoped identities. Use a
   separate consumer process whose deserialization classpath uses the DTO
   classes built from the baseline `master` commit
   `49a4a5d726d1bdc979ca6b7f5ba6a547b729b991`, not from the candidate
   digest or a moving branch. Record the baseline SHA and candidate digest
   with the evidence. Require the baseline consumer to decode and verify
   both candidate ObjectMessage bodies, including their project collections.
   Do not point the local `JmsProbe.java` at staging. Observe
   correlations, types, delivery mode, priority/expiry and topic fan-out;
   test deny-by-default ACLs, broker interruption and reconnect. Confirm whether
   each adapter has a required invocation path with its eventual owner.
5. Record scheduled tick timestamps and unique side-effect keys for 10 min.
   Stop/restart the worker and overlap two deployments; measure lease takeover
   and check single-active effects, lag and duplicates against the ADR. Review
   both redacted request/log evidence and negative access checks before a
   shared pilot deployment.
6. Insert timestamped synthetic SQL markers and record the last committed
   marker. Start the RTO clock at the declared incident time (or at the
   declared restore-drill start if there is no simulated incident), before
   initiating the SQL restore. Restore privately into an isolated Cloud SQL
   instance and reconcile the markers and domain counts. By default, deploy
   the candidate digest to the separate private restore-drill service, using
   only the restored database and isolated integration fixtures. Use the
   prior approved digest only if rehearsing a schema-incompatible rollback:
   fence the current worker and pause drill API traffic, then restore SQL or
   roll back the schema and verify compatibility and reconciliation before
   reactivating the prior API or worker. For either digest, first confirm
   any previous worker for the drill is stopped and no active lease holder
   remains. Start the drill worker, then verify that it acquired the lease
   and is the sole active holder. Set `BASE_URL` to the drill service URL
   and `SNOWMAN_TOKEN_AUDIENCE` to the application audience configured on
   that drill revision. Run `refresh_staging_token` from step 2 to mint
   both tokens for the drill target; do not start probing unless it succeeds.
   Verify the database target
   by observing a drill-only fixture through the API and reconciling it
   against the restored database. When the drill target is a pre-Wave-4
   digest, run the staging access check from step 2 as
   `SNOWMAN_URL="$BASE_URL" SNOWMAN_CHECK_WAVE4=0 bash scripts/check-staging-access.sh`,
   with `BASE_URL` pointing to the private drill service running the prior
   revision. This skips only Actuator and OpenAPI checks. For Wave 4 and
   later, pass the same `SNOWMAN_URL="$BASE_URL"` and leave Wave 4 checks
   enabled. Repeat the API and database tests in step 2,
   the Client System and JMS contracts in steps 3–4 and the worker checks in
   step 5 with restore-drill configuration. Time synthetic cutover and
   rollback while probing the active drill target at 1 Hz using authenticated
   `/health` checks. Stop the RTO clock only when the API and integration
   probes pass against the restored instance. The ≤30-minute gate includes
   SQL restore, reconciliation, deployment and validation, not just cutover.
   Record observed RPO, RTO and downtime separately.
   Leave the original service and database unchanged; do not switch real
   consumers or retire any legacy capacity.
