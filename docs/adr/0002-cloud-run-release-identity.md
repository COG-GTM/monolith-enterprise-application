# 0002. Cloud Run release identity and promotion

- **Status:** Proposed
- **Date:** 2026-12-01
- **ARB ticket:** TO BE CREATED (shared GCP migration exception)
- **Related decision:** [ADR 0001, Migrate Snowman to GCP](https://github.com/COG-GTM/monolith-enterprise-application/pull/85)
- **Migration ticket:** 5 — CI/CD to Cloud Run

## Context

Ticket 5 implements ADR 0001's GitHub Actions deployment path. The release
creates a trust boundary between GitHub and GCP (T6) and targets a cloud outside
the approved AWS-only infrastructure policy (T5). Terraform in [#86](https://github.com/COG-GTM/monolith-enterprise-application/pull/86)
remains responsible for provisioning the GCP resources. Ticket 0 provisions the
CI deploy service account and its WIF binding.
CI sets `GCP_DEPLOY_SERVICE_ACCOUNT` to that account's email, the same value
passed to #86's `ci_deploy_service_account_email` input, and sets
`LIQUIBASE_JOB` from #86's `liquibase_job` output.

## Decision

We will build and test without GCP credentials, then use per-environment
federated identities from `master` to publish the production app and Liquibase
images by digest. The simulated DC uses a separate test-only app image.
Each normal release uses a publish and a resume dispatch. CI can publish the
reviewed image to Artifact Registry and record its digest, but cannot update
or run the job, use overrides, act as its runtime account or impersonate
the executor. The named operator uses the executor identity to update only
the image, guard the resulting job with `liquibase-job.jq`, run against the
checked etag without overrides, and poll the exact result. Before updating,
the executor checks the live job against the reviewed baseline and rejects
unfinished executions. CI has only `run.executions.get` and
`run.executions.list` on `snowman-liquibase` and `snowman-liquibase-status`;
it cannot read either live job configuration. Resume requires the verified
same-commit publication record, matching environment and digest, and the latest exact
successful execution started after publication. See the
[operator procedure](../migration/cloud-run-releases.md#liquibase-publication-and-resume).
Production requires manual dispatches, an exact-commit successful staging
rollout, and protected production approval. Production `prepare_dc_return` and
`verify_dc_return_digest` dispatches go to that approval gate after Maven
and smoke without a staging rollout in that dispatch. They rely on prior staging
rehearsal and the return digest checks.
Before API DNS cutover, set production `HEALTH_HOST` to Terraform's
`predns_hostname`; switch it to Terraform's `domain` only after verifying
primary DNS points to the production load balancer. Do not use retained
`additional_certificate_domains` aliases, which route `/health` to IAP.
Before running Liquibase, the normal production preflight requires public
`/health` to identify a serving Cloud Run revision. Only the normal
production path accepts the distinctive Cloud Run bootstrap page with HTTP
200 when the sole serving revision uses #86's exact bootstrap image.
First cutover always requires HTTP 200/UP naming the attested maintenance
revision pinned at 100% and running the exact-commit staging-verified digest.
A bootstrap page or status-only response does not pass first cutover.
The `update_dc_return` dispatch keeps public health on DC and instead
checks the live write deny, maintenance pin, and promoted database target
before running Liquibase.
Every normal production release must match the Liquibase image digest in the protected
`production` environment's `APPROVED_LIQUIBASE_DIGEST` before publishing
or verifying execution. Production uses the original staging build
artifact and checks both digests against the selected staging resume.
The approver records that exact Liquibase digest before approving production.
Select `first_cutover` and start the production dispatch before the write freeze. Keep production
awaiting approval. Before freezing writes, use that exact staging-published
candidate job image to check a staging or DC-snapshot copy for no pending
changes except repeatable 008, and match all 14 resolved changelog filenames
to DC's `DATABASECHANGELOG` by changeset ID and author. Once writes are
frozen and DMS has drained, recheck the final DC history against the same
manifest and rerun status on a fresh DC snapshot before promotion, allowing
only repeatable 008 to appear pending. Do not
run Liquibase on the unpromoted destination. After promotion, with writes
still frozen, require the promoted history to match the manifest with 008
recorded as `EXECUTED` or `RERAN`, and require status to list no pending
changes except repeatable 008. The approver
records the digest of the exact image that passed against the promoted
database. Status does not run 008. If any check fails, stop the
cutover without running `update`. This gate requires the #90 head carrying
#89 `45938be`. Run `update` with the approved digest.
It must succeed against the promoted database before app rollout or
unfreezing writes.
First-cutover CI deploys only with Terraform maintenance on and Quartz off,
verifies both settings on the new zero-traffic revision, and leaves the
maintenance pin in place. Before database promotion, operators remove
traffic and tags from unsafe revisions, delete them (minimum instances
are immutable), and verify none remain or have running instances. CI
requires the operator's protected drain attestation to match the live
maintenance pin; it cannot list or delete revisions. Keep these
protections until reverse replication is verified.
After confirming the DC Quartz JVM has stopped and cannot restart, they
require zero `QRTZ_SCHEDULER_STATE` rows with `SCHED_NAME = 'snowman'` and a check-in in the last
22.5 seconds before enabling Quartz. Older DC rows are left for Quartz
cluster recovery. Operators verify the approved post-promotion Liquibase
update ran and passed repeatable 008 before setting #86's Terraform
`cutover_reverse_replication_verified` before changing the default
maintenance-on, Quartz-off settings. They verify the candidate at 0% behind `return-check`
with a revision-level minimum of one instance and record protected
production cutover sign-off after the live checks. Normal
production release and DC return require this sign-off.

## Alternatives considered

- **Do nothing (manual releases):** rejected because build, migration and
  staging verification would not gate releases consistently.
- **Static service-account key in GitHub Secrets:** rejected because it creates
  a long-lived credential to rotate and increases the impact of a leak.
- **Automatic production release on merge:** rejected because production
  deployment must remain gated, including the database cutover.

## Architecture

```mermaid
C4Container
    title Snowman release trust boundary (one GCP project per environment)
    Container(ci, "GitHub Actions", "Ephemeral runners", "Tests, approval and release orchestration")
    System_Boundary(gcp, "Staging or production project") {
        Container(wif, "Workload Identity Federation", "Google STS + IAM", "Short-lived deployer credentials")
        Container(registry, "Artifact Registry", "Docker repository", "Tested app and migration images")
        Container(job, "Snowman Liquibase job", "Cloud Run", "Schema migration with runtime IAM")
        Container(app, "Snowman service", "Cloud Run", "Application with runtime IAM")
        ContainerDb(db, "Existing staging or promoted database", "Cloud SQL MySQL", "Snowman schema")
        Container(lb, "HTTPS load balancer", "Cloud Armor + IAP", "Public health route, protected APIs")
    }
    Rel(ci, wif, "HTTPS / GitHub OIDC token")
    Rel(ci, registry, "HTTPS / federated deployer")
    Rel(ci, job, "Cloud Run API / federated deployer")
    Rel(ci, app, "Cloud Run API / federated deployer")
    Rel(job, registry, "HTTPS / Cloud Run service agent")
    Rel(app, registry, "HTTPS / Cloud Run service agent")
    Rel(job, db, "Cloud SQL Java connector / IAM DB auth")
    Rel(app, db, "Cloud SQL Java connector / IAM DB auth")
    Rel(ci, lb, "HTTPS GET /health / no credentials")
    Rel(lb, app, "Serverless NEG")
```

## Non-functional requirements

Availability, latency, RPO/RTO, peak traffic and application scaling remain
those in ADR 0001. Release jobs run on ephemeral GitHub-hosted runners and
deployments are serialized within each environment. Staging health gates
production; neither application rollback nor schema rollback is automatic.

## Security & compliance

Release artifacts contain code and changelogs, not live Snowman records or
secret values. GitHub, registry and Cloud Run API traffic use TLS. Images are
stored in the target region under standard Google-managed encryption.
WIF is restricted to the repository, `master` and the matching GitHub
environment; deployer and workload identities are distinct. Terraform in #86
uses `ci_deploy_service_account_email` to grant `snowmanCiAppDeployer` on the
Snowman service (`google_cloud_run_v2_service_iam_member.app_ci`) and Service
Account User on the app runtime account (`google_service_account_iam_member.app_ci`).
When enabled, Liquibase grants the separate CI publisher identity
`run.executions.get` and `run.executions.list` on the two jobs. It grants no
job reads. The app deployer publishes the images and records the digest;
staging stops before updating the job or app until the operator completes
Liquibase and a separate staging resume verifies the named execution.
Only the executor gets the release-time update grant and Liquibase runtime
`actAs`.
#86's `google_artifact_registry_repository_iam_member.ci_writer` grants
`roles/artifactregistry.writer` on the Snowman image repository to the same
deploy account. CI checks `artifactregistry.repositories.uploadArtifacts`
before pushing either image.
The [release runbook](../migration/cloud-run-releases.md) lists the Terraform
bindings and the permissions used by the read-only preflight and release.
[#86's `snowmanCiBackendReader`](https://github.com/COG-GTM/monolith-enterprise-application/blob/74497d691fa48f08874c0aa47488a651ab24cda4/infra/gcp/identity.tf)
grants CI only `compute.backendServices.get` on `snowman` and, when enabled,
`snowman-predns`, plus the isolated browser backend when configured. CI verifies the configured template audiences against
the live backend IDs and project number. First cutover requires both
audiences. CI does not read either IAP IAM policy.
[#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/blob/adbf46f/infra/gcp/run.tf)
sets `USER_OWNERSHIP_ENFORCED=true` on Cloud Run with no opt-out;
CI verifies it without changing it. Hardened DC also runs with
`USER_OWNERSHIP_ENFORCED=true`. During [the parallel rollout](https://github.com/COG-GTM/monolith-enterprise-application/blob/65d49164d7bee296b57f71ca6362d4724c4d420e/README.md),
keep Quartz off on the hardened instance until the old listener is retired,
its auto-restart is disabled, and every old JVM has exited. Migrated readers
use the DC IAP verification hostname until the production DNS move;
that hostname is read-only during the parallel rollout.
For DC cutover, failback, and return, hardened Jetty and its replacements
run on the TLS listener host with `HTTP_BIND_ADDRESS=127.0.0.1`. The listener
overwrites `X-Forwarded-Proto` and `X-Forwarded-Host` with the validated
public HTTPS origin. Before routing, the
[listener checks](../migration/cloud-run-releases.md#dc-jetty-listener-checks)
verify the loopback-only bind and that client-provided values do not reach
Jetty. Repeat the checks when switching to a replacement.
Before the freeze, enable `cutover_api_read_only`,
the [primary Cloud
Armor write block](../migration/cloud-run-releases.md#primary-cutover-write-block).
With the priority-10 deny active and before DNS moves, each writer uses
its own production identity and existing primary IAP grant for a signed
read on the primary hostname pinned to the load balancer IP. Missing
primary IAP sign-off blocks the freeze.
Route 100% of Cloud Run traffic to the verified API revision before DNS
moves. Confirm an ordinary user's write through the primary load balancer
gets HTTP 502 with matching deny logs and no database change before any
writer canary. The isolated pre-DNS backend allows only programmatic
read probes on the exact configured fixture paths for that hostname.
Its permanent priority-10 deny never permits writes. An inventory with
programmatic writers cannot freeze until a separate fail-closed production
write-canary path is approved and rehearsed. Keep the primary block
through the DNS change, post-DNS health and authenticated reads, and
the write-deny probes on the final hostname. Before freeze, verify the real
browser's same-origin authenticated primary read and rehearse the
[isolated final-hostname IAP listener](../../infra/gcp/README.md#isolated-final-hostname-browser-writer-canaries).
After DNS, open it only to approved canary identities; keep public DNS
and the priority-10 deny unchanged and verify ordinary writes still yield
HTTP 502 and a matching deny log. Apply the same isolation to re-cutover
and the PITR write canary. If a canary fails, close the listener, restore
and verify the full deny, and keep routine writes and CI paused. If no browser
writers exist, keep the full deny through the applicable post-DNS checks.
Close the isolated listener before removing the public fence and resuming writes.
If retiring the backend, verify its audience is removed from the release
revision and `BROWSER_WRITER_CANARY_IAP_AUDIENCE` is absent from the GitHub
environment before CI resumes.
Before DNS moves, require each production employee reader to use its
own IAP credential for a signed `GET /employee/{id}` on the primary
hostname with `--resolve` pinned to the Terraform load balancer IP and
`--noproxy '*'`. Missing or failed reads block DNS cutover and legacy
listener retirement. After DNS moves, readers verify on the primary
Cloud Run IAP hostname. The [isolated pre-DNS IAP backend](../migration/cloud-run-releases.md#pre-dns-iap-isolation)
allows only approved read-probe principals. For a browser-only inventory,
one approved programmatic verifier is the sole member for maintenance
and client-enrichment reads, not writes. The IAP denial check gates the freeze
and writer canaries. There is no early production writer handoff or early
writer-canary gate on the freeze. Legacy writers, including `/user` writers,
stay on DC until the freeze and drain there. Rehearse each IAP-backed writer
replacement in staging before cutover.
`dc_writer_replacement` is a temporary canary route, not a handoff target.
The pre-cutover route can be prepared with the primary deny active, but
return and failback fences block it. For Cloud Run cutover, remove any
such route before fencing DC MySQL. For
failback to DC, use the separate canary procedure and remove the route
before lifting the public DC write deny.
A future early handoff would need a named, writable IAP-backed destination
that writers actually use.
The paging probe's IAP grant is for exact `/app/info` only; Cloud Armor
permits only GET and HEAD there. The
[operator isolation check](../../infra/gcp/README.md#paging-probe-isolation-check)
requires HTTP 503 and `Retry-After: 60` after confirming the named Cloud Run
maintenance revision serves 100% and before freeze, and HTTP 200 after
promotion before DNS. POST and
`GET /app/info/` are denied. For DC, use the successful probe's listener
log as a positive control and require no listener entry for the IAP-denied
business GET or Armor-denied POST. Verify the IAP denial marker and live
Cloud Armor policy without enabling DC backend request logging.
Writes to `/client`, `/employee`, and `/project` require a valid IAP JWT for a
configured audience in every mode; they do not require a new role. Cloud Run
also requires a verified assertion on every path except exact `/health`,
`/health/`, and `/app/info`, including reads and unmapped paths.
Database and broker secrets stay with the runtime, not CI. Release evidence is in GitHub
Actions run histories and GCP administrative activity in Cloud Audit Logs.
Data residency remains subject to the migration's project and region approval.
As described in the [release runbook](../migration/cloud-run-releases.md#first-rollout-and-ongoing-releases),
#86's `google_sql_user.runtime` registers the app and Liquibase service accounts
as Cloud SQL IAM database users during staging bootstrap and only after
promotion on the DMS path. A DB administrator applies and verifies both users'
MySQL grants before Liquibase runs; IAM database login does not require a
password.

## Cost

Incremental items are GitHub-hosted runner minutes and Artifact Registry
storage for two images per release. Monthly total is TBD — the owner must
confirm release volume, retention and billing rates before ARB. Cloud Run,
Cloud SQL and edge costs are covered in ADR 0001.

## Operations

Use refreshed saved plans for targeted reverse-replication database work
and its DB IAM dependencies, the [outage-forced API fence](../migration/cloud-run-releases.md#dc-failback),
the two rollback-window PITR health-only handoffs,
and the [return API fence handoff](../migration/cloud-run-releases.md#hand-off-the-cloud-run-api-fence).
Other applies that can change Cloud Run or routing are interactive.
Production uses the default `deployment_environment = "production"`.
Terraform requires at least one nonblank on-call notification channel for
every production configuration. Set it before the first production plan,
including the targeted DMS bootstrap plan. Verify the
[live paging policy](../migration/cloud-run-releases.md#production-paging-preflight)
before freezing writes.
Keep the production API throttle configured after DC retirement, even
when all fences are off.
For database-only applies, keep CI deploys paused from before planning until
the live Cloud Run service and Liquibase job image digests are checked
against their pre-plan values, as described in the [release runbook](../migration/cloud-run-releases.md#verify-digests-after-a-database-only-apply).

See the [release runbook](../migration/cloud-run-releases.md). Application
ownership and on-call remain TBD pending migration approval. Use the GitHub
run and Cloud Monitoring uptime check to diagnose failures. A failed release
can leave traffic pinned to the failed revision. To roll back, set
`PREVIOUS_GOOD_REVISION` to the last healthy revision that is compatible with
the current schema and route all traffic back to it:

```bash
gcloud run services update-traffic "$CLOUD_RUN_SERVICE" \
  --to-revisions="${PREVIOUS_GOOD_REVISION}=100" \
  --project "$GCP_PROJECT_ID" --region "$GCP_REGION"
```

If that revision cannot be reused, redeploy a prior compatible image digest
with current runtime configuration using
`gcloud run services update --image … --no-traffic`. Confirm that the resulting
revision is Ready and uses the intended digest before sending traffic to it.
Before reverse replication is verified at first cutover, verify maintenance
on and Quartz off on any reused revision or on both the Terraform template
and the resulting revision when redeploying an image.
Set `PREVIOUS_GOOD_REVISION` to that exact revision and use the
`update-traffic` command above, not latest-revision routing.
After switching traffic, verify that the public `/health` returns
HTTP 200 and `"status": "UP"`. For targets that report `K_REVISION`, require
the response's `revision` to match the rollback target. Waive that match only
for targets that predate the `revision` field: verify the target serves 100% in
Cloud Run's traffic split and confirm the load balancer is not on DC failback.
For Cloud SQL, use a reviewed forward changeset through the Liquibase
`update` job. Terraform owns the command and args and alerts on drift.
The executor updates only the approved image digest, rejects command or args
drift or other non-image drift against a reviewed baseline before the update
and before execution, and runs with the checked etag and without overrides.
Liquibase releases stay disabled until the guard passes in staging. If
data was lost, follow the PITR runbook
[during the rollback window](../migration/cloud-run-releases.md#pitr-during-the-rollback-window)
or [after DC retirement](../migration/cloud-run-releases.md#pitr-after-dc-retirement).
During the rollback window, use the
[Cloud Run-only PITR branch](../migration/cloud-run-releases.md#recover-when-dc-cannot-serve-health)
only if DC itself cannot serve health. If health is already on DC, move
only that route back in a separate reviewed saved plan and verify the
live URL map. Keep the API on Cloud Run and verify on the primary hostname
under the forced deny, without a private tag. Keep priority 0 live through
reconciliation and verification of the pinned recovery revision. Before
removing that deny, verify the live template and 100% named pin against the approved digest,
restored connector and verified environment. The saved plan must not
change the Cloud Run service or revisions. DC failback remains unavailable
until repair and fresh reverse-replication attestation.
In every PITR path, remove former-primary tags and verify the revision
and scheduler drain before taking the final commit boundary, reconciling,
or staging a Quartz-enabled recovery revision, even at zero traffic.
Healthy-DC reconciliation includes the former primary's final post-drain
GTID set as well as DC's. An unknown boundary or unreadable transaction
requires explicit, recorded data-owner approval of the unknown loss.
In both rollback-window PITR branches, complete step 1 of the
[API fence handoff](../migration/cloud-run-releases.md#hand-off-the-cloud-run-api-fence)
to restore workload IAM, then verify the maintenance pin and both
workload logins. Defer only handoff steps 2 and 3 to the applicable PITR
branch. In the healthy-DC path, before rebuilding reverse replication,
install and verify the priority-10 write deny on the primary and any configured
pre-DNS Cloud Run API policies. Keep the priority-0 forced deny live
until reverse replication is re-attested.
If a PITR canary POST gets no response, restore the
deny, drain in-flight writes, and rerun the exact-name lookup without
retrying the POST.
[Both rollback-window staging drills](../migration/cloud-run-releases.md#timed-staging-pitr-rehearsals)
must show an RPO of at most five minutes and an RTO of at most one hour,
measured until normal Cloud Run traffic resumes, before production cutover.
Do not run `liquibase:rollback` against Cloud SQL or legacy DC production.
For legacy DC production, use a reviewed forward changeset or restore
from backup: changeset 004's rollback truncates the `user` table.
Use the [007 rollback procedure](../../README.md#roll-back-changeset-007)
only for local or disposable databases.
For DC failback,
follow the [failback guidance](../migration/cloud-run-releases.md#dc-failback):
pause CI releases and manual Liquibase executions against Cloud SQL, and
confirm the authenticated synthetic probe's
`GET /app/info` returns HTTP 200 and app-info JSON on both the Cloud Run
main API host and the read-only DC verification host before the freeze.
Before Cloud Run enters maintenance, pass the DC listener, health, and
signed-in IAP read checks while DC MySQL is still read-only. Stop if any
check fails.
Terraform requires `dc_failback.verification_domain` for either DC route.
Recheck the private listener and certificate if they or the hostnames
changed after the read-only preflight. With DC still read-only, set
`dc_failback.route_health = true` and leave `dc_failback.route_api = false`.
Use a separate interactive apply limited to exact `/health` routing
and URL-map tests, with no Cloud Run service or revision change, before
changing maintenance inputs.
Require a healthy public `GET /health` and a matching DC listener log on
the primary and any pre-DNS hostname before fencing. If this check fails
before maintenance or either fence, follow the runbook's health-only rollback.
Its completion probes bypass proxies with `--noproxy '*'` and use
`--resolve` to pin the primary and any configured pre-DNS hostname to the
same Terraform load balancer IP. If DC health passes, start the time-bounded
Cloud Run API and signed-in IAP paging snoozes before applying
`maintenance_mode = true` and `quartz_enabled = false`. Pin that revision,
drain older instances and in-flight work with public health still on DC,
and verify DC replication catches up.
Then fence Cloud SQL workload access, drain sessions, verify the final
replication boundary, and audit the binlog as described in the runbook.
Only after the audit passes, remove the reverse-replication channel and
restore and verify both DC workload accounts' original write grants with
`read_only` still on. Briefly lift `super_read_only` for the DBA's grant
change only, then restore it and recheck the fences and boundary before
reopening DC writes or starting Quartz. Reopen the DC app with
`USER_OWNERSHIP_ENFORCED=true`. Keep the DC verification hostname
read-only. Use [#86's operator check](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
to validate each DC audience against its own live backend ID before routing.
Verify the live read-only deny on the public DC API backend and
verify that only the dedicated IAP principal can reach the temporary
writer backend before setting `dc_failback.route_api = true`.
After verifying that the primary API route serves DC and still denies
writes, run the
[authenticated write canary and cleanup](../migration/cloud-run-releases.md#dc-failback-write-canary)
only through the temporary writer hostname as that principal. After
exact-row cleanup, remove the temporary backend and grants and verify
the route is gone before lifting the public deny in a separate apply.
Keep routine writers paused until those checks pass. Exercise the DC API backend during the
staging rehearsal and immediately after the production API switch. While
`route_api` is on, a separate 5xx alert policy watches DC API traffic. Restore
connector enforcement only once both routes are on DC and post-switch checks
pass. Use a separate database-only apply and verify IAM connector access
after Cloud SQL restarts.
#86 pre-provisions `iap_access_members` access on the production main and DC
API backends before routing changes, not on the separate DC verification
backend. Before DNS cutover, verify every intended caller's grants and
run programmatically authenticated reads on the isolated pre-DNS backend
only as approved programmatic read-probe principals. After DNS cutover, require the load balancer IPv4
as the only A answer from authoritative and client-side DNS, with no
authoritative AAAA answers. A client AAAA passes only if it uses the
NAT64 prefix recorded for that resolver before the freeze and embeds
exactly the load balancer IPv4 per RFC 6052. Any other AAAA blocks the
IAP probe. Before the production freeze, record each DNS64 resolver's
NAT64 prefix and rehearse the DNS checks and signed-in staging read from
a representative IPv6-only DNS64 network, or record "no DNS64 clients".
Once production DNS passes, require a successful primary
Cloud Run IAP read per reader, including ordinary and migrated DC readers.
Migration through `iap_access_members` grants read access, not write
access. After lifting the temporary Cloud Run fence for first cutover,
return from DC, or PITR, require the
[post-fence reader and writer checks](../migration/cloud-run-releases.md#post-fence-reader-and-writer-checks):
a valid disposable write by a migrated reader is denied without a
database change, and an approved writer succeeds through the approved
path. Restore the fence on failure and keep routine writes and CI paused.
From each affected production DNS64 client network, verify the authorized
read over NAT64 with a connected peer matching the validated synthesized AAAA.
Terraform requires both `iap_synthetic_probe_service_account_email` and
`iap_programmatic_client_id` to enable the DC verification hostname.
If a planned failback post-switch check fails, freeze DC writes and end
any active failback snoozes before restoring only the API route with
`dc_failback.route_api = false`. Clear the canary verification flag and
remove the temporary canary route if present. Keep public health on DC
and the Cloud SQL fence in place. Verify HTTP 503 with `{"status":"DRAINED"}` on the restored
signed-in API route and keep writes frozen. On a separate, deliberate
return, restore Cloud SQL access and verify Cloud Run health before setting
`dc_failback.route_health = false`; never move public probes back to a
fenced workload during planned failback rollback. A staging rehearsal must
pass before production failback.
Rehearse [return](https://github.com/COG-GTM/monolith-enterprise-application/blob/7d5618b57a43d298c15fac5728322dd8c6f53443/infra/gcp/README.md#return-traffic-to-cloud-run) in staging. Drain DC Quartz before fencing and recording the final DC boundary. Use a runbook-managed DMS job to apply through that boundary on a fresh Cloud SQL target before promoting it. Reset `cutover_reverse_replication_verified` to true for the promoted return instance only after the rebuilt reverse channel and pre-start Quartz checks pass. The `reverse_replica_retired` input permits normal operation after the window closes, not failback or tagged return. Keep the read-only DC app serving and Cloud Run traffic pinned to
the exact maintenance revision until the zero-traffic revision, with a
revision-level minimum of one instance behind `return-check`, passes
the authenticated in-VPC `/health` and `/app/info` checks, revision-log checks,
and a Quartz check-in within the last 22.5 seconds. The approved `prepare_dc_return` dispatch can
deploy only the existing registry image matching the approved staging
digest, with no rebuild or traffic shift. Once Terraform provisions the job
for that live tag and revision, the separate `verify_dc_return_digest` dispatch
validates the tag mapping and approved image digest, then executes the job
without overrides. #86's fixed verifier uses only authenticated GET requests
to `/health` and `/app/info`; keep its dedicated identity out of IAP, admin,
and writer allowlists. Temporary private `run.app` access requires the public
invoker to be removed first; Terraform requires public health on DC while
tag access is prepared or private. Keep the private tag until the exact API revision has 100%
of Cloud Run traffic. Confirm it is gone before recording the Quartz
checkpoint. Disable the default URL before restoring the public invoker
and routing.
Only operators move 100% after verification. The helper checks the exact
successful job execution directly from the Cloud Run v2 API, live image
digest, and the `return_api_read_only` Cloud Armor read-only deny on
both configured Cloud Run API backends before
the shift. Keep the deny and client write pause through the post-switch
health, IAP, deny, and fresh serving Quartz check-in checks. Within the
rollback window, rebuild DC reverse replication from the consistent return
seed before enabling Cloud Run Quartz or writes. Keep the deny until the DC
app exits and DC executes both marker GTIDs, with exact row checks, zero lag
and no errors. For the [fence evidence](../migration/cloud-run-releases.md#priority-10-log-evidence),
require matching load-balancer logs showing DENY, the expected policy,
priority 10 and `denied_by_security_policy` for a signed project-delete GET
and a signed non-GET/HEAD write on the primary and, if configured for the
return, pre-DNS hostnames. If `predns_hostname` is unset or retired, skip
pre-DNS fence probes and logging changes. PITR probes remain primary-only.
Retire the reverse replica before permanent DC shutdown: clear
`pitr_cloud_run_only` in the same [saved plan that closes the rollback window](../migration/cloud-run-releases.md#retire-the-dc-reverse-replica).
Stop if it changes Cloud Run or the URL map.
Re-pin
maintenance if a check fails. Only operators can delete the maintenance
revision, after the post-tag handoff checks and verified restoration to
100% latest routing.
Normal CI refuses while a maintenance revision serves traffic.

After rollback, traffic stays pinned to the selected revision. Later
configuration-only revisions, such as those created by Terraform applies,
receive no traffic. Run a fixed release so the workflow restores
latest-revision routing after it verifies the release is healthy, or
deliberately restore it once you have verified that the latest revision is
known-good:

```bash
gcloud run services update-traffic "$CLOUD_RUN_SERVICE" --to-latest \
  --project "$GCP_PROJECT_ID" --region "$GCP_REGION"
```

Do not carry a rollback pin into failback or broker credential rotation.
On return, replace any rollback pin with the explicit maintenance pin
above. After cutover or return, use
`cloud-run-promote-return.sh --restore-latest-after-dns VERIFIED_REVISION`
once production DNS and signed-in IAP are verified. It restores latest-revision
routing only when the verified revision is still latest-ready, latest-created
and pinned at 100%.

## Policy exceptions requested

| Rule | Resources | Justification | Expiry |
| --- | --- | --- | --- |
| AWS-only approved services and regions | WIF, Artifact Registry and Cloud Run | Release existing migration workloads without static credentials | Shared ADR 0001 exception; ARB to confirm |

## Open questions

- ARB ticket ID, target projects and residency region, and deployer provisioning.
- Release cadence, artifact retention, owner and escalation rotation.
