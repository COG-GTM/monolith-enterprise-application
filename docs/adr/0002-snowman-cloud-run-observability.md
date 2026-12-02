# ADR 0002: Snowman Cloud Run observability

- **Status:** Proposed
- **Date:** 2026-12-01
- **Ticket:** TASK-8
- **ARB ticket:** TO BE CREATED; use the migration's pending GCP exception
- **Related:** [Migration plan and ADR 0001](https://github.com/COG-GTM/monolith-enterprise-application/pull/85)

## Context

The migration needs to detect SQL-dependent readiness failures and regressions in
Cloud Run request availability and latency. The on-call bot triages incidents
delivered to Slack. GCP Monitoring and Logging resources are outside the AWS-only
approved-infrastructure policy (T5). No GCP project exists; review is offline and
there is no apply or merge before ARB approval.

## Decision

We will use the foundation's existing HTTPS probe and the HTTPS load balancer's
Cloud Run API backend metrics for request SLOs and burn alerts. We will route
incidents to existing approved notification channels and use log-based
counters and a Cloud Monitoring dashboard to assist
triage. When both `iap_programmatic_client_id` and
`iap_synthetic_probe_service_account_email` are configured, a Cloud Monitoring
synthetic monitor also checks a signed-in read through IAP. The Cloud Run
function mints a Google-signed OIDC ID token from the metadata server using its
dedicated same-project runtime identity supplied through the foundation's
`iap_synthetic_probe_service_account_email` input, and the foundation's
`iap_programmatic_client_id` output as the audience. Foundation grants the
identity access only to exact `/app/info` on the main IAP backend and, when DC
verification is configured, on both the DC verification and DC API backends.
Cloud Armor allows only GET and HEAD on that path on the DC verification backend.
The DC API grant is in place before routing moves so the main monitor can
keep checking the main API hostname after failback. Terraform requires
both probe inputs to configure DC verification, which adds a second monitor
using the same source and identity to check the DC hostname without paging.
Both probes fail without minting a token unless DNS resolves their hostname
exclusively to the IAP load balancer's IPv4 address. They connect to that
address using the original TLS and HTTP hostname.
A configured probe account without the programmatic client ID fails validation.
Native uptime-check OIDC cannot specify this audience.

## Alternatives considered

- **Do nothing:** The foundation would have a health probe but no incident policy
  for it, no service error budget, and no Cloud Run latency/error-rate alerting.
- **Add a separate external monitoring vendor:** Duplicates Cloud Run telemetry
  and introduces another integration, data boundary and payment relationship.

## Architecture

```mermaid
C4Container
  title Snowman Cloud Run observability
  System_Ext(slack, "Existing Slack channel", "GCP on-call bot observes alerts")
  System_Boundary(gcp, "Snowman GCP project") {
    Container(edge, "Foundation HTTPS load balancer", "IAP and Cloud Armor", "Exact /health is the only public application path")
    Container(app, "Snowman Cloud Run", "Java", "Returns readiness based on MySQL connectivity")
    Container(metrics, "Cloud Monitoring", "GCP managed", "Uptime, request telemetry, SLOs, policies and dashboard")
    Container(probe, "Signed-in synthetic read", "Cloud Run function", "Keyless service-caller identity")
    Container(logging, "Cloud Logging", "GCP managed", "Structured app logs and retry counters")
  }
  Rel(metrics, edge, "Probes GET /health", "HTTPS, no caller credentials")
  Rel(metrics, probe, "Invokes synthetic monitor", "Google-managed IAM")
  Rel(probe, edge, "Reads GET /app/info", "HTTPS with Google-signed IAP ID token")
  Rel(edge, app, "Proxies app/health traffic", "Serverless NEG; IAP on non-health paths")
  Rel(edge, metrics, "Publishes API backend request counts and latency", "GCP managed telemetry")
  Rel(app, metrics, "Publishes container request metrics for triage", "GCP managed telemetry")
  Rel(app, logging, "Emits structured logs", "Cloud Run stdout")
  Rel(logging, metrics, "Publishes count metrics", "GCP managed telemetry")
  Rel(metrics, slack, "Delivers incident notifications", "HTTPS, existing authorized Slack integration")
```

## Non-functional requirements

- **Availability:** 99.5% non-5xx among requests served by the Cloud Run API
  backend over 30 days. The external readiness probe measures `/health` separately.
- **Latency:** Provisional 95% within 1,000 ms from the proxy's dispatch to the
  last response byte from the Cloud Run API backend over 30 days;
  confirm the threshold with the service owner before ARB.
- **Scope:** Both SLOs and their burn alerts filter on the Cloud Run API
  backend service in the load balancer metrics, not the `/health` backend.
  Rejections before backend dispatch, including Cloud Armor API throttle
  429s, are outside the SLOs and burn alerts. Those 429s are not 5xx and
  do not affect public `/health` uptime, but can fail the signed-in API
  probe. Check Cloud Armor logs and frontend request counts. Cloud Run
  container p95 and per-revision charts remain separate diagnostic signals.
  The signed-in monitor schedules one read per minute. Reads that reach the
  API backend count toward its SLOs and 5xx telemetry; at low traffic they can
  materially shift the observed 5xx fraction and latency distribution.
- **Burn rate:** A PromQL condition per objective and tier evaluates both
  lookback windows together. Availability compares the 5xx fraction to the
  allowed error fraction multiplied by the burn threshold. Latency uses the
  request histogram: the quantile at one minus the allowed slow fraction
  must exceed the latency target in both windows. This estimates violations
  using histogram bucket interpolation.
- **RPO / RTO:** No change to the application/data targets in ADR 0001.
- **Peak load and scaling:** Peak load TBD per ADR 0001; counters and alerts reuse
  managed signals across revisions without adding application instances.

## Security & compliance

Existing log classification, region, encryption, audit settings and access to
Cloud Monitoring and Logging are inherited from the migration. Terraform stores
channel IDs, not credentials. Notifications carry service identifiers and triage
steps, not request bodies or client data. The dedicated probe identity has
backend-scoped IAP grants limited to exact `/app/info` on the main API and,
when configured, the DC verification and DC API backends. The DC API grant
is provisioned before routing moves. Cloud Armor permits only GET and HEAD
on that path; the synthetic sends only `GET /app/info`, without a trailing slash.
The [operator isolation check](../../infra/gcp/README.md#paging-probe-isolation-check)
requires GET and HEAD to return 200 on the normal revision after promotion
and before moving DNS. Before the freeze, pin the primary hostname to the
load balancer IP and require maintenance HTTP 503 with `Retry-After: 60`
for GET and HEAD, `DRAINED` for GET, and no body for HEAD. Correlate those
results with the pinned maintenance revision; they prove admission, not
database readiness. POST and `/app/info/` must be denied, and an IAP-denied
business read must reach neither the app nor the DC listener. On DC, leave
backend request logging disabled: use a successful probe in the TLS
listener log as a positive control, then verify the denied requests are absent
using the IAP denial marker for the read and the live Cloud Armor policy
for POST.
No new public path, log export or retention policy
is introduced. With the probe enabled, the Terraform applying identity needs project Role Administrator
(`roles/iam.roleAdmin`) or equivalent permissions, including
`iam.roles.create` and `iam.roles.get`, to manage the probe's custom build
role. Terraform removes the role when the probe is disabled and assigns a
fresh suffixed role ID on re-enable so the deleted ID need not be reused.
The build account has only log entry creation at project scope; its
Artifact Registry Writer and Storage Object Viewer grants are scoped to the
dedicated probe image repository and probe source bucket, respectively.
A conditional grant also permits reads of only the probe-function objects
in the Google-managed staging bucket created during deployment.
Access to staging Slack and bot
configuration needs confirmation before enabling delivery.

## Cost

Monthly incremental cost is TBD pending staging traffic and current Google Cloud
pricing. Estimate from one existing public probe, the optional signed-in
synthetic function for the main hostname (one run per minute, with an alert),
and, when the signed-in probe and DC verification are both enabled, a second
function for the DC hostname (one run per minute, without an alert). Also
include two SLOs, seven other policies (including the foundation's Cloud Run
API backend 5xx policy), a separate DC API 5xx policy during routed failback,
one dashboard
and three project log-based counters; check pricing for condition evaluation and
time series volume using expected log and request rates. No extra Snowman app instances or log sinks are introduced by observability.
Budget separately for the foundation's Cloud Run baseline: one minimum
instance with CPU always allocated so Quartz can run between requests.

## Operations

The Snowman service owner and on-call rotation are TBD as in ADR 0001. The
[Terraform README](../../infra/gcp/README.md#cloud-run-observability) documents
signals and staging verification using the cloud-ready build's log events. To
pause delivery without changing traffic or the probe, snooze the affected
policies in Cloud Monitoring. If delivery must stop at the channel level,
disable the channel in Cloud Monitoring outside Terraform; this also stops
delivery for other policies that use it. Do not clear `notification_channels`
while production cutover is attested or another control still requires channels.
Once those controls are cleared, reconcile the channel change in Terraform
and review the resulting policy plan.
Close Ticket 8 (observability) in maintenance once the configured staging
probe pages Slack on the expected `GET /app/info` HTTP 503 `DRAINED`.
Do not stage an IAP rejection in maintenance or wait for a successful read
to close Ticket 8. In Ticket 9, first require HTTP 200 from a fresh
primary-host probe after DNS handoff and normal traffic resumes. Then
enable probe paging and stage the IAP rejection page in staging.
If the production rollback window has already closed without a deployed
probe, use the [first-probe bootstrap](../../infra/gcp/README.md#production-paging-preflight)
to deploy it without paging. Verify the first pass, then clear bootstrap
and enable attestation and paging. Keep both enabled during DC failback
and return to Cloud Run. A rollback-window PITR write fence does not
establish handoff; healthy-DC PITR identifies that use explicitly.

For [cutover to Cloud Run](../../infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance),
keep legacy writers, including direct `/user` callers, on the legacy DC
app until the freeze. There is no early writer handoff or early writer
canary gate. The optional DC IAP writer route is only a temporary canary
route after the legacy drain, not a legacy writer destination. Remove it
before capturing the DMS boundary. Before freezing writes, copy the approved
staging digest to the production registry if separate, without retagging.
Verify the same digest resolves in production. Stage that production
reference without traffic, with maintenance on and Quartz off. Verify the Ready
revision, digest and IAP audiences, then pin it for pre-DNS while production
DNS still points to DC. Verify the primary write deny before promotion.
The pre-DNS priority-10 write deny is permanent and independent of
promotion and fence flags. Pre-DNS IAP grants match only the pre-DNS
host and the exact read paths in `predns_read_probe_paths`. During backfill,
bind the dedicated user fixture named by the exact `/user/{id}` path to
the non-admin verifier's validated IAP subject. Before DNS,
run only the approved programmatic reads there; after promotion repeat
them against the normal revision. Browser writers canary after DNS on
the isolated final hostname, from their real origin with unmodified
`Sec-Fetch-Site`. Programmatic write canaries also run after DNS on that
listener using their approved IAP identities and clients. Keep the
public deny active and block cutover until that path is supported and
rehearsed; never canary a write on pre-DNS.
Before changing DNS, require each production employee reader to use
their own credential for a signed `GET /employee/{id}` on the primary
hostname, pinned to the new load balancer IP with `--resolve` and
`--noproxy '*'`. Keep the write deny active. A missing or failed read
blocks cutover; the pre-DNS hostname is for canaries only.
For a browser-only writer inventory, use one approved programmatic verifier
as the sole pre-DNS principal for the maintenance and client-enrichment
reads. Do not grant it app-admin privileges or use it for writes.
Before freezing writes, each writer must also sign off using its own
production identity and existing primary IAP grant for a read-only GET on
the primary hostname pinned to the load balancer IP. Keep the priority-10
write deny active. An authenticated maintenance 503 corroborated by the
revision log proves IAP access only, not route authorization.
Cutover with browser writers is blocked until the separate
[isolated IAP browser listener](../../infra/gcp/README.md#isolated-final-hostname-browser-writer-canaries)
passes staging rehearsal for first cutover and re-cutover. It uses the
final hostname on a separate IP and is closed by default; never publish
that IP in DNS. Keep the public priority-10 fence active while opening
the isolated listener. Ordinary signed-in writes via normal DNS must
receive the matching priority-10 502 and deny log with no database change.
Unapproved users must also be denied by IAP on the isolated listener.
Require approved browser writes from the real origin to succeed with
backend and disposable database evidence. A pre-DNS write, a client-supplied
header or an IP allowlist alone cannot satisfy this gate. Close and verify
the isolated listener before lifting the public deny, after all applicable
canaries and post-DNS checks pass. Browser admins run a
separate final-host delete canary in step 7
from the real origin on the primary hostname. Owner-only browser writers
prove self-delete with a dedicated non-admin identity in isolated staging;
in production require an authorized read and a signed DELETE of a
different disposable row on the final hostname. Require exactly one
unmodified browser-generated `Sec-Fetch-Site: same-origin` header, a
matching load balancer log showing Cloud Run returned the HTTP 403,
and the row still intact.
When retiring the temporary listener, remove
`BROWSER_WRITER_CANARY_IAP_AUDIENCE` from the CI environment and verify it is
absent before resuming CI.

Before the first cutover freeze, require the
[Liquibase executor preflight](../../infra/gcp/README.md#production-liquibase-executor-preflight):
review the post-promotion plan for an available named operator outside CI,
and record their read-only guarded staging rehearsal with the approved digest.
Recheck production impersonation and the stored job guard after provisioning
and before executing the update; keep writes fenced if the check fails.
Cloud SQL schema repairs use the same guarded forward-change flow, not CI
execution or Liquibase rollback. Also require a passing staging
`snowman-liquibase-status` execution with the exact approved Liquibase
digest. Missing or failed evidence or a changed digest blocks the freeze.
After promotion, the cutover operator named in
`liquibase_status_operator_member` runs the fixed status job without
overrides and reads its logs through the status-only view with conditional
`roles/logging.viewAccessor`, not project-wide log access. An approved
principal outside CI uses the dedicated Liquibase executor: check the stored
job against the reviewed baseline, update only the image to the approved
digest, recheck, and execute the checked v2 etag without overrides. CI
publishes the reviewed digest and stops; it cannot act as the Liquibase
runtime, update the job, or execute either job. A separate CI publisher
identity has job-scoped execution get/list access to verify the record,
but no live job read. The executor checks stored job configuration and
checks for unfinished executions; CI does neither.
The executor can read images only from the Snowman Artifact Registry
repository through its repository-scoped Reader grant.
Both jobs pin the entrypoint and arguments in
Terraform. Use the [Liquibase job drift gate](../../infra/gcp/README.md#liquibase-job-drift-gate)
to verify the live job against the reviewed baseline before execution.
The audit-log job-change policy is distinct from API alerts and stays
unsnoozed during maintenance. With
[#92 at `858b88d`](https://github.com/COG-GTM/monolith-enterprise-application/commit/858b88d),
resume binds the execution to the approved publication via
`liquibase_publication_run` (`run-ID/attempt`) and rejects unreviewed
non-image drift, including environment, changelog file, volumes, and
mounts. Both the reviewed task template and execution receipt must contain
integer `maxRetries: 0`; an omitted or nonzero retry limit blocks resume.
This is unproven until a live staging execution confirms the receipt.
Production uses the exact smoke archive and app and Liquibase
digests attested by staging. Smoke uses #90's no-redirect client.
First cutover requires both the primary and permanent pre-DNS write denies.
The operator's Liquibase timeout
is outside the CI rollout budget. The resumed dispatch's elapsed time and
reserve must total strictly less than 1,500 seconds. Reserve 320 seconds for
normal releases or staging bootstrap, and 90 seconds for `first_cutover`.
The Liquibase-only `update_dc_return` does not roll out the app.
To roll back a Cloud SQL schema change, use a reviewed forward changeset
via the guarded update job run by the separate Liquibase executor; CI
publishes the reviewed image by digest only. If data was lost, use the
applicable PITR procedure.
Reserve `liquibase:rollback` for local or disposable databases. For legacy
DC production, use a reviewed forward changeset or restore from backup;
changeset 004's rollback truncates the `user` table.
Keep traffic pinned to the verified maintenance revision and check the
guarded `snowman-liquibase` execution logs for repeatable 008 before
enabling Quartz. Changeset 008 rejects extra unique indexes on the
validated Quartz JobStore tables.
Before freezing writes, verify that both DC MySQL and Cloud SQL have all
13 Quartz JobStore columns from changeset 008 as `bigint` rather than
relying on Liquibase status alone.

Complete the organization-scoped [IAP inheritance preflight](../../infra/gcp/README.md#iap-inheritance-preflight)
before opening any pre-DNS, DC verification, or temporary DC writer host
mapping.

Complete the [API rate-limit preflight](../../infra/gcp/README.md#api-rate-limit-preflight)
before attesting cutover, fencing writes or routing the API to DC. Set
the staging threshold separately from production and include the
read-only DC verification route and its configured probe in the test.
With throttling enabled, verify probe results under representative load
for the full rate-limit interval; the once-a-minute probe can share the
same IP quota with other readers. A throttle 429 fails the read; the
verification monitor remains non-paging.
Record the shared-NAT traffic test showing no
429s for representative callers, and confirm the live policies match the
rehearsed settings. Check the DC API policy with an isolated test source
IP while the API is routed to DC, not on the read-only verification hostname.

Before freezing writes for first cutover or return, complete the
[revision-aware health preflight](../../infra/gcp/README.md#revision-aware-health-preflight)
in staging with the exact approved app image digest. Require `/health` on
the staging Cloud Run revision to return HTTP 200, `status: UP`, and that
revision's name. Missing evidence or a changed digest blocks the freeze
until the check passes for the selected digest. This does not replace the
in-VPC exact-revision check on the production tag.

Before the freeze, announce the first-cutover read outage to affected DC
verification readers and prepare the production DNS change. Submit it as
soon as all required post-promotion gates and programmatic writer canaries pass,
including HTTP 200 with the expected record for each production employee
reader's signed `GET /employee/{id}` on the primary IAP hostname pinned to
the load balancer IP. Require unsigned `GET /client/{id}` on the hardened
DC app to return 401 without expanding the verification route's allowlist.
At the DNS handoff, replace stale A records with the load balancer A
record and remove legacy AAAA records. Before sending IAP credentials to
the DNS-resolved hostname, verify that authoritative DNS and client
resolvers return only the load balancer's IPv4 in A answers. Authoritative
DNS and the managed probes' resolver must return no AAAA answers. Operator
and reader clients may accept only DNS64-synthesized AAAA answers that
encode the same IPv4 per RFC 6052 under the NAT64 prefix recorded for
that resolver before the freeze.
Wait out cached legacy answers and recheck.
Before the freeze, identify DNS64 client networks and record each DNS64
resolver's NAT64 prefix. Rehearse the DNS checks and a signed-in read on the
staging primary from a representative IPv6-only DNS64/NAT64 network, or
record "no DNS64 clients." In production, require the expected authorized
response over NAT64 from each affected DNS64 client network. In both
cases record HTTP 200 and the connected peer address, which must be one
of the validated synthesized AAAA addresses; an IPv4 or proxied response
does not qualify.
End the outage only when the affected readers' signed-in reads pass on the primary Cloud Run API
after DNS moves. The DC verification synthetic can fail in that window
without paging, and its backend is outside the
Cloud Run API SLOs. This does not change alerting for the primary API
or public uptime.

Public uptime pages when more than one checker location fails for 60 seconds
and stays enabled during failback. Production requires on-call
`notification_channels` for attestation, fences and API routing to DC, with
live policy channel attachments and on-call delivery verified before the
write freeze in the [production paging preflight](../../infra/gcp/README.md#production-paging-preflight),
after verifying the approved maintenance revision serves 100% of Cloud
Run traffic. Probe isolation evidence is required only if the probe
identity is configured.
Explicit staging and local
deployments can leave channels empty. The Cloud Run maintenance
revision (PR #89 `edbc402` or later, with Quartz off) serves `/health` while
draining the API. Confirm older revisions and in-flight Quartz jobs have
drained and Liquibase is paused. Cloud Run health can fail after workload
database access is revoked; do not snooze it. Move exact `/health` on the
primary and configured pre-DNS hostnames to the IAP-disabled health backend
serving verified read-only DC before revoking that access on either path,
and before the Cloud Armor outage fence on the forced path. Match the
requests to the DC listener logs. Keep API routing unchanged until DC
Quartz recovery and the signed-in verification reads pass. A green
public probe alone proves neither
the backend nor API readiness.

Before the freeze, verify the paging probe already has the exact `/app/info`
IAP grant on the DC API backend and confirm a fresh passing main-host read.
If a Cloud Run outage forces failback, skip the Cloud Run read and fresh
main-host monitor result and record why; DC preflight still must pass.
If Cloud Run cannot deploy maintenance, use the foundation's
[outage-forced failback fence](../../infra/gcp/README.md#outage-forced-failback-fence).
Target only the Cloud Armor policy instances for `app` and, if enabled,
`predns`. The maintenance snooze still uses the Cloud Monitoring policies
listed below; health and DC API paging stay active.
The Cloud Run API returns HTTP 502 without `Retry-After`; that response
does not prove the database fence. Planned failback uses the named Cloud
Run maintenance revision (HTTP 503 with `Retry-After: 60` once the request
passes IAP on protected paths), not the edge deny. In both paths,
follow the [shared Cloud SQL database fence](../../infra/gcp/README.md#cloud-sql-database-fence-for-both-failback-paths).
The targeted workload IAM revocation requires a configured API throttle.
Keep DC read-only: revoke workload IAM
roles and drain sessions before catching up to the GTID boundary and stopping
the channel without resetting it. Then revoke MySQL grants, recheck that the
workload processlist is empty, and audit the Cloud SQL binlog.
Only audited revoke GTIDs are allowed in the delta. A late commit or
missing audit evidence blocks promotion. Reset the channel only after
the audit passes; recheck the source immediately before making DC writable.
If Cloud SQL is unreachable during forced failback, keep DC read-only,
the API off DC, and any active write fences in place. Recover in GCP
with Cloud SQL HA failover or PITR. Unaudited DC promotion requires an
explicit owner decision and is outside the runbook.
Before production cutover, time both rollback-window PITR paths. On the
healthy-DC path use a restore point behind DC's applied transactions,
and keep DC fenced and read-only. On both paths, measure RTO from the
simulated outage until the primary canaries and `LATEST` handoff pass and
Cloud Run serves normal traffic. Pause and drain other staging writers
before writing the Cloud SQL primary marker and verify there was no later
acknowledged write. Inject the outage immediately after acknowledgment.
Measure RPO from the restore point to that acknowledgment plus the
measured delay to outage injection. For the healthy-DC rehearsal, stop
both DC replication threads, verify no relay work is queued, and keep
the channel stopped from before the final marker through reconciliation.
Verify the marker's GTID is present in the former primary's final boundary
and absent on DC and the restored instance. Recover the exact synthetic
marker from former-primary evidence and verify its identifier and contents
before reseeding. Loss approval is for actual PITR, not the synthetic marker.
Missing evidence, an RPO over five minutes, or an RTO over one hour blocks
cutover.
When the read-only DC listener is healthy, move public health to DC in a
separate untargeted saved plan limited to exact `/health` routing and its URL-map tests.
Pause CI, reject Cloud Run or API route changes, and verify the listener
before changing maintenance inputs.
Set maintenance on and Quartz off in Terraform, then clear both
attestation inputs before adopting the restored Cloud SQL instance.
Activate the maintenance snooze from `maintenance_snooze_policy_names`
before applying the forced deny. Verify the live deny on the Cloud Run API
policies before adoption, even when Cloud Run can roll revisions. Keep the
API off DC. On every PITR path, remove former-primary tags and verify the
revision and scheduler drain before establishing the final commit boundary
and reconciling. Stage the Quartz-on recovery revision only after that
drain is verified, even with no traffic: a tagged revision can start a
minimum instance with CPU allocated and run its scheduler.

On the healthy-DC path, stop the reused adoption procedure once the new
maintenance pin and both workload logins are verified. Use the PITR-specific
edge handoff order below instead of completing the adoption handoff.
Keep public health on DC on this path only until return tag access
is disabled and the public Cloud Run invoker is restored. Verify the DC reverse
channel is stopped and idle before capturing its executed GTIDs. Reconcile
both the DC and former-primary deltas against the final post-drain source
boundary before reseeding. Unreadable transactions count as unknown loss
and require explicit, recorded data-owner approval. Stop with DC untouched
if either delta is unaccounted for. Before rebuilding reverse replication,
install and verify the priority-10 write deny on the primary and any
configured pre-DNS Cloud Run API policies. Keep the priority-0 forced
deny and the maintenance snooze active through rebuild and re-attestation.
At rehearsal, promotion and return, verify reverse replication uses the
exact Cloud SQL certificate hostname and the approved CA PEM's absolute
path and SHA-256, with `SSL_VERIFY_SERVER_CERTIFICATE` enabled.
Verify the rebuilt reverse channel, new GTID boundary, zero lag, both marker GTIDs on
DC, and Quartz before reattesting for that instance. DC failback stays
blocked until then. After re-attestation, remove only the priority-0
deny, leaving the verified write deny in place for normal-mode health,
signed-in reads, and Quartz checks. Run the PITR write canary and cleanup
on the isolated IAP listener using the final primary hostname while the
public priority-10 deny stays live. Close the isolated listener, verify
that following latest still serves the verified revision, and repeat
health, the signed read, and the public deny evidence before lifting the deny.
Before the probe DNS handoff, verify the recovered revision with the
signed primary-host read pinned to the Cloud Run load balancer rather
than requiring the configured main-host monitor to pass over legacy DNS.
If DC cannot serve health, do not move public health to DC or open private
tag access. Follow the
[Cloud Run-only PITR branch](../../infra/gcp/README.md#recover-when-dc-cannot-serve-health).
Stop the shared adoption steps at the verified maintenance pin and
workload logins, without completing the edge handoff. Keep priority 0
live through reconciliation and verification of the pinned recovery
revision.
Start its staging drill with health on DC; when the listener fails, move
health back with an untargeted health-only saved plan and inspect the live URL map.
Move health before the forced deny when possible. If the targeted deny is
already live, complete pending former-primary workload IAM deletions in a
separate apply first, leaving the deny and both routes unchanged.
Keep the API on Cloud Run and use the same snooze. Only after the verified
drain, stage the recovery revision with maintenance off and Quartz on.
Verify primary-host health,
Quartz, and the 100% named pin, live template, approved digest, restored
connector and environment before lifting the forced deny. A signed API
GET still gets 502 until the deny is removed, and the removal plan must
show no Cloud Run changes. Run the primary-host canaries with the
priority-10 write deny still live. DC failback remains unavailable
until DC is repaired and reverse replication is rebuilt and re-attested
against the current instance, outside this branch's RTO.
Before starting DC Quartz, restore the DC app
and Liquibase write grants revoked at cutover and compare `SHOW GRANTS`
with the cutover record.
For return and PITR, use the foundation's
[saved-plan API fence handoff](../../infra/gcp/README.md#hand-off-the-cloud-run-api-fence).
Do not use it in production without passing Cloud Run-only staging
evidence with the forced deny on and reverse-replication attestation
cleared. Record the live non-preview priority-10 `deny(502)` with
the runbook's exact expression (deny non-GET/HEAD and legacy project
deletes on any method) on the primary API policy and on pre-DNS only if
configured for return, before removing priority 0. Verify the rule is
unchanged after removal.
Terraform permits restoring workload IAM under the forced deny only in
maintenance with Quartz off and the SQL-only fence cleared. After
adopting the instance, gate and apply the workload IAM restore plan
first, then apply the dependent connector and revision changes. Verify
the new maintenance pin and both workloads' login access to the adopted
instance only before changing the edge policy. Before removing the forced
deny, verify the live priority-10 write deny alongside it. After removing
the forced deny, require HTTP 502 and matching load-balancer logs for
both a signed project-delete GET and a signed non-GET write. Verify
`DENY`, the expected policy (`snowman` or `snowman-predns`), priority 10,
and `denied_by_security_policy`. During return, collect both logs on the
primary and on pre-DNS only if configured for return. If `predns_hostname`
is unset or retired, skip the pre-DNS probes, temporary logging, and
evidence. For PITR, use the primary hostname only and use the isolated
listener for the write canary even if routine browser writers are absent.
Require HTTP 200 for an ordinary signed GET once the verified
non-maintenance revision is serving. On the healthy-DC
path, a signed GET still returns maintenance HTTP 503 between forced-deny
removal and recovery revision rollout. If the writer canary POST gets no
response, restore the deny, drain in-flight writes, and redo the exact-name
lookup without retrying the POST. Keep the snooze active through this work.
End it after the recovery checks and signed-in reads pass, including a
fresh monitor pass if configured. On abort, end it without waiting for a
passing read; keep the applicable fences in place.
Saved-plan review and live checks, not Terraform,
enforce the order. The fence does not change the replication account.
Rehearse the binlog audit in staging before relying on it in production.
For cutover and return, follow the foundation's pre-freeze MySQL version
and maintenance deny-period gates and verify live versions again after
promotion. The optional Terraform deny period (at most 90 days) protects
the planned rollback window; it does not replace version checks or paging.
While DC is still read-only and before Cloud Run enters maintenance, require
passing private HTTPS listener, direct health, and signed-in IAP read checks
on DC. Stop before the freeze if any check fails. Keep the DC
verification backend read-only and verify that temporary reader access
has been removed before moving API traffic. Run the authenticated write
canary only after verifying the primary API route on DC, through the
primary IAP hostname, and verify cleanup before resuming routine writes.
Do not
expect `GET /app/info` to succeed on either app in maintenance; the
non-paging DC monitor is not a separate
cutover gate. Before the foundation cutover attestation, Cloud Run defaults
to maintenance with Quartz off. A maintenance response is not a passing
first result for the signed-in monitor; require the first pass after the
serving API leaves maintenance. If the configured paging probe will see
the maintenance revision, use the time-boxed snooze without silencing
public uptime or DC API backend 5xx. If production already serves
maintenance before the freeze, activate the cutover snooze for every
policy in `maintenance_snooze_policy_names` before enabling a listed policy
or applying channels to an already enabled listed policy. This requirement is independent of probe
configuration. Prefer creating the policies before the first maintenance
pin while the primary serves normal traffic. If it already serves
startup maintenance and policies are missing, stage only missing
snooze-listed policies disabled with their configured channels (except
the pre-handoff probe). Allow only in-place documentation, display name,
or user label changes to existing policies; preserve channels and enabled
state. Compare the output to the full live policy set,
activate the snooze for that set, and only then enable the staged policies.
Set non-empty on-call `notification_channels` before the first production plan,
including targeted DMS and probe bootstrap, and keep them configured
even with all fences off.
Verify the output against the full set of live snooze-listed policies,
snooze that set before exposing maintenance, and verify live on-call
delivery before freezing writes. For first cutover, leave only the main signed-in probe
policy unattached by leaving `iap_synthetic_probe_paging_enabled` at its
default of `false`:
the check rejects legacy DNS. Once DNS checks and a fresh signed-in
monitor result pass, attest `iap_synthetic_probe_dns_handoff_verified`
and attach the probe channels while the snooze is still active. Persist
both values as `true` in production tfvars after first cutover. Verify
the live policy and its approved channels before the failback freeze and
after the switch, even if an outage prevents a pre-freeze signed-in read. For later upgrades
outside first cutover, confirm both production tfvars settings are still
`true` and verify the live probe policy is enabled with every approved
on-call channel before proceeding. Defer creation of missing snooze-listed
policies until the primary API serves normal traffic.
Outside the startup maintenance bootstrap, keep all alert policies
enabled. Immediately before entering
maintenance, create one time-boxed Cloud
Monitoring snooze per policy for Cloud Run API backend 5xx, all four SLO burn-rate
policies, and the main signed-in probe policy if configured, using the
`maintenance_snooze_policy_names` Terraform
output. After moving public health and then the API routes, require HTTP 200
and valid app-info JSON on a direct signed-in read at the main hostname as
an ordinary API caller, plus a fresh passing result against the primary
hostname now served by DC if the paging monitor is configured. On the
[return to Cloud Run](../../infra/gcp/README.md#return-traffic-to-cloud-run),
if outage-forced, wait for Cloud Run to be able to create revisions and
verify the forced API deny remains live on the primary and any pre-DNS
Cloud Run policies. Then create and verify the Ready
maintenance revision from the approved digest with Quartz off, record
its exact name as `MAINTENANCE_REVISION`, and verify the initial 100%
named pin before staging the return candidate. This pre-freeze pin is
distinct from the new pin on the adopted instance after workload IAM is
restored. If the pre-freeze check fails, stop and leave both
public routes on DC. For either return path, verify before freezing writes
that the live Cloud Run template references
the approved return image. If needed, stage it without shifting traffic,
with Quartz off and both public routes on DC. Require the same image in the
refreshed saved plan; use that plan only as evidence, never apply it.
Keep Cloud Run traffic pinned to maintenance and keep the DC listener
serving public traffic on a read-only, Quartz-disabled instance until the
verified Cloud Run revision is pinned for promotion. The
return procedure verifies the live service invoker policy and inherited
grants at organization scope before opening private tag access. The
probe's Google-managed Cloud Functions service agent is expected only
under the return procedure's same-project identity, role and scope
allowlist. That procedure checks
the tag mapping and image digest separately from the in-VPC job's HTTP
checks. The distinct verifier identity is not in IAP,
admin or writer grants. Its fixed job sends only GET to `/health` and
`/app/info` without execution overrides and requires `/health` to report
the exact expected revision. The DC unsigned-read concurrency limit
does not apply to the Cloud Run verifier. HTTP 503 still fails that
execution; investigate and rerun the same fixed job within the deadline,
leaving routes and fences unchanged. The `--operator-verified` helper
receives the approved verifier digest and the adopted Cloud SQL instance
name from Terraform. Keep shell tracing off during promotion and return
until the verifier receipt has been checked. Neither check replaces
the Quartz check. Drain DC Quartz before fencing DC and capturing the final boundary.
The operator-managed DMS job to a fresh Cloud SQL target must show zero
lag, no errors, full DC GTID containment and destination application
through the fenced binlog position before promotion.
Public uptime and the main-host probe continue checking DC
until the routes move to the verified revision; do not restore the
API route to the maintenance revision during promotion. Keep public health
on DC while tag access is prepared or private. The outage fence
returns HTTP 502 to the main-host probe when that API route points to
fenced Cloud Run, but does not intercept public health. Neither monitor
checks the private tag. After
the verified revision takes 100% of traffic, require fresh public uptime,
a direct signed-in read from each production API caller, and a fresh main-host
probe pass if configured. Keep the temporary API write deny until the
serving DC JVM exits and reverse replication has applied both marker
transactions. Retire that replica before permanent DC shutdown. On success,
end the snooze after the applicable checks pass on the serving API. If
either public route moved to Cloud Run, keep the snooze through rollback
until both read-only DC routes are verified in the live URL map and have
propagated. This applies during the named pin and after `LATEST`. If both
routes still serve DC, end the snooze immediately. Do not wait for passing
signed-in reads on abort. If a read fails, page on-call and escalate. Public
uptime and DC API backend 5xx remain unsnoozed.

If retiring after Cloud Run-only PITR, clear `pitr_cloud_run_only` in
the same saved plan that closes the rollback window and sets
`reverse_replica_retired = true`. Stop if it changes Cloud Run or the URL map.
After the rollback window closes and DC failback resources and migration
controls are cleared, `reverse_replica_retired = true` permits normal API and
Quartz operation without a live reverse channel. The Cloud Run SLOs,
burn alerts, public uptime, and configured main-host paging and maintenance
snooze coverage remain in place. Keep the production API throttle
configured even with all fences off. The DC verification synthetic and DC
API paging policy are no longer needed.
For [PITR after DC retirement](../../infra/gcp/README.md#recover-with-pitr-after-dc-retirement),
leave retirement set and put the priority-10 write deny in place
before adopting the instance. Keep DC routes, failback fences and private
tag access disabled; verify through the primary hostname. After the
former-primary drain, establish its final commit boundary and reconcile
valid post-restore commits or record the data owner's approval of the
loss. Unreadable transactions require explicit, recorded approval for
unknown loss; an unknown boundary requires approval for unbounded loss.
If the former primary is unreachable,
record post-drain metrics and logs and prove no workload connector path
remains in lieu of live Quartz table checks.
If an unattested probe is already deployed, keep bootstrap enabled until a
fresh pass on the pinned recovery revision while the public deny is live.
Clear bootstrap, attest, and enable paging in the deny-lift plan. If the
first probe was never deployed, defer its inputs and bootstrap until normal
service returns.
The probe still requires HTTP 200. Maintenance 503s served by Cloud Run
count against the availability SLO and can fire the Cloud Run API backend
5xx policy outside the snooze. Edge rejections do not reach the backend
and do not count against its SLOs. IAP grants for
ordinary callers exist on both backends before routing changes.
The public uptime matcher deliberately ignores the origin header so either
backend can pass. For manual verification, only the Cloud Run health backend
sets `X-Snowman-Health-Origin: cloud-run`; correlate DC health with the
DC listener logs. Published Cloud Monitoring uptime checker addresses
have a separate quota of 10 requests per minute per source IP on both
backends, rather than the 60-per-minute aggregate quota for other
sources. If uptime receives 429, check the matched rule, deployed
priority, current checker ranges, and use of the shared IP quota. A
non-checker 429 does not imply uptime failed, and health 429s are not
API backend SLO errors.
`dc_failback.route_api` moves the primary and retained API hostnames to DC,
outside the Cloud Run SLOs and burn alerts. Verify the public DC API
denies non-GET/HEAD and legacy project deletes on any method before
switching API routes. When starting or restarting DC, use the verified
`dc_app_iap_audience` list: Cloud Run API, DC verification, and DC API,
in that order, then the temporary DC writer audience when configured.
Use [#86's four-audience check](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
to compare the entries in order with their live backend IDs and confirm
the running DC process uses the same list before routing.
The read-only staging rehearsal has its own API route switch with public
health already on DC. It does not run a write canary, has no canary
backend, and skips DC write grants, the Cloud SQL
fence, reverse-replication changes, DC promotion and DC Quartz. On success
or abort, restore both routes to the verified normal Cloud Run revision,
verify the handoff to `LATEST`, then end the snooze and resume staging CI
and writers. Verify canary-host isolation only for
write-capable failback, then run its writer canary through the temporary
backend using the dedicated IAP principal. Verify
exact-row cleanup and remove that backend before lifting the public deny.
The foundation creates a
separate unsnoozed DC API 5xx policy only while DC serves the API. The paging monitor stays on the
primary hostname, and the non-paging monitor stays on the DC verification
hostname. Both mint tokens for the shared programmatic OAuth client; each
backend sends a distinct IAP assertion audience to the app. The paging probe
does not substitute for an ordinary caller's primary-host IAP check.
Before freezing writes, verify the exact `/app/info` grant and the shared
client registration on all three IAP backends, including the DC API backend
before it serves traffic.
Verify each browser writer from its real application origin with the
browser's `Sec-Fetch-Site` unchanged; a 403 blocks that writer's sign-off.
Headerless CLI canaries verify only programmatic writers.
Configure exact trusted write origins via Terraform `allowed_write_origins`,
which sets `ALLOWED_WRITE_ORIGINS` on Cloud Run revisions. Never set that
environment variable by hand.

Terraform requires `dc_failback.verification_domain` for either DC route.
Before routing changes, verify the private listener's trusted certificate
for that hostname while varying the HTTP Host independently. The
verification backend stays read-only regardless of API routing.
If failback health verification fails before the maintenance pin or fence,
pause CI and drain deploys. Use an untargeted health-only saved plan to
return health to Cloud Run and verify the live URL map. For planned
failback, probe live `/health` on the primary hostname and, whenever
`predns_hostname` is set, on that hostname too. Pin each hostname to the
Terraform load balancer IPv4 with `curl --resolve "HOST:443:LB_IP"` and
bypass proxies with `--noproxy '*'`. Keep
`--connect-timeout 10 --max-time 10` on each request. Require trusted TLS, HTTP 200,
`status: UP`, and exactly one `X-Snowman-Health-Origin: cloud-run` header
on each. If the build reports its revision, confirm it matches a revision
serving traffic in the Cloud Run service's live status. If any required
probe times out or otherwise fails, the rollback is incomplete. Stop failback.
In the write-capable staging drill, pin Quartz-off maintenance, remove old
tags, and verify older revisions have drained. Use a private staging-only
service as the sole Quartz-enabled instance. Record its exact Cloud SQL
fired-trigger row, then use the specified one-shot in-process halt keyed
to that row. The hook is a staging requirement, not implemented here.
Verify the same row on DC before
revoking grants, removing the reverse channel or starting DC Quartz; rerun
the drill if the row is missing or differs. For the second kill,
stop only a DC Quartz instance that is not the TLS listener's upstream.
For cutover, failback, and return, run hardened Jetty and its replacements
on the TLS listener's host with `HTTP_BIND_ADDRESS=127.0.0.1`. Verify
Jetty listens only on loopback and that the TLS listener overwrites
`X-Forwarded-Proto` and `X-Forwarded-Host` with the validated public HTTPS
origin instead of relaying client-supplied values. Repeat these checks
when switching the listener's upstream.
Before the caller backfill, verify each legacy TLS listener entry point
denies an unsigned disposable `DELETE /user/{id}/delete` without forwarding
to Jetty or changing the row or its `iap_subject`. A Jetty response is not
evidence of the listener deny. Keep the block through freeze and rollback
while bindings exist.
Keep queued legacy deletes paused until every required post-DNS check
passes, the write fence is lifted, and routine writes resume. Then drain
them only through each caller's verified IAP replacement, never through
the legacy listener. A caller's successful canary does not release its queue.
Require public `/health` to stay HTTP 200 with `status: UP`. Verify from the
Quartz tables and DC row-based binlog that the surviving peer clears the
exact stranded row without replaying the interrupted scheduled run.
Follow the foundation's
[reverse-replication safeguards](../../infra/gcp/README.md#reverse-replication-to-dc):
the replica verifies the Cloud SQL shared CA chain and the private
`*.sql-psa.goog` hostname, a DBA attests to the verified superuser revoke
before connector enforcement is relaxed, and the saved-plan gate applies
only to allowlisted reverse-replication database work and its IAM
dependencies. Before the production freeze, use the real Google provider
in isolated staging to prove recovery from partial password rotation:
the secret version is created, the SQL user update fails, then a fresh
version and gated plan succeed. Use a separate gated database-only apply
to switch to direct TLS, wait for readiness, and verify connector access
before the replica logs in with the latest secret. Record version numbers
and login evidence, not secret values. Before starting the channel on DC,
require the verified seed GTID set to be a subset of DC's executed set and
enable GTID auto-position with `SOURCE_AUTO_POSITION=1` (or
`MASTER_AUTO_POSITION=1` on MySQL 8.0.17–8.0.22).
The gate blocks replication credential changes while
enforcement is relaxed. Cloud Run and routing changes stay interactive
except for the reviewed untargeted health-only saved plans,
with CI paused until the service and update job's recorded digests and the
status job's intended Terraform digest are verified. Restore
connector enforcement in a separate database-only apply, and verify IAM
connector access after the restart, only after health and API traffic are
verified on DC.

The Cloud SQL on-call's monthly reminder is the control for
[rotating the active shared-CA server certificate](../../infra/gcp/README.md#rotate-the-cloud-sql-shared-ca-server-certificate)
at least 60 days before expiry, outside migration or failback. Cloud SQL's
built-in expiry notices supplement the reminder; there is no native
Cloud Monitoring metric for the active certificate's expiry.

Primary load-balancer request logging starts on its first apply; verify
the required sink exclusions first. The exclusion applies to Snowman
request logs with a non-empty `password`, `password1`, `password2`, or
`password3` query value, including encoded
password keys with encoded hex digits, in
`httpRequest.requestUrl` for any method or in `httpRequest.referer` for GET
and HEAD only, regardless of response status or whether a status is recorded.
This preserves the write audit trail at the accepted risk of retaining a
write's password-bearing Referer unless the request URL also matches. It does not remove
the structured application events on stdout that feed the integration
counters, or affect native backend metrics and probe results.

The rehearsal project's dual-publish counters track each
[#96 at `1a2e07e`](https://github.com/COG-GTM/monolith-enterprise-application/commit/1a2e07e)
`DualPublishUnconfirmed` ERROR and `DualPublishConfirmed` INFO after ActiveMQ
accepts the message. Both loggers stay at their respective levels regardless
of `LOG_LEVEL`. #96 pins gRPC/Netty frame logging at INFO so
`LOG_LEVEL=DEBUG` cannot log Pub/Sub request headers. The counters label
counts by port, not correlation ID. The
on-call alert fires on any unconfirmed count and stays outside maintenance
snoozes; confirmed copies do not page.
The deployed app does not call these messaging ports. Run
`MessagingHarnessITest` where its JVM's structured stdout reaches the
rehearsal project's Cloud Logging. Run the Cloud Run harness job with
`--max-retries=0` so retries cannot resend fixtures. Set
`dual_publish_harness_resource_type` to match those entries. Supply the
exact `dual_publish_harness_job_name` for `cloud_run_job` or numeric
`dual_publish_harness_instance_id` for `gce_instance`. Also set
`dual_publish_harness_location` to the exact Cloud Run region or GCE zone.
Without a configured
harness, Terraform omits the two counters, dashboard chart, and alert.
Restrict rehearsal-project log write access and use the approved harness's
exact `logName` and resource labels. Reject entries unless trusted platform
or audit evidence verifies the authenticated writer as
`dual_publish_harness_service_account_email`. Resource labels and payload
fields do not prove writer identity. The harness writer must differ from
both probe identities when they share a project.
Pass `-Dharness.send=true` for both the positive control and each rehearsal
run. Use `HARNESS_JMS_USERNAME` and `HARNESS_JMS_PASSWORD` for ActiveMQ.
In Bash, read the password with `read -rs HARNESS_JMS_PASSWORD`, never
inline, and scope both variables to the harness invocation. Only the
harness passes them into its broker context; ordinary test contexts
never inherit a broker password from the environment.
Ordinary `mvn test`, `mvn verify`, and `mvn install` skip sending
without that flag even with the harness environment variables set, so
those runs do not count. Pass `PUBSUB_NOTIFICATION_TOPIC` explicitly to
the harness so a blank value is not replaced by a test default.
First, run a positive control through that same harness and log export:
set `MESSAGING_PROVIDER=both` and `PUBSUB_INVOICE_TOPIC` to a nonexistent
topic, and send one invoice harness message with disposable IDs reserved for
the control. Require the deployed counter to
rise by exactly one and record the alert incident. If either check fails,
the rehearsal cannot pass. Restore the valid topic and run with
`MESSAGING_PROVIDER=both` and `HARNESS_JMS_BROKER_URL` configured. Count only
runs that print the rehearsal Google Cloud project as the Pub/Sub target,
both payroll and invoice fixtures, and the topics their consumers subscribe
to. Each consumer's subscription must exist before the harness run and
before any publisher first publishes directly or any bridge first
publishes to its topic. A later subscription does not receive those
earlier messages, and seeking cannot recover them.
Instances that split the work of one JMS queue share one Pub/Sub
subscription; separate subscriptions each receive every message.
Create each subscription with `--expiration-period=never` so it and its
retained messages are not deleted after 31 days of inactivity. For each
consumer, set its subscription's `--message-retention-duration` to at
least the planned gap from its seek bound (the earlier of its JMS read
stop and the first direct publish to its topic, if any) to that consumer's
switch, plus the longest cutover slip. Set retention at creation or before
the first bridge or direct publish, and record creation and settings-change
times and values using audit evidence.
Do not switch if history is missing or retention was ever shorter than
the time elapsed since the seek point. Set `--retain-acked-messages` if harness fixtures,
bridged-message checks, or anything else acknowledges messages before the
switch. Subscription retention defaults to 7 days and can be set up to
31 days. If the planned gap could exceed 31 days, move the switch earlier.
Check each printed topic against the corresponding subscription; a swapped
pair does not count. Exclude emulator, skipped or JMS-only runs. A run
ending in an error does not qualify: in `both` mode the adapter unwraps
and rethrows a wrapped Pub/Sub `OutOfMemoryError` instead of returning
success. Missing confirmations block the gate; fix the failure and
repeat the run. Every harness run sends both fixtures. After a partial
failure, tell the consumer owners which IDs the failed run used and rerun
with both a new disposable `HARNESS_EMPLOYEE_ID` and a new disposable
`HARNESS_CLIENT_ID`; even an unprinted fixture may already have been sent.
Measure from the start of the first qualifying run through the end
of the last. After log ingestion catches up, query raw Cloud Logging entries
by event timestamp within those exact bounds, not metric buckets. Exclude
the control IDs and match every payroll and invoice
message printed by the harness to exactly one `DualPublishConfirmed` entry
in Cloud Logging by port and `correlationId`. Require exercised traffic and
zero unconfirmed entries across every port and harness instance over the
whole recorded window. #85 blocks the production Pub/Sub consumer switch
if either check fails. Zero unconfirmed copies alone could mean the harness
never dual-published, such as when the provider or broker URL is unset.
An unconfirmed copy might still arrive and must not be blindly replayed.
Before switching either consumer, inventory publishers on the deployed
`JMS_PAYROLL_QUEUE` and `JMS_INVOICE_QUEUE` values, not only their defaults.
Use producer connections on every broker serving those queues (DC and any
GCE rehost) and consult the queue owners. Verify each publisher delivers
the same message to the matching Pub/Sub topic, directly or via a
JMS-to-Pub/Sub bridge. A bridge reads its own copy of each send, for
example via an ActiveMQ composite destination that forwards to the live
queue and a separate bridge queue. It must never consume the live payroll
or invoice queue while any JMS consumer still reads it, because they
would compete for messages. For each bridged publisher, the production
consumer must decode a bridged message and match its full body to what the publisher
sent over JMS. Verify that `JMSCorrelationID` becomes `correlationId` and
every publisher-set JMS property is carried as a same-name Pub/Sub
attribute. Missing publisher or parity evidence blocks that queue's switch.
The last JMS consumer starts Pub/Sub consumption only if both conditions
hold: first, every JMS send to the queue is stopped or bridged to the
matching Pub/Sub topic, including Snowman's own `both` dual-publish sends;
second, after the last consumer stops reading JMS and no bridged send
still copies to the live queue, the queue is empty on every serving broker
or each message left on the live queue is republished to the matching
topic. Only a publish after the seek time counts; a pre-stop bridge copy
does not count as bridging the backlog. An earlier empty-queue check does
not count. Keep copying bridged sends to the live queue until
the last consumer stops reading JMS, then stop copying to that queue
before checking the drain. Bridging the backlog does not satisfy the
first condition. Before switching, recheck every broker for new unhandled
messages; repeat the drain and recheck if any appear. No broker serving
these queues retires until every JMS send to these queues has stopped,
including sends that still feed a bridge copy queue. Only after all sends
have stopped, verify that the live queue and every bridge copy queue
are empty on that broker. Check every dead-letter queue holding messages
from these queues, whether `ActiveMQ.DLQ` or a per-queue DLQ. Before
retirement, the queue owner must handle any such messages or republish
them to the matching topic after the consumer's JMS stop, leaving none
in the DLQ.

Before consuming from Pub/Sub, each consumer seeks its
subscription no later than the earlier of its JMS read stop and the first
direct publish to its topic. If there was no direct publish, the JMS read
stop is the bound. The first bridge publish does not set a seek bound:
the bridge reads its own copies of sends and only bridges the unread JMS
backlog after the last JMS consumer stops reading. Before seeking, use
`gcloud pubsub subscriptions describe`
to verify retention reaches back past the seek time,
`retainAckedMessages` is true where required, and the subscription never
expires. If the seek time falls outside
the retained window, do not switch. Consumers must tolerate duplicates.
Each payroll and invoice consumer must pull and decode its harness message
from its own subscription before switching. Match every printed fixture
field, including nested projects and dates, and the `correlationId` message
attribute; require `pristine=true` for payroll. Neither a confirmed publish
nor Snowman's own test decoding satisfies this check.

If post-switch verification fails, freeze DC writes and keep the database
fence in place. End the failback snooze and confirm paging has resumed
before applying the route rollback. Set `dc_failback.route_api = false` to
restore the API to Cloud Run, clear the canary verification flag, and
remove the temporary canary route. Keep public health on DC on either path.
The API returns the
maintenance response on the planned path or HTTP 502 on the forced path;
leave the applicable fence active. The DC caller grants can
remain for future failback.
For the return to Cloud Run, confirm the old DC scheduler-enabled JVM and any
in-flight Quartz work have stopped before starting Cloud Run with Quartz
enabled. Keep the Quartz-disabled DC app available for rollback until the
restored Cloud Run routes and post-switch checks pass.
If the return rolls back to DC, restore both routes in the same
interactive apply that sets `dc_failback.api_read_only = true` and
clears `dc_failback.write_canary_verified`.

## Policy exceptions requested

ARB risk: Pub/Sub's gRPC library bundles Netty 4.2.17, affected by CVE-2026-93492; #96 uses Google Cloud BOM 26.94.0 and cannot pin bundled Netty independently. Exposure requires a hostile Pub/Sub peer, and no HTTP route calls the publishers.

| Rule | Resources | Justification | Expiry |
| --- | --- | --- | --- |
| Approved infrastructure is AWS-only | GCP Cloud Monitoring, Cloud Logging, and the signed-in synthetic monitor's Cloud Run function, build, storage and IAP grant | Use native telemetry and the existing migration/on-call integration | As determined by ARB for the migration exception |
