# Cloud Run release setup

No Google Cloud project or Workload Identity Federation (WIF) provider exists
yet. Leave the repository variable `ENABLE_GCP_DEPLOY` unset until staging is
ready. The organization’s GCP exception to its AWS-only policy must be approved
before merging or deploying this migration (ADR 0001 in [#85](https://github.com/COG-GTM/monolith-enterprise-application/pull/85)).

## GitHub and GCP configuration

Use curl 7.82.0 or later for the deploy workflow and linked GCP runbooks:
the workflow uses `--json`, and the runbooks also use `--fail-with-body`.

Create `staging` and `production` GitHub environments restricted to the
`master` branch. Configure required reviewers on `production` and prevent
   self-review before enabling releases. Do not run a production release until
the ticket 9 database cutover prerequisites have been met.
Approve within the tested image artifact's 30-day retention window; after
expiry, start a new full release run from `master`.

Set these variables separately in each GitHub environment. Use separate
projects and deployer identities so staging cannot release to production.

| Variable | Value |
| --- | --- |
| `GCP_PROJECT_ID`, `GCP_REGION` | Terraform `project_id` and `region` (defaults to `us-central1`). |
| `GCP_WIF_PROVIDER` | Ticket 0 provider resource name: `projects/PROJECT_NUMBER/locations/global/workloadIdentityPools/POOL/providers/PROVIDER`. |
| `GCP_DEPLOY_SERVICE_ACCOUNT` | Ticket 0 deployer service account email, the same email passed to #86's `ci_deploy_service_account_email` input. Do not use the runtime account. |
| `GCP_LIQUIBASE_PUBLISHER_WIF_PROVIDER`, `GCP_LIQUIBASE_PUBLISHER_SERVICE_ACCOUNT` | Independent WIF provider and existing service account for the Liquibase execution reader, matching Terraform's `ci_liquibase_publisher_service_account_email`. Used only on resume. Do not use the deployer, executor, or runtime account. |
| `BROWSER_WRITER_CANARY_IAP_AUDIENCE` | Optional exact numeric audience from Terraform's `browser_writer_canary_endpoint`. Set when the audience is installed on the service. CI checks the live IAP backend; Terraform alone configures the revision. See [isolated browser canary backend retirement](#retire-the-isolated-browser-canary-backend). |
| `PROGRAMMATIC_WRITER_CANARY_BACKEND`, `PROGRAMMATIC_WRITER_CANARY_IAP_AUDIENCE` | Optional pair, reserved for the protected target environment. Leave both unset until #86 exposes an approved dedicated backend and its exact `/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID` assertion audience. CI checks the Terraform-managed service template and the named live IAP-enabled backend using a reader grant scoped to that backend. These values do not authorize writer canaries. |
| `ARTIFACT_REGISTRY_REPOSITORY` | [#86](https://github.com/COG-GTM/monolith-enterprise-application/pull/86) output `artifact_registry_repository`: `REGION-docker.pkg.dev/PROJECT/snowman`. |
| `CLOUD_RUN_SERVICE` | Output `cloud_run_service` (`snowman`). |
| `LIQUIBASE_JOB` | #86's `liquibase_job` output (`snowman-liquibase` after enabling the job; `null` while disabled). |
| `LIQUIBASE_GUARD_STAGING_VERIFIED` | Leave unset in both protected environments until the Liquibase drift guard passes in staging. Record `true` only after reviewing the staging evidence. Missing or any other value blocks the Liquibase step. |
| `LIQUIBASE_REVIEWED_JOB_JSON` | In each protected target environment, store the reviewed full Cloud Run v2 update-job JSON as one compact line. Capture it after a no-drift Terraform plan with deployments paused; the deploy identity must not be able to change it. Omit password env entries for IAM authentication; any password entry must be a Secret Manager reference, never a literal. Re-review after intentional configuration changes; never populate it from a live job during release. |
| `CLOUD_SQL_INSTANCE_NAME` | #86's `cloud_sql_instance_name` output for the active database. Update it when adopting a promoted instance; CI checks the live app and reviewed Liquibase connector targets and workload IAM database usernames. The executor checks the live job against that reviewed baseline. |
| `APPROVED_LIQUIBASE_DIGEST` | Required in `production` for first cutover and normal releases, and in either target environment for `update_dc_return`. Use the verified staging resume summary for the exact commit for first cutover or a normal release. For return update, use the approved Liquibase digest already in the target registry and checked by the operator's fixed status job. Use `sha256:` followed by 64 lowercase hexadecimal digits. |
| `APPROVED_RETURN_APP_DIGEST` | Required in either target environment for `update_dc_return`, `prepare_dc_return`, and `verify_dc_return_digest`. The approver records the app digest from passing staging health evidence, not from a new build or the dispatch input. The live service template must already use that digest. |
| `APPROVED_RETURN_VERIFIER_DIGEST` | Required in the protected target environment for `verify_dc_return_digest`. Set the approved digest portion of #86's `return_verification_image` (`sha256:` plus 64 lowercase hexadecimal digits), not the app digest and not a value copied from a live execution. |
| `CLOUD_RUN_CUTOVER_COMPLETE` | Production only. Leave it unset until the first cutover passes the reverse-replication, Quartz and routing checks below. Record sign-off as `true` in the protected `production` environment, not at repository or organization scope. Ordinary production releases and DC return are blocked before sign-off. |
| `CLOUD_RUN_CUTOVER_DRAIN_VERIFIED` | Production only. Set to the exact pinned maintenance revision after operators verify that all unsafe revisions were deleted and their instances stopped. Clear before a new promotion or whenever the revision inventory becomes unverified. |
| `CLOUD_RUN_RETURN_IAM_VERIFIED` | Required in either target environment for `prepare_dc_return` and `verify_dc_return_digest`. Record `PROJECT_ID/REGION/SERVICE` only after verifying direct and inherited invocation access for the private tag. |
| `HEALTH_HOST` | For production, use Terraform's `predns_hostname` before DNS cutover. Switch to Terraform's `domain` only after verifying primary DNS points to the production load balancer. Both need working DNS and valid TLS. Exact `/health` is public on these hosts; `additional_certificate_domains` aliases route it to IAP. Before Liquibase, the probe must reach Cloud Run. |

Required protected variables by target and mode (in addition to the audit
secret below). Every mode that runs Liquibase also requires
`LIQUIBASE_GUARD_STAGING_VERIFIED=true` and `LIQUIBASE_REVIEWED_JOB_JSON`:

| Mode | `staging` | `production` |
| --- | --- | --- |
| Normal release | None | `APPROVED_LIQUIBASE_DIGEST`, `CLOUD_RUN_CUTOVER_COMPLETE` |
| `staging_bootstrap` | Liquibase guard settings above and `CLOUD_SQL_INSTANCE_NAME` in the protected staging environment; no digest approval variables | Not supported |
| `first_cutover` | Normal staging release runs first | `APPROVED_LIQUIBASE_DIGEST`, `CLOUD_RUN_CUTOVER_DRAIN_VERIFIED` |
| `update_dc_return` | `APPROVED_LIQUIBASE_DIGEST`, `APPROVED_RETURN_APP_DIGEST` | Same, plus `CLOUD_RUN_CUTOVER_COMPLETE` |
| `prepare_dc_return` | `APPROVED_RETURN_APP_DIGEST`, `CLOUD_RUN_RETURN_IAM_VERIFIED` | Same, plus `CLOUD_RUN_CUTOVER_COMPLETE` |
| `verify_dc_return_digest` | `APPROVED_RETURN_APP_DIGEST`, `APPROVED_RETURN_VERIFIER_DIGEST`, `CLOUD_RUN_RETURN_IAM_VERIFIED` | Same, plus `CLOUD_RUN_CUTOVER_COMPLETE` |

Reserve `LIQUIBASE_GUARD_STAGING_VERIFIED`, `LIQUIBASE_REVIEWED_JOB_JSON`,
`APPROVED_LIQUIBASE_DIGEST`, `APPROVED_RETURN_APP_DIGEST`, `APPROVED_RETURN_VERIFIER_DIGEST`, `CLOUD_RUN_CUTOVER_COMPLETE`,
`CLOUD_RUN_CUTOVER_DRAIN_VERIFIED`, and `CLOUD_RUN_RETURN_IAM_VERIFIED` for
environment scope. In each protected GitHub environment (`staging` and
`production`), set `VARIABLE_SCOPE_AUDIT_TOKEN` to an expiring fine-grained
token restricted to this repository with **Variables: read** and
**Environments: read**. Do not set a
repository or organization secret by that name. Have a designated owner
rotate each environment's secret before expiry and revoke the old token.
The standard workflow token cannot request the Variables permission.
Update existing audit tokens to include Environments read before releasing.

When Terraform overrides `cloud_run_bootstrap_image`, set
`CLOUD_RUN_BOOTSTRAP_IMAGE` to that exact digest-pinned image in the
corresponding protected GitHub environment. Leave it unset for #86's
default. CI checks this optional setting's format and rejects it at
repository or organization scope. This is not a first-cutover health
alternative.

Before authenticating to GCP, both environments list all pages of the repository
variables and [organization variables available to this repository](https://docs.github.com/en/rest/actions/variables#list-repository-organization-variables).
GitHub documents repository **Variables: read** for both repository
endpoints. The separate organization-wide endpoint requires organization
**Variables: read** and is not used. A successful list without the reserved
names means they are absent at that scope. A collision, missing token, or
incomplete response blocks the deployment. Neither list documents HTTP 404 as
an empty scope, and GitHub can return 404 when a token lacks access, so
an HTTP 404 also blocks the deployment. The audit
then lists the target environment's variables and fetches protected values
individually from that environment's API, rather than using queued
workflow values. Staging bootstrap looks up the Liquibase guard settings
and optional placeholder, not the digest approval values. Missing required values, or unreadable values listed
in the environment, block deployment. Optional values can be absent
only when the environment inventory succeeds.
The scope audit
does not see organization variables that are not shared with this repository,
lock variable settings after the check, or enforce an org-wide policy.
Operators must keep the reserved names out of broader scopes, restrict who
can change variables and secrets, and avoid scope changes during a release.

Set backend URLs in Terraform, not in GitHub. [#86](https://github.com/COG-GTM/monolith-enterprise-application/pull/86)
requires `client_system_projects_url` at deployment. Use an HTTPS endpoint
with a literal `{clientId}` in the path or query. HTTP is accepted only on
loopback and is not supported for the DC rollout. Before pushing images or
running migrations, normal releases (including first cutover) and
`staging_bootstrap` validate the service URL using the build they deploy.
`prepare_dc_return` uses the approved return app digest's validator.
`verify_dc_return_digest` and the Liquibase-only `update_dc_return` do
not change the app service or validate its URL. The workflow never
rewrites the URL. Terraform also requires
`jms_broker_url` (a single endpoint or fixed failover list; every remote
endpoint must use `ssl://`). The runtime must trust the remote certificates.
Before allowing HA VPN broker access, verify every DC broker runs ActiveMQ
Classic 5.19.11+ in 5.x or 6.3.2+ in 6.x and set `dc_vpn.broker_version` to
the oldest verified version. Terraform validates the declared version;
the deploy workflow does not probe the brokers.
The workflow rejects missing or blank broker URLs, URI userinfo, and
`jms.userName` or `jms.password` query keys, including percent-encoded forms.
Terraform also rejects any `@` and percent-encoded parameter names.
It pins `CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS=4` and
`REQUEST_BODY_READ_TIMEOUT_MS=10000`; CI does not set them.
Supply broker credentials only
through the pinned Secret Manager references for `JMS_USERNAME` and `JMS_PASSWORD`.

Terraform sets `IAP_AUDIENCE` from `iap_audience` for the main
`snowman` backend and appends `predns_iap_audience` when the dedicated
`snowman-predns` backend is enabled. Both are numeric JWT audience paths
(`/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID`), not
the OAuth client ID. Before pushing images or migrating, CI requires the
service template's audience to match the live main backend. If the
template declares a second distinct audience, CI verifies it against
the live `snowman-predns` backend. First production cutover requires both
even if the template omits the second. CI requires IAP to be enabled on
both described backends.
[#86's `snowmanCiBackendReader`](https://github.com/COG-GTM/monolith-enterprise-application/blob/608fc8bb5b5f902ea68cc38faa6d9e0c1bad0fec/infra/gcp/identity.tf)
grants `compute.backendServices.get` only on `snowman` and, when configured,
`snowman-predns` and the isolated `snowman-browser-canary` backend. The
canary audience is distinct and checked against the live backend ID only
when the protected audience variable is set. CI checks the primary and
pre-DNS priority-10 policies in the fenced cutover and return modes, when
#86 grants the temporary policy-read permission. Outside those modes, the
permanent pre-DNS rule still applies; verify it and the path-scoped IAP
grants as an operator. CI does not read IAP grants. When retiring the
pre-DNS backend, remove its audience from the template through Terraform.

Before the foundation's first apply enables full primary LB request
logging, install the password-query exclusions on every sink that may
retain these entries. Before first apply, verify the [README's logging gate](../../README.md#password-query-log-exclusion)
for both load-balancer and Cloud Run request entries, including no-status
entries and the `password`, `password1`, `password2`, and `password3` keys
decoded by either application decoding pass. Bare or
empty password keys remain logged. The exclusion applies to the request
URL at every method and to the Referer only for GET and HEAD. Accepted
risk: a caller-set Referer that matches the exclusion can suppress a
read request log.

Set `USER_OWNERSHIP_ENFORCED=true` on hardened DC.
[#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/blob/adbf46f/infra/gcp/run.tf)
sets `USER_OWNERSHIP_ENFORCED=true` on Cloud Run in both normal and
maintenance modes, with no input that disables it. CI accepts an unset value (the
app's enabled default) or an explicit `true` and rejects other values.
Normal releases do not set or clear it.

Terraform supplies the Cloud SQL connector URL for both the app (`JDBC_URL`)
and the Liquibase job (`LIQUIBASE_COMMAND_URL`). Do not embed credentials in
either URL. Use `JDBC_USERNAME` and `JDBC_PASSWORD` for the app, and
`LIQUIBASE_COMMAND_USERNAME` and `LIQUIBASE_COMMAND_PASSWORD` for the job.
With Cloud SQL IAM authentication, Terraform sets the app password to an empty
string and leaves the Liquibase job password unset. For either URL, preflight
requires `socketFactory=com.google.cloud.sql.mysql.SocketFactory` and
`enableIamAuth=true` unless the live configuration contains a nonempty
literal password. The checks do not fetch secret-backed password values.
With `register_iam_db_users = true`, #86's `google_sql_user.runtime["app"]`
and `google_sql_user.runtime["liquibase"]` register both runtime accounts as
Cloud SQL IAM database users. Terraform registers them during staging bootstrap;
on the [DMS path](https://github.com/COG-GTM/monolith-enterprise-application/blob/9c3de7ee058f6c442f2084906ff295f8140c3cee/infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance),
keep registration disabled until after promotion. A DB administrator must
apply and verify the app's runtime DML and the job's Liquibase grants on the
target database before any Liquibase run. Verify #86's
`cloudsql_iam_authentication` flag is enabled on the instance.
The connector URL is exempt from the direct MySQL TLS startup rule because
the connector supplies TLS and server authentication. For direct non-loopback
MySQL outside this Cloud Run pipeline, set `sslMode=VERIFY_IDENTITY`
and configure Connector/J to trust the database CA.

Pause CI releases and manual Liquibase executions before changing Cloud SQL
client-certificate mode. Entering or leaving that mode restarts Cloud SQL.
Use [#86's database-only maintenance apply](https://github.com/COG-GTM/monolith-enterprise-application/blob/9c3de7ee058f6c442f2084906ff295f8140c3cee/infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance);
do not bundle it with bootstrap, a release, digest reconciliation, or a
routing apply. Wait for Cloud SQL to recover and verify an IAM-authenticated
connector connection before proceeding. Keep releases paused if a cutover or
failback is still in progress.

Use refreshed saved plans for targeted reverse-replication database work,
including recovery and its Cloud SQL IAM dependencies, the
[outage-forced API fence](#dc-failback), the failed pre-maintenance DC
health rollback, the two rollback-window PITR
health-only handoffs [to DC](#pitr-during-the-rollback-window) and
[back to Cloud Run](#recover-when-dc-cannot-serve-health), and the
[return API fence handoff](#hand-off-the-cloud-run-api-fence). Other Cloud
Run or routing changes require interactive Terraform applies. Review
health-only saved plans without `-target`; compare the entire URL map
before and after. Only exact `/health` rules and their URL-map test entries
may change. The mocked PITR health plan test compares the whole URL map
and allows only those entries to move from DC to Cloud Run on the primary
and pre-DNS hostnames; even an API default backend change fails. For targeted
reverse-replication database work, before planning,
pause CI deploys, wait for in-flight deploys to finish, and record the live
Cloud Run service and Liquibase job image digests, or that either workload
does not yet exist. Review the database saved plan and run #86's
`reverse-replication-plan.jq` gate, which rejects changes to any resource
address or type outside its explicit allowlist. Apply only the checked file.
Keep CI paused until the [digest checks below](#verify-digests-after-a-database-only-apply)
pass.

Ticket 0 creates each CI deploy service account and binds
`roles/iam.workloadIdentityUser` to its corresponding GitHub identity. Restrict the provider and
binding to this repository (prefer immutable repository/owner IDs),
`refs/heads/master` and the corresponding GitHub environment.

With `ci_deploy_service_account_email` set,
[#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/pull/86)
creates these bindings for the ticket 0 account rather than requiring manual grants:

- `google_cloud_run_v2_service_iam_member.app_ci` grants `snowmanCiAppDeployer`
  on the Snowman service: `run.services.get`, `run.services.update`,
  `run.revisions.get`, and `run.operations.get`.
- `google_service_account_iam_member.app_ci` grants Service Account User
  (`roles/iam.serviceAccountUser`) on the app runtime account for
  `iam.serviceAccounts.actAs`.

When Liquibase is enabled, set the separate publisher service account input:

- The execution-reader role grants only
  `run.executions.get` and `run.executions.list` on the two Liquibase jobs.
  Verify effective IAM, including inherited and group grants: CI may publish
  to Artifact Registry and read, but may not update or run either job, use
  overrides, act as the Liquibase runtime account, or impersonate the executor.
  Only the executor gets the release-time update grant (on the update job)
  and `actAs` on the Liquibase runtime account. Update permission is not
  field-scoped; the executor guard and Terraform drift alert are separate controls.
  The executor can read images from the Snowman Artifact Registry repository.
  CI's execution-only access cannot detect a job edit made after execution;
  keep job edits paused between the guarded update and resume.
  The foundation defaults `liquibase_task_timeout_seconds` to 1,080 seconds
  for both the update and status jobs, configurable up to 1,180 seconds.

Before setting `LIQUIBASE_GUARD_STAGING_VERIFIED`, follow the
[#86 drift-gate procedure](../../infra/gcp/README.md#liquibase-job-drift-gate)
in staging. With CI paused, record the reviewed Terraform baseline, successful
guard checks before and after an approved image-only update, and delivery
of the drift alert. Leave the gate unset if any evidence is missing.
  CI checks the reviewed single-task, no-retry update baseline before
  recording publication and again on resume; it never reads the live job.
  Resume requires the exact execution's environment to match the reviewed
  baseline, including the JDBC URL and Cloud SQL instance, the changelog
  file, and any secret reference metadata (not the secret contents).
  Normal releases and staging
  bootstrap reserve 90 seconds for rollout operations plus up to 230
  seconds for the health probe (12 ten-second requests and 11 ten-second
  waits). The operator runs Liquibase outside CI, so neither publication nor
  resume subtracts the configured Liquibase task timeout from the 1,500-second
  CI job budget. The Terraform maximum of 1,180 seconds is not, by itself,
  a reason for CI to reject a release.
  CI checks the reserve before updating the service, since a
  no-traffic update can pin the previously serving revision. It also
  rechecks before moving traffic: if the update used up the reserve, CI
  leaves the candidate at zero traffic and operators must check the prior
  revision's traffic pin. First cutover does not run that health probe
  and keeps the 90-second rollout margin. The Liquibase-only DC return
  does not roll out the app.
Before pushing images, the read-only preflight checks those service grants
and verifies `iam.serviceAccounts.actAs`
only on the Snowman app runtime account.

#86's `google_artifact_registry_repository_iam_member.ci_writer` grants
`roles/artifactregistry.writer` to `ci_deploy_service_account_email` on the
Snowman image repository, not at the project level. The preflight checks
`artifactregistry.repositories.uploadArtifacts` on that repository before CI
pushes either release image.
Do not issue service-account keys or grant the deployer permission
to change IAM bindings. The workflow does not change ingress. Before
enabling CI, have the policy administrator verify effective
`run.allowedIngress` permits only `internal-and-cloud-load-balancing`.
Prefer a centrally managed policy. Set `manage_cloud_run_ingress_policy = true`
only with the policy owner's approval; it changes the project policy for
all Cloud Run services. Do not grant organization policy access to CI.

Before the first foundation apply, have the project IAM owner inspect
the live project audit configuration for Cloud SQL and Secret Manager.
Preserve existing service-specific exemptions in
[`audit_log_exempted_members`](https://github.com/COG-GTM/monolith-enterprise-application/blob/d7c7040a2ce4bc63ceb9bd38908202183ac3c44b/infra/gcp/README.md#before-a-future-staging-deployment),
keyed by service and log type. The default is empty; stop if the live
policy cannot be read or the plan would drop an existing exemption. Do
not copy inherited or `allServices` exemptions into this input.

### Per-caller capacity gate

Staging and production must both set positive per-caller caps. Zero is
for disposable Compose capacity smoke only; omitting either variable
also disables its cap. Set both through #86's Terraform, not by editing
the Cloud Run revision.

- Set `CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER` from 1 through
  `min(CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS, 8) - 1` (1–3 by
  default). The same value caps a subject's active enrichments and its
  shared-enrichment waiters separately.
- Set `CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` from 1 through
  `min(JDBC_MAXIMUM_POOL_SIZE, 16) - 1` (1–9 by default). Running and queued
  lookups both count against the subject's cap, but do not add the four
  shared queue slots to its allowed maximum.

Before freezing writes, identify the serving revision from live traffic
in each environment and use `gcloud run revisions describe` to record
both caps and the shared limits. Block cutover until #86's Cloud Run
service sets both variables and the live values are present and in range.
Recheck the values on any replacement revision before shifting traffic.
Where concurrent requests can be controlled on one isolated staging
instance, fill each cap, verify the next request from the same signed
subject gets 503, verify another approved subject can use the remaining
shared capacity, and verify recovery after release. Record the results
or why the probe was not feasible. Do not load-test production.

### API rate-limit preflight

[#86's Terraform runbook](../../infra/gcp/README.md#api-rate-limit-preflight)
defines `api_rate_limit = { count = COUNT, interval_sec = INTERVAL_SECONDS }`,
off by default. Rehearse representative peaks, bursts and retries in
staging, counting callers behind a shared NAT or proxy together. Require
no HTTP 429s at expected traffic and record the combined peak, headroom,
chosen threshold and staging result.
Configure a separate `api_rate_limit` in staging tfvars and first apply it
without attesting, fencing, or routing to DC. The configured threshold and
shared-NAT no-429 evidence are prerequisites for any staging apply that
attests cutover readiness, applies a cutover, failback or return fence, or
routes the API to DC.
Keep `api_rate_limit` configured in production after retiring reverse
replication, even with every fence off. Terraform rejects retirement in
production without the threshold.

Before freezing production writes, apply the rehearsed threshold separately
and verify the live priority-2000 source-IP throttle on the primary, pre-DNS,
DC failback API, DC verification and temporary DC writer policies wherever provisioned. Require
the rehearsed count and interval and no preview mode. Collect evidence of
HTTP 429 above the threshold on an unfenced backend (in staging, a routed
rehearsal, or before applying the forced-return fence). Fenced requests
return HTTP 502 before reaching the throttle and cannot supply that
evidence. For the DC API, verify 429 during a routed staging failback or
immediately after switching the API to DC, with routine writers still
paused; the read-only verification host uses a different policy. For
post-switch evidence record the test source IP, request count and interval,
and HTTP results below (success) and above (429) the threshold before
resuming writers. DC API backend logging stays off; logs are not required
as evidence. Permitted DC verification reads and the configured synthetic
probe share that backend's optional per-source-IP throttle. Missing
staging evidence or a missing or different live rule blocks the freeze.
Terraform rejects `cutover_reverse_replication_verified`,
`cutover_api_read_only`, the failback fences, `return_api_read_only`, and
`dc_failback.route_api` without a threshold; it cannot verify the staging
evidence or prevent a manual freeze. A 429 is retryable by the release health
probes, never evidence of health.

### Liquibase publication and resume

Keep other releases, job executions, and Terraform changes paused from
publication through resume. GitHub's per-environment concurrency covers a
dispatch, not the gap between dispatches. Publish in the protected target
environment without resume inputs. CI pushes the images to Artifact Registry
and records the environment, digest, publication time, run ID and attempt
after validating the reviewed job baseline, not the live job or execution
list. For a DC return update it confirms the approved image is already in
the registry instead of pushing it again.
It stops before updating or starting the job, changing the app or moving traffic.

After successful publication, a named operator in
`liquibase_executor_impersonators` uses a reviewed checkout and the approved
baseline stored independently of CI:

```sh
bash scripts/cloud-run-execute-liquibase.sh "$PROJECT_ID" "$PROJECT_NUMBER" \
  "$REGION" snowman-liquibase "$REVIEWED_IMAGE_BY_DIGEST" "$REVIEWED_JOB_JSON"
```

The helper impersonates `snowman-liquibase-executor@$PROJECT_ID.iam.gserviceaccount.com`,
lists executions to reject unfinished ones, and checks the live job against
the reviewed baseline before setting only the update job image to the
recorded digest. It reads fresh v2 job JSON, runs
`infra/gcp/liquibase-job.jq` with the reviewed digest, submits only the
checked etag (no overrides), and polls the exact operation. Treat a drift,
etag or polling failure as a stop; do not retry an unverified execution.
The separately scoped status operator may use the
[foundation status procedure](../../infra/gcp/README.md#liquibase-job-drift-gate).

From the same master commit, dispatch again in the same target and mode with
`liquibase_publication_run` in `run-ID/attempt` form as printed in the successful
publication attempt's summary, and the full `liquibase_execution` resource
name printed by the executor. For production app releases use the same
`staging_release_run` in both dispatches. On the exact master commit, CI uses the
selected successful publication attempt and the first successful attempt of
the selected staging health run. A rerun cannot replace either artifact.
The staging record binds both image digests to the exact smoke-tested image
archive so production downloads that archive, even if staging smoke is rerun.
If that attempt's artifact is missing or expired, start a new dispatch.
CI checks the release mode, validates the reviewed
baseline, and verifies that the exact execution was created after publication,
succeeded with the approved digest and pinned update command and arguments,
matches the reviewed volumes and non-image container settings, and is still
the update job's latest. The operator's executor checks the live job
before and after the image-only update, then runs by the checked etag. CI has
execution reads only and cannot check for post-execution job edits; keep job
edits paused until resume completes. An execution can use either the project ID
or the corresponding project number. Do not proceed unless resume succeeds.

## First rollout and ongoing releases

1. Follow the first staging rollout sequence in [#86's Terraform README at `0664981`](https://github.com/COG-GTM/monolith-enterprise-application/blob/0664981ff3dd1e67f69a6b6391d43cbf9e4f44e8/infra/gcp/README.md#first-staging-rollout-after-arb-approval).
   Enable `monitoring.googleapis.com` before the targeted IAP bootstrap plan
   or the first full plan if it is not already enabled. See the
   [foundation prerequisites](https://github.com/COG-GTM/monolith-enterprise-application/blob/0664981ff3dd1e67f69a6b6391d43cbf9e4f44e8/infra/gcp/README.md#before-a-future-staging-deployment).
   Each workload subnet in `subnet_cidrs` must be `/26` or larger and entirely
   within a Direct VPC egress IPv4 range: RFC 1918, RFC 6598
   (`100.64.0.0/10`), or Class E (`240.0.0.0/4`).
   Use a staging database separate from the empty DMS destination. Set
   `enable_liquibase_job = true` and follow #86's targeted bootstrap to
   register both IAM database users before creating the job. A DB administrator
   creates the staging database and applies and verifies their MySQL grants
   before the full apply creates the service and job with #86's placeholder
   image. Leave `app_image` and `liquibase_image` unset. Do not execute
   the placeholder job or send application traffic to the placeholder service.
   Even with the placeholder image, the [Terraform job template](../../infra/gcp/run.tf)
   pins `/liquibase/docker-entrypoint.sh` and `args = ["update"]`.
   With CI disabled, complete the
   [Liquibase drift-gate rehearsal](../../infra/gcp/README.md#liquibase-job-drift-gate)
   on the Terraform-created staging job. Capture the reviewed baseline
   after a refreshed no-drift plan, and have an authorized operator publish
   an approved Liquibase image by digest to staging Artifact Registry
   independently of the bootstrap workflow. Record a passing guard check
   before the image-only update and another after it against that digest,
   plus delivery of the drift alert from the controlled staging drill.
   Do not execute the job in this rehearsal. Store the baseline as
   `LIQUIBASE_REVIEWED_JOB_JSON` in the protected staging environment and
   set `LIQUIBASE_GUARD_STAGING_VERIFIED=true` there only after review.
   Before the first publication, set `CLOUD_SQL_INSTANCE_NAME` in that
   protected staging environment to the staging workspace's
   `terraform output -raw cloud_sql_instance_name`. It must match the
   live app connector and the reviewed Liquibase job baseline.
   Finish configuring the service and its real IAP audience, and make the
   load balancer reachable at `HEALTH_HOST` for the release probe. The first CI
   release publishes the job image, pauses for guarded operator execution, and
   resumes only on verified success. No separate `app_image` apply is needed.
2. Once staging is provisioned and the guard evidence and settings are in
   place, set the repository variable
   `ENABLE_GCP_DEPLOY` to `true`. The first staging rollout is a manual
   **Cloud Run CI/CD** dispatch from `master` with only `staging_bootstrap`
   selected, not a push. Leave `promote_to_production` and `first_cutover`
   unchecked, and leave the DC return inputs unset. The dispatch has no
   `target` input; the workflow selects staging from these inputs, as in
   [#86's staging procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/5b72a2b696615a5f9bdd39fb24e37a80d646f8a0/infra/gcp/README.md#first-staging-rollout-after-arb-approval).
   The staging template must have maintenance on
   and Quartz off. Follow [publication and resume](#liquibase-publication-and-resume).
   The resume dispatch deploys Snowman with no traffic,
   checks the revision's digest and settings, then routes to it and checks
   exact-revision health before restoring latest routing.
   If bootstrap failed after moving traffic, retry resume with the same
   evidence if it still passes all gates; do not restart Liquibase.
   CI also accepts a sole serving revision pinned to a Snowman digest in
   the staging repository with maintenance on and Quartz off, as long as
   the service template still has both settings and no traffic tags exist.
   Bootstrap ends at the Liquibase update and exact-revision health checks
   (including restoring latest routing after health passes). It does not
   count as the staging release required for production. Signed protected
   reads return HTTP 503 while the bootstrap revision is in maintenance.
   Do not enable normal mode or Quartz on the reserved DMS destination
   during bootstrap. After the staging data migration completes, require
   reverse replication to be configured and its zero-lag canary to pass.
   Then apply normal mode and enable Quartz through Terraform, and
   dispatch from `master` without bootstrap, production promotion, first
   cutover, or return inputs.
   Before Liquibase or traffic changes, CI requires an explicit
   `MAINTENANCE_MODE=false` in both the service template and all serving
   revisions. CI then routes to the release revision and reads its live environment. It must
   explicitly set `MAINTENANCE_MODE=false` before the staging health smoke can
   run. Do not run the live staging smoke until this check passes: verify
   health and signed API reads, and check for fresh Quartz rows from the
   serving revision.
   If a newer commit has reached `master` before staging or production
   starts, the stale release stops before making cloud changes. Start a
   new run from current `master` to promote.
3. Each release pins the digests returned by pushing the `app` and `liquibase`
   images built in CI. Only the simulated DC smoke test uses the `dc-app`
   target; it is not part of the release artifact.
   Before the production Liquibase job can run, HTTPS `/health` at
   `HEALTH_HOST` must identify a revision currently serving traffic on the
   Cloud Run service. Either HTTP 200/UP or HTTP 503/DOWN from that revision
   proves routing for a normal release. Only the normal production path
   accepts the distinctive Cloud Run bootstrap page with HTTP 200 when
   the sole serving revision uses the exact bootstrap image. First cutover
   requires the Ready named maintenance pin at the exact-commit staging-verified production
   digest and HTTP 200/UP naming that revision. The normal post-rollout
   check still requires HTTP 200/UP from
   the newly deployed revision. After a rollback to a legacy non-maintenance
   image that does not report a revision, normal production CI stays blocked.
   Use the manual rollback procedure below to restore a known-good,
   schema-compatible, revision-aware app image (or route to its existing
   verified revision). Confirm public `/health` reports that serving
   revision before running a normal release. Do not disable the preflight.
   To release to production, dispatch **Cloud Run CI/CD** from `master` with
   `promote_to_production` selected and `staging_release_run` set to the
   successful staging resume run for the exact master commit. Save that link
   showing verified Liquibase execution and
   app rollout, polling, revision reads and traffic verification. Mocked CI
   and IAM policy reads are not substitutes; resolve any live permission
   denial before production. Staging records both digest references before
   protected production approval. Production loads the original staging
   publication's build artifact and verifies both pushed
   digests match staging before making any Cloud Run changes. On first
   cutover it resolves the operator-verified production app digest instead
   of tagging or pushing the app again. Do not approve an image from a different
   commit or a staging publication not yet verified by staging resume.
   For the first cutover, start a separate production publication dispatch
   with `promote_to_production` and `first_cutover` before freezing writes.
   Set `staging_release_run` to the successful staging resume for the same
   commit. Leave the production job, not the staging dispatch, awaiting
   approval during the checks below.
   Pass the [per-caller capacity gate](#per-caller-capacity-gate) and the
   [API rate-limit preflight](#api-rate-limit-preflight).
   After confirming the named maintenance revision serves 100% and before
   freezing writes, pass the [production paging preflight](#production-paging-preflight).
   Before freezing production writes, identify the DNS64 client networks
   and record each DNS64 resolver's NAT64 prefix. If none uses DNS64,
   record "no DNS64 clients". Otherwise, rehearse the DNS checks and
   post-DNS signed-in probe on the staging primary hostname from a
   representative IPv6-only DNS64 network that needs NAT64 to reach the
   IPv4-only staging load balancer. Record the DNS results, verified NAT64
   peer address, and successful authorized read before freezing.
   Require both [timed staging PITR rehearsals](#timed-staging-pitr-rehearsals)
   to meet the recovery point and recovery time limits.
   Before the freeze, follow [#86's revision-aware health preflight](https://github.com/COG-GTM/monolith-enterprise-application/blob/e0b6c9cb54e240355fdb6a5a57344c9f83acbb68/infra/gcp/README.md#revision-aware-health-preflight).
   Require the selected staging resume summary to record HTTP 200, `UP`,
   and the serving staging revision for the exact approved app digest.
   Keep staging health routed to Cloud Run for the rehearsal. Before
   Liquibase or any traffic change in a normal staging release, CI checks
   that `HEALTH_HOST/health` returns exactly one
   `X-Snowman-Health-Origin: cloud-run` header and identifies a serving
   revision. The post-rollout exact-revision probe still runs. Do not freeze
   production if the record is missing, reports status only, or the selected
   digest changed; repeat the rehearsal for that digest. After approval, CI
   also refuses to roll out without matching exact-commit
   staging health digest.
   Before freezing production writes, rehearse the workflow's
   first-cutover maintenance pin preflight against a live Cloud Run
   revision created by Terraform in staging. Before the rehearsal, record
   the normal staging revision, its digest, and its Quartz setting.
   Use the staging deploy identity and the workflow's
   `gcloud run services describe` and
   `gcloud run revisions describe` queries and predicates with staging
   values. Pin the revision at 100% by name, not LATEST. Require Ready at
   the approved staging digest, maintenance on, Quartz off, and the
   JDBC connector and database user matching the staging Cloud SQL
   configuration. If the revision has a Cloud SQL instance annotation,
   require it to name that same instance. Probe staging HTTPS `/health`
   and require HTTP 200/UP naming the pin. Record the run link or timestamp,
   revision, traffic, readiness, expected and observed digest, mode flags,
   database check results and health result; do not record credentials
   or dump the revision environment. CI covers the revision check only
   with mocked `gcloud` output. Do not freeze if any check fails or
   its evidence is missing.
   Whether the rehearsal passes or is aborted, keep staging releases
   paused while restoring normal mode through Terraform
   (`maintenance_mode = false` and the recorded `quartz_enabled` value).
   Keep traffic pinned to maintenance while verifying that both the
   template and the Ready normal revision set `MAINTENANCE_MODE=false`
   and use the recorded Quartz setting. Verify the normal revision uses
   the recorded digest, pin it by name at 100%, and require HTTPS
   `/health` to return HTTP 200/UP naming it. Then restore `LATEST`
   routing and confirm all traffic still resolves to that normal revision
   before the next staging release.
   Before dispatching, put a merge hold on `master` (for example, a branch
   protection rule or ruleset that also prevents direct updates). Keep the hold
   through production completion. The production job checks that its commit
   is still the tip of `master` after approval, so a merge while it is waiting
   invalidates the dispatch. If `master` advances anyway, cancel the stale run
   and either abort cutover through the migration runbook or re-dispatch from
   the new tip. For a retry, extend the merge hold and any active write freeze
   through production completion, repeat the applicable cutover checks with the
   new run's candidate, and record and approve its staging Liquibase digest
   before releasing the production job.
   [The migration plan](https://github.com/COG-GTM/monolith-enterprise-application/blob/e17e3d8f596523dd292e9fe01ac5beec4c7250fc/docs/migration/gcp-migration-plan.md#3-phases-and-execution-tickets)
   applies the Quartz and `iap_subject` changesets and the `iap_subject` backfill
   on DC MySQL before the DMS full dump starts. Pass the
   [legacy user-delete block gate](../../README.md#legacy-user-delete-block-gate)
   before any production backfill and before deploying the hardened DC build.
   Backfill only existing
   `/user` callers, using their verified IAP subjects. Complete this before deploying the
   hardened DC build. Apply Quartz schema validation (008) in that same
   window. Before freezing writes, query `information_schema.COLUMNS`
   on both DC MySQL and Cloud SQL. Require all 13 exact Quartz
   table/column pairs listed in [changeset 008 at #89 `3d3aebf`](https://github.com/COG-GTM/monolith-enterprise-application/blob/3d3aebf/src/main/resources/db/changelog/008_Validate_Quartz_JobStore.xml)
   to have `DATA_TYPE = 'bigint'` and a `COLUMN_TYPE` without `unsigned`.
   A missing, undersized, or unsigned column blocks the freeze. Do not
   treat a successful Liquibase status as proof of the column types.
   DMS copies those changes. Follow [#89's parallel DC rollout](https://github.com/COG-GTM/monolith-enterprise-application/blob/65d49164d7bee296b57f71ca6362d4724c4d420e/README.md):
   deploy the hardened build behind the verification hostname alongside the
   old listener. Pass the [DC Jetty listener checks](#dc-jetty-listener-checks)
   before admitting traffic. Use the exact production foundation `dc_app_iap_audience`
   output. Keep `QUARTZ_ENABLED=false` on hardened DC throughout cutover,
   including through restarts. Before retiring the old listener,
   require a signed-in owner/admin `GET /user/{id}` canary that returns
   HTTP 200 and the expected record without a `password` field. Confirm migrated
   readers can read their authorized rows through the DC IAP verification hostname,
   with reader access managed separately in `dc_verification_reader_iap_members`.
   Keep the verification hostname read-only during the parallel rollout.
   In the staging legacy-DC smoke with ownership enforcement off, verify
   an unsigned `DELETE /user/{id}/delete` returns an empty HTTP 200 for
   bound, unbound, and missing users without changing rows or bindings.
   On hardened DC with ownership enforcement on, require HTTP 401 instead.
   Do not use unsigned deletes as a general reader or writer canary.
   Before retiring the old listener, verify that all client and project
   readers have moved to an approved replacement serving their routes.
   Writes on the hardened JVM do not invalidate the old listener's
   JVM-local EhCache. Early production writer handoff is not supported.
   Except for deletes paused by the legacy user-delete block gate, legacy
   writers stay on the legacy DC app until the normal production freeze,
   then drain there. The freeze does
   not wait for an early production writer canary. Before cutover, rehearse
   an IAP-backed replacement for every writer and method/route with the intended
   credentials, disposable data, and the matching staging IAP backend.
   Verify the expected database result and that missing, invalid, or
   wrong-audience JWTs cannot write to protected routes. The DC verification
   hostname is read-only, pre-DNS blocks writes at Cloud Armor, and
   `dc_writer_replacement` is a temporary canary route, not a production
   handoff. Block cutover for
   programmatic writers before the freeze until a separate fail-closed
   production write-canary path is approved and rehearsed. Do not use
   pre-DNS, the private tag, or lift the primary deny as a substitute.
   Once the separate path is approved, take the backend name and assertion
   audience from #86's Terraform output. Configure the audience in the
   service via Terraform and set both protected environment variables above.
   Require `compute.backendServices.get` for the deploy identity on that
   backend only; do not widen the reader grant. Before the freeze, compare
   the serving revision's `IAP_AUDIENCE` with the numeric ID of the live,
   IAP-enabled backend and require an authenticated canary read. Recheck
   the audience on the serving writable revision against the live backend
   before any approved canary writes. The browser canary audience cannot
   substitute for this check; matching audiences alone do not lift the
   programmatic write-canary block.
   Browser writers canary on the final
   hostname after DNS under a verified principal-scoped write fence while
   routine writes are paused. If a browser canary fails, restore the full block.
   Do not enable writes on the hardened app while legacy writers still use
   the shared database, or reopen the legacy listener as a fallback after the freeze.
   Before freezing production writes, require evidence from
   [#86's real-provider staging password recovery drill](../../infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance):
   a new Secret Manager version paired with a failed Cloud SQL user update,
   a fresh gated retry with another password version bump and both targets,
   and a successful replica login using the latest secret. Before that login,
   repeat the DBA grant check, switch to direct TLS in a separate gated
   database-only apply targeting only `google_sql_database_instance.snowman`,
   wait for readiness, and verify connector access. Record versions
   and outcomes, never the secret value. Mocked results do not pass this gate.
   <a id="liquibase-status-pre-freeze"></a>
   Before freezing writes, verify the live staging jobs defined in
   [Terraform](../../infra/gcp/run.tf).
   The fixed status job uses the update job's runtime identity, database
   settings and VPC network. Pin staging's `liquibase_image` to the exact
   approved staging digest. As an authorized job reader, run this read-only
   check from the repository root. Set `PROJECT_ID` and `REGION` to the
   staging target, `REVIEWED_STATUS_JOB_JSON` to the path of the reviewed
   Terraform baseline for the status job, and `REVIEWED_STATUS_IMAGE` to
   the full approved image reference by digest. Repeat with the equivalent
   production inputs after promotion.

   ```bash
   (
     set -euo pipefail
     set +x
     : "${PROJECT_ID:?}" "${REGION:?}" "${REVIEWED_STATUS_JOB_JSON:?}"
     [[ "${REVIEWED_STATUS_IMAGE:?}" =~ @sha256:[0-9a-f]{64}$ ]]
     token=$(gcloud auth print-access-token)
     describe_job() {
       curl -q --fail --silent --show-error --header @- \
         "https://run.googleapis.com/v2/projects/$PROJECT_ID/locations/$REGION/jobs/$1" \
         <<< "Authorization: Bearer $token"
     }
     status_job=$(describe_job snowman-liquibase-status)
     update_job=$(describe_job snowman-liquibase)
     jq -es --arg job snowman-liquibase-status --arg image "$REVIEWED_STATUS_IMAGE" \
       -f infra/gcp/liquibase-job.jq "$REVIEWED_STATUS_JOB_JSON" - <<< "$status_job" > /dev/null
     printf '%s\n' "$status_job" "$update_job" |
       jq --slurp --exit-status -f scripts/cloud-run-check-liquibase-status.jq
   )
   ```

   Separately audit effective IAM on both jobs, including inherited and
   group grants, per [#86's foundation runbook](https://github.com/COG-GTM/monolith-enterprise-application/blob/1f9dfcf9f69a6f32958549ef5d108112f6594a49/infra/gcp/README.md#L1133).
   Require the named operator to have only job-scoped execution and
   monitoring access on the status job, no execution access on the
   update job and no edits to either. Remove all effective
   `run.jobs.runWithOverrides` access on either job for the operator and
   CI. Stop before freezing if either live job is missing, its
   configuration differs or effective IAM cannot be verified in staging.
   Use [#86's filtered log view](https://github.com/COG-GTM/monolith-enterprise-application/blob/0664981ff3dd1e67f69a6b6391d43cbf9e4f44e8/infra/gcp/README.md#read-the-liquibase-status-execution-logs):
   `roles/logging.viewAccessor` is conditioned to the exact
   `snowman-liquibase-status` view in the `_Default` bucket, filtered to
   the status job in the project and Cloud Run region. Verify log routing,
   set `liquibase_status_log_bucket_location` if the bucket is not global,
   and have the IAM owner review and remove old broad grants.
   Before freezing, verify the selected staging resume's successful
   `snowman-liquibase` update used the exact digest awaiting production
   approval. Staging publication stops before any job or app change. After
   the operator runs the job, the separately dispatched staging resume
   verifies the execution and rolls out the app. Record the exact verified
   execution resource name from that **staging resume** summary. In the
   staging project's Cloud Run job logs, filter by
   `labels."run.googleapis.com/execution_name"` using the ID after
   `/executions/` in that name. Cite that execution ID and its logs showing
   repeatable 008 ran and passed against the staging database. Do not use
   logs from a different execution of the same digest. This update executes the Quartz
   schema checks; neither `status --verbose` nor the manifest comparison
   executes them. Stop if the update or its 008 evidence is missing.
   Check the staging database target. As the named
   cutover operator, run the status job with the
   [drift guard and checked etag](../../infra/gcp/README.md#liquibase-job-drift-gate)
   without overrides and read that execution's logs. Record the operator,
   digest, execution and result against the staging changelog manifest.
   Stop before freezing if execution, monitoring or log access fails, or
   if the digest changes. Do not run either job against an unpromoted DMS destination.
   Compare against DC's applied changelog. Require no pending changesets other than repeatable 008,
   and confirm 008 is already recorded as `EXECUTED` or `RERAN`. The image
   must pin `LIQUIBASE_COMMAND_CHANGELOG_FILE=src/main/resources/db/liquibase-changelog-schema.xml`
   (no leading slash) and `LIQUIBASE_SEARCH_PATH=/liquibase/changelog`, and
   preserve the source tree under that search root. For the separate
   release-container rehearsal, use [#89 `26433f5`](https://github.com/COG-GTM/monolith-enterprise-application/blob/26433f556d83ab6493f6bf4d84d2e20cd42e10fe/README.md)
   or later and follow [#86's read-only ADC mount procedure](../../infra/gcp/README.md#rehearse-the-liquibase-status-job-in-staging)
   for both status and update with Cloud SQL IAM. The local Docker bind
   mount is not part of the Terraform Cloud Run job baseline.

   Status on the copy lists only pending entries. To check all 14 resolved
   paths, run the same image and command with the same changelog settings
   against a separate disposable MySQL schema with no Liquibase history.
   Save the successful output as `image-status.txt`. From the DC application
   schema, run the following read-only query using MySQL's
   `--batch --raw --skip-column-names` options and save stdout as `dc-changelog.tsv`:

   ```sql
   SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG;
   ```

   Compare the three columns without normalizing paths or removing duplicates:

   ```sh
   awk -F '::' 'NF == 3 && /^[[:space:]]/ {
     sub(/^[[:space:]]+/, "", $1); print $2 "\t" $3 "\t" $1
   }' image-status.txt | LC_ALL=C sort > image-changelog.sorted.tsv
   LC_ALL=C sort dc-changelog.tsv > dc-changelog.sorted.tsv
   test "$(wc -l < image-changelog.sorted.tsv)" -eq 14 &&
     test "$(wc -l < dc-changelog.sorted.tsv)" -eq 14 &&
     diff -u dc-changelog.sorted.tsv image-changelog.sorted.tsv
   ```

   Stop before freezing writes if either status command fails, the copy lists
   any unexpected pending change, or the comparison fails. Keep the sorted
   image changelog as the pre-freeze manifest.

   <a id="pre-dns-iap-isolation"></a>

   Before writer sign-off, enable `cutover_api_read_only = true` in a
   separate interactive Terraform apply. Before the freeze and before DNS
   changes, pass [#86's primary writer
   sign-off](../../infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance).
   Each writer uses its own production identity and existing primary IAP
   grant for a signed GET on the primary hostname pinned to the production
   load balancer IP. Require trusted TLS, the expected response and a
   matching primary IAP backend log. During maintenance an authenticated
   backend 503 proves access, not a successful read. Keep
   `cutover_api_read_only = true` and the isolated browser listener closed.
   Require a disposable write probe to yield HTTP 502 and a matching
   priority-10 Cloud Armor deny log. Missing sign-off blocks the freeze;
   separate pre-DNS programmatic read-probe access does not count.

   Before the freeze, follow [#86's pre-DNS backend setup](../../infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance).
   If using the optional pre-created primary-host certificate, follow
   [#86's certificate setup](https://github.com/COG-GTM/monolith-enterprise-application/blob/dfeb33550813dac5d94baf4c85254d2bfeecd3de/infra/gcp/README.md)
   and set `primary_cutover_certificate_name`. Terraform checks the exact
   primary-host SAN case-insensitively without stripping a trailing dot;
   still prove trusted TLS against the
   new load balancer before moving DNS. After moving DNS, wait at least
   30 minutes after the Google-managed certificate and its domain are both
   `ACTIVE` before detaching the temporary certificate, then verify trusted
   HTTPS again.
   Require `predns_hostname` to use the dedicated IAP-enabled
   `snowman-predns` backend and its own serverless NEG to the same Cloud
   Run service. A separate hostname on the main backend is not isolation.
   Exact `/health` on both hosts routes to the IAP-free health backend.
   Verify the live URL map and effective IAP grants.
   Limit `predns_iap_access_members` to approved programmatic read-probe
   principals and set `predns_read_probe_paths` to the exact numeric
   `/client/{id}` and `/user/{id}` fixtures. Require each grant to match the
   pre-DNS hostname and those paths only, and verify the permanent live
   priority-10 `deny(502)` regardless of promotion and fence flags.
   If all writers are browser-only, use one individually approved
   programmatic verifier as the sole member for the maintenance and
   client-enrichment reads. Give it no app-admin privileges and do not
   use it for writes. Browser writes still use the isolated final-hostname
   listener after DNS.
   Cloud Armor runs before IAP; do not copy normal production or read-only
   grants. Before enabling the pre-DNS, DC verification, or temporary writer
   host mapping, complete [#86's organization-scoped IAP inheritance preflight](https://github.com/COG-GTM/monolith-enterprise-application/blob/7d5618b57a43d298c15fac5728322dd8c6f53443/infra/gcp/README.md#iap-inheritance-preflight)
   for the applicable backend. Analyze project and ancestor IAM, including
   expanded groups and conditional grants, and inspect shared and individual
   backend grants in the IAP console. Stop if access could exceed the intended
   principal and path scopes or if the evidence is incomplete.
   Before freezing production writes, the release operator must rehearse
   the digest-only app copy below between two separate Artifact Registry
   repositories in isolated staging. Use the production deploy identity
   for the read from the staging destination: fetch the raw manifest by
   digest with the same registry API request and Accept header as the
   workflow's production check, then require the SHA-256 of the response
   bytes to match the approved staging digest. Record the run link or
   timestamp, source and destination references, deploy identity, expected
   and computed digests, and copy and manifest-check results. Do not
   record credentials. GCP-free CI covers this registry check only with
   mocks. Do not freeze if the live staging rehearsal fails or its evidence
   is missing.

   For the actual cutover, if the repositories are separate, have the
   release operator copy the exact-commit staging-verified app digest to
   production before the freeze
   with `crane copy "${STAGING_APP_REPO}@${APP_DIGEST}" "${PROD_APP_REPO}@${APP_DIGEST}"`
   without tagging. Whether shared or separate, require
   `crane digest "${PROD_APP_REPO}@${APP_DIGEST}"` to return `APP_DIGEST`.
   Stop before the freeze if the copy or lookup fails. Before publishing
   pre-DNS, stage that exact production reference with no traffic,
   maintenance on and Quartz off. Require the named revision to be Ready and
   verify its resolved digest, both mode flags, and the exact main and
   pre-DNS audiences in that order. Then pin it at 100% by name, clear old
   tags, and verify the live pin. Keep production DNS on DC. Stop if the
   revision or pin cannot be verified. CI's protected `first_cutover`
   job later checks that the attested maintenance pin uses this digest
   before Liquibase; its post-Liquibase deployment still stages at zero
   traffic behind that pin. Publish only pre-DNS and verify DNS, managed
   TLS, and approved programmatic service-token access. Using an ordinary
   production user allowed on the primary backend but not approved for
   canaries, require IAP HTTP 403 with
   `X-Goog-IAP-Generated-Response: true` on signed-in `GET /app/info`
   through `predns_hostname`. With that same identity, repeat the GET
   on the exact fixture listed in `predns_read_probe_paths` that the
   approved verifier uses below. Require the same IAP-generated 403 on
   both paths. The off-list `/app/info` check proves path isolation but
   cannot detect an overbroad principal grant on an allowed fixture path.
   Do not follow redirects or count an application-level denial.
   Record the TLS, routing, policy and allow/deny results; failure blocks
   the freeze. Send a
   signed-in `GET /user/{userId}` as an approved programmatic read-probe principal,
   or `GET /client/{id}` for the known enrichment fixture as the designated
   browser-only verifier. Require
   HTTP 503 with `Retry-After: 60` and correlate the 503 with that
   revision's request log. This proves assertion acceptance, not row
   access; the separate HTTP 200 proof still applies. In staging, send an
   unsigned request for the same protected path through the pre-DNS load
   balancer without following redirects. Require an IAP-generated HTTP 401
   or HTTP 302 to Google sign-in. Use #89's maintenance tests for the
   app-level 401; do not enable the default URL or bypass ingress.

   Before freezing production writes, prove dual-audience JWT verification
   on a serving Snowman revision with the exact main and pre-DNS audiences
   for its environment and no DC audiences. While production serves the
   Snowman maintenance revision, use staging evidence
   from the same approved Snowman image digest intended for production,
   configured with the exact staging main and pre-DNS backend audiences.
   A maintenance response does not prove authorized row access. Send authenticated
   `GET /user/{id}` as an approved owner through each backend, require HTTP
   200 for that owner's row, and verify both responses reached the intended
   revision. Use a database where that disposable fixture is available and
   roll out a staging revision with maintenance off through Terraform for
   the check, as in the transition to regular staging traffic.
   Repeat on the
   first production Snowman API revision with maintenance off and the exact
   production audiences, before writer canaries or DNS cutover. For a
   browser-only inventory use the designated verifier's pre-DNS client
   read after promotion and require the expected upstream project ID.

   Before freezing, announce the planned read outage to affected readers
   and agree on abort criteria. Migrated readers on the DC verification
   hostname lose API reads when the hardened app enters maintenance at the
   freeze. Do not widen pre-DNS access or use the private tag to avoid the
   outage. If cutover is blocked or aborted, notify readers that the outage
   continues until a safe read path is verified; keep write fences in place.

   Before freezing, require `gtid_mode = ON` and
   `enforce_gtid_consistency = ON`. Record the DC app and Liquibase write
   grants at their original account, host, and privilege scopes with
   `SHOW GRANTS`. Rehearse those exact forward revokes in staging on the
   same DMS configuration. Capture the source binlog positions and GTIDs;
   verify DMS applies the statements without error or filters them while
   advancing through the recorded boundary. Require the destination
   GTID and applied-position checks below before approving the rehearsal.
   <a id="dc-writer-route-at-cutover"></a>

   At the freeze, pause and drain legacy DC writers and Quartz, disable
   JVM automatic restart, and verify all writable JVMs exited. A scheduler
   table check alone does not prove the old RAMJobStore scheduler stopped.
   This freeze does not require a DC writer canary. If operators use
   [#86's optional DC canary](../../infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance),
   the IAP-gated route may be prepared while the primary priority-10 deny
   stays active. The pre-cutover route remains blocked by the return and
   failback fences. If prepared,
   run it only after this drain and before fencing DC MySQL, using approved
   IAP callers and disposable data. If a temporary IAP writer route exists,
   pause and drain its writers, then clear `dc_writer_replacement` and remove
   the host mapping, backend, IAP grants, DNS record, and the temporary
   audience from the live app and recorded configuration. Before fencing
   DC MySQL and capturing the DMS boundary, verify the former writer
   hostname no longer routes to DC, including with DNS pinned to the
   load balancer. Keep hardened DC in maintenance except during that
   optional canary.
   The [failback-to-DC writer canary](#dc-failback-write-canary) is a
   separate procedure and does not use this cutover fence.
   Have the DBA revoke app and Liquibase write grants, retaining health
   reads, and terminate sessions with open write transactions. Set and
   verify `@@GLOBAL.super_read_only = ON` to fence operators. Drain
   non-replication sessions except verified read-only health connections.
   Leave DMS connected. Check the process list and
   `information_schema.innodb_trx` to confirm no write transactions remain.
   Only then record the source GTID set and binlog
   coordinates with `SHOW MASTER STATUS`. Rehearse the boundary checks in
   staging. Immediately before promotion, require the intended DMS job in
   CDC with fresh zero lag and no replication errors. Require
   destination-side evidence that DMS applied through the fenced DC
   binlog file and position; a source/read position or zero lag alone
   does not prove application. Stop if the evidence is unavailable.
   On the unpromoted
   Cloud SQL destination, require
   `GTID_SUBSET('<DC_BOUNDARY_GTID_SET>', @@GLOBAL.gtid_executed) = 1`
   from an authorized read-only connection. The destination may have its
   own GTIDs. Separately require the DC source GTID set still equals the
   boundary using `GTID_SUBSET` in both directions. Record the job, sample
   time and both SQL results. Keep the fence active and stop if evidence is
   missing or any check fails.
   Once DC writes are fenced and DMS has drained, compare the final DC
   `DATABASECHANGELOG` with that manifest again. Re-run the same image's
   `liquibase status --verbose` against a fresh DC snapshot and require no
   pending changesets apart from repeatable 008. Do not promote if either
   check fails. Do not run Liquibase on the unpromoted DMS destination.
   While the fence remains active, [retain the frozen DC changeset manifest](../../README.md#retain-the-frozen-dc-changeset-manifest)
   and record its path and SHA-256 alongside the DMS boundary before
   promotion.
   Before promotion, inventory **every** production Cloud Run revision that
   can reach the promoted primary, including prestarted, tagged, and
   min-instance revisions at 0% traffic. Apply `maintenance_mode = true` and
   `quartz_enabled = false` through Terraform, verify those values on the
   revision, pin 100% to its exact name, and clear all tags. Revision settings
   are immutable: changing the template minimum creates a new revision and
   does not stop older revisions. The operator removes all traffic and tags
   from each revision without both required flags and deletes it with
   `gcloud run revisions delete REVISION --project PROJECT --region REGION`.
   Before DMS promotion, wait until each deleted revision is absent from the
   live revision list and instance metrics show no unsafe instances running.
   Check the pin is Ready at the exact-commit staging-verified
   production image reference and test its `/health` on the
   live Cloud Run health route. Verify the live URL map points to the Cloud
   Run health backend, not DC, and correlate the request with Cloud Run
   request logs for that pin. Require Snowman health naming that exact
   revision. Expect HTTP 503 with `DOWN` if the pin targets the fresh
   DMS destination whose app IAM database user is not registered yet.
   This proves routing, not database readiness. Where the IAM database
   user is already registered and has access, require HTTP 200 with `UP`.
   Do not promote if either check fails. Record the named maintenance pin
   in `CLOUD_RUN_CUTOVER_DRAIN_VERIFIED` in the protected production
   environment. First-cutover CI refuses to proceed unless the live pin
   matches the operator attestation. The CI role lacks `run.revisions.list`
   and `run.revisions.delete`; use an authorized operator identity for these
   commands, and do not grant the permissions to CI. Clear the attestation
   if anything invalidates the inventory. Keep these protections until
   reverse replication is verified; do not make concurrent Terraform or
   routing changes. CI does not trigger DMS promotion.
   After promotion, with writes still frozen, apply #86's targeted
   registration of the workload IAM database users (`register_iam_db_users = true`)
   and verify their database grants. Repeat the same health probe and
   require HTTP 200 with `UP` naming the pin before approving first-cutover
   CI. Stop if the pin targets another database or health fails. Then follow [#86's promoted
   database checks](https://github.com/COG-GTM/monolith-enterprise-application/blob/a3d4f7101091a337bc4b388e78b01ed363d846a1/infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance).
   Before running `status` or approving the production job, copy the exact
   Liquibase digest from the selected staging resume summary into the production
   registry if the registries are isolated. Use an approved operator with
   staging repository read and production repository write access; do not
   wait for the approval-gated CI push. For example, with registry
   authentication configured and `DIGEST` set to the staging summary's
   `sha256:…` value:

   ```sh
   source_image="$STAGING_ARTIFACT_REGISTRY_REPOSITORY/snowman-liquibase@$DIGEST"
   target_image="$PRODUCTION_ARTIFACT_REGISTRY_REPOSITORY/snowman-liquibase"
   copy_tag="$target_image:cutover-${DIGEST#sha256:}"
   crane copy "$source_image" "$copy_tag" &&
     test "$(crane digest "$copy_tag")" = "$DIGEST"
   ```

   Stop if the copy or digest check fails. Configure the separate production
   status job by setting Terraform's `liquibase_image` to
   `$target_image@$DIGEST`, not the copy
   tag; if both environments share the repository, use the existing
   digest reference. Record the production digest reference with approval
   and keep the input pinned to it. Check that the refreshed saved plan
   shows the approved digest for `snowman-liquibase-status`.
   Repeat the live job and effective IAM checks. Verify the live status
   job uses the pinned digest and both jobs target the promoted database.
   As the named `liquibase_status_operator_member`, run
   the status job with the
   [drift guard and checked etag](../../infra/gcp/README.md#liquibase-job-drift-gate)
   without overrides. Only the named executor runs the fixed `update`
   after production publication and approval. Require no pending changesets apart from
   repeatable 008, [verify the retained frozen DC manifest checksum and
   compare all 14 promoted rows against it](../../README.md#compare-the-promoted-changeset-manifest).
   Separately, with the same verified read-only `snowman-promoted` login,
   query `DATABASECHANGELOG.EXECTYPE` for 008's exact identity:
   `ID = '008-validate-quartz-jobstore'`, `AUTHOR = 'snowman'`, and
   `FILENAME` equal to its exact filename in the retained manifest.
   Require exactly one row with `EXECTYPE` equal to `EXECUTED` or `RERAN`.
   Status lists 008 even if already applied. Neither status nor the manifest
   identity comparison checks the execution type. The row can have
   replicated from DC; it does not replace the
   required post-promotion `update` that runs Quartz validation.
   If any check fails, stop the cutover; do not run `update`. Before approving
   publication, the approver records the Liquibase digest from the selected
   staging resume summary in `APPROVED_LIQUIBASE_DIGEST`; for the first cutover
   that exact image must have passed the post-promotion checks. If a new run
   publishes a different digest, do not reuse the previous candidate's
   validation or approval. The production scope audit rejects repository
   and applicable organization copies and fetches the approval value
   directly from the protected `production` environment. It fails closed
   if the value is missing or unreadable.
   The approver must verify the value for the
   first cutover and every normal production release and update it when the
   approved image changes.
   A missing, malformed, or mismatched digest blocks both the Liquibase job
   update and execution. For the first cutover, use an image that includes
   [#89's repeatable Quartz validation (008)](../../src/main/resources/db/changelog/008_Validate_Quartz_JobStore.xml),
   including the signed numeric, string-width, and BLOB-capacity checks.
   The approved digest must pass the
   Liquibase job's `update` against the promoted database to execute 008.
   Before opening Cloud Run for production writes, record and retain the
   Cloud SQL app and Liquibase accounts' `SHOW GRANTS` at their original
   account, host, and privilege scopes as the cutover grant baseline.
   CI verifies the operator's exact successful execution before updating the app by digest.
   If the job fails, stop the cutover and keep writes frozen. In first-cutover
   mode, CI keeps the existing maintenance revision pinned, checks the
   Terraform template again just before updating the app, and verifies the
   new Ready revision's digest and both flags. It does not route traffic or
   restore latest-revision routing. Do not apply concurrent Terraform
   changes during the workflow, and fence any revision that fails these checks.
   A normal release
   creates the new revision with `--no-traffic`, explicitly routes all traffic
   to that revision, and verifies that it is serving before probing the load
   balancer. The public `/health` response must return
   HTTP 200 with JSON `"status": "UP"` and a `revision` matching the release.
   The app reports Cloud Run's `K_REVISION`; a healthy response from the DC
   failback backend or a different revision cannot pass. The check
   is not a test of IAP, broker delivery or client-system connectivity, and
   runs after the database and routing changes. Pause releases during
   [DC failback](#dc-failback). Before updating or executing Liquibase or
   updating the service, normal CI checks both the current template and
   every revision serving traffic for maintenance mode. The deploy identity
   needs `run.revisions.get`, included in #86's service-scoped custom role.
   After the probe passes, the workflow restores 100% latest-revision routing
   so subsequent Terraform revisions can receive traffic. If the tested revision
   is no longer the latest ready revision, the release fails and leaves traffic
   pinned. Avoid concurrent Terraform applies during releases.
   While writes are still frozen after promotion, follow [#86's reverse-replication setup](https://github.com/COG-GTM/monolith-enterprise-application/blob/11e97b37e2dda46c97a483f08b34ea202311ae29/infra/gcp/README.md#before-cutover-to-the-promoted-cloud-sql-instance).
   Compare `SELECT VERSION();` on both systems and require a compatible
   DC MySQL version at or above the Cloud SQL version.
   Create the built-in `snowman_reverse_replica` user. A DBA must revoke
   `cloudsqlsuperuser`, verify only the required replication privileges
   remain, and record the host and current password version in
   `reverse_replication_grants_verified` before the separate database-only
   apply with `require_cloud_sql_connector = false`. Use #86's refreshed
   saved-plan credential gate. On an existing instance, it rejects replication
   account and secret-version changes unless connector enforcement is required
   before and after the apply. #86 provisions the password through write-only
   inputs without storing new passwords in Terraform state.
   After the restart and connector check, install and verify #86's
   system-schema filter on the stopped reverse channel before starting it.
   Use the [replication commands for the DC MySQL version](../../README.md#mysql-replication-commands-by-version).
   Reapply and verify the filter before starting the channel after any DC MySQL
   restart. Before starting the reverse channel, require
   `GTID_SUBSET('<SEED_EXECUTED_GTID_SET>', @@GLOBAL.gtid_executed) = 1`
   on DC for the verified Cloud SQL seed. The DC replica must trust the shared
   Google-managed Cloud SQL CA bundle and use the instance's private
   `*.sql-psa.goog` DNS name with `MASTER_SSL_VERIFY_SERVER_CERT=1`
   through MySQL 8.0.22 or `SOURCE_SSL_VERIFY_SERVER_CERT=1` from 8.0.23.
   Follow [#86's manual certificate rotation procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/c48d0bda6e56578ee58371c1f2fffcd3f4899d90/infra/gcp/README.md#rotate-the-cloud-sql-shared-ca-server-certificate):
   check expiry monthly and schedule rotation at least 60 days before expiry,
   outside migration or failback.
   Verify the channel is running before switching DNS or allowing Cloud Run
   to take writes. On DC, require the I/O and SQL threads to be running without
   replication errors and the channel to have reached the recorded position.
   Confirm the DC JVM that ran Quartz has exited and cannot restart with
   Quartz enabled. Record its `INSTANCE_NAME` from startup logs or the
   scheduler table's `snowman` rows. Before enabling Cloud Run Quartz, query
   the promoted primary for Snowman scheduler rows that checked in within
   the last 22.5 seconds:

   <a id="quartz-freshness-query"></a>

   ```sql
   SELECT SCHED_NAME, INSTANCE_NAME, LAST_CHECKIN_TIME, CHECKIN_INTERVAL
   FROM QRTZ_SCHEDULER_STATE
   WHERE SCHED_NAME = 'snowman'
     AND LAST_CHECKIN_TIME >
         CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED) - 22500;
   ```

   Require zero fresh rows. The 22.5-second window is two 7.5-second
   check-in intervals plus a 7.5-second margin. Leave older DC rows for
   Quartz cluster recovery; stale rows do not replace proof the DC JVM
   exited. CI has no SQL access to this database; a DBA records the result
   before the next step, not after Quartz starts creating rows.
   #86 defaults to maintenance on and Quartz off. Set
   `cutover_reverse_replication_verified = true` only after verifying
   the approved post-promotion Liquibase `update` actually ran and passed
   repeatable 008, reverse replication, the DC Quartz stop, and the
   zero-fresh-row gate. Set `cutover_reverse_replication_instance_name` to
   the active `cloud_sql_instance_name`. The workflow summary confirms successful execution
   of the approved image; check the job logs for 008 before enabling Quartz.
   Reset the boolean to false and the instance name to null before a new
   DMS promotion or PITR adoption. Keep the maintenance pin and writes
   frozen while Terraform creates the
   candidate with `maintenance_mode = false`, `quartz_enabled = true`,
   instance-based billing, and a revision-level minimum of one instance.
   Verify the Ready revision's settings and digest. Before removing the
   public Cloud Run invoker, route only public `/health` to the read-only,
   Quartz-off DC app (`dc_failback.route_health = true`,
   `dc_failback.route_api = false`) in a separate apply. Allow the pre-DNS
   Host header for exact `/health` on the DC TLS listener. Set `PREDNS_HOST`
   to the certificate-backed `predns_hostname` and pin the request to the
   new load balancer:

   ```sh
   LB_IP=$(terraform output -raw load_balancer_ip)
   HEALTH_PROBE_ID="snowman-predns-health-$(date -u +%Y%m%dT%H%M%S)-$$"
   curl --silent --show-error --include --noproxy '*' \
     --resolve "${PREDNS_HOST}:443:${LB_IP}" \
     --user-agent "$HEALTH_PROBE_ID" "https://${PREDNS_HOST}/health"
   ```

   Require trusted TLS, HTTP 200/UP and a fresh DC listener log matching
   the User-Agent, Host and exact path. A response from the old primary
   frontend does not count. Do not change tag access if this fails. Keep
   health on DC until the tag is gone, the default URL is disabled, and the
   Cloud Run invoker is restored.
   Use [#86's private tag
   procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/ec8f307bc776f5cc2bf11b5132bf5d2f3cf972b4/infra/gcp/README.md#return-traffic-to-cloud-run) and its operator-run job to verify the exact candidate
   at 0% behind `return-check`; do not route a public hostname to the tag.
   Require one fresh `snowman` row per running Quartz-enabled instance,
   matching startup logs, with no other fresh Snowman rows. To verify the
   recorded DC row is gone, keep the `SCHED_NAME` filter, replace the
   freshness condition with a match on the recorded DC `INSTANCE_NAME`,
   and require zero rows. On failure, clean up the
   verifier, tag and private URL access; keep maintenance pinned and writes
   frozen.

   <a id="primary-cutover-write-block"></a>

   Keep `cutover_api_read_only = true` from pre-freeze writer sign-off.
   Before routing any traffic to the writable API revision, reverify
   the live primary Cloud Run API backend `snowman` has the non-preview
   priority-10 Cloud Armor `deny(502)` for non-GET/HEAD requests and for
   the project delete path on every method,
   including requests via retained API hostnames or the URL-map default
   that route to `snowman`. The dedicated pre-DNS backend must keep its
   permanent priority-10 write deny, normal WAF rules, and host- and
   exact-path-bound read-probe IAP grants. Stop with maintenance pinned if
   either backend policy cannot be verified. Verify primary `snowman` load-balancer request
   logging is enabled at a 100% sample rate.

   Once the primary block is verified, route 100% of Cloud Run traffic to
   the exact API revision and confirm `return-check` still points to it. Remove the
   verifier and tag, then confirm the tag is gone and the revision still has
   100% before recording the database's current time in epoch milliseconds.
   Disable private URL access before restoring the public invoker and then
   moving public health back to Cloud Run in a separate apply.
   Verify the live URL map points exact `/health` to Cloud Run, then repeat
   the pinned pre-DNS probe and require HTTP 200/UP. If it fails, put the
   health route back on DC while investigating; do not move the API route.
   Confirm the API revision still has 100% and passes exact-revision public
   health and signed-in IAP checks. Rerun the freshness query and require one
   fresh `snowman` check-in per serving instance after the recorded checkpoint,
   matching revision startup logs, and no unexpected fresh Snowman rows.
   Before changing production routing, verify that every production
   `iap_access_members` caller has access on
   the production main and DC API IAP backends (not DC verification).
   Before DNS, verify programmatically authenticated reads on the isolated
   pre-DNS backend from approved programmatic read-probe principals, or from
   the sole designated verifier for a browser-only inventory. Have that
   approved identity read a known client with no local projects and require
   the expected upstream project ID, not just HTTP 200. Require an IAP
   denial for the approved credential on an unlisted numeric fixture path.
   A bodyless POST to an admitted client path must get the permanent
   priority-10 HTTP 502 without reaching the app. Before DNS moves,
   repeat exact `GET` and `HEAD /app/info` as the paging probe on the
   promoted Cloud Run revision: require HTTP 200, app-info JSON on GET
   and no body on HEAD.
   After DNS, require a
   successful primary Cloud Run IAP read per reader, including each
   migrated DC reader, using a signed-in `GET /user/{id}` for user rows.
   End the announced read outage only after those per-reader checks pass
   and each recorded DNS64 client network passes the signed-in NAT64
   probe below, unless "no DNS64 clients" was recorded. The NAT64 probe
   must return the expected authorized record from a connected peer
   matching a validated synthesized AAAA answer; IPv4 and proxied
   successes do not count.
   Move verified writer replacements to the primary Cloud Run IAP hostname
   at cutover. Require signed-in or approved programmatic IAP credentials
   and any endpoint-specific authorization. Cloud Run requires a verified JWT
   on every path except exact `/health`, `/health/`, and `/app/info`.
   The assertion must match a configured `IAP_AUDIENCE`,
   including the pre-DNS backend's audience on that hostname. Missing,
   invalid, or wrong-audience assertions return HTTP 401; a valid assertion
   does not require admin membership for `/client`, `/employee`, or `/project`.
   Keep DNS unchanged and the primary `cutover_api_read_only` write deny
   active. Require each production employee reader to use its own
   production IAP credential for `GET /employee/{id}` through the primary
   IAP backend on the new load balancer. With `PRIMARY_HOST` set to
   Terraform's `domain`, reuse the new `LB_IP` from the probe above.
   Use Bash and curl to read the header from stdin, not argv:

   ```bash
   (
     set +x
     curl --silent --show-error --noproxy '*' \
       --resolve "${PRIMARY_HOST}:443:${LB_IP}" \
       --header @- \
       --write-out '\n%{http_code}\n' "https://${PRIMARY_HOST}/employee/${EMPLOYEE_ID}" \
       <<< "Authorization: Bearer ${IAP_ID_TOKEN}"
   )
   ```

   Require trusted TLS, HTTP 200 without redirects, and the expected
   authorized employee record. Missing or failed checks block DNS cutover
   and legacy listener retirement; post-DNS reads and the pre-DNS
   `/user` canary are not substitutes. Do not
   use the pre-DNS or DC verification hostname for these checks or add the
   readers to the separate writer-canary allowlist.
   Do not send browser writer canaries to pre-DNS. After DNS and after
   opening the separate IAP listener as described below, run
   each on the final primary hostname from the real application origin with the browser-generated
   `Sec-Fetch-Site` unchanged. A 403 or a canary requiring an altered
   origin or header blocks writer sign-off. Headerless CLI canaries
   (omit `Sec-Fetch-Site`) qualify only for programmatic writers.
   Set any required trusted origins on Cloud Run through Terraform's
   `allowed_write_origins` before staging the cutover revision; never set
   `ALLOWED_WRITE_ORIGINS` by hand. Before browser canaries, verify the
   serving revision has the reviewed value or omits it for an empty list.
   The allowlist applies only when `Sec-Fetch-Site` is absent; `same-site`
   and `cross-site` writes still return HTTP 403 for allowlisted origins.
   The hardened build with #89 `5479dc1` returns HTTP 403 for signed writes
   with `cross-site` or `same-site` before the write handler. Signed
   `/employee` create and update return HTTP 500 on legacy main too; record
   those as pre-existing failures, not successful writes.
   Before sign-off, require each caller
   to verify an authorized Cloud Run IAP API call for every route it uses
   with its production identity. For an owner-only delete writer, apply the canary
   criteria for its client type below or after DNS instead of deleting
   its production row or granting admin.
   Before changing DNS or resuming routine writes, inventory every production
   writer and its methods and routes, including non-`/user` routes. Keep DC
   in maintenance and routine writers paused; use `predns_hostname` only
   for approved read probes. Recheck its path-scoped IAP policy and the
   ordinary production user's IAP-generated HTTP 403 on both `/app/info`
   and the exact allowed read-probe fixture from the
   [pre-freeze gate](#pre-dns-iap-isolation). Keep that policy read-only
   even after routine writes resume.
   Also, before any writer canary, have an ordinary signed-in production
   user who is allowed on the primary backend, but not on the canary
   backend, verify a read through the primary hostname. Pin the connection
   to the new load balancer IP, preserving the primary TLS and HTTP
   hostname, if primary DNS still points to DC. Use the primary backend's
   IAP credentials for both requests; the deny must come from Cloud Armor,
   not an IAP or application rejection. Generate and record an
   approved, run-specific disposable client name of at most 30 characters
   and verify zero exact matches in Cloud SQL. On that same endpoint,
   send a valid `POST /client/new` with `clientId: 0`, the recorded name,
   and no projects. Collect [priority-10 log evidence](#priority-10-log-evidence)
   for that POST and a signed project-delete GET on the primary only.
   Verify zero matching client rows in Cloud SQL before and after the
   request. A missing deny log or an inconclusive check blocks all writer
   canaries; an application error or IAP denial does not count.
   On a non-502 result, a matching row, or an unknown outcome (including
   a lost response), do not retry the POST. Keep writes frozen, leave the
   primary block on, and re-pin the named maintenance revision. Once the
   probe drains, have the DBA look up the exact recorded name with
   `SELECT id FROM client WHERE client_name = ?`. If exactly one row
   matches, verify it is the disposable row and no projects reference it;
   delete only by the verified ID and name. Reconcile multiple matches
   instead of deleting by name. Verify zero matches before a new gate attempt.
   Only exact `/health` bypasses IAP, using the active health backend.
   Rehearse programmatic self-delete in isolated staging with a non-admin
   identity bound to an approved disposable row. Self-update is not a pass
   criterion because `saveUser` is unimplemented. Do not add cache-only
   operators to `iap_admin_subjects`: that grant also authorizes cross-user
   deletion. The current cache-clear endpoint requires a verified IAP admin.
   If any write fence, writer, health or Quartz check fails before DNS,
   keep the primary write block enabled, leave DNS unchanged and routine
   writes frozen, and re-pin to maintenance:

   ```sh
   gcloud run services update-traffic "$CLOUD_RUN_SERVICE" --project "$GCP_PROJECT_ID" \
     --region "$GCP_REGION" --to-revisions="$MAINTENANCE_REVISION=100"
   gcloud run services describe "$CLOUD_RUN_SERVICE" --project "$GCP_PROJECT_ID" \
     --region "$GCP_REGION" --format='yaml(status.traffic)'
   ```

   Verify a single 100% target on the named maintenance revision, not
   LATEST. If the helper prints `pin NOT confirmed` or the live target
   cannot be verified, keep writes frozen and escalate immediately. Apply
   the same check to the verified API revision after a failed LATEST switch.

   Keep the maintenance revision available for rollback. After these checks
   pass, replace the primary A record with Terraform's `load_balancer_ip`
   IPv4 address and remove all legacy AAAA records for that hostname.
   Check A and AAAA answers on the authoritative servers and using the
   resolvers of the signed-in probes and migrated clients. Require the
   load balancer IPv4 as the only A answer in both checks and no AAAA
   answers from authoritative servers. Accept a client resolver's AAAA
   answer only if it is DNS64-synthesized within the NAT64 prefix
   recorded for that resolver before the freeze and embeds exactly the
   load balancer IPv4 per RFC 6052. Any
   other AAAA answer blocks the IAP probe. Wait out cached legacy answers
   and recheck; do not send IAP credentials to the DNS-resolved hostname
   or end the read outage until these checks pass.
   Then recheck public health and signed-in IAP on the production host.
   From each affected production DNS64 client network, run the signed-in
   probe over NAT64. Use `curl --ipv6 --noproxy '*'` with the signed
   request to the primary hostname, without `--resolve` or redirects. Use a
   single `--write-out '\nHTTP status: %{http_code}\nRemote IP: %{remote_ip}\n'`.
   Require trusted TLS, `HTTP status: 200` with the expected authorized
   record, and a `Remote IP` matching a validated synthesized AAAA
   answer. An IPv4 or proxied success does not count. Keep the read outage
   open until these checks pass.
   Keep CI and Terraform changes paused. Restore
   latest-revision routing with the verified API revision and production
   `HEALTH_HOST` set to Terraform's `domain`:

   ```sh
   bash scripts/cloud-run-promote-return.sh --restore-latest-after-dns "$API_REVISION"
   ```

   The helper refuses unless the verified revision is still latest-created,
   latest-ready and pinned at 100%. If it refuses, leave the pin in place
   and verify the new revision before trying again. If the switch to LATEST
   cannot be verified, the helper restores the exact revision pin.
   Keep the maintenance revision available until the browser writer gate
   passes. With the primary write block still active, use each browser
   writer's real origin and production identity on the final hostname to verify an authorized read
   and require a disposable write probe to get Cloud Armor HTTP 502,
   not HTTP 403, with no data change. Keep CI and routine writers paused.
   If there are no browser writers, leave the isolated listener closed and
   retain the full deny through the applicable post-DNS checks. Otherwise,
   follow [#86's isolated final-hostname listener](../../infra/gcp/README.md#isolated-final-hostname-browser-writer-canaries).
   Open only the separate IAP listener after public DNS and read checks pass.
   Approved browser profiles override only resolution of the final hostname.
   Preserve the ordinary-user Cloud Armor HTTP 502 deny
   on the primary backend, including retained hostnames and default routes.
   Cloud Armor evaluates before IAP; do not trust a caller-supplied email or JWT
   header or use the pre-DNS IAP grant as primary access control. The current
   `cutover_api_read_only` is all-or-nothing; do not turn it off as a standalone
   step. If the scoped control is unavailable or inconclusive, keep the full deny
   and stop. Verify normal WAF and isolated pre-DNS IAP remain unchanged.
   Repeat the ordinary-user disposable write probe under the full deny and
   again over normal DNS before and during browser canaries. Require
   HTTP 502, the matching priority-10 deny log, and zero exact-name Cloud SQL rows
   before and after each probe. Stop on any failed or inconclusive probe.
   Verify supported authorized browser writes on approved disposable data
   from the same origin and identity with `Sec-Fetch-Site` unchanged.
   HTTP 403 blocks authorized-write sign-off; retain the separate
   expected-denial checks for unauthorized operations. Each browser admin
   who writes through `DELETE /user/{id}/delete` must use its own production
   identity to delete a separate approved disposable row not bound to that
   writer. Require HTTP 200 and verify deletion. For each owner-only browser
   delete writer, require a signed GET of its live row (HTTP 200) and a
   signed DELETE of a different approved disposable row. In the browser's
   network inspector, confirm the DELETE went directly to the final primary
   hostname with exactly one unmodified browser-generated
   `Sec-Fetch-Site: same-origin`. Missing or different values fail; the
   origin filter can return HTTP 403 before checking ownership. Require
   HTTP 403 from Cloud Run for that DELETE, with a matching load-balancer
   log showing `statusDetails: response_sent_by_backend`, and verify the
   disposable row remains intact. Record only non-secret request metadata,
   not cookies or tokens. A 403 alone is not a pass. Never delete or rebind
   the writer's live row. Prove self-delete in isolated staging from the
   real browser origin using a dedicated non-admin browser identity bound
   only to a disposable staging row; require HTTP 200 and verify deletion.
   If a browser check fails, immediately close the isolated listener and
   restore and verify the full deny,
   stop and drain canaries, and keep routine writers and CI paused.
   Reconcile disposable writes and follow the [failback procedure](#dc-failback);
   do not reopen the legacy listener.
   Only after all applicable post-DNS checks pass, including browser canaries,
   close and verify the isolated listener. If retiring the backend, follow
   the [retirement steps](#retire-the-isolated-browser-canary-backend).
   Then lift the public fence with a
   separate reviewed interactive apply and have
   an authorized operator remove any remaining maintenance revision tags,
   wait for in-flight requests to drain, delete the maintenance revision,
   and verify it is absent with zero running instances.
   Before resuming routine writes or CI, pass the
   [post-fence reader and writer checks](#post-fence-reader-and-writer-checks).
   Then resume writes through the verified IAP-backed replacements.
   Confirm each writer succeeds as its own production identity.
   Keep queued legacy `/user` deletes paused until this routine-write release
   gate. Drain them only through verified IAP-backed replacements; passing an
   individual canary is not permission to drain the queue.
   If a switch fails, pause that writer without reopening the legacy listener.
   Permanently retire the listener only after all callers pass and the old DNS
   TTL has expired. Resume CI after the cutover checks pass.
   After completing the cutover checks, record
   `CLOUD_RUN_CUTOVER_COMPLETE=true` in the protected production environment
   to allow normal production releases.
4. The workflow updates the image digests without changing Terraform-managed
   runtime configuration, including `IAP_AUDIENCE`, backend URLs and secret
   references. Record the app digest from each environment's job summary
   in `app_image` only after that environment's deployment succeeds,
   including Liquibase and the health probe. Terraform ignores image
   changes on the existing app service and `snowman-liquibase` update job.
   It manages the image of `snowman-liquibase-status`: keep
   `liquibase_image` pinned to the approved status digest, verify that
   digest in the refreshed saved plan, and never revert the input as
   record-only. Reverting either input is not a rollback of the live app
   or update job.
   If recovery requires restoring the previous images, first verify schema
   compatibility. Before the reverse-replication gate, restore only revisions
   that run with `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false`. For an
   image redeploy, verify the Terraform template before updating and the
   resulting revision before any routing. Do not reuse an older revision
   that cannot honor both flags. Use `gcloud run jobs update --image` with the previous
   Liquibase digest without executing the job. Reuse the known-good app
   revision if possible. Otherwise, deploy the previous app digest using
   `gcloud run services update --image … --no-traffic` so it does not receive
   traffic even if the service was following `LATEST`. Verify the resulting
   revision is Ready and uses the intended digest before routing.
   Use `gcloud run services update-traffic --to-revisions=REVISION=100` to
   send traffic to that exact revision, then apply
   [ADR 0002's rollback health checks](../adr/0002-cloud-run-release-identity.md#operations).
   A failed health check blocks promotion; it does not undo a completed
   migration. On Cloud SQL, reverse a schema change with a reviewed forward
   changeset through the guarded fixed Liquibase `update` job, or follow the
   [PITR procedure](#pitr-during-the-rollback-window) if data was lost.
   Never run `liquibase:rollback` against Cloud SQL or legacy DC
   production: changeset 004's rollback truncates the `user` table.
   For legacy DC production, use a reviewed forward changeset or restore
   from backup. For local or disposable databases only, see the
   [007 rollback procedure](../../README.md#roll-back-changeset-007).

Before [rotating broker credentials](https://github.com/COG-GTM/monolith-enterprise-application/blob/aebacc92462bd5b0d89e0b59eb68b8c38187dbf8/infra/gcp/README.md#L149-L171),
verify 100% of traffic follows the latest ready revision, not a pin left by a
failed release or rollback. Restore latest-revision routing only after verifying
the latest ready revision is the one intended to serve. After the Terraform
apply, confirm the new revision receives 100% of traffic.

### Post-fence reader and writer checks

Migration through `iap_access_members` grants readers read access, not
write access. Before lifting the temporary Cloud Run write fence, verify
that the reader and writer roles are configured separately. If that split
cannot be verified, keep the fence up. Keep routine writers and CI paused
until these checks pass after the lift:

1. On the final primary IAP hostname, use a migrated reader identity
   with no writer grant. Confirm an authorized read returns the expected
   record. Then submit an otherwise valid write to a supported route with
   approved disposable data. Require an authorization denial and verify no
   matching change in Cloud SQL. A denial from the old fence, a failed
   sign-in, malformed input, or an application error does not prove the
   role split.
2. Through the approved writer path, use an approved writer's own
   identity for an equivalent write on separately identified disposable
   data. Require success and the expected Cloud SQL change; verify
   exact-row cleanup. Do not enable a still-unapproved canary path or
   use real data to complete this check.

Record both outcomes. If either result fails or is inconclusive, restore
and verify the temporary public write fence and keep routine writers and
CI paused.

### Retire the isolated browser canary backend

Follow the [foundation's listener closure and retirement steps](../../infra/gcp/README.md#close-the-isolated-browser-listener).
After the Terraform apply, verify the backend is gone and the intended
release revision no longer includes its audience in `IAP_AUDIENCE`.
Unset `BROWSER_WRITER_CANARY_IAP_AUDIENCE` in the corresponding GitHub
environment and verify the variable is absent before resuming CI. If only
closing the listener and keeping the backend and its audience, leave it set.

### Verify digests after a database-only apply

Read the live service and Liquibase job image digests again after the
saved-plan apply. Compare them to the pre-plan live digests, not just the
configured `app_image` and `liquibase_image` values. A workload that was absent
must still be absent. If either live digest changed or a workload was
unexpectedly created or removed, keep CI paused and investigate. A successful
comparison does not lift a separate cutover or failback pause.

### Production paging preflight

Use Terraform's default `deployment_environment = "production"` in
production. Before the first production plan, including the targeted DMS
bootstrap plan, configure at least one on-call channel in
`notification_channels`; no entry may be blank.
Before the write freeze, verify the live Snowman HTTPS
health uptime policy is enabled, lists those channels, and can page
on-call. Complete [#86's paging probe isolation check](../../infra/gcp/README.md#paging-probe-isolation-check):
its IAP grant matches exact `/app/info`, and Cloud Armor permits only GET
and HEAD there. After verifying that the named Cloud Run maintenance
revision receives 100% of traffic, and before the first cutover freeze,
pin the primary hostname to the load balancer IP and require both methods on that
maintenance revision to return HTTP 503 with `Retry-After: 60`; GET
returns `{"status":"DRAINED"}` and HEAD has no body. Correlate with the
pinned revision's request logs. Do not unpin for the check. In normal mode,
require HTTP 200 for both; repeat on the promoted revision before DNS.
Require POST and `GET /app/info/` to be denied, and an Armor-permitted
business GET to be denied by IAP. For Cloud Run, correlate with load
balancer logs and verify the denies did not reach the app. For DC, leave
backend request logging off. Use distinct nonsecret User-Agents and
confirm the successful GET appears in the DC TLS listener log, then
check that neither denied request appears after allowing for log delivery.
Require HTTP 403 with `X-Goog-IAP-Generated-Response: true` for the business
read and verify the live Cloud Armor denial of the exact POST path and
method, with HTTP 403 and no IAP marker in the staging test with temporary
fences off. Stop before freezing writes if verification fails. The policy
alerts when more than one uptime check location fails for 60 seconds.
This Terraform requirement applies even with cutover, failback, and return
controls disabled. Only actual staging and local environments may set
`deployment_environment` to `"staging"` or `"local"` and leave the list empty.
See the [foundation paging preflight](../../infra/gcp/README.md#production-paging-preflight).

## DC failback

<a id="dc-jetty-listener-checks"></a>
For cutover, failback, and return to Cloud Run, run hardened Jetty and
every replacement on the DC TLS listener's host. Set
`HTTP_BIND_ADDRESS=127.0.0.1` explicitly and use
`http://127.0.0.1:<upstream-port>` as the upstream. Use a separate loopback
port for a replacement and leave the hybrid NEG pointed at the TLS listener.
For each public hostname routed to Jetty, the listener must overwrite, not
append to, `X-Forwarded-Proto` with `https` and `X-Forwarded-Host` with the
validated public authority, including the port if non-default.
Before admitting traffic, use `ss -ltn` on the listener host to verify that
Jetty's upstream port listens only on `127.0.0.1`, and confirm a connection
to that port on a non-loopback address fails. In staging, send a request
with incorrect values for both headers through the listener. Verify at
the upstream that each header appears once with the expected value and
neither client-supplied value was forwarded. Repeat the bind and header
checks when switching the upstream.

Follow the [password-query logging gate](../../README.md#password-query-log-exclusion).
This exclusion does not replace the app's password-query rejection.

Follow [#95's failback runbook](https://github.com/COG-GTM/monolith-enterprise-application/blob/devin/task-8-observability-slos/infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic),
including the freeze snooze and paging-probe checks before the freeze, after
cutover, and after rollback. Use [#86's Terraform runbook](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
for the backend layout, routing, Terraform inputs, and resource names.
Terraform rejects either DC route without `dc_failback.verification_domain`.
The private HTTPS listener must serve a trusted certificate for that name;
all DC backends use it for TLS SNI and certificate validation, independent
of the HTTP host.
Before production failback, pass and record
[#86's staging Quartz rehearsal](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic).
In the write-capable staging drill, verify the Quartz-off maintenance
pin, remove old tags, and verify that the main service's older revisions
have drained. Run a private staging-only service with one instance using
the same staging Cloud SQL Quartz tables and an instrumented rehearsal
image. Only that instance may run Quartz. Hold the job in flight after
Quartz persists the fired row and record its exact
`QRTZ_FIRED_TRIGGERS` row for `SCHED_NAME = 'snowman'`, including entry ID,
instance, fired and scheduled times, and trigger name and group. The
staging DBA then releases the one-shot database control keyed to that
entry ID. The hook must persist consumption and immediately halt the
process inside the job without shutdown hooks. A replacement instance
must leave Quartz off. Verify the exit, remove the rehearsal service,
and verify the exact row remains on Cloud SQL. Keep the main maintenance
pin and tags unchanged. The hook is specified but not built; the drill
cannot pass without it and the recorded evidence. No fault endpoint or
rehearsal image may be promoted.
After the DC scheduler clears the trigger stranded by the Cloud Run
instance, kill a clustered DC scheduler mid-execution in staging only
if it is not the TLS listener's active upstream. Poll public
`GET /health` on the primary hostname through the listener before, during,
and after recovery; require HTTP 200 and `status: UP` throughout. Record the
exact fired row from `QRTZ_FIRED_TRIGGERS`, the matching
`QRTZ_TRIGGERS` row's previous and next fire times, and the starting
DC row-based binlog position before the kill. Require the surviving peer
to clear that exact row. Use the Quartz tables and DC binlog through a
subsequent normal fire, not app logs, to prove there was no fired row for
the interrupted job at its original scheduled time or in the recovery
trigger group, and no regression in fire times. The subsequent normal
fire must have a later scheduled time.

For the separate read-only staging rehearsal, start with both routes on
Cloud Run and record the original routes, traffic policy, normal revision,
digest and Quartz setting.
Pause CI and routine writers and use the planned Cloud Run maintenance
pin with Quartz off. Keep `cloud_sql_failback_fence = false`,
`forced_failback_fence = false`, `dc_failback.api_read_only = true`,
`dc_failback.write_canary_verified = false` and
`dc_writer_replacement = null`. Keep DC MySQL read-only and the DC app
in normal mode with Quartz off. Leave reverse replication and its
attestation unchanged. Skip
DC write grants, the Cloud SQL fence, DC promotion and the writer canary.
With public health on DC and the Cloud Run maintenance pin in place,
follow [#86's step 6 route checks](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic),
skipping only the writer-canary checks. Match fresh public health to the
DC listener log and verify the live priority-10 DC API write deny. Then
set `dc_failback.route_api = true` in a separate interactive Terraform apply
with `dc_failback.route_health = true`. Verify the plan leaves Cloud Run
and the read-only verification host unchanged while moving the primary
and retained API hostnames to DC. Follow #86's signed read, exact paging
probe and signed write-deny checks on DC. While the API route is on DC,
verify and record that the DC API 5xx alert policy is active.

Whether the read-only rehearsal passes or is aborted, leave CI and
writers paused. With Cloud Run still pinned to maintenance and the
routes unchanged, restore normal mode and the recorded Quartz setting.
Verify the Ready revision uses the recorded digest and Quartz setting,
pin it by name at 100%, then return both routes to Cloud Run in one
interactive apply. Verify exact-revision public health, signed primary
and retained API reads, and the paging probe on Cloud Run. Confirm reverse
replication still runs, both DC MySQL read-only settings remain on and DC
Quartz remains off. If staging originally followed `LATEST`, restore that
policy only when both `status.latestCreatedRevisionName` and
`status.latestReadyRevisionName` equal the verified revision. Otherwise
keep the named pin and leave CI and writers paused. After restoring
`LATEST`, verify the revision still serves 100%. End both rehearsal snoozes and verify monitoring
is active before resuming CI and writers. Keep them paused if cleanup cannot
be verified.
A failed rehearsal still blocks production failback.
The canary-host checks below apply only to write-capable failback.
Pass the [API rate-limit preflight](#api-rate-limit-preflight) before
freezing writes or switching the API to DC.
Pass the [production paging preflight](#production-paging-preflight)
before freezing writes.
Before starting the rehearsal, verify #95 and #86 still agree on route scope and the paging probe target; earlier revisions disagreed on both.
Enabling the DC verification hostname requires both
`iap_synthetic_probe_service_account_email` and `iap_programmatic_client_id`.
Terraform also requires the client ID whenever the synthetic probe is
configured, even without the DC verification hostname.
Before freezing writes, verify the probe's grants and the shared client's
registration on the Cloud Run API, DC verification, and separate DC API
backends, as described by #86. Require the authenticated synthetic probe's
`GET /app/info` on both the Cloud Run main API host and the read-only DC
verification host to return HTTP 200 and app-info JSON without redirects
before freezing writes. Do not probe the main host during Cloud Run maintenance.

Pause all Liquibase job runs against Cloud SQL during failback: pause CI
deployments, ensure queued or in-flight deploy jobs cannot make changes, and
do not execute the job manually. Preflight blocks normal releases when the
service is in maintenance, but does not coordinate with concurrent Terraform
applies or detect every stage of failback.

Before putting Cloud Run in maintenance, preflight DC while its MySQL is
read-only and still replicating. Keep `dc_failback.route_health` and
`dc_failback.route_api` false in production. For these reads run the DC app with `MAINTENANCE_MODE=false`,
`QUARTZ_ENABLED=false`, and `USER_OWNERSHIP_ENFORCED=true`. From the designated
ops host, whose direct access is limited to exact `/health`, test
`GET /health` on the private listener with
`dc_failback.verification_domain` as TLS SNI and normal certificate
validation. Require HTTP 200 and `{"status":"UP"}` with the verification,
primary, and each retained API hostname as the Host header. Separately
verify DNS and the managed certificate for the IAP-protected DC verification
endpoint. Before opening the host mapping, complete the [IAP inheritance
preflight](https://github.com/COG-GTM/monolith-enterprise-application/blob/7d5618b57a43d298c15fac5728322dd8c6f53443/infra/gcp/README.md#iap-inheritance-preflight)
for the DC verification backend. Require a signed-in
browser `GET /user/{id}` as a permitted user and a separate authorized
service-caller read to return HTTP 200 from DC without redirects. The service
caller uses a Google-signed OIDC ID token for `iap_programmatic_client_id`.
Stop before entering Cloud Run maintenance if any check fails.

With DC still read-only and Quartz off, set only
`dc_failback.route_health = true` with `dc_failback.route_api = false`.
Review a separate interactive plan before changing the maintenance inputs.
Require only exact `/health` routing and its URL-map tests to change,
with no Cloud Run service or revision change. Apply only that reviewed
plan interactively. Require unauthenticated HTTP 200/UP on the primary
hostname and any configured `predns_hostname`; match a unique non-secret
User-Agent, Host and exact path in a fresh DC listener log for each.
If DC health verification fails before either fence or the maintenance
pin, pause CI and drain deploys. Set only `dc_failback.route_health = false`
and apply a reviewed, untargeted saved plan limited to exact `/health`
routing and its URL-map tests. Describe the live global `snowman` URL
map; require public health rules to point to `snowman-health` and the
API to remain on Cloud Run. Before declaring rollback complete, make an
unauthenticated HTTPS `GET /health` through the primary hostname and
through `predns_hostname` whenever configured, without following
redirects. Bypass proxies and pin both hostnames to the same Terraform
`load_balancer_ip`:

```sh
LB_IP=$(terraform output -raw load_balancer_ip)
curl --connect-timeout 10 --max-time 10 --silent --show-error --include \
  --noproxy '*' --resolve "${PRIMARY_HOST}:443:${LB_IP}" "https://${PRIMARY_HOST}/health"
```

If `predns_hostname` is configured, set `PREDNS_HOST` to that hostname and
repeat the probe with the same `LB_IP`:

```sh
curl --connect-timeout 10 --max-time 10 --silent --show-error --include \
  --noproxy '*' --resolve "${PREDNS_HOST}:443:${LB_IP}" "https://${PREDNS_HOST}/health"
```

For each required probe, require trusted TLS, HTTP 200, JSON `status: UP`,
and exactly one `X-Snowman-Health-Origin: cloud-run` response header. If the build
reports a revision, require it to match a revision with live traffic in
the Cloud Run service's `status.traffic`. Any failed required probe,
including a timeout, leaves rollback incomplete even when the URL map is
correct. Stop failback and
investigate. If the original DC health checks pass, keep health on DC
and do not apply either fence until all checks pass.

Use [an image with #89's maintenance and Quartz switches](https://github.com/COG-GTM/monolith-enterprise-application/blob/6149715d56d6f895360da545178cf7124d18dd10/README.md#clustering)
or a later image that retains both. Start time-bounded snoozes for the
Cloud Run API 5xx and signed-in IAP paging alerts before applying the
maintenance revision: latest routing could start returning 503 before
the explicit pin. Keep public uptime and DC alerts active, and end both
snoozes if failback is abandoned. Announce the freeze and pause writers.
Set
#86's Terraform inputs `maintenance_mode = true` and `quartz_enabled = false`
to deploy a Cloud Run revision with `MAINTENANCE_MODE=true` and
`QUARTZ_ENABLED=false`. Verify it is the latest ready revision, pin 100% of
Cloud Run traffic to it by name (not `LATEST`), and remove older revision
tags. Use #89 `5479dc1` or equivalent: protected requests reaching the app
with no valid assertion return HTTP 401 before the drain; authenticated
requests reaching the drain return HTTP 503 with `Retry-After: 60`. Keep
public health on read-only DC throughout the drain. Wait for in-flight
writes and Quartz work to drain, older instances to stop, and DC
replication to catch up through the last Cloud Run write.
In the write-capable staging drill, compare the exact Cloud SQL
`QRTZ_FIRED_TRIGGERS` row recorded before the kill to the row on DC
after catch-up and before revoking workload grants or stopping or
removing the reverse channel. If it is missing or differs, stop and
rerun the drill without starting DC Quartz.

Use the reverse-replication channel established at cutover. For planned
failback the named maintenance pin is the API fence; leave
`forced_failback_fence = false` (no HTTP 502 rule).
For [outage-forced failback](https://github.com/COG-GTM/monolith-enterprise-application/blob/296f3029553a0bcea847f044864aa83759785c7e/infra/gcp/README.md#outage-forced-failback-fence),
set `forced_failback_fence = true` and
`restore_workload_iam_under_forced_deny = false`. Save and review the
API fence plan targeting only
`google_compute_security_policy.app["app"]` and, if pre-DNS exists,
`google_compute_security_policy.app["predns"]`. Reject any other resource
changes before applying that exact saved plan.
Set `cloud_sql_failback_fence = true` and, with DC still read-only, follow
[#86's Cloud SQL fence and binlog/GTID audit](https://github.com/COG-GTM/monolith-enterprise-application/blob/ba245d1980385fe865db13da98e6e8dd62ab031e/infra/gcp/README.md#cloud-sql-database-fence-for-both-failback-paths):
finish any in-flight Liquibase runs and require the configured, rehearsed
`api_rate_limit` before the targeted
`google_project_iam_member.cloud_sql` apply. Without it, the targeted
plan does not revoke the workload IAM grants. Stop unless the plan
shows exactly those revocations and the live fence is verified. Revoke
workload database privileges as directed, drain Cloud SQL sessions and verify DC applied the captured
boundary. Stop the replica channel without resetting it and audit the
binlog interval and final Cloud SQL state before removing the channel or
letting DC accept writes. Stop if the fence, catch-up or audit cannot be
verified. Cloud SQL must be reachable for the final GTID/binlog audit
and source recheck. If it is unreachable, leave DC MySQL read-only and
the API off DC. Recover in GCP with Cloud SQL HA failover or point-in-time
recovery into a fresh instance. Promotion without the audit requires an
explicit owner decision outside this runbook; there is no unaudited
promotion procedure here. The separate return-to-Cloud-Run path below still
uses its own write block.

### Hand off the Cloud Run API fence

Use [#86's API fence handoff](../../infra/gcp/README.md#hand-off-the-cloud-run-api-fence)
for return-target and PITR adoption. Before a production handoff, pass
the staging rehearsal on the primary policy and on the pre-DNS policy if
configured for the return. In the Cloud Run-only PITR rehearsal, enter
step 2 with `forced_failback_fence = true`,
`cutover_reverse_replication_verified = false`, and
`cutover_reverse_replication_instance_name = null`. Record each applicable
live policy after step 2 with priority 0 present and again after step 3
with priority 0 absent. Both captures must show the same non-preview
priority-10 `deny(502)` with the exact expression below. It blocks
non-GET/HEAD requests and the project delete path on all methods.
Cloud Armor can return HTTP 502 or 403 for TRACE or TRACK before Jetty
returns HTTP 405. Those methods do not substitute for the priority-10
evidence below.

```text
(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')
```

Stop before production if the staging evidence is missing or fails.

Keep maintenance on, Quartz off,
both routes unchanged, and routine writes, Liquibase runs, and CI paused.
Use a separate, securely stored plan for
each apply: save with `terraform plan -out=FILE`, review with
`terraform show FILE`, and apply only that reviewed file with
`terraform apply FILE`. Verify the live result before proceeding.
**Saved-plan review enforces this order; Terraform does not.** Stop on
an unexpected plan or live state. These are not the evidence-only image
preflight plan, which must not be applied.

1. **Restore workload IAM.** Have the DBA restore the recorded MySQL
   grants at their original scopes and verify them with `SHOW GRANTS`.
   If the outage prevented a failback grant audit, use the last approved
   Cloud SQL grant record for those workloads (the cutover baseline or a
   later approved grants audit). If no approved baseline is available, stop;
   Terraform's Cloud SQL IAM bindings are not a MySQL privilege baseline.
   Clear `cloud_sql_failback_fence`. If the unconditional priority-0
   deny is active, keep `forced_failback_fence = true` and set
   `restore_workload_iam_under_forced_deny = true`. Terraform allows
   this override only with the forced deny enabled, the SQL fence
   cleared, maintenance on, and Quartz off. Target
   `google_project_iam_member.cloud_sql` in the saved plan. Verify any
   forced deny remains live on the primary and configured pre-DNS Cloud
   Run API policies before and after applying. Use #86's dedicated gate,
   with `FORMER_INSTANCE` set to the recorded former instance. From the
   repository root:

   ```bash
   (
     set -o pipefail
     terraform -chdir=infra/gcp show -json workload-iam-restore.tfplan |
       jq -e --arg former "$FORMER_INSTANCE" -f infra/gcp/workload-iam-restore-plan.jq
   )
   ```

   The plan may create missing bindings from the four workload IAM
   grants scoped to the adopted instance. It may replace an existing
   binding only with maintenance on and Quartz off and either the forced
   deny live or, after DC retirement, the live read-only deny.
   Change only the condition's instance name from the former instance;
   the gate treats empty and unset optional condition fields as equivalent.
   Reject standalone deletes or other resource changes.
   The reverse-replication saved-plan gate still rejects replacements;
   do not use it for this step. After IAM propagates, verify all four
   conditions name only the adopted instance and neither workload has
   effective access to the former primary through direct, inherited, or
   group grants. Complete this step before applying connector or
   revision changes that depend on workload IAM.
2. **Install the read-only policy.** After verifying the new
   maintenance pin and both workloads' login to the adopted instance,
   set `return_api_read_only = true`
   without changing either forced-deny input or removing the priority-0
   rule. Allow only the addition of the priority-10 write deny on the
   primary and configured pre-DNS policies and temporary CI policy-read
   access, if configured. Describe each live policy and record a
   non-preview `deny(502)` at priority 10 with the exact expression shown
   above, including the project delete path. Confirm any
   priority-0 forced deny is still live and unchanged. A request cannot
   prove the priority-10 rule while the priority-0 rule denies all methods.
3. **Remove only the forced deny, if active.** After verifying step 2,
   set `forced_failback_fence = false` and
   `restore_workload_iam_under_forced_deny = false`. Require the same
   verified priority-10 rule before and after in the saved plan for every
   affected policy. Reject a plan that adds that rule in the same apply
   as removing priority 0, or changes IAM, routing, or anything else.
   After applying, verify priority 0 is absent and priority 10 is unchanged.

<a id="priority-10-log-evidence"></a>

**Priority-10 log evidence.** Send a signed `GET /project/{id}/delete` using
a verified unused numeric project ID and a signed non-GET/HEAD write canary
with disposable data. Require HTTP 502 and a matching load-balancer request
log for each. Correlate hostname, method, path, and a unique non-secret
User-Agent for each probe. Require
`jsonPayload.enforcedSecurityPolicy.outcome="DENY"`,
`jsonPayload.enforcedSecurityPolicy.name` equal to `snowman` on the primary
or `snowman-predns` on pre-DNS,
`jsonPayload.enforcedSecurityPolicy.priority=10`, and
`jsonPayload.statusDetails="denied_by_security_policy"`.
An HTTP 502 alone is not evidence. Keep the fence in place and routine
writes and CI paused if either log is missing or differs.

For return from DC, collect both logs and require a signed
`GET /user/{id}` to return HTTP 200 with the expected authorized record
on the primary and, if configured, pre-DNS hostnames in staging and production.
Run these probes only when the hostname reaches the Cloud Run policy and
serves the verified non-maintenance revision. Retain staging logs from
each applicable hostname before proceeding in production.
The `snowman-predns` backend exists only when `predns_hostname` is set.
If pre-DNS was never configured or has been retired, require only primary
evidence and skip all pre-DNS probes and logging changes. Otherwise, pre-DNS
request logging is normally disabled; follow [#86's fence handoff](../../infra/gcp/README.md#hand-off-the-cloud-run-api-fence)
to verify the password-query exclusions on all applicable sinks, enable
full pre-DNS request logging temporarily with routine traffic paused, and
verify it is disabled again after the probes, even on failure, before
any further Terraform apply. For [PITR recovery](#pitr-during-the-rollback-window),
run the probes on the primary only, never sending PITR writes to pre-DNS.
Keep this deny through the route changes and all post-switch checks.
The primary-only `cutover_api_read_only` setting does not substitute for
it.

### PITR during the rollback window

HA failover preserves the instance and connection name. For PITR, follow
[#86's recovery procedure](../../infra/gcp/README.md#outage-forced-failback-fence).
Keep writers paused, DC read-only, and the API off DC. Pause CI and routine
Liquibase runs and verify in-flight deployments and migrations have finished.
Before changing the maintenance inputs, test the read-only DC listener
using [#86's DC failback health checks](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic).
If the listener is healthy and public health is not already there, save a
separate untargeted plan that sets only
`dc_failback.route_health = true`, leaving `dc_failback.route_api = false`.
Require only exact `/health` routing and its URL-map tests to change and
reject any Cloud Run service or revision change. Apply only that reviewed plan.
Require public `GET /health` to return HTTP 200 with `status: UP` and
correlate it with a fresh DC listener log entry. Stop if verification fails.
If the listener itself cannot serve healthy `/health`, record the failure
and take step 1 of the [Cloud Run-only branch](#recover-when-dc-cannot-serve-health)
instead. Do not use that branch to bypass an unverified DC routing plan.
Keep the public HTTPS health uptime alert active and verify
`notification_channels` routes failures to on-call in production.
Only after verifying public health on DC or selecting the Cloud Run-only
branch, set the recovery Terraform inputs
`maintenance_mode = true` and `quartz_enabled = false`, then set
`cutover_reverse_replication_verified = false` and
`cutover_reverse_replication_instance_name = null`. Before adopting the
restore, apply only the
[forced API deny policy change](../../infra/gcp/README.md#apply-the-forced-api-deny)
if not already live. Verify the priority-0 deny on every configured Cloud
Run API policy. Do not apply the shared database fence or switch the API
to DC. With the forced deny live, import the restored instance as the
active `cloud_sql_instance_name` and recreate or import its app and
Liquibase database users. Complete step 1 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence), keeping the forced
deny live, before applying the connector or revision changes. Repoint both
connectors. Update the affected protected
GitHub environment's `CLOUD_SQL_INSTANCE_NAME` to the restored instance
name and verify it matches Terraform's active instance before dispatching
CI against the restored database. Keep normal releases paused through
recovery.
Verify and pin a new maintenance revision with Quartz off that targets
the restored instance. Verify both workloads can connect and log in to the restored
instance. In both rollback-window PITR branches, stop the reused
return-target adoption procedure here. Do not run its final API fence
handoff steps 2 and 3; follow the applicable PITR sequence below instead.
Do not run the DMS promotion or DC API routing steps.
If using the Cloud Run-only branch, continue at step 2 below instead of
rebuilding DC reverse replication now.

Before capturing the final GTID sets or enabling Quartz, complete the
[former-primary drain checks](#verify-the-former-primary-drain), not the
retirement steps. Keep the maintenance pin and denies in place.
Before any reseed or channel reset, stop the DC reverse-replication
channel and confirm it is idle: both replication threads are stopped, no
queued relay work remains, and channel status shows no active apply.
Only then capture the executed GTID sets on fenced DC and restored Cloud
SQL. With former-primary writes stopped, capture its final executed GTID
set if reachable. Record
`GTID_SUBTRACT('<DC_EXECUTED_GTID_SET>', '<RESTORED_GTID_SET>')` and verify a
backup preserving the DC data and available binlogs for that difference.
Separately identify commits absent from both DC and the restore with
`GTID_SUBTRACT(GTID_SUBTRACT('<FORMER_PRIMARY_EXECUTED_GTID_SET>', '<RESTORED_GTID_SET>'), '<DC_EXECUTED_GTID_SET>')`.
Preserve the former primary's available binlogs or exports for that
delta; the DC backup cannot account for commits that never replicated.
With the DBA and data owner, reconcile or reapply valid changes from both
deltas under the write fences and verify against the preserved evidence.
Never mark unapplied GTIDs as executed. If the former-primary boundary
is unavailable or a post-restore-point transaction cannot be read and
reconciled, record the evidence gap and any affected GTIDs as unknown
loss. Require explicit, recorded data-owner approval for unknown loss or
any unrecovered valid commit before continuing or reseeding DC. Otherwise
stop with DC untouched.

Before rebuilding DC reverse replication, complete step 2 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence): install and verify
the priority-10 write deny on the primary and any configured pre-DNS
Cloud Run API policies. Keep the priority-0 forced deny live throughout
the rebuild and until re-attestation is complete.

Before leaving maintenance or enabling Quartz, rebuild DC replication
from a consistent seed and fresh GTID boundary on reconciled Cloud SQL,
not the old channel. Before starting the rebuilt channel, use the
[version-specific channel setup](../../README.md#mysql-replication-commands-by-version)
and verify on DC that `GTID_SUBSET('<SEED_EXECUTED_GTID_SET>', @@GLOBAL.gtid_executed) = 1`.
Require both replication threads healthy, the new boundary applied, zero lag,
the DC scheduler stopped, and no Quartz check-ins on the restored instance
newer than 22.5 seconds. With routine writes fenced, run the
[insert and delete marker check](#verify-live-reverse-replication) from the
restored instance and require both GTIDs and their row changes on DC.
Only then set
`cutover_reverse_replication_verified = true` and name the restored instance
in `cutover_reverse_replication_instance_name`. Do not start DC failback
before that fresh attestation; keep fences in place if any check fails.

After re-attesting, keep routine writers and CI paused and leave
`dc_failback.route_api = false`. With the maintenance revision still
pinned, complete step 3 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence) without changing
routes or opening writes.
Require the verified read-only DC health route before setting
`return_tag_access` to `prepared` or `private`. Keep health on DC until
tag access is `disabled` and the public Cloud Run invoker is restored.
Adapt the [tagged return checks](#verify-the-private-return-tag)
to the restored target: only after the verified drain and reconciliation,
stage the approved digest with no traffic, `MAINTENANCE_MODE=false`, and
`QUARTZ_ENABLED=true`; verify the exact revision, database
target, and Quartz startup through the private tag and pinned verifier.
Pin 100% of Cloud Run traffic to the verified recovery revision by name,
remove the temporary tag and verifier access, and restore public health
to Cloud Run. Do not route API traffic to DC.

#### Recover when DC cannot serve health

Follow [#86's Cloud Run-only PITR branch](../../infra/gcp/README.md#recover-when-dc-cannot-serve-health):

1. Before the shared maintenance, forced-deny and IAM adoption steps,
   confirm `dc_failback.route_api = false` and leave any live deny in place.
   If private tag access was prepared or enabled, close it without changing
   either route; verify the default URL is disabled and the public health
   invoker is restored. If public health is on DC, move it back before
   setting the forced API fence if the deny is not live yet. If health is
   on DC and the deny is already live with
   `restore_workload_iam_under_forced_deny = false`,
   keep both routes and the deny unchanged. With writers, CI and Liquibase
   paused and drained, apply the four pending app and Liquibase Cloud SQL
   IAM grant deletions separately with an interactive
   `terraform apply -target=google_project_iam_member.cloud_sql`. Reject
   any change other than deleting the remaining former-primary grants
   (or a no-op if already gone). Verify priority 0 is still live and the
   grants are gone. Do not revoke SQL privileges, alter reverse replication
   or set `cloud_sql_failback_fence` in this step.
   For the health move, keep `pitr_cloud_run_only = false` and save a
   separate untargeted plan setting only
   `dc_failback.route_health = false`. Approve only the exact `/health`
   route and its URL-map tests moving to Cloud Run; reject changes to API
   routing, fences, or the Cloud Run service or revisions. Apply only that
   plan. Describe the live URL map
   (`gcloud compute url-maps describe snowman --global --project="$GCP_PROJECT_ID"`)
   and confirm the primary hostname's exact `/health` rule points to
   `snowman-health` and its API still points to the Cloud Run API backend.
   Stop if routing is not verified; the old revision need not be healthy.
   With both public routes confirmed on Cloud Run, set `pitr_cloud_run_only = true`.
   Leave the rollback window open and keep `return_tag_access = "disabled"`
   and the default Cloud Run URL disabled. Skip private tag verification.
   Confirm DC is isolated from writes and Quartz is stopped; do not reseed
   DC. Record that DC failback is unavailable. Complete the shared steps
   above only through the verified maintenance pin and both workload
   logins. Leave reverse-replication attestation cleared and priority 0
   live through reconciliation and verification of the pinned recovery
   revision in steps 2 and 3.
2. With priority 0 still live, require public primary-host health to
   report `UP` and the pinned Quartz-off maintenance revision exactly,
   and a signed primary API GET to return HTTP 502. Complete the
   [former-primary drain checks](#verify-the-former-primary-drain), then
   [establish the final commit boundary and reconcile](#reconcile-through-the-final-commit-boundary).
   Use any available DC evidence without overwriting DC. Do not retire
   the replica or repeat IAM restoration.
3. Install and verify the priority-10 write deny with priority 0 still
   live. After the drain and reconciliation checks pass, stage the approved
   digest with `MAINTENANCE_MODE=false`, `QUARTZ_ENABLED=true`, no traffic and
   no tag, then pin it by name under priority 0. Leave Terraform in
   maintenance with Quartz off until the forced deny is removed. Verify
   the serving revision, restored database target, exact public health
   and Quartz check-ins. In the separate fence handoff apply, remove
   priority 0, retain priority 10 and set `maintenance_mode = false`
   and `quartz_enabled = true` to match the verified revision. Reject
   any refreshed saved plan that changes the Cloud Run service or revisions.
   Immediately before applying it, describe the live service and named
   revision. Require the Ready revision to remain pinned by name at 100%
   and both the live template and revision to match the approved image
   digest, restored connector target and verified environment. If anything
   drifted, leave priority 0 live and stop. Otherwise apply only that
   reviewed plan. Run the
   [primary-host PITR checks and LATEST handoff](#verify-pitr-recovery-on-the-primary-hostname).
4. Leave `pitr_cloud_run_only` enabled after normal traffic resumes.
   Later re-attestation is outside this path's recovery time objective.
   Before restoring
   DC failback, repair DC, schedule a separate freeze, pause writes and
   CI, and return Cloud Run to maintenance with Quartz off. Drain its
   schedulers, then rebuild and verify reverse replication from the
   current Cloud SQL primary using a fresh boundary, both marker GTIDs,
   zero lag and the Quartz checks above. Clear `pitr_cloud_run_only`
   only after re-attesting against the current instance. If retiring DC
   instead, leave it enabled until the [retirement saved plan](#retire-the-dc-reverse-replica)
   clears it while closing the rollback window and attesting retirement.
   Do not clear it on its own with the recovery revision active.

#### Verify PITR recovery on the primary hostname

With the write deny still live, require public health UP for the pinned
revision and fresh Quartz check-ins only from that revision. Run PITR canaries through the **primary
IAP API hostname only**, not the pre-DNS or DC verification hostname.
Keep routine writers and CI paused throughout:

1. With the deny in place, require a signed `GET /user/{id}` to return
   HTTP 200 with the expected authorized record. Choose a uniquely named
   disposable client (at most 30 characters) and verify it is absent
   from restored Cloud SQL. With an approved IAP identity authorized to
   create and delete clients, send a signed JSON `POST /client/new`
   with `clientId: 0`, that `clientName`, and `projects: []`, without
   `Sec-Fetch-Site`. Collect [priority-10 log evidence](#priority-10-log-evidence)
   for that POST and a signed project-delete GET on the primary only.
   Verify the client row is still absent.
2. Keep the recovery revision pinned and leave `return_api_read_only = true`.
   Before opening the listener, require both Cloud Run routes, private tag
   access disabled, both forced and Cloud SQL fences off, and the verified
   isolated audience already present on the pinned revision. Open the
   [isolated final-hostname listener](../../infra/gcp/README.md#isolated-final-hostname-browser-writer-canaries)
   with only the named IAP canary user. Verify the public HTTP 502 and
   corresponding priority-10 deny log, and the isolated IAP rejection of
   an unapproved signed-in user. From the actual browser resolving the final
   hostname to the isolated IP, repeat the read; require HTTP 200 and the
   same expected record. Reconfirm the row is absent, then send the same
   signed write once without modifying the browser's fetch metadata.
   Require HTTP 200 and exactly one matching row in restored Cloud SQL.
   Record its generated ID, verify it still matches the exact recorded
   name and no projects reference it, then send signed
   `DELETE /client/{id}`. Require HTTP 200 and verify the row is gone.
   Close the isolated listener and verify it is unreachable while keeping
   the public deny active. If a probe fails, close the listener and keep
   or restore the full public block.
3. After canaries and cleanup pass, require that both latest-created and
   latest-ready still name the verified recovery revision. Using the
   affected environment's service, project and region, run:

   ```sh
   gcloud run services update-traffic "$CLOUD_RUN_SERVICE" --to-latest \
     --project "$GCP_PROJECT_ID" --region "$GCP_REGION"
   ```

   Describe the service and confirm that 100% `LATEST` traffic
   resolves to that same revision. Repeat the exact-revision health and
   signed read and write-deny checks through the primary hostname, and
   confirm Quartz check-ins are still fresh and only from that revision.
   Only then clear the public deny in a separate reviewed apply and run
   the [post-fence reader and writer checks](#post-fence-reader-and-writer-checks)
   on the primary hostname. If the handoff or these rechecks fail,
   restore the write deny and the exact verified
   recovery pin, verify both live, and stop.

If any earlier check fails, restore the write deny and verified
maintenance pin; keep routine writers and CI paused and, during the rollback
window, keep DC fenced. Never retry a POST whose outcome is unknown.
If the POST gets no response, verify the restored deny is live and wait
for in-flight writes to drain before rerunning the exact-name lookup on
restored Cloud SQL. An earlier absence does not rule out a late commit.
If the response was lost or API cleanup is unavailable, have the DBA
delete only the exact verified ID
and name on restored Cloud SQL after confirming a unique match with no
referencing projects. If the identity or uniqueness is uncertain, stop
without deleting anything. Resume routine writers and CI only after the
canaries, cleanup, `LATEST` rechecks, and post-fence checks pass.

#### Timed staging PITR rehearsals

Before production cutover, time both paths with the rollback window open:

- **Healthy DC:** Use a restore point behind transactions already applied
  on fenced, read-only DC. Record proof DC was ahead. Also exercise the
  primary-only delta using the final marker described below. Preserve and
  reconcile both deltas and rebuild and re-attest reverse replication
  before normal traffic resumes.
- **Cloud Run-only:** Start with public `/health` on the read-only DC
  listener, then make that listener unavailable. Apply the separate
  health-only saved plan back to Cloud Run and verify the live URL map.
  Keep API routing on Cloud Run and private tags disabled. With priority 0
  still live, record public primary-host health `UP` for the exact pinned
  maintenance and recovery revisions in turn and a signed primary API
  GET returning HTTP 502.

For each drill, record RTO from the simulated outage until the primary-host
canaries and `LATEST` rechecks pass and Cloud Run serves normal traffic.
Record start and end times and route, revision, and fence evidence.
For each drill, pause or deny all other staging writers and drain their
in-flight transactions before writing a marker to the Cloud SQL primary.
In the healthy-DC drill, once DC has applied the earlier test
transactions, stop the reverse-replication channel at an idle boundary
before writing the marker. Keep apply stopped through reconciliation so
the marker cannot reach DC; keep DC read-only and serving health.
Record the marker's acknowledgement timestamp independently, stop the
marker writer, and inject the outage immediately after acknowledgement
with all staging writes still paused or denied. Record the injection
timestamp, time elapsed since acknowledgement, and rehearsal write-log
evidence that no later write was acknowledged.
Before reconciliation, calculate the rehearsal RPO as the gap from the
restore-point timestamp to that last acknowledged primary write **plus**
the measured delay from acknowledgement to outage injection. Record the
restore-point timestamp; do not substitute the DC replica's timestamp.
In the healthy-DC drill, keep the fenced former primary accessible for
post-outage inspection. Record the marker transaction's GTID and verify
it is in the former primary's final post-drain GTID set but absent from
both DC and the restored instance. Require the primary-only reconciliation to find that
transaction in the preserved evidence, recover the marker on the restored
instance, and verify its exact identifier and contents before reseeding
DC. A missing or mismatched synthetic marker fails the drill; data-owner
loss approval is for actual PITR data loss only.
Missing evidence, RPO over five minutes, or RTO over one hour on either
path blocks production cutover.

### PITR after DC retirement

Follow [#86's post-retirement PITR procedure](../../infra/gcp/README.md#recover-with-pitr-after-dc-retirement)
only after the rollback window is closed and `reverse_replica_retired = true`.
Leave the live reverse-replication attestation cleared and both failback
fences off. Do not run DC GTID, replication, or scheduler checks, route
anything to DC, or enable private tag verification.

Pause routine writes, CI and Liquibase, and wait for in-flight work to
finish. Set maintenance on and Quartz off. Apply and verify the targeted
priority-10 `return_api_read_only` deny on the configured Cloud Run API
policies before adopting the restored instance. Restore and retarget
workload IAM under that deny using the dedicated step 1 saved-plan gate,
repoint both connectors, update the protected `CLOUD_SQL_INSTANCE_NAME`,
and verify workload logins and the Quartz-off maintenance pin against
the restored instance. Require public health on the primary hostname to
report that exact maintenance revision UP.

Complete the [former-primary drain checks](#verify-the-former-primary-drain)
and [reconcile through the final commit boundary](#reconcile-through-the-final-commit-boundary).
Only then stage the approved digest with `MAINTENANCE_MODE=false`,
`QUARTZ_ENABLED=true` and no traffic.
Check the resolved digest, database target and runtime settings before
pinning it by name under the write deny. Complete the
[primary-host PITR checks and LATEST handoff](#verify-pitr-recovery-on-the-primary-hostname)
before resuming CI or writers. On failure, keep or restore the write deny
and verified maintenance pin; do not fall back to DC.

#### Verify the former-primary drain

Have the DBA preserve available binlogs and exports from the former
Cloud SQL primary and record the restore point. Do not start reconciliation.

Before deploying any Quartz-enabled revision, remove all tags, traffic
and minimum instances from former-primary revisions or delete them.
Inventory all such revisions, including untagged ones. Confirm zero
active or idle instances and no new Quartz starts in their logs. If the
former primary is reachable, confirm there are no fresh scheduler
check-ins or live fired triggers. If it is unreachable, record the
post-drain Cloud Run metrics and logs and verify there is no remaining
workload connector path: grants are scoped only to the restored instance
with no equivalent inherited access, or the former primary is stopped.
On all PITR paths, stop if drain evidence is missing. Do not create a
Quartz-enabled recovery revision before the drain is verified, even
with `--no-traffic`: a tagged or traffic-referenced revision with a
revision-level minimum instance and always-allocated CPU can start its
scheduler without an HTTP request.

#### Reconcile through the final commit boundary

After verifying the drain, confirm no other writers can commit on the former
primary, then record its final executed GTID set or committed binlog position.
If the primary is unreachable, use preserved logs only if they establish
that final boundary. With writes fenced and Quartz off, account for every
commit from the restore point through the boundary, including late Quartz
commits. Reconcile or reapply valid changes, verify against the preserved
evidence and recheck if coverage is incomplete. Do not blindly replay the
transaction that triggered recovery. Any unrecovered valid commit needs
recorded data-owner approval. An unreadable post-restore-point transaction
is unknown loss even with a known final boundary. Record its affected
GTID or binlog position and stop until the data owner explicitly approves
that unknown loss and the approval is recorded. If the boundary cannot
be established, record what could not be verified and stop unless the data owner
explicitly approves the unbounded loss beyond the verified evidence.
Record that approval; approval for a known delta does not cover it.
Keep Quartz off and do not serve normal traffic until this check passes.

### Continue the audited failback

After the audit and channel removal, keep the API off DC, keep
`read_only = ON`, and keep all non-DBA writers blocked and drained.
Set `dc_failback.api_read_only = true` and
`dc_failback.write_canary_verified = false`. Configure
`dc_writer_replacement` with a distinct hostname, `failback_canary = true`,
and exactly one dedicated IAP principal in `iap_members`. Follow
[#86's failback canary setup](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
for DNS, TLS, IAP OAuth, and the DC app audience; do not change Cloud
Run's audience. Verify effective access is limited to the canary principal.
Do not send canary writes yet. Temporarily
turn `super_read_only` off only for the DBA to restore the exact DC app
and Liquibase write grants, then turn it back on. Do not alter the
replication account. Compare both accounts' `SHOW GRANTS` against the
original scopes; stop if any grant is missing or broader. Reconfirm that
the Cloud SQL fence holds, the source GTIDs and workload sessions are
unchanged, and the reverse channel is stopped and reset. Only then clear
both DC read-only flags and verify both global values are 0 before starting
Quartz or the canary.
Start the Quartz-enabled DC app on a separate loopback port on the
TLS listener host with `HTTP_BIND_ADDRESS=127.0.0.1`,
`MAINTENANCE_MODE=false` and `USER_OWNERSHIP_ENFORCED=true`. Keep the
Quartz-off instance serving health until the new upstream is healthy and
its loopback bind is verified. Switch the existing TLS listener without
changing the NEG, then recheck the header overwrite and public health.
Keep Cloud Run in maintenance during the switch.
Before routing, verify the running DC process's `IAP_ADMIN_SUBJECTS` exactly
matches the applied production Terraform `iap_admin_subjects` list (empty
means empty). Repeat the check if the process or list changes.
Repeat the private-listener checks before either routing apply if the
listener, certificate, or hostnames have changed since the last check.
After reopening DC, and before moving API traffic, empty
`dc_verification_reader_iap_members` and remove any former readers from
`dc_verification_iap_members` in a separate apply. Follow
[#86's live-policy check](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
to verify former readers cannot inherit access. Before switching API
traffic, require a read without redirects through the
verification hostname to return IAP-generated HTTP 403 with
`X-Goog-IAP-Generated-Response: true` for each removed reader. Require an
approved migration operator still gets HTTP 200.

After the DC checks pass, keep `dc_failback.route_health = true` with
`dc_failback.route_api = false`. #86 pre-provisions `iap_access_members` grants on
the DC API backend for the primary and retained hostnames. The separate DC
verification backend uses `dc_verification_iap_members` for operator grants
and `dc_verification_reader_iap_members` for temporary reader grants.
These grants do not move API routes. Cloud Armor allows `GET` and `HEAD`
on the verification backend's exact read paths; run the signed-in checks
as `GET`. The verification hostname remains read-only throughout.
Before the API switch, require
a successful public `GET /health` and match its unique, non-secret
User-Agent, primary Host, and exact path in a fresh DC listener access log
entry. A passing uptime check alone does not prove DC served it. Verify
the live non-preview priority-10 `deny(502)` on `snowman-dc-api` for
non-GET/HEAD requests and for the project delete path on every method.
On the canary hostname, require a successful signed
read by the dedicated principal and an IAP-generated 403 on a signed
read by an ordinary API caller. Stop if any check fails. Only then switch
API routing to DC. Follow
[#86 for the routes moved by `dc_failback.route_api`](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
and [#95 for cutover acceptance checks](https://github.com/COG-GTM/monolith-enterprise-application/blob/devin/task-8-observability-slos/infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic).
While `route_api` is on, a separate 5xx alert policy watches DC API traffic
without changing the Cloud Run API policy.
If post-switch verification fails, freeze DC writes, end both failback
snoozes if still active, and apply `dc_failback.route_api = false` to restore
the API route to Cloud Run. Clear `dc_failback.write_canary_verified` and
remove the temporary canary route if present. Verify it is gone and
drain in-flight canary writes before any exact-row lookup. Verify the
Cloud Run API 5xx and main signed-in
IAP synthetic paging policies are enabled and unsnoozed.
For planned failback, keep public health on DC: the fenced Cloud Run app
cannot query Cloud SQL. Verify public health and the maintenance response
on restored API routes, then stop the cutover. Do not reopen Cloud Run writes.

<a id="dc-failback-write-canary"></a>

Once the primary API route is verified on DC, keep routine writers paused.
Require signed reads to succeed and a harmless signed non-GET/HEAD request
to receive Cloud Armor HTTP 502 on the primary and every retained API
hostname. Recheck that an ordinary IAP caller is denied on the temporary
canary hostname. Use only that hostname and its dedicated programmatic
IAP principal to create and delete the disposable row. Do not use the
primary API hostname, the DC verification hostname, or the private Jetty
listener. Record an approved,
run-specific name (at most 30 characters) and verify it does not exist in
DC MySQL. Send one `POST /client/new` with `Content-Type: application/json`
and the exact recorded name:

```json
{"clientId":0,"clientName":"failback-20261201T120000Z","projects":[]}
```

Require HTTP 200 and exactly one matching `client` row by `client_name`
in DC MySQL. Record its generated ID. If the response is lost or either
check fails, do not retry the POST. Keep routine writes paused, roll back
the API route as above, keep public health on DC, and use the DBA cleanup
below. Do not use `POST /project/create`: it leaves `project.client_id` unset.

Check that the recorded ID still identifies the disposable client by name
and that no projects reference it, since client deletion cascades to
projects. Send `DELETE /client/{id}`, require HTTP 200, and confirm the row
is gone in DC MySQL. If the response was lost, failback was aborted, or API
cleanup is unavailable, have the DC DBA look up the exact pre-recorded name
using `SELECT id FROM client WHERE client_name = ?` with the name bound.
If one row matches, verify no projects reference it and delete only the row
with that ID and name. If multiple rows match or the name differs, stop
and reconcile without deleting any rows. Repeat the lookup and require
zero rows.

After the canary and exact-row cleanup pass, clear `dc_writer_replacement`
and apply removal of the temporary hostname route, backend, and grants
while the public DC deny is still live. Verify that the hostname no
longer routes to that backend and remove its audience from the DC app
and recorded configuration. In a separate interactive apply, set
`dc_failback.api_read_only = false` and
`dc_failback.write_canary_verified = true`. Verify that the plan removes
the DC priority-10 deny without changing routes or Cloud Run fences.
Verify the live policy and signed reads before resuming routine writes.

Only after health and API traffic are on DC and all post-switch checks
(including the writer canary and cleanup) pass,
restore `require_cloud_sql_connector = true` in a separate database-only
apply that leaves both routes, the replication user, and its secret untouched.
Wait for Cloud SQL to recover and verify IAM-authenticated connector access.
Then clear `reverse_replication_host` and `reverse_replication_grants_verified`
in a separate gated cleanup plan to remove the user and secret. Keep Cloud Run
in maintenance and Liquibase runs against Cloud SQL paused while DC is authoritative.

Follow [#86's return procedure](https://github.com/COG-GTM/monolith-enterprise-application/blob/d7c7040a2ce4bc63ceb9bd38908202183ac3c44b/infra/gcp/README.md#return-traffic-to-cloud-run)
and rehearse the full return in staging before production. Do not start an
outage-forced return until Cloud Run can create revisions again and the live
unconditional deny has been verified. While waiting, leave both public
routes on DC and keep the Cloud Run API and former database fenced.
Pass the [API rate-limit preflight](#api-rate-limit-preflight) before freezing
writes, and pass the [production paging preflight](#production-paging-preflight)
for production. Provision a fresh Cloud SQL destination and a new continuous DMS job from DC outside
the foundation Terraform. Let the job finish its initial load and enter
CDC before freezing writes. Keep the former Cloud SQL primary fenced and rehearse the
Terraform state handoff without replacing or deleting either database.
Before the freeze, run `SELECT VERSION();` on DC and the unpromoted target.
Require a replication-compatible MySQL 8.0 pair with Cloud SQL no newer
than DC, comparing numeric major, minor, and patch. Verify the maintenance
deny period covers return through the rollback window; for a
Terraform-managed target the optional `deny_maintenance_period` input
uses UTC dates and time and allows at most 90 days. Verify
`snowman_replication_probe.markers` has the same definition on both.

Before freezing production writes for return, deploy the exact approved
return digest in the separate staging rehearsal. With staging health
routed to Cloud Run rather than DC, check the serving revision's
`status.imageDigest` and record the result of HTTPS `GET /health` without
following redirects: HTTP 200, JSON `status: UP`, and `revision` equal to
that serving revision. Before freezing, if registries are isolated, have
an approved operator copy the exact manifest from the staging `snowman`
image into the target `snowman` repository and verify the destination
digest is unchanged. Confirm the image is readable there by digest.
Compare the digest with the selected candidate immediately before freezing,
and have the approver set `APPROVED_RETURN_APP_DIGEST` in the protected
target environment from the staging record. Missing evidence, a digest
mismatch, or an unavailable target image blocks the freeze. Production
CI compares the requested digest with that recorded digest but cannot
query the separate staging project with its scoped identity. The staging
record does not replace the in-VPC production tag check.

Before freezing writes, verify the **live** Cloud Run service template
uses the full approved target-registry image reference by digest. Seeing
the digest only on a serving revision is not sufficient. Terraform ignores
`app_image` changes on an existing service. Pause CI and, if the live
template or the pin has the wrong digest,
have the authorized release operator [stage the approved image](https://github.com/COG-GTM/monolith-enterprise-application/blob/1ea109fbf9647e1b5368d3a1f49c54a826f23f86/infra/gcp/README.md#return-traffic-to-cloud-run)
with `--no-traffic`, no tag, `MAINTENANCE_MODE=true`, and `QUARTZ_ENABLED=false`.
Keep any existing maintenance pin in place while staging. After
[outage-forced failback](https://github.com/COG-GTM/monolith-enterprise-application/blob/9779784305dcb70a88afe570fc3418f16c61d637/docs/adr/0001-migrate-snowman-to-gcp.md),
there may be no verified pin. In that case, stage the maintenance
revision this way even if the template digest already matches. Before
staging it, verify that the unconditional priority-0 `deny(502)` is live
on the primary and any configured pre-DNS policy attached to Cloud Run.
Keep it in force, along with the former database fence and both DC routes.
Inspect the live throttle settings without lifting the forced deny or
trying to obtain new 429 evidence through it.

Set the environment's Terraform inputs to `maintenance_mode = true`
and `quartz_enabled = false` before running the refreshed preflight
plan; staging the live revision does not change those inputs. Keep both
DC routes and the failback fences in place; do not apply unrelated changes.

Verify the maintenance revision is Ready at the approved resolved digest
and that maintenance is on and Quartz off. Record its exact name as
`MAINTENANCE_REVISION`, pin 100% of Cloud Run traffic to that name (not
`LATEST`), and clear old tags. Verify the live pin, both DC routes and the
unchanged fences. If creation or verification fails, stop the return and
leave DC serving; do not stage the return candidate.

Inspect the image in a refreshed saved Terraform plan, even if no staging
update was needed. Record the live template digest and passing plan check
with the approval. The plan is evidence only; keep it secure and do not
apply it. Stop if either digest differs or cannot be checked.

Pause routine writers and Liquibase and block direct DC writers. If the
DC app still runs Quartz, start a read-only, Quartz-disabled replacement
on a separate loopback port on the TLS listener host with
`HTTP_BIND_ADDRESS=127.0.0.1`. Verify its health, signed-in reads, and
loopback bind, then switch the existing DC listener to it without changing
the NEG. Recheck the forwarded-header overwrite, public health, and
signed-in reads. Drain and stop the old Quartz JVM and verify it cannot
restart and has no work in flight. Keep the read-only, Quartz-disabled
app serving. Only then set and verify DC MySQL
`read_only = ON` and `super_read_only = ON`. Drain remaining write
transactions and record the full final DC `@@GLOBAL.gtid_executed` set
and binlog file and position.

Before promoting the fresh target, using a Cloud SQL seed, rebuilding
reverse replication, or moving either public route, require the DMS job
to be in CDC with fresh zero lag and no replication errors, then reconcile
the final DC writes to Cloud SQL.
On Cloud SQL, require
`SELECT GTID_SUBSET('<FINAL_DC_GTID_SET>', @@GLOBAL.gtid_executed);`
to return 1. Separately require destination-side proof that Cloud SQL
applied through the recorded DC binlog file and position. A source
position, replication read position, zero lag, or GTID containment alone
does not prove application through that position. Record both checks and
recheck that the DC boundary has not moved. If either check fails or
cannot be verified, or the boundary changed, keep writes frozen and stop.
Keep the DC fence in place through the final app drain.
Before adopting the promoted target, confirm the Terraform inputs still
set `maintenance_mode = true` and `quartz_enabled = false`, then clear
both reverse-replication attestation inputs (`false` and `null`). Clearing
the attestation with the old normal-mode inputs fails Terraform validation.
After promotion, recheck the MySQL versions before configuring reverse
replication. Confirm Terraform, app and Liquibase connector URLs, and
workload IAM users target the promoted instance before restoring access.
Update the protected environment's `CLOUD_SQL_INSTANCE_NAME` from the
new Terraform output.

Complete step 1 of the [API fence handoff](#hand-off-the-cloud-run-api-fence)
before applying connector or revision changes that depend on workload IAM.
Deploy a **new** Cloud Run maintenance revision from the same approved
digest with no traffic or tag and with
`maintenance_mode=true` and `quartz_enabled=false`. The previous pin
still points to the former database after the state import. Require the
new revision to be Ready at the approved resolved digest with both safe
settings. Check its live JDBC URL against the promoted
`cloud_sql_connection_name`, set `MAINTENANCE_REVISION` to its name, pin
100% to it (not `LATEST`), clear old tags, and verify older revisions and
Quartz work have drained. Stop and leave DC serving if any check fails.
Keep both routes on the live, read-only DC app through verification and until
the routes switch. Keep client writes and normal releases paused.
Verify both workloads can connect and log in to the adopted instance,
then complete steps 2 and 3 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence) with the verified
maintenance revision pinned.
Keep `dc_failback.route_health = true` until the deliberate return
has verified the intended Cloud Run revision is healthy and the private
tag has been removed. Do not lift the fence or move health as part of
aborting planned failback.

Before enabling the return candidate or starting Quartz, follow
[#85 at `84907556`](https://github.com/COG-GTM/monolith-enterprise-application/blob/849075562b95be3a1348abc0c8401cdf171816dd/docs/adr/0001-migrate-snowman-to-gcp.md):
check changelog identities and [verify the fixed jobs and effective IAM](#liquibase-status-pre-freeze)
against the promoted instance. Pin the already-approved Liquibase image
in the target registry by digest (copy the exact staging manifest and
verify its digest if registries differ). As the named operator run only
`snowman-liquibase-status` without overrides. Require no pending
changesets other than repeatable 008. In the protected target environment,
record the Liquibase digest as `APPROVED_LIQUIBASE_DIGEST` and the app
digest from staging health evidence as `APPROVED_RETURN_APP_DIGEST`.
Both staging and production return updates require both values;
production also requires `CLOUD_RUN_CUTOVER_COMPLETE=true`.

From `master`, dispatch **Cloud Run CI/CD** with only `update_dc_return`
selected for staging, or with `promote_to_production` as well for the
same protected production approval as a normal release. Keep routine CI
paused, traffic on the promoted-instance maintenance pin, Quartz off,
and the return write block on. Do not make concurrent Terraform changes.
CI checks the live fences and database and publishes the approved digest
already in the target registry. The named executor runs only the fixed
`snowman-liquibase` update without overrides; repeat the dispatch with
`update_dc_return`, its publication run ID and attempt, and the exact execution name.
Neither dispatch deploys the app or moves traffic. Require verification and confirm
`snowman:008-validate-quartz-jobstore` ran and passed in its logs before
proceeding. Stop if any check fails. The later prepare and verify
dispatches do not rerun Liquibase.

CI and the promotion helper look up `snowman-predns` by name even if
the template lists only one audience. Rehearse return in a staging
environment without that backend, using the actual scoped backend-reader
identity (and exercise the helper with its scoped operator identity).
Only the exact resource-not-found error for the target project's global
`snowman-predns` backend counts as absence; a permission error, ambiguous
failure, or malformed response stops return. Record the rehearsal before
using this path in production. Do not grant broad list or read access to
work around an inconclusive lookup.

#86 grants the configured deployer policy read access
(`compute.securityPolicies.get`, project scope because Cloud Armor does not
support policy-level IAM) only while the write block is on. Terraform grants
`run.jobs.get`, `run.jobs.run`, `run.executions.get` and `run.executions.list`
on the temporary verifier job, not on other jobs. These grants do not allow
execution overrides, job updates, or Cloud Armor list or write access.

Confirm public `/health` still reaches the DC listener (HTTP 200/UP and a
matching User-Agent in the DC access log) before using #86's
`return_tag_access = "prepared"` to remove the public invoker.
Terraform requires `dc_failback.route_health = true` for both
`prepared` and `private`. Keep it true until tag access is `disabled`
and the public invoker has been restored.
Before opening the default `run.app` URL, #86 checks the live service IAM
policy against its direct-binding allowlist. An authorized operator must
also follow [#86 at `ba245d1`](https://github.com/COG-GTM/monolith-enterprise-application/blob/ba245d1980385fe865db13da98e6e8dd62ab031e/infra/gcp/README.md#rebuild-reverse-replication-for-the-return-target)'s
organization-scoped analysis of effective `run.routes.invoke`, including
expanded roles, conditions and groups. Archive the complete result and
run #86's `return-tag-inherited-invokers.jq` on every effective inherited
grant using the live project number. Only these inherited grants may pass,
and only when attached to that same project:

| Service account (`NUMBER` is the live project number) | Role |
| --- | --- |
| `service-NUMBER@gcf-admin-robot.iam.gserviceaccount.com` | `roles/cloudfunctions.serviceAgent` |
| `service-NUMBER@serverless-robot-prod.iam.gserviceaccount.com` | `roles/run.serviceAgent` |
| `service-NUMBER@gcp-sa-monitoring-notification.iam.gserviceaccount.com` | `roles/monitoring.notificationServiceAgent` |

Block all other inherited invocation grants, including parent attachments,
and stop on incomplete evidence. Do not grant these roles for the procedure
or relax the direct-service allowlist. Only after both checks pass, set
`CLOUD_RUN_RETURN_IAM_VERIFIED` to `PROJECT_ID/REGION/SERVICE` in the target
GitHub environment for this rehearsal or return. Clear it on an IAM change
or after the return. The CI role lacks `run.services.getIamPolicy`, so CI
cannot read the policy itself and refuses to tag or run the verifier without
the operator's attestation. Direct calls to `return-check` bypass Cloud Armor;
Cloud Run invocation credentials are not an IAP JWT. Before opening private
tag access, verify the candidate contains #89 `b788160` or equivalent
protection. #90 `cf3d2166` contains that build and satisfies this application
gate: it rejects unsigned direct Cloud Run requests, including reads and
unmapped paths, except exact
`/health`, `/health/`, and `/app/info`. The verifier calls only `/health`
and `/app/info`. Before enabling Cloud Run Quartz, reconfirm the
former DC Quartz JVM is stopped and cannot restart, and require zero fresh
rows on the Cloud Run database
using the [22.5-second freshness query](#quartz-freshness-query). Do not delete
stale DC rows manually. For a tagged return within the rollback window,
keep DC fenced against local writes and rebuild reverse replication before enabling
Cloud Run Quartz or allowing Cloud Run writes. Recreate the dedicated
Cloud SQL replication account and secret, reconcile the databases, and
capture the Cloud SQL GTID set of the consistent application-data seed.
Use DC data verified against that seed and boundary, not the old cutover
GTIDs. Use the [version-specific channel setup](../../README.md#mysql-replication-commands-by-version)
and verify the exact certificate hostname, the approved CA file path and
SHA-256, and `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'` as described there.
Before starting the channel, require
`GTID_SUBSET('<SEED_EXECUTED_GTID_SET>', @@GLOBAL.gtid_executed) = 1`
on DC. After recreating the reset channel
and while it is still stopped, reinstall its system-schema
`REPLICATE_IGNORE_DB` filter with `CHANGE REPLICATION FILTER ... FOR CHANNEL`.
Verify the intended exclusions in `Replicate_Ignore_DB` before starting
the channel. Record DC's pre-start `@@GLOBAL.gtid_executed` and its
`@@GLOBAL.server_uuid`, then verify the channel applies through the
return boundary and has zero lag.
After the rebuilt channel passes those checks and the pre-start Quartz
checks pass, set `cutover_reverse_replication_verified = true` again for
the promoted return instance and set
`cutover_reverse_replication_instance_name` to its `cloud_sql_instance_name`.
In the same interactive Terraform apply set
`maintenance_mode = false`, `quartz_enabled = true` and
`return_tag_access = "private"` without changing traffic. Check the image
again in a refreshed saved plan with those inputs, then use a fresh
interactive apply, not the saved plan. This tagged
return requires `reverse_replica_retired = false`. Retirement permits
normal Cloud Run operation only; it cannot substitute for the live
channel checks in this procedure. The tag URL will
now work from the VPC with an authorized identity, while ingress remains
internal plus load balancer. Keep the candidate behind the temporary
`return-check` tag at 0% and confirm its Terraform-managed revision-level
minimum is one instance. Do not route a load-balancer hostname to the tag;
in staging, verify direct service and tag invocations cannot succeed from
outside the VPC.

The live template must still have the approved digest. Use #86's operator
tag and job procedure, or dispatch **Cloud Run CI/CD** from `master`
with `prepare_dc_return` selected and `prepare_dc_return_digest` set to
the rehearsed `sha256:…`; leave `promote_to_production` off for a
staging rehearsal or select it for a protected production run. Production
return dispatches do not run a normal staging release or move staging traffic.
Preparation deploys the already-rehearsed image from the target registry
by digest; it does not build or publish a replacement release image. Both
dispatches require the approved app digest to be readable in the target
registry and still run Maven and Compose smoke. Keep the prior
live staging release and return rehearsal evidence with the approval. CI verifies
the Terraform settings and maintenance pin, deploys the app digest with
`--no-traffic --tag return-check`, then records the Ready revision, exact
tag URL, and resolved image digest. Preparation and verification do not
run Liquibase, change Terraform settings, or move traffic. Use only a
schema-compatible image.

### Verify the private return tag

With the live tag mapped at zero traffic to the approved revision, set
`return_verification_target` (exact tag URL, corresponding untagged service
URL, expected revision, and approved invoker) and the digest-pinned
`return_verification_image` in Terraform. Use #86's targeted interactive
apply to provision the job and temporary IAM. Start a second **Cloud Run
CI/CD** dispatch with `verify_dc_return_digest` set to the approved
`sha256:…` from preparation (or the operator-approved digest for a
Terraform-created revision). Select `promote_to_production` only for the
protected production target. Both targets require the protected
`APPROVED_RETURN_APP_DIGEST` (matching the dispatch digest),
`APPROVED_RETURN_VERIFIER_DIGEST`, and `CLOUD_RUN_RETURN_IAM_VERIFIED`;
production also requires `CLOUD_RUN_CUTOVER_COMPLETE=true`.
This dispatch does not deploy. It checks the
live tag mapping and resolved image digest, matches the job's stored
target to that mapping, and runs `snowman-return-verification` without
overrides. CI waits for the exact execution to succeed and rechecks the
mapping and digest. CI sends only the checked job's etag to the v2 job run endpoint
and polls the exact execution through v2, not the regional operation. The
fixed job in [#86's Terraform](https://github.com/COG-GTM/monolith-enterprise-application/blob/ba245d1980385fe865db13da98e6e8dd62ab031e/infra/gcp/run.tf#L294-L331)
issues only Cloud Run invoker-authenticated `GET /health` and `GET /app/info` to the exact
tag origin without redirects, and job-scoped IAM does not grant execution
overrides. The job reaches the writable revision outside Cloud Armor.
Keep its dedicated `snowman-return-verifier` account and subject out of
all IAP, admin and writer allowlists, including group and inherited grants,
as required by #86. Do not grant keys or impersonation outside the platform
access for the fixed job. CI requires the stored job and execution to use the
dedicated account, independently approved image digest, and exact fixed
Python command and script from #86. CI and the promotion helper permit only
the three literal verifier target variables and no volumes or mounts.
The [fixed verifier script](https://github.com/COG-GTM/monolith-enterprise-application/blob/7d5618b57a43d298c15fac5728322dd8c6f53443/infra/gcp/verify-return-revision.py)
requires both `status == "UP"` and `health["revision"] == EXPECTED_REVISION`.
CI and the helper pin the exact bytes and fail closed for the old
status-only verifier or any unapproved change.
These checks cannot attest external allowlists
or prove what other code is present inside the approved image.
Do not modify the tag or job while verification is running. App info
accepts a string or null `version`.
The fixed job sends one unsigned `/app/info` read to the tagged Cloud
Run revision. #89 `3d3aebf` uses `K_SERVICE` to skip the unsigned-read
budget on Cloud Run. The four-request budget applies to unsigned DC
`/app/info` and `/project` reads, not to the Cloud Run verifier request.
Run only one verifier execution at a time.
HTTP 503 fails the execution; the pinned verifier does not retry the
request. If logs confirm a 503, leave the tag, public routes and write
fences unchanged, confirm the execution has finished, and investigate
the 503. Within the verification deadline, redispatch the
same verify-only inputs to start a fresh execution of the same fixed job
without overrides. Require its new successful receipt for the same
candidate. Do not retry indefinitely or reuse the failed receipt.

Verify the tagged revision's digest and runtime settings, revision-scoped
startup and Quartz initialization logs, and fresh `QRTZ_SCHEDULER_STATE`
check-ins (within 22.5 seconds) attributable only to running Quartz instances
of that revision. Record the successful execution
name from the verification summary (or operator-run job). Save that name
for the promotion helper:

```sh
jq -n --arg name "$VERIFICATION_EXECUTION" '{name: $name}' > "$EXECUTION_JSON"
```

Use the full execution resource name reported by verification. Keep the job
and execution available until the helper checks it live and confirms the exact
API revision has 100% traffic. If verification fails and no fresh execution
is allowed or succeeds by the deadline, keep maintenance pinned,
both DC routes unchanged, and writes frozen; clear
`return_verification_target` and remove the job and temporary IAM through
#86's targeted cleanup.

On failure remove the tag and disable private URL access. On success, keep
`return-check` private and attached until the helper confirms the exact API
revision has 100% of Cloud Run traffic. Do not restore the public invoker
or routes before the shift.
Before invoking the helper, confirm both public routes serve the read-only
DC app and that the tagged service still has no public invoker. Leave the
private default URL enabled and keep the `return-check` tag attached for
the helper's live verification.

Set `CLOUD_RUN_SERVICE`, `GCP_PROJECT_ID`, `GCP_REGION`, `HEALTH_HOST`,
`CLOUD_SQL_INSTANCE_NAME` (the promoted instance from Terraform),
and `APPROVED_RETURN_VERIFIER_DIGEST` (the independently approved verifier digest)
for the target. Use an operator identity that can read the backend and policy
(`compute.backendServices.get`, `compute.securityPolicies.get`), read the
live verifier execution (`run.executions.get`), inspect the service and
revision, and shift traffic. Supply the approved digest and execution-name JSON:

```sh
CLOUD_SQL_INSTANCE_NAME="$CLOUD_SQL_INSTANCE_NAME" \
  APPROVED_RETURN_VERIFIER_DIGEST="$APPROVED_RETURN_VERIFIER_DIGEST" \
  bash scripts/cloud-run-promote-return.sh --operator-verified \
  "$MAINTENANCE_REVISION" "$RETURN_REVISION" "$APP_DIGEST" "$EXECUTION_JSON"
```

The helper reads only the name from the file and fetches the exact Cloud Run
v2 execution to verify the job, completion, success, target revision and
stored URLs, verifier identity, image digest, and exact fixed command and
script. The live revision must still have the approved app digest,
the revision is still Ready and latest-created, the service is still pinned
with the private `return-check` tag, and the attached Cloud Armor policies
enforce the read-only deny on the primary and, if present, pre-DNS API
backends. The helper skips the pre-DNS policy check only when the backend
is confirmed absent; it stops if discovery fails for any other reason.
Before
shifting traffic, the helper requires the operator to confirm the pre-start
Quartz and reverse-channel checks, and that Terraform applied
`cutover_reverse_replication_verified = true` with
`reverse_replica_retired = false`. Enter the applied
`cutover_reverse_replication_instance_name` at the prompt. The helper
compares it to `CLOUD_SQL_INSTANCE_NAME`, already checked against the live
revision database settings. It cannot read Terraform inputs independently.
It then moves 100% to the exact verified
revision. At its first prompt, clear `return_verification_target` and
remove the temporary verifier and grants through #86's targeted cleanup,
then enter `verifier-removed` so the helper removes the tag and verifies the
traffic pin. Keep both public routes on read-only DC until this is done.
At the next prompt, record the database clock in epoch milliseconds
(`SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED);`).
Apply `return_tag_access = "prepared"` to disable the default URL. Verify
the URL is disabled and there are no tags before applying
`return_tag_access = "disabled"` to restore the public health invoker.
With the write block still active, review and apply the interactive
routing plan setting `dc_failback.route_health = false`,
`dc_failback.route_api = false`, and
`dc_failback.write_canary_verified = false` together. Do not clear the
canary flag on its own while the DC API is still routed and writable.
Confirm both load-balancer routes are on Cloud Run before entering
`routes-ready`.
The helper checks exact-revision HTTPS health and waits for the
operator to confirm the signed GET and write-deny canaries from the
[API fence handoff](#hand-off-the-cloud-run-api-fence) on both configured
backends, and fresh `snowman` check-ins after the database checkpoint and within
22.5 seconds, matched to serving instances via the revision's logs. CI
does not query SQL. On any failure or interruption before confirmation it
re-pins to maintenance; do not enter `checks-passed` if a check fails.
On failure, restore both DC routes to the still-serving read-only DC app
in one interactive apply: set `dc_failback.route_health = true`,
`dc_failback.route_api = true`, `dc_failback.api_read_only = true`, and
`dc_failback.write_canary_verified = false`, even if the failed switch left
the previous canary attestation in place. End both failback snoozes before
the rollback apply and confirm signed reads and public health on DC
afterward. Finish tag/private URL cleanup and leave the Cloud Run write deny
enabled. Only after #86 and #95's post-switch checks pass, verify DNS and
signed-in IAP on the production host
and restore latest-revision routing with
`bash scripts/cloud-run-promote-return.sh --restore-latest-after-dns "$RETURN_REVISION"`.
Keep CI and Terraform changes paused. If the helper refuses, keep the traffic
pin and the write block until the operator verifies the new revision.
The Cloud Run health backend throttles aggregate `/health` traffic at
60 requests per minute. CI backs off 10 seconds on HTTP 429, with at most
six pre-Liquibase attempts and twelve post-rollout attempts. A throttled
response never proves health. The promotion helper also waits 10 seconds
between attempts, with up to twelve during handoff and six on HTTP 429
after DNS. Cloud Monitoring uptime-check source ranges have a separate
10 requests/minute throttle per source IP, shared with other Google Cloud
customers using the same IP. GitHub release probes and other sources
share the aggregate 60 requests/minute quota per backend. A single source
can exhaust that quota. This is accepted: Cloud Armor cannot verify a
JWT on public `/health`, so an exemption would be spoofable. The retry
budgets are at most 110 seconds for six requests and at most 230 seconds
for twelve (10-second request cap and 10-second backoff), within the
25-minute deploy job timeout. If 429 persists, the release stops: before
Liquibase it cannot proceed to migration, after rollout it cannot restore
`LATEST`, and during return handoff the helper restores the maintenance
pin or reports that the pin could not be confirmed. After DNS, exhaustion
leaves the exact revision pinned. Never treat a 429 as healthy or bypass
the gate. Avoid running release probes in parallel or retrying faster.
After successful restoration, drain and stop the DC app and verify its JVM
has exited. Keep the deny on. Delete the drained
maintenance revision using the command the helper prints and verify it is
absent with zero running instances. Within the rollback window, before
clearing the deny, prove that the rebuilt channel applies new writes.
For browser writers, use the [isolated final-hostname listener](../../infra/gcp/README.md#isolated-final-hostname-browser-writer-canaries)
after public DNS and reads are verified. Keep `return_api_read_only = true`
and require the ordinary user's HTTP 502 and priority-10 deny log while
the isolated listener is open. Close it and verify it is unreachable before
clearing the public fence; on failure keep or restore the full block. If
retiring the backend, follow the [retirement steps](#retire-the-isolated-browser-canary-backend). The
helper only checks that the isolated forwarding rule is absent during
traffic handoff and does not manage the listener. Its operator needs
`compute.globalForwardingRules.list` to make that check.

#### Verify live reverse replication

On `snowman_replication_probe.markers`, confirm from live channel status
that the probe table is not filtered and that a run-specific marker is absent
on both databases. Insert it on Cloud SQL in one committed transaction
and record the transaction GTID. On DC require that GTID in
`@@GLOBAL.gtid_executed` using `GTID_SUBSET` and require the exact row.
Delete only that marker on Cloud SQL in a separate committed transaction
and record that GTID. On DC require that GTID using `GTID_SUBSET` and
confirm the row is gone on both databases. Verify both marker GTIDs
together with `GTID_SUBSET` on DC. Require both replication
threads to be running with zero lag and no errors. If any check fails,
keep both denies active and writes frozen. After the app drain, verify
DC MySQL is still write-fenced. Do not compare the full DC GTID set for
equality with the pre-replication set: require the intervals for DC's
own `@@GLOBAL.server_uuid` to match the recorded final DC boundary
exactly. Use `GTID_SUBTRACT` against the pre-start set to verify any
additions are only Cloud SQL GTIDs applied by the rebuilt channel,
including the insert and delete marker GTIDs. Retain both Cloud SQL
application checks against the originally recorded DC boundary. Retire the
channel only after this tagged handoff is complete and the window closes.
If a check fails after stopping the DC app, restart and verify the
read-only, Quartz-disabled app before restoring any DC route. Keep
writes fenced on both sides. Only after all applicable checks pass,
set `return_api_read_only = false` in an interactive apply and verify
the lift on the primary, leaving the permanent pre-DNS write deny intact.
Pass the [post-fence reader and writer checks](#post-fence-reader-and-writer-checks)
before resuming client writes and normal CI.

<a id="retire-the-dc-reverse-replica"></a>

When the rollback window closes with Cloud Run authoritative, retire the
active DC reverse replica, including any rebuilt on return, before
permanent DC shutdown. Stop and reset only the channel that uses
`snowman_reverse_replica`, using the version-specific commands.
Verify the channel and its filters are gone and will not be recreated
on restart. Remove reverse-replication access and clear its host and grant
inputs. After restoring Cloud Run API and health routing and clearing
cutover, failback and return controls (including direct tag access), use a
separate saved plan with `pitr_cloud_run_only = false`,
`rollback_window_open = false`,
`cutover_reverse_replication_verified = false`,
`cutover_reverse_replication_instance_name = null`, and
`reverse_replica_retired = true`. Stop unless the plan shows no Cloud Run
or URL-map changes, and apply only that reviewed plan. This permits normal API and Quartz;
it does not permit tagged return or failback. Reset the input before a new
migration. If an already verified normal API revision is pinned after
retirement, use
`bash scripts/cloud-run-promote-return.sh --restore-latest-after-dns "$REVISION" --reverse-replica-retired`.
Confirm the pre-start Quartz checks and the applied retirement inputs at
the prompt; the helper does not read Terraform inputs. It checks exact
DNS health before shifting traffic and requires no tags and a disabled
default URL both before and after restoring latest routing.

Set the DC app's `IAP_AUDIENCE` to the exact value of #86's `dc_app_iap_audience`
output (`terraform output -raw dc_app_iap_audience`): the separate Cloud Run API,
DC verification, and DC API audiences, comma-separated in that order, followed
by the temporary DC writer audience when `dc_writer_replacement` is configured.
Record that value in `dc_failback.configured_iap_audience` and leave Cloud Run's
`iap_audience` unchanged. Cloud Run uses its main API audience followed by
its own pre-DNS audience when configured, never the DC verification or DC
API audiences. CI's live audience checks cover only Cloud Run;
they do not check the DC app. #86's Terraform
check compares the recorded DC value with all configured backend-specific
audiences in order. It warns on a mismatch but does not read the running DC
app. Before routing, use [#86's operator check](../../infra/gcp/README.md#verify-dc-failback-before-shifting-api-traffic)
to compare each output entry with its live backend ID in order. The check
includes `snowman-dc-writer` last when the writer endpoint is configured.
Confirm the running DC app uses that exact list. Stop on a mismatch and recheck after
any backend replacement or deployment change. Exercise the DC API backend
through the main and retained hostnames in the read-only staging routing
rehearsal and immediately after the production API switch.
