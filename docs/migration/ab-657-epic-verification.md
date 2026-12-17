# AB-657: Integration branch verification

Pre-AB-710 baseline verified on 2026-12-01 UTC against `0447ce78236119e06704f0fe522a4b56d7cb7850`
(`devin/ab-657-snowman-gcp-migration`). The branch includes [AB-658 #88](https://github.com/COG-GTM/monolith-enterprise-application/pull/88),
[AB-659 #94](https://github.com/COG-GTM/monolith-enterprise-application/pull/94)
and [AB-660 #93](https://github.com/COG-GTM/monolith-enterprise-application/pull/93).
[AB-661 #97](https://github.com/COG-GTM/monolith-enterprise-application/pull/97)
is open and its staging and pilot IaC policy gates fail: the GCP region and
resource types are not approved by the AWS-only policy. AB-662 through AB-667
remain blocked directly or indirectly on the foundation.

## Epic acceptance criteria

The criteria below are quoted from Jira AB-657. Local evidence is not staging
acceptance or authorization to deploy.

| Jira acceptance criterion | Status | Evidence and remaining work |
| --- | --- | --- |
| The target ADR is approved and names the release and rollback owners, environments, acceptance thresholds, dependencies, and whether a live cutover is in scope. | Partially met | [ADR 0001](../adr/0001-private-gcp-synthetic-pilot.md) proposes private staging and a synthetic-only pilot, with no live cutover, and records dependencies, proposed owner roles and thresholds. Individuals and thresholds are not confirmed. ADRs 0001–0003 are Proposed; ARB ticket TO BE CREATED. |
| CI builds and scans one immutable image and promotes its digest through approved environments. Terraform defines the GCP resources and passes the infrastructure policy gate. | Partially met | [Container workflow](../../.github/workflows/container-build.yml) tests, builds and exercises a local image. It does not scan, publish or promote the image digest. Terraform is not on the branch; PR #97 still fails both policy gates. |
| A repeatable staging run validates the supported REST routes, all three database access paths, JMS and Client System contracts, Quartz under restart and rollout, cache consistency, and access and log controls. Results distinguish pre-existing gaps from migration regressions. | Partially met | Local Maven and container checks below separate known gaps from verified behavior. No staging run, full Client System contract, scheduler restart/rollout, or cross-instance cache proof. Local auth fixtures do not validate platform ingress or Google IAM. |
| A Cloud SQL restore and a timed cutover and rollback rehearsal meet approved RPO, RTO, and downtime thresholds. If live migration is in scope, use a signed go/no-go checklist, reconcile data and integrations, and complete the agreed observation window before retiring legacy capacity. | Not verifiable without GCP | No restore or timed rehearsal; RPO, RTO and downtime thresholds are proposed, not approved. A synthetic rehearsal and handoff are still required; live cutover and legacy retirement are out of scope under the current discovery finding. |
| Scope excludes decomposition into microservices, automatic replacement of JMS with Pub/Sub, and unrelated completion of demo features. | Met | The branch retains one Snowman application, ActiveMQ/JMS and its payload contracts. Demo gaps remain documented rather than filled in as migration work. |

## Reproduce local verification with Spring Boot

See the [README prerequisites](../../README.md#prerequisites). The smoke
script needs Docker, Bash, `curl`, `jq`, `openssl`, `awk`, `grep`, and GNU
coreutils (`date`, `dirname`, `mktemp`, `rm`, `sleep`, `timeout`).

Run these commands from the repository root to verify the Spring Boot artifact:

```bash
mvn -B -ntp clean verify
sha256sum target/Snowman.jar
docker pull mysql:8.0@sha256:7dcddc01f13bab2f15cde676d44d01f61fc9f99fe7785e86196dfc07d358ae2b
docker pull apache/activemq-classic:5.18.7@sha256:65814d0a18a16bef9096ce7829fcb27e501e281e0ef1064857b9eded4927508c
docker buildx build --builder default --provenance=false --output=type=docker,rewrite-timestamp=true \
  --build-arg SOURCE_DATE_EPOCH=1795996800 -t snowman:ab-657-epic-verify .
bash scripts/container-smoke.sh snowman:ab-657-epic-verify
```

## Pre-AB-710 baseline results

The results below are from the December 1 baseline, not the Spring Boot build.
The run used Ubuntu (linux/amd64), OpenJDK 21.0.13.1, Maven 3.6.3, Docker
29.9.2, and Buildx 0.38.1.

Maven reported `Tests run: 75, Failures: 0, Errors: 0, Skipped: 2` and
`BUILD SUCCESS`. Failsafe reported `No tests to run.`; the Docker smoke
is separate from Maven. Both skips are in `ClientServiceImplUTest`: handling a
missing client during create and delete dereferences the missing record.
The JDK 21 compile and old PowerMock failures cited for pre-AB-659
revisions did not occur in this baseline. The build used Jetty
12.0.38 with its Jakarta EE 10 servlet module. Shaded JAR SHA-256:
`66ae14993e0bc6ddc7fead44b330a7eb9bcffae3f50ffd0831b4f27c21285534`.

The local run used Buildx's `default` builder (Docker driver, BuildKit v0.34.0),
which exported the manifest
`sha256:dfb1277c44251cdec8fde51dd351371c9b1101d2e4d740a011cd9d5ae34fadfc`.
This digest records only that local run; it does not verify CI's build.
The workflow uses its own builder provisioned by `docker/setup-buildx-action`.
Docker reported 808291438 bytes, UID/GID 10001:10001, and
Temurin 21.0.13.1. The pinned database, broker and base images were available
without a mirror. No artifact was published or promoted.

The smoke script exited 0. It confirmed that startup stayed closed while SQL
was paused and refused to initialize a blank database. The separate Liquibase
command applied four shared changesets with no demo users, was idempotent on
repeat, and applied six local fixtures only with `--local-demo`. The simulated
legacy history upgraded ten v7 checksums to v9 without rerunning changesets.

Selected smoke output:

```text
Packaged startup: unauthenticated health returns 401 with no verifier bypass
Occupied port: startup exited 1 after closing Jetty and Spring
Quartz disabled: no reporting job log lines over 12 seconds
SIGTERM: exit 143 in 176 ms
Authenticated readiness: GET /health on PORT=8085 returns 200 {"status":"UP"}
Spring/Jackson REST: app version, cache clear, and JDBC user delete
Hibernate: seeded client and project read under a Spring transaction
ActiveMQ: payroll payload, correlation ID and baseline QoS (persistent, priority 4, no expiration) verified
ActiveMQ: invoice ObjectMessage payload and correlation ID verified
ActiveMQ: notification adapter round trip over OpenWire
SIGTERM: exit 143 in 3136 ms
SIGTERM drain: in-flight authenticated request completed with HTTP 200
Default startup port: 8090
Quartz enabled: observed two reporting job intervals of 4–6 seconds
SQL outage: GET /health returns 503 {"status":"DOWN"}
SIGTERM: exit 143 in 299 ms
```

`ApplicationInfoRepositoryImpl` loads application info via raw JDBC at
startup; `/app/info` serves that data from memory. The user path used JdbcTemplate:
the operator was denied (403), the admin read only `userId` and `username`,
and the script verified the deletion in MySQL. The separate probe used Hibernate
in a Spring transaction for seeded client and project reads.

## Limits of the local evidence

- The Client System unit test verifies the outbound HTTP method and configured
  path against a loopback stub, not payload mapping, retries, or compatibility
  with a real system. The [baseline inventory](ab-658-baseline-inventory.md)
  records the incomplete Client System processing, user-write stub and
  Hibernate-backed HTTP gaps. Direct transactional Hibernate reads do not
  prove the corresponding HTTP routes.
- Quartz trigger activity is not a successful report. The reporting service
  remains a stub and there is no verified single-active scheduler or
  cross-instance cache freshness. Broker interruption, backlog, duplicate
  and replay handling, real consumers, and Client System timeouts remain open.
- The application security tests cover sanitization and access decisions.
  The container test mounts a test-only verifier for authorized requests;
  it is not shipped in the image and is not a test of Google-signed tokens.

## Not verified: requires approved GCP environments

- Credentialed Terraform plans and deployment, policy compliance, private
  ingress and egress, private DNS/routes/firewall, workload identity
  federation, least-privilege IAM, Secret Manager access/rotation, CMEK
  and audit log delivery.
- Scanned and attested image promotion by digest, Cloud Run release job,
  platform startup and tagged-revision health, caller identity at ingress,
  traffic rollback and revision termination. Staging dashboards and alert
  routes are not in place.
- MySQL version/settings, TLS identity, connection budgets under load,
  migration/runtime role separation on Cloud SQL, upgraded data from a
  snapshot or transfer, backup/PITR restore into an isolated instance,
  and measured RPO/RTO/downtime.
- Staging REST/data/integration parity with approved private stubs or real
  consumers where available, Quartz restart/rollout and execution
  exclusivity, cross-revision cache consistency, performance, and
  dependency and application failure recovery.
- Timed forward and rollback rehearsal, data and integration reconciliation,
  observation window, owner sign-offs, and operational pilot handoff.
