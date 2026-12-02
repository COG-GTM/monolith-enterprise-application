# Snowman GCP foundation

This Terraform root implements [ticket 4 and ADR 0001](https://github.com/COG-GTM/monolith-enterprise-application/pull/85).
**The GCP exception to the AWS-only infrastructure policy is pending. Do not merge or
provision this foundation until ARB approves the exception.** No cloud project, services,
images, or secret values are provisioned by the PR checks.

ARB review must include the [IAP inheritance preflight](#iap-inheritance-preflight):
broader IAM grants can bypass the restricted backend allowlists.

## Residual authorization risk

IAP access is the only caller authorization gate for `/client` and
`/project` writes. There is no separate write role or per-operation
allowlist. When a backend permits writes, any principal admitted by its
IAP policy, including through group membership, can invoke any
`/client` or `/project` write operation, including client deletion, which
cascades to associated projects. This also applies to the temporary DC
writer route when it permits writes. The DC verification and pre-DNS
hostnames remain read-only.

The failback write canary uses a separate DC backend restricted by IAP
to its dedicated principal while Cloud Armor denies writes on the public
DC API backend. The one-row limit is procedural: send one recorded
disposable `POST /client/new` and clean up only the exact row after
verifying its identity, as specified in the
[DC failback procedure](#verify-dc-failback-before-shifting-api-traffic).

## Credential-free verification

From `infra/gcp`, using Terraform 1.11.4 and TFLint 0.58.1:

```sh
terraform fmt -check -recursive
terraform init -backend=false -lockfile=readonly
terraform validate
terraform test
python -m unittest discover -s tests -v
tflint --init
tflint --recursive --config "$PWD/.tflint.hcl"
```

The Terraform tests simulate plans with mocked providers; they do not authenticate to GCP
or test real service behavior.

For the operational runbooks below, use curl 7.82.0 or later
(`--json` requires 7.82.0; `--fail-with-body` requires 7.76.0).
Use Cloud SQL Auth Proxy (`cloud-sql-proxy`) 2.13.0 or later for the
instance's [shared server CA](https://docs.cloud.google.com/sql/docs/mysql/sql-proxy#before-you-begin)
(`GOOGLE_MANAGED_CAS_CA`).
Commands labeled `bash` require Bash, not POSIX `sh`.

## IAP inheritance preflight

Before opening the pre-DNS, browser canary, DC verification, or temporary DC writer
backend, and after any change to its IAP access, have an operator with
organization-wide IAM and group visibility review each backend separately.
Perform the review before enabling its host mapping or publishing DNS;
an unpublished hostname can still be reached through a known load-balancer IP.

Use organization-scoped IAM Policy Analyzer for the IAP-Secured Web App
User permission, `iap.webServiceVersions.accessViaIAP`. Analyze the
project and each parent folder and organization as Cloud Resource Manager
resources (set `IAM_SCOPE_RESOURCE` to the full name of each in turn, for
example `//cloudresourcemanager.googleapis.com/projects/PROJECT_NUMBER`):

```sh
gcloud asset analyze-iam-policy --organization="$ORG_ID" \
  --full-resource-name="$IAM_SCOPE_RESOURCE" \
  --permissions=iap.webServiceVersions.accessViaIAP --expand-roles --expand-groups
```

Review the project and ancestor IAM policies directly as well, including
`roles/iap.httpsResourceAccessor`, other roles granting the permission,
and conditions that could allow access to the backend. Do not interpret
an empty analyzer result on an ancestor as proof that no conditional
grant applies to its children. Policy Analyzer does not support IAP web
service assets. In the IAP console, inspect **All Web Services**,
**Backend Services**, and any existing individual backend policy.
Require no IAP-Secured Web App User bindings at project or shared IAP
scope; move needed grants to their intended individual backends.

Compare applicable inherited access, including expanded groups, against
the backend's intended access: `predns_iap_access_members` on the exact
pre-DNS host and configured read-probe paths;
`primary_reader_iap_members` on the exact primary host and each
principal's approved read paths on the Cloud Run and DC API backends;
`browser_writer_canary_members` for the isolated browser listener;
`dc_verification_iap_members`, `dc_verification_reader_iap_members`, and
the probe's exact-path grant for DC verification; and
`dc_writer_replacement.iap_members` for the temporary writer route.
Stop if any principal outside the intended list could gain access or an
inherited grant would broaden a path-limited grant. Stop if IAM, group
membership, or condition evidence is incomplete. Terraform manages the
explicit backend grants, not effective access through these other policies.

## Revision-aware health preflight

In the staging rehearsal for first cutover or return, deploy the exact
approved app image by digest to Cloud Run. Verify the serving staging
revision's resolved image digest (`status.imageDigest`) matches the
approved digest. With staging health routed to that revision rather than
DC, send an HTTPS `GET /health` without following redirects. Require HTTP
200 and JSON with `status: UP` and a `revision` equal to the serving
staging revision name (the app reports `K_REVISION` only when both
`K_SERVICE` and `K_REVISION` are set and nonblank). Do not require a
revision in DC health responses. Record
the digest, revision, and result. A status-only response, missing or
mismatched revision, or proof from a different digest does not pass.

Immediately before freezing production writes, verify that the digest
selected for the tagged candidate matches the passing staging record.
If evidence is missing or the digest changed, repeat the staging check
and do not start the freeze until it passes. This preflight does not
replace the in-VPC exact-revision check on the production tag.

## API rate-limit preflight

`api_rate_limit` defaults to `null` (off). In staging, measure requests
per source IP for the primary, pre-DNS and DC APIs, including the read-only
DC verification route and temporary DC writer route when used. Use representative peak traffic, bursts, and
retries from the caller inventory. Count concurrent callers behind the
same NAT or proxy together: they share one IP quota. Choose a supported
`interval_sec` and a request `count` above the highest expected combined
burst in that window, with headroom. Test the proposed settings using
representative callers from shared egress. Require that expected requests
pass without HTTP 429 and record the peak rates, headroom, chosen settings,
and staging results. If there is no threshold that accommodates legitimate
peaks while protecting the backend, stop and revisit the limit or caller
egress design rather than exempting the shared source.

Set `api_rate_limit` in the **staging** tfvars separately from production.
Enable it in a staging apply that does not attest, fence, or switch the
API to DC, then record the shared-NAT no-429 evidence for that staging
threshold. Require both the configured staging threshold and its passing
evidence before any staging apply that attests cutover readiness, applies
a cutover, failback or return fence, or routes the API to DC. A routed
staging rehearsal can then verify the DC API's over-limit 429.

Set `api_rate_limit = { count = COUNT, interval_sec = INTERVAL_SECONDS }`
to the recorded values in production before freezing writes. In a separate
reviewed apply, enable the rule and check the live policies on the primary,
pre-DNS, DC failback API, DC verification, and temporary DC writer API
wherever provisioned.
Inspect each live policy to verify that the priority-2000 rule throttles
by source IP with the recorded threshold and is not in preview. On
reachable API backends, verify HTTP 429 above the threshold. The DC
failback API policy can be inspected before cutover, but it serves no
API traffic until `dc_failback.route_api = true`; the read-only DC
verification hostname uses a different policy. Verify a 429 from the
DC API policy during a routed staging failback rehearsal or immediately
after the switch with routine writers still paused. Existing WAF and
write-fence denies take precedence. On the DC verification hostname,
permitted reads and the configured synthetic probe share one source-IP
quota; the hostname, method, and path restrictions still apply. The
health policy is unchanged. Budgets are per backend, not a shared quota
across all routes.

Do not start the production write freeze if the staging evidence is missing,
any required policy is absent or in preview, or its live threshold differs
from the rehearsed values. Terraform rejects cutover attestation, cutover,
failback and return fences, and switching the API to DC without a
configured threshold in either environment. Keep the throttle configured
in production after retiring reverse replication, including in normal
operation with all fences off. Terraform rejects retirement in
production without a configured threshold. It cannot verify staging traffic or prevent a manual
freeze; the operator must verify the evidence and live policies before
pausing writers.

## Production paging preflight

Use `deployment_environment = "production"` (the default) in production.
Before the first production Terraform plan, including the targeted DMS
destination bootstrap, set `notification_channels` to a non-empty list of
on-call Cloud Monitoring channel resource names. Keep the list populated even
after retiring reverse replication with all fences off. Before the production
write freeze, verify the live Snowman HTTPS health uptime policy is enabled,
lists those channels, and can page the on-call team. Complete the
[paging probe isolation check](#paging-probe-isolation-check) only after
verifying that 100% of Cloud Run traffic is pinned to the approved
`MAINTENANCE_REVISION` and before starting the production write freeze.
Do not freeze writes if these checks fail. Staging and local plans may leave the list empty if their
tfvars set `deployment_environment` to `"staging"` or `"local"`, respectively;
never use those values to bypass the production gate.

### Paging probe isolation check

Use the dedicated probe's own Google-signed IAP credential. Verify the
exact-path binding and check for broader direct or inherited access using
the [IAP inheritance preflight](#iap-inheritance-preflight). Check each
API backend the probe is allowed to use: Cloud Run, DC verification if
configured, and the main API routed to DC during the staging failback
rehearsal. Before production DNS moves, use `curl --noproxy '*' --resolve
"${PRIMARY_HOST}:443:${LB_IP}"` for the primary Cloud Run checks. Do not
follow redirects.

- On each backend in normal mode, require `GET /app/info` to return HTTP
  200 with app-info JSON and `HEAD /app/info` to return HTTP 200 without
  a body. For the pre-freeze Cloud Run check on the pinned maintenance
  revision, require HTTP 503 and `Retry-After: 60` for both methods,
  `{"status":"DRAINED"}` for GET and no body for HEAD. Correlate the
  responses with requests to the pinned revision; this proves probe
  admission, not database readiness. Do not unpin maintenance for the check.
  Repeat the normal-mode checks on the writable revision before DNS moves.
- On the same exact path send a bodyless POST; require Cloud Armor to deny
  it, not the app. Run this method check with the temporary write fences
  off in staging to exercise the permanent rule.
- With the same credential, require IAP to deny a GET to a business
  route on each active API backend (for example `/user/1`; use an approved
  disposable fixture on DC verification). Also check `GET /app/info/`
  on the primary API to prove that the grant is not a path prefix.
  Where Cloud Armor denies a path first, record that deny separately
  rather than treating it as an IAP deny. Test an Armor-permitted
  business read to prove the IAP restriction.
- For Cloud Run, correlate each denial with the load balancer log and
  confirm the app did not receive the request. For DC verification and
  DC API, leave backend request logging disabled. Use a distinct
  nonsecret User-Agent for each request. First confirm a successful
  probe GET appears in the DC TLS listener access log with its Host,
  path, and User-Agent. Then require HTTP 403 with
  `X-Goog-IAP-Generated-Response: true` for the business read rejected
  by IAP. For the POST, verify that the live Cloud Armor policy denies
  the exact path and method (an explicit deny or the verification
  policy's default deny), and require HTTP 403 without the IAP header
  in the staging check with temporary fences off. After allowing for
  log delivery, confirm neither denied request appears in the DC
  listener log. If the positive control is missing, absence is not
  evidence. Record the backend, method, path, and result without
  recording credentials. Stop if a denial is missing or a request
  reaches a business route.

## Before a future staging deployment

- Supply the existing billed `project_id`, `region` (defaults to `us-central1`),
  the HTTPS `domain`, and at least one internal Workspace IAM
  user or group in `iap_access_members`. Verify the egress subnets and private-service
  address allocation do not overlap DC ranges before connecting the networks.
  Both workload subnets in `subnet_cidrs` need an IPv4 range of `/26` or larger
  contained within a [Cloud Run Direct VPC egress range](https://cloud.google.com/run/docs/configuring/vpc-direct-vpc#supported-ipv4-ranges):
  RFC 1918, RFC 6598 (`100.64.0.0/10`), or Class E (`240.0.0.0/4`).
  Rehearse non-RFC 1918 ranges with the DC network before production.
- Ticket 0 supplies the GCS state bucket and deployment identity. Use a dedicated,
  nonpublic, versioned bucket per environment; pass its name with
  `terraform init -backend-config="bucket=BUCKET_NAME"`. This root enables the project APIs
  it uses and manages the project-level audit configuration for Cloud SQL
  and Secret Manager authoritatively. Use a dedicated project with no
  pre-existing exemptions where possible. Before the first apply, have
  the project IAM owner inspect the live audit policy:

  ```sh
  gcloud projects get-iam-policy "$PROJECT_ID" --format=json |
    jq '[.auditConfigs[]? | select(.service == "cloudsql.googleapis.com" or .service == "secretmanager.googleapis.com")]'
  ```

  In a shared project, carry over every existing service-specific
  `exemptedMembers` list under its exact service and log type in
  `audit_log_exempted_members`, for example:

  ```hcl
  audit_log_exempted_members = {
    "cloudsql.googleapis.com" = {
      DATA_READ = ["serviceAccount:existing-reader@PROJECT_ID.iam.gserviceaccount.com"]
    }
  }
  ```

  The default is empty and would remove any unmanaged exemptions on
  those two project-level service configurations. If the live policy
  cannot be read or the plan would remove an existing exemption, stop
  and reconcile with the IAM owner or use a dedicated project. Do not
  copy inherited or `allServices` exemptions into these service-specific
  entries.
- Bootstrap the Artifact Registry repository, Cloud SQL instance, and Secret Manager
  secret containers before provisioning Cloud Run. Terraform creates the service
  and enabled Liquibase jobs with the digest-pinned
  `us-docker.pkg.dev/cloudrun/container/hello` in `cloud_run_bootstrap_image`
  unless their optional initial image inputs are pinned by digest (`image@sha256:…`).
  CI publishes the real images; CI rolls out the app, and the guarded executor updates the job;
  Terraform ignores subsequent image updates on those two workloads. Terraform
  manages the status job's image through `liquibase_image`. Do not execute a
  placeholder job or admit application
  traffic to the placeholder service. The service still needs its rollout
  configuration, even when bootstrapped before the app image is published.
  The image input only controls creation, not whether CI has since deployed
  the app. Keep its runtime configuration present so the CI image update can
  start the real app without a separate Terraform rollout.
  Never apply a saved Terraform plan that can change Cloud Run or routing:
  Cloud Run updates can send the whole template and overwrite an image CI
  deployed after planning. The only exceptions for applying a saved plan
  are the targeted reverse-replication database workflow and outage-forced
  API fence, the failed DC health probe rollback in
  [failback step 4](#verify-dc-failback-before-shifting-api-traffic),
  and the two rollback-window PITR health-only handoffs
  [to DC](#outage-forced-failback-fence) or
  [back to Cloud Run](#recover-when-dc-cannot-serve-health). For any
  health-only handoff or rollback, pause CI and wait for in-flight deploys
  to finish before planning. Review an untargeted saved plan so unrelated
  changes cannot be hidden. Approve only the exact `/health` route and its
  URL-map tests; reject any other change. For all
  other Cloud Run or routing changes, pause CI
  deploys and wait for in-flight deploys to finish. Record the current image
  digests for the service and, if enabled, both Liquibase jobs. Run
  `terraform apply` without a plan file so it refreshes, plans, and applies
  in one invocation; review its plan at the approval prompt. Before resuming
  CI, verify the Cloud Run service and update job still reference the
  recorded digests, and the status job references its intended Terraform
  digest (or the intended initial digests on first creation).
  Add active broker secret versions out of band and set `broker_secret_versions`
  to their version numbers; do not put secret payloads in Terraform state.
  Set `jms_broker_url` for the app to the broker's TLS listener (for example,
  `ssl://broker.example.org:61617`) and ensure the JVM trusts its certificate.
  The image must use an ActiveMQ client that verifies the broker hostname
  (enabled by default in ActiveMQ Classic 5.15.6 and later). Use a hostname
  valid for the certificate and do not disable hostname verification.
  For failover, list the endpoints explicitly and use `ssl://` for every
  remote member. Set `updateURIsSupported=false` and `reconnectSupported=false`
  in the outer failover query (for example,
  `failover:(ssl://broker.example.org:61617)?updateURIsSupported=false&reconnectSupported=false`)
  and omit `rebalanceUpdateURIs` or set it to `false`. This keeps failover on
  the configured endpoints. The app permits non-TLS brokers only on loopback.
  ActiveMQ may log the URL on failover. Do not put credentials in userinfo
  or query options (including `jms.userName` and `jms.password`), either
  on an individual endpoint or in the outer failover URL.
  Cloud Run supplies the credentials only through the Secret Manager-backed
  `JMS_USERNAME` and `JMS_PASSWORD` variables.
  Set `client_system_projects_url` to the DC client system's HTTPS projects
  endpoint (for example,
  `https://client-system.example.org/client-system/client/{clientId}/projects`).
  Use exactly one literal `{clientId}` placeholder in the path or query,
  with no other braces. Use Java URI syntax: percent-encode characters
  not allowed in their URI component (for example, `%20` for a space,
  `%7C` for a pipe, or `%5B` and `%5D` for brackets in the path).
  Every percent escape must have two hexadecimal digits.
  For IPv6 literal hosts, use hexadecimal groups in brackets; the app
  rejects a dotted IPv4 suffix inside the brackets.
  HTTP is permitted only on loopback and is not supported for the DC rollout.
  Set `iap_audience` to the IAP-protected API backend's
  `/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID` path.
  Terraform passes it to the app as `IAP_AUDIENCE` for JWT verification and,
  when pre-DNS is enabled, appends `predns_iap_audience` as a second,
  comma-separated value. If configured, Terraform appends the isolated
  browser writer canary audience after those values. Use the numeric project number and backend IDs,
  not an OAuth client ID or a backend name. DMS and staging bootstrap plans
  that omit the app do not need this input.
  Cloud Run pins `REQUEST_BODY_MAX_BYTES=65536`. On `/user` routes, method
  or content-type matching (HTTP 405 or 415) and required IAP authentication
  (HTTP 401) can reject a request before the body-size check returns HTTP 413.
  Both images need MySQL Connector/J and the Cloud SQL Java connector.
  The Liquibase image's entrypoint must support `update` and `status --verbose`.
  Bundle the changelogs under `/liquibase/changelog/src/main/resources/db/`,
  preserving the relative includes. The job sets `LIQUIBASE_SEARCH_PATH` to
  `/liquibase/changelog` and `LIQUIBASE_COMMAND_CHANGELOG_FILE` to
  `src/main/resources/db/liquibase-changelog-schema.xml`, matching the image
  layout and Maven's normalized changelog path.
  To roll back a Cloud SQL schema change, ship a reviewed forward changeset
  through the guarded Liquibase `update` job. If data was lost, follow the
  [rollback-window PITR](#outage-forced-failback-fence) or
  [PITR after DC retirement](#recover-with-pitr-after-dc-retirement), as applicable.
  `liquibase:rollback` is for local or disposable databases only. Never run it
  on legacy DC production data: changeset 004's rollback truncates the
  `user` table. Use a reviewed forward changeset or restore from backup instead.
- The workloads authenticate to private Cloud SQL with their respective service accounts.
  Terraform generates only Cloud SQL connector JDBC URLs, with no embedded
  credentials. For the app and Liquibase, do not put userinfo or `user`,
  `username`, or `password` properties in any JDBC URL, whether in the query
  or in individual host entries. For password-based direct MySQL, supply
  credentials separately through `JDBC_USERNAME`/`JDBC_PASSWORD` for the app
  or `LIQUIBASE_COMMAND_USERNAME`/`LIQUIBASE_COMMAND_PASSWORD` for Liquibase.
  The Cloud SQL connector supplies short-lived credentials and TLS,
  so URLs using `socketFactory=com.google.cloud.sql.mysql.SocketFactory` are
  exempt from the direct MySQL TLS rule. For any operator-supplied direct
  non-loopback MySQL JDBC URL, such as for DC staging, set
  `sslMode=VERIFY_IDENTITY` and configure Connector/J to trust the database CA.
  This verifies both the CA and the hostname; `VERIFY_CA` is not accepted.
  The app waits at most 3 seconds to acquire a pooled DB connection, including
  in maintenance mode. That limit is separate from the generated app URL's
  `socketTimeout=30000` (30 seconds per socket read). The Liquibase
  job has its own URL with `liquibase_socket_timeout_ms` (default `0`, no read
  timeout), so long changesets aren't subject to the app's 30-second limit.
  Separately, `liquibase_task_timeout_seconds` limits the whole job task to
  1,080 seconds (18 minutes) by default for both the update and status jobs.
  Terraform caps `liquibase_task_timeout_seconds` at 1,180 seconds. The named operator runs Liquibase outside CI, so publication and resume do not deduct that timeout from the 1,500-second CI job budget. CI checks only the applicable app rollout reserve when it rolls out the app.
  For an operator-supplied direct MySQL URL, set `socketTimeout` exactly once
  in the URL query (for example, `?sslMode=VERIFY_IDENTITY&socketTimeout=30000`).
  Do not set it in individual host entries, including in multi-host URLs:
  the app rejects per-host timeouts at startup.
  Terraform sets the app's `JDBC_PASSWORD` to an empty
  string to override its local demo default and leaves `LIQUIBASE_COMMAND_PASSWORD`
  unset. Terraform registers both IAM database users by default but does not
  create the application database. `enable_liquibase_job` defaults to false.
  Set `register_iam_db_users = false` for the **fresh DMS destination** and leave
  it untouched until migration and promotion
  (ticket 6): no application database, Terraform-managed database users, or
  Liquibase executions. Leave `reverse_replication_host` unset in staging unless
  rehearsing reverse replication.
  Before provisioning Cloud SQL for DMS, set `private_services_range` with an
  `address` and `prefix_length` for a block that does not overlap DC or VPC
  address space. If unset, Google allocates a /16.
  Before starting DMS, verify that the Cloud SQL producer learns the DC MySQL
  prefix through private services access and that the DC learns the allocated
  private services range over both VPN BGP sessions.
  [DMS temporarily changes backup and recovery settings](https://cloud.google.com/database-migration/docs/mysql/known-limitations)
  on an existing destination. Pause Terraform applies to that destination during
  migration. After promotion, set `register_iam_db_users = true` and run
  the targeted apply below to reconcile the backup settings, register both
  IAM database users on the promoted instance, and ensure the Cloud SQL IAM
  grants are in place without deploying Cloud Run or supplying app images
  or broker secrets. Keep the same `domain`, `iap_access_members`, and
  production `notification_channels` inputs as in the DMS bootstrap below:

  ```sh
  terraform apply \
    -target=google_sql_database_instance.snowman \
    -target=google_service_account.run \
    -target=google_project_iam_member.cloud_sql \
    -target=google_sql_user.runtime
  ```

  Review the plan at the approval prompt, then verify automated backups
  and seven-day PITR before cutover.
  Use a separate Cloud SQL instance for the Liquibase-seeded staging environment.
  After Terraform registers the users, a MySQL administrator must grant
  `snowman-app` the required runtime DML on `snowman`, including the Quartz
  tables, and grant `snowman-liquibase` the required DDL and changelog-table
  permissions, plus `INSERT`, `UPDATE`, `DELETE`, and `SELECT` on application
  tables so changesets can seed and update data. Scope both grants to
  `snowman` and verify them with `SHOW GRANTS`. Create the database out of
  band for standalone staging.
  The application image must consume `JDBC_URL`, `JDBC_USERNAME`, `JMS_BROKER_URL`,
  `JMS_USERNAME`, and `JMS_PASSWORD` from its environment.
  Terraform sets `USER_OWNERSHIP_ENFORCED=true` on Cloud Run in both normal
  and maintenance mode. It cannot be disabled through Terraform; the
  application refuses to start on Cloud Run with enforcement off.
  Cloud Run keeps one minimum instance with CPU always allocated
  (`cpu_idle = false`, equivalent to `--no-cpu-throttling`) so Quartz can
  run between requests. Terraform keeps the same settings in maintenance
  mode with Quartz off. Budget for an always-running instance even when
  the service receives no requests.
- When rotating broker credentials, keep the old pair active while creating the
  new pair on the broker and publishing both new secret versions. Before applying,
  use an approved broker client to verify the new pair can authenticate and has
  the required permissions. This checks the credentials, not the new revision.
  Before applying, verify that 100% of service traffic follows the latest
  ready revision rather than a pinned revision. If pinned, use
  `gcloud run services update-traffic snowman --to-latest --project=PROJECT_ID --region=REGION`
  only after verifying the latest ready revision is the one intended to serve.
  Treat the apply as a live cutover: update both entries in
  `broker_secret_versions` together during a maintenance window. Cloud Run
  routes live traffic to the new revision as soon as it is ready. The default
  `run.app` URL is disabled and the load balancer targets the service, not a
  revision tag, so this foundation has no isolated pre-cutover revision URL.
  If isolated pre-cutover testing is required, defer the apply until an
  authenticated test route is available; do not relax ingress restrictions.
  After applying, verify that the new revision receives 100% of traffic and handles a broker-dependent
  operation and check its logs for broker errors; `/health` alone is not a
  broker check. If verification fails, restore both previous secret version
  numbers and apply again. Keep the old secret versions and broker credentials
  active through the revision rollback window; otherwise a rollback cannot
  start new instances.
  After revocation, roll back the image by deploying it with the current pair
  instead of routing traffic to the old revision.
- Point the hostname's DNS A record at `load_balancer_ip` and verify the certificate
  and IAP access before admitting traffic. If the API backend does not yet exist,
  its numeric ID is unavailable until it is created. Before planning the
  targeted IAP bootstrap, enable Cloud Monitoring if it is not already
  enabled. The shared Cloud Armor resource reads the published uptime
  checker IPs even when targeting only the API backend:

  ```sh
  terraform apply -target=google_project_service.monitoring
  ```

  Wait for API enablement to take effect. Keep DNS unpublished,
  temporarily set `iap_audience = "/projects/0/global/backendServices/0"` and
  plan and apply with `-target=google_compute_backend_service.app`. This creates
  the app and API backend without publishing the load balancer frontend. The
  temporary audience matches no real IAP assertion, so app routes that verify
  assertions fail closed.

  Use these commands to obtain the real components:

  ```sh
  gcloud projects describe PROJECT_ID --format='value(projectNumber)'
  gcloud compute backend-services describe snowman --global --project=PROJECT_ID \
    --format='value(id)'
  ```

  Replace the temporary audience, review and apply a full plan, then verify
  IAP access before admitting traffic. Terraform's `iap_audience` check warns
  (it does not block apply) if the configured value differs from the Cloud
  Run API backend. The DC verification runbook below covers the DC audience.
  A replacement's numeric ID is available only after creation. If the API
  backend is replaced, keep traffic off it while you look up the new ID, update
  the corresponding audience and apply the app configuration change in the same
  rollout, then verify IAP access before restoring traffic. The load balancer
  uses Google's managed OAuth client for internal users.

  For service callers using Google-signed OIDC ID tokens, create a custom
  OAuth client in Google Auth Platform in ticket 0 and pass only its ID as
  `iap_programmatic_client_id`. The IAP OAuth Admin API is shut down; this
  Terraform root registers the pre-created ID on the main API backend and
  does not take or store the client secret.
  **Terraform owns all IAP settings on the main API backend when this client
  is configured.** The Google provider does not send an update mask, so
  omitted backend settings can be reset. Before setting
  `manage_app_iap_settings = true`, inspect the backend's existing settings
  and declare any non-default settings that must survive in
  `google_iap_settings.app_programmatic_access` in `edge.tf`. Do not change
  these settings in the console or in other automation. Without a client ID,
  a fresh plan does not manage the backend's settings. Once managed,
  `prevent_destroy` blocks an accidental settings reset when removing the
  client or replacing the backend; review any intentional removal or
  replacement separately before lifting that guard.
  Add authorized service callers as `serviceAccount:EMAIL` in `iap_access_members`.
  When DC verification is enabled, Terraform grants these production API
  principals access on the separate DC API backend. It does not grant them
  access on the DC verification backend or move API traffic to DC.
  For the authenticated synthetic read probe, instead set
  `iap_synthetic_probe_service_account_email` to the dedicated account's bare
  email in this Terraform project (`ACCOUNT@PROJECT_ID.iam.gserviceaccount.com`).
  Terraform grants that account `roles/iap.httpsResourceAccessor`
  separately on the main API backend and, when enabled, on the DC verification
  backend and the separate DC API backend before either DC route moves.
  The pre-provisioned API grant lets paging continue on the primary hostname
  once `dc_failback.route_api` is on.
  All probe grants are restricted to exact `/app/info`, the read-only endpoint
  used by #95. IAP matches the path, not the method; the Cloud Run and
  DC Cloud Armor policies allow only GET and HEAD on that path. Do not add the probe
  account to either backend's caller list.
  Set `iap_programmatic_client_id` when configuring the dedicated synthetic
  probe, even without a DC verification hostname.
  Callers use the `iap_programmatic_client_id` output as the audience of their
  Google-signed OIDC ID tokens. Keep the app's `IAP_AUDIENCE` set to the
  backend-service audience used in the separate assertion that IAP sends to
  Cloud Run. The same client is registered on the optional pre-DNS and DC
  verification backends; it does not change the public health route.

  Per the migration plan, Cloud Run grants
  invoker to `allUsers` for the credential-free uptime probe and retains the
  IAP service agent's invoker grant. Before the full apply, check the effective
  policies for both domain-restricted sharing constraints:

  ```sh
  gcloud resource-manager org-policies describe iam.allowedPolicyMemberDomains \
    --project=PROJECT_ID --effective
  gcloud org-policies describe iam.managed.allowedPolicyMembers \
    --project=PROJECT_ID --effective
  ```

  Neither the legacy constraint `iam.allowedPolicyMemberDomains` nor the managed
  constraint `iam.managed.allowedPolicyMembers` can block `allUsers` without
  causing the invoker grant to fail. If either blocks it, obtain an approved
  organization-policy exception or project-level override before applying.
  Keep ingress restricted to internal and
  load-balancer traffic and the default `run.app` URL disabled to prevent
  bypassing the edge. Only exact `/health` on the primary or configured
  pre-DNS hostname bypasses IAP. On both the Cloud Run and DC health
  backends, Cloud Armor allows only GET and HEAD on exact `/health`. After
  the WAF and method/path checks, the published Cloud Monitoring public uptime
  checker IPs have a separate throttle of 10 requests per minute per IP.
  Other sources share an aggregate throttle of 60 requests per minute per
  backend. Excess requests receive HTTP 429; other paths or methods receive
  HTTP 403. The checker IPs are shared, not per-project identities; other
  customers' checks from the same IP share its quota. Review changes to the
  published list and reapply the policy when it changes. Enable
  `monitoring.googleapis.com` in the project before the targeted IAP
  bootstrap or first full plan if
  it is not already enabled, using
  `terraform apply -target=google_project_service.monitoring`.
  Verify the uptime check and
  IAP enforcement on other paths after DNS and the managed certificate are live.
  The primary and pre-DNS load-balancer API backends enable full request
  logging on their first apply. Before applying either, verify that
  `google_logging_project_exclusion.password_query_requests` is live on
  `_Default` and that equivalent exclusions are live on any custom or
  aggregated sink that can retain these entries. Apply that exclusion
  separately first if needed. Stop if any applicable exclusion still
  filters by status. For Snowman load-balancer and Cloud Run request logs,
  the exclusion matches a non-empty `password`, `password1`, `password2`,
  or `password3` query value in
  `httpRequest.requestUrl` for every method and in `httpRequest.referer`
  only for GET and HEAD. Neither match depends on response status or
  whether status is recorded. It matches mixed-case,
  single-, double-, and mixed-encoded key names. Bare keys and empty
  values do not suppress logs. To preserve the write audit trail, a password
  in a write's Referer is retained in request logs unless the request URL
  itself matches the exclusion. This is an accepted risk: callers should
  not send password-bearing page URLs. Deploy the app from #89, which
  rejects `password` query parameters on every route and rejects all four
  password keys in MySQL JDBC URLs. The 5xx alert uses
  load-balancer request count metrics, not request logs, so the exclusion does
  not affect it. These request logs are not routed by the immutable
  `_Required` audit sink. Apply the same exclusion to any custom or aggregated
  sinks that could retain these requests before enabling request logging or
  admitting traffic. The exclusion does not remove logs already stored.
- To change hostnames, point the new hostname at the existing load balancer and
  add it to `additional_certificate_domains` without changing `domain`. Apply
  and wait for the new certificate to be active before switching `domain`. Keep
  the old hostname in `additional_certificate_domains` until old clients have
  drained. Move it to `detached_certificate_domains` and apply to detach the
  certificate without deleting it. Remove it from that set and apply again to
  delete the detached certificate. The uptime check always targets the
  primary hostname.
- Before allowing broker access over HA VPN, verify that every configured DC
  ActiveMQ Classic broker runs a final release patched for
  [CVE-2023-46604](https://activemq.apache.org/security-advisories.data/CVE-2023-46604-announcement.txt)
  and [CVE-2025-27533](https://activemq.apache.org/security-advisories.data/CVE-2025-27533-announcement.txt),
  the OpenWire advisories
  [CVE-2026-50734](https://activemq.apache.org/security-advisories.data/CVE-2026-50734-announcement.txt)
  and [CVE-2026-50750](https://activemq.apache.org/security-advisories.data/CVE-2026-50750-announcement.txt),
  and [CVE-2026-74761](https://activemq.apache.org/security-advisories.data/CVE-2026-74761-announcement.txt).
  The latest of these fixes sets the minimum: 5.19.11 in 5.x or 6.3.2 in
  6.x. Check [Apache's current advisories](https://activemq.apache.org/components/classic/security)
  for newer fixes before opening broker access.
  Set `dc_vpn.broker_version` to the verified release (the oldest if multiple
  brokers are configured). Terraform validates the declared value; it does not
  inspect the brokers. Also verify that the deployed app image uses a client
  patched for CVE-2023-46604. Keep broker access blocked at the DC firewall
  until both checks pass, and allow only the app subnet to reach the TLS
  listener.
- Agree two DC public gateway IPs, the peer ASN, two non-overlapping link-local BGP
  /30 ranges, and the exact BGP route prefixes for DC MySQL, ActiveMQ, and client-system.
  Supply them as `dc_vpn`. Both tunnels advertise the workload subnets and the
  private services range back to the DC. Configure the DC side with the two
  `vpn_gateway_interfaces` outputs, the
  second host IP of each /30, and the matching IKEv2 keys. Inject the keys from your
  approved secret store as `TF_VAR_dc_vpn_shared_secrets` at plan and apply time; do
  not put them in repository files. Rotate one key and its `dc_vpn_secret_versions`
  revision at a time. Verify both tunnels and BGP sessions, all three learned DC routes,
  and reachability with each tunnel disabled in turn. Routing is not a substitute for
  DC firewall rules; allow only the expected source networks and service ports. DMS
  connection profiles and their source connectivity are configured in ticket 6.
  Verify the client-system hostname resolves to an address reachable through the
  advertised DC routes over the HA VPN, and that its HTTPS listener presents a
  certificate trusted by the app and valid for that hostname.
- The app is capped at one instance per revision by default. Increase
  `app_max_instances` only after the image uses clustered Quartz JDBC JobStore and
  disables the per-instance client cache (ticket 2). The cap alone does not prevent
  overlapping revisions from running the scheduler during rollouts.
  Budget Cloud SQL connections for the application pool plus one dedicated
  `/health` connection per normal instance, counting overlapping revisions.
  Maintenance instances use only the one health connection; reserve capacity
  separately for Liquibase, replication, and operators.

### DMS destination bootstrap after ARB approval

In the DMS destination project and state, use this targeted apply before the
Cloud Run images and broker secret versions are available. Set
`register_iam_db_users = false`, leave `enable_liquibase_job = false`,
and supply the VPN inputs as above.
Terraform still requires `domain` and `iap_access_members` for both this plan
and the post-promotion backup-reconciliation apply, even though neither targets
Cloud Run or IAP. For production, configure `notification_channels` before the
bootstrap plan and keep it set for reconciliation. The fairness cap inputs
may remain unset for these targeted plans; set both before the first plan
that manages the staging or production Cloud Run API service. For example, include these
inputs in production `terraform.tfvars`:

```hcl
domain                = "snowman.example.org"
iap_access_members    = ["group:snowman-operators@example.org"]
notification_channels = ["projects/PROJECT_ID/notificationChannels/CHANNEL_ID"]
```

```sh
terraform apply \
  -target=google_compute_subnetwork.run \
  -target=google_compute_network_peering_routes_config.private_services \
  -target=module.ha_vpn \
  -target=google_sql_database_instance.snowman \
  -target=google_service_account.run \
  -target=google_project_iam_member.cloud_sql \
  -target=google_project_iam_audit_config.data_access
```

Terraform includes the VPC, private services range and peering, and required
APIs as dependencies. Supply the VPN secrets for this invocation and review
the plan at the approval prompt to configure Cloud SQL and Secret Manager data access
audit logging before migration. The plan grants both workload service accounts
`roles/cloudsql.client` and `roles/cloudsql.instanceUser` in the project IAM
policy, with both roles conditioned on the exact managed instance name.
The plan does not register IAM database users on the instance. Only after promotion,
register them with the post-promotion Terraform apply above, then apply the
MySQL grants before testing workload logins or running Liquibase.
If an earlier state has unconditional workload grants, replace them in a
separately reviewed IAM-only apply before using the reverse-replication
saved-plan procedure, which rejects workload grant replacement. Allow for
IAM propagation and verify both connector and login access after the change.
Verify the VPN and routes in both directions before starting DMS. Confirm
the destination and DC run the same MySQL 8.0 line, and that the
destination runs at least 8.0.30 and uses Terraform's
`GOOGLE_MANAGED_CAS_CA` server CA mode. Do not run a full apply during migration.

### Prepare trusted primary HTTPS before the freeze

If the primary hostname still points to DC, obtain a publicly trusted
certificate using the CA's DNS challenge. Issue it for exactly `domain`:
one DNS SAN, no wildcard or additional SAN, and no common name other than
that hostname. Do not point the primary A/AAAA records at the new load
balancer just to validate the certificate.

Using the approved key-handling workflow, upload the certificate and
intermediate chain with its private key as a global, self-managed Compute
SSL certificate in the foundation project. Keep the private key out of
Terraform inputs, state, logs, and source control. Set
`primary_cutover_certificate_name` to the uploaded resource name and
review and apply the change before freezing writes. Terraform reads the
public certificate and validates its names using Python 3 and OpenSSL; the
plan should only add this certificate to the existing proxy attachments
without removing any managed certificates or changing routes.

Verify the new load balancer can complete trusted TLS for the primary
hostname without moving DNS. Use the configured `domain` for
`PRIMARY_HOST` and do not use `-k`. Use `--noproxy '*'` on every
`--resolve` probe: an HTTPS proxy can resolve the hostname itself and
send the probe to the old DC endpoint rather than the pinned IP.

```sh
LB_IP=$(terraform output -raw load_balancer_ip)
curl --silent --show-error --noproxy '*' --output /dev/null --write-out '%{http_code}\n' \
  --resolve "${PRIMARY_HOST}:443:${LB_IP}" "https://${PRIMARY_HOST}/health"
```

Require a successful TLS connection and the expected HTTP response for
the current health route. Stop before the freeze if this fails. This TLS
check does not replace the later primary write-deny probe.

After production DNS points at the load balancer and the primary
Google-managed certificate and its domain are both `ACTIVE`, wait at
least another 30 minutes for the certificate to reach all Google Front
Ends. Then clear `primary_cutover_certificate_name`, review the proxy-only
detachment and apply it. Verify trusted HTTPS again on the primary hostname; only then
retire the temporary Compute certificate through the key-handling workflow.

### Before cutover to the promoted Cloud SQL instance

**Staging reverse-replication password recovery gate.** Before freezing
production writes, run this drill against real Secret Manager and Cloud SQL
resources in an isolated staging environment using the real Terraform
Google provider, not mocks. Start with an existing replica user, stop the
reverse channel, and require connector enforcement to be `REQUIRED`.
Increment `reverse_replication_password_version` and use the gated
reverse-replication saved plan below to target both the SQL user and secret
version. Deliberately fail the apply after Secret Manager creates the new
version but before Cloud SQL updates the user. For example, use a staging-only
apply identity that can create the secret version but lacks
`cloudsql.users.update`. Verify and record the new Secret Manager version
number and the failed SQL user update. If both operations succeeded or
neither did, the drill did not exercise a partial failure.

Retry with an authorized staging apply identity: increment
`reverse_replication_password_version` again, generate a fresh gated plan,
and apply both targets together with the channel still stopped and connectors
still required. Do not retry the failed plan or reuse its version. Repeat
the DBA grant check, then follow step 3 of the reverse-replication setup
below: switch to direct TLS in a separate gated, database-only apply
targeting only `google_sql_database_instance.snowman`. Wait for readiness
and verify connector access as described there. Only then, from the staging replica,
require a successful login as `snowman_reverse_replica` using the password
from the latest Secret Manager version. Record the version numbers and
login result, never the secret value. Missing evidence or a failed login
blocks the production write freeze.

Before the DMS job starts its full dump and before deploying the hardened DC
build, run Liquibase on **DC MySQL** to apply
`snowman:006-quartz-jobstore`, `snowman:007-user-iap-subject`, and
`snowman:008-validate-quartz-jobstore` (and any pending prerequisites).
Use the changelog from PR #89 commit `edbc402` or later: changeset 008
rejects undersized Quartz JobStore columns and unexpected unique indexes
on Quartz tables. Before freezing writes, query
both DC MySQL and Cloud SQL `information_schema.COLUMNS` and require all
13 Quartz timestamp/long columns to have `DATA_TYPE = 'bigint'`:
`NEXT_FIRE_TIME`, `PREV_FIRE_TIME`, `START_TIME`, `END_TIME`,
`REPEAT_COUNT`, `REPEAT_INTERVAL`, `TIMES_TRIGGERED`,
`LONG_PROP_1`, `LONG_PROP_2`, `FIRED_TIME`, `SCHED_TIME`,
`LAST_CHECKIN_TIME`, and `CHECKIN_INTERVAL`. Check the exact table and
column set from changeset 008, require 13 matching rows on each database,
and stop if any column is missing, signed with the wrong type, or has a
different type. Do not rely on a successful Liquibase status alone.
Stop if validation fails.
Before backfilling any `user.iap_subject`, inventory the legacy listener's
direct readers and writers. Notify delete caller owners before disabling
legacy `/user` deletes. Pause those callers when the block takes effect
and queue their deletes. Have the DC TLS listener owner block DELETE requests
under `/user` before they reach legacy Jetty on every legacy hostname and
port. Match the normalized request path. Verify from legacy caller
networks that direct connections to all legacy Jetty ports fail.
Before the caller backfill, send an unsigned `DELETE /user/{id}/delete`
for an approved disposable bound fixture through public DC HTTPS and
repeat against every other legacy listener entry point. Require a matching
TLS listener deny log, no forwarding to legacy Jetty, and an unchanged
row and `iap_subject`. Neither Jetty's HTTP 401 with
`USER_OWNERSHIP_ENFORCED=true` nor its empty HTTP 200 in enforcement-off
compatibility mode proves the listener blocked the request. Neither
application response looks up or changes rows. Stop if any check fails.
Keep the listener block active through the freeze and any rollback while
bindings exist. Do not move writers early. Keep delete callers and their
queues paused until every required post-DNS check passes, the temporary
write fence is lifted, and routine writes resume. A caller passing its
own canary does not release its queue. Drain queued deletes only through
each caller's verified IAP replacement, never through the legacy listener.

Backfill `user.iap_subject` on DC MySQL only for existing `/user` callers,
using their verified IAP subjects, and for the dedicated pre-DNS verifier
fixture. After the legacy delete block passes, reserve a disposable DC
`user` row for the designated non-admin verifier and put its exact numeric
`/user/{id}` in `predns_read_probe_paths`. Bind only that fixture row to
the full `sub` from the verifier's validated IAP assertion. Do not infer
the subject from email, reuse a real user's row, overwrite a different
binding, or add the verifier to `IAP_ADMIN_SUBJECTS`. Verify the exact
binding on DC and rehearse with a separate staging fixture and identity.
Never run these changes during the full dump.
DMS must copy the Quartz tables, the
`user.iap_subject` column and its populated mappings, and their
`DATABASECHANGELOG` entries to Cloud SQL; verify all of them after promotion.
After the staging data migration completes, and only after reverse
replication is configured and its zero-lag canary passes, run the staging
normal-mode smoke: enable normal mode and Quartz, verify signed health and
API reads, and check fresh Quartz rows. This smoke is not part of the
bootstrap; bootstrap ends after Liquibase and health checks.
Before the initial load, have the DBA create the dedicated
`snowman_replication_probe.markers` table on DC in staging and production.
Use an InnoDB table with a unique marker key, outside the application
schema, and grant neither the app nor Liquibase access. Include the probe
schema in the DMS initial load and CDC and in later application-data
seeds. Do not add it to the source binlog or reverse-channel exclusions.

The following Liquibase rollback procedure is for local or disposable
databases only. For legacy DC production schema recovery, use a reviewed
forward changeset or restore from backup; do not run Liquibase rollback.

If rolling back changeset 007, freeze changes to IAP bindings and record
`SELECT COUNT(*) FROM user WHERE iap_subject IS NOT NULL;` before rollback.
Stop the upgraded build or replace it with a schema-compatible build
before any rollback that can drop `user.iap_subject`. Confirm no upgraded
instance can still reach the database, including instances serving probes
or direct requests, and prevent their restart. Pausing writes is not
enough: health checks and `findUser` read the column.

Confirm 008 and 007 are the two most recently applied changesets, in that
rollback order. Use `rollbackCount=2` to reach 007: a count of one runs
only 008's no-op rollback. If the applied order differs, stop and verify
the rollback plan rather than increasing the count.

With bindings present, 007 retains the column, its unique index, and its
bindings. Verify the retained schema and rerun the binding count; it must
be unchanged before reopening traffic. If the initial count was zero and
007 dropped the column, verify its absence and verify a zero binding count
after reapplying 007, before restarting the upgraded build. Never roll back
through changeset 004 on a live database: its rollback truncates the user table.

**Harden the DC listener before the write freeze.** After the schema changes
and backfill, identify and notify direct Jetty readers and writers. Start the
hardened #89 Jetty on the same host as the DC TLS listener, on a separate port
against the same DC MySQL database, in parallel with the old instance. Set
`HTTP_BIND_ADDRESS=127.0.0.1` explicitly; the default is all interfaces.
Using the DC verification
preparation below, point the single shared hybrid NEG endpoint at the
private DC TLS listener on `dc_failback.tls_port`. Configure that listener
to forward the verification hostname to `http://127.0.0.1:<upstream-port>`. Do not add
another NEG endpoint or change the old direct-Jetty routing. Keep the
legacy delete block in place, both DC route flags off, and the verification
hostname read-only. Verify that the hybrid listener never falls back to
legacy Jetty for the verification, API failback, or optional writer
hostname, including when hardened Jetty is unavailable.

For every hostname routed to hardened Jetty, the TLS listener must overwrite,
not append to, `X-Forwarded-Proto` with `https` and `X-Forwarded-Host` with the
validated public authority (including the port if non-default). DC Jetty trusts
these headers only when it is bound to loopback and its immediate peer is loopback.
Before admitting traffic, use `ss -ltn` on the listener host to verify that
Jetty's upstream port listens only on `127.0.0.1` (for example,
`127.0.0.1:8090`) and confirm a connection to that port on a non-loopback
address fails. Send a staging request through the TLS listener with
deliberately incorrect values for both forwarded headers. Verify at the
upstream that each header appears exactly once with the expected value
and neither client-supplied value was relayed.

Set the hardened instance's `IAP_AUDIENCE` to the exact value from
`terraform output -raw dc_app_iap_audience` in the production foundation
state; leave Cloud Run's audience unchanged. Use a hardened build that
requires a valid IAP JWT on every write route and keep
`USER_OWNERSHIP_ENFORCED=true`. Reads still require IAP and the route's
authorization. For operations on an existing
row, use its owner or an approved admin. Among supported `/user` writes,
only a cross-user delete requires admin access; user creation and update
do not persist because `UserDaoImpl.saveUser` is unimplemented. The
cache-clear endpoint separately requires a verified IAP admin.
Keep `QUARTZ_ENABLED=false` in the hardened instance's service configuration
throughout cutover, including through restarts.

Through the verification hostname, sign in as the owner or an allowed admin
and run `GET /user/{id}`. Require HTTP 200 and the expected row without a
`password` field. After the canary passes, move the notified readers to the
**DC IAP verification hostname** and confirm they can read their authorized
rows there. They use that hostname until the planned read outage begins.
Before retiring the legacy listener, inventory client and project readers on the old
listener and verify that each has moved to an approved replacement
serving its routes. The verification hostname does not serve these routes.
The old JVM's EhCache `clientFindCache` is local to that JVM: a write to the
hardened app does not evict the old instance's cached clients and projects.
Early writer handoff is not supported: legacy writers, including direct
`/user` writers, stay on the legacy DC app until the production write
freeze, which does not wait for an early canary.
Never route unauthenticated writers to hardened Jetty. The optional DC writer
route is only for already IAP-backed replacements; it does not move legacy
production writers before the freeze. To prepare the optional route, set
`dc_writer_replacement = { hostname = "writers.example.org", iap_members = [...] }`
using only explicit programmatic IAP principals from the caller inventory.
Leave Cloud Run in maintenance and both DC failback route flags off.
Keep the primary Cloud Run cutover write deny active after writer sign-off;
it does not open or route any requests to this separate DC listener.
Review the plan for a distinct `snowman-dc-writer` HTTPS backend over the
existing authenticated hybrid NEG and verify that the DC TLS listener
forwards that hostname only to the hardened app. Do not open private
Jetty ingress to callers. Confirm the programmatic OAuth client and the
exact IAP member list on the new backend. Complete the
[IAP inheritance preflight](#iap-inheritance-preflight) for the writer
backend before enabling its host mapping. Use the dedicated DNS record and certificate name
from `dc_writer_replacement_endpoint`, wait for the managed certificate
to become active, and set the hardened DC app's `IAP_AUDIENCE` to the
updated `dc_app_iap_audience` output. Record it in
`dc_failback.configured_iap_audience`. Leave Cloud Run's audience unchanged.
Compare the output's writer JWT audience with the live numeric backend
ID; callers use the programmatic OAuth client ID for their caller token,
not that backend JWT audience. Prove an unapproved caller is denied by
IAP and that the hardened app rejects writes without a valid IAP JWT in
staging before allowing any use of the optional route.

For browser writers, run the canary from the writer's real application
origin, targeting the approved IAP endpoint. Leave the browser-generated
`Sec-Fetch-Site` unchanged. The hardened app rejects signed writes with
`Sec-Fetch-Site: cross-site` or `Sec-Fetch-Site: same-site` with HTTP 403
before the write handler. A 403 or a canary that needs a different origin
or a modified header blocks that writer's verification. Headerless CLI
canaries (omit `Sec-Fetch-Site`) cover only programmatic writers.
For an older browser or programmatic client that sends `Origin` or
`Referer` without `Sec-Fetch-Site`, add only the required trusted origins.
On Cloud Run, set `allowed_write_origins` in Terraform to a list of exact
`https://host[:port]` origins without paths, queries, fragments, or userinfo
(for example, `["https://writer.example.org:8443"]`). Terraform sets the
comma-separated `ALLOWED_WRITE_ORIGINS` on the app revision, including in
maintenance and recovery; an empty list omits the variable. Never set it
by hand on Cloud Run. For a DC deployment, set the equivalent comma-separated
value in the hardened service configuration only if needed. The app
consults this allowlist only when `Sec-Fetch-Site` is absent. Writes marked
`same-site` or `cross-site` still get HTTP 403 even for allowlisted origins.

Before the write freeze, inventory every direct caller and route on the old
listener, including `/client`, `/project`, `/employee`, `/user`,
`/app/info`, `/health`, and `/cache/{cacheName}/clear`. For each
caller and route verify a replacement that actually serves it. Every
writer must authenticate to IAP as its production identity and verify
each supported write route using its actual browser or programmatic client.
Verify each writer's IAP-backed replacement in staging before the freeze;
an unverified replacement blocks the freeze. Before the production freeze,
include each approved writer's production identity in `iap_access_members`
and apply the primary backend's IAP grants. Do not copy the primary list
to pre-DNS or grant application admin permissions for this check.
Enable `cutover_api_read_only = true` on the new load balancer before
sign-off and verify its enforced priority-10 write deny. Keep the
isolated browser listener closed.

Have every writer sign in to IAP with its own production identity and
send an authorized GET on the primary hostname pinned to the production
load-balancer IP, before the freeze and before DNS changes. For a CLI
probe use `curl --noproxy '*' --resolve "${PRIMARY_HOST}:443:${LB_IP}"`
with the writer's approved IAP credentials; for a browser, pin the
hostname locally and verify the remote IP and trusted TLS. Require a
matching log on the primary IAP backend and the expected signed response.
If the backend is in maintenance, require the IAP allow and matching
backend HTTP 503 instead; this proves IAP access, not a successful read.
Never disable maintenance for this check. Confirm a disposable write
probe gets HTTP 502 with the matching priority-10 Cloud Armor deny log.
Record every writer's result. Neither staging rehearsal nor pre-DNS
access substitutes for this production primary-host proof; missing proof
blocks the freeze. Run separate production
writer canaries only once the writable Cloud Run API is serving after
promotion. Use the pre-DNS hostname only for programmatic read probes.
Run browser and programmatic write canaries on the final hostname
after DNS moves, through the isolated listener.
Do not send writes to the read-only DC verification hostname.

In the hardened DC app, every `GET /client/{id}` requires a verified IAP
JWT. Missing, invalid, or wrong-audience assertions return HTTP 401
before lookup, even for an unknown ID. A signed request returns HTTP 200
for a known ID (with enrichment where applicable) or HTTP 404 for an
unknown ID. There is no unsigned base-payload response. An unsigned
`POST /user/update` returns the same empty HTTP 500 for known and unknown
IDs without a lookup or write; do not count this as a successful update.
App responses for protected reads and IAP denials carry
`Cache-Control: no-store` and `Vary: X-Goog-IAP-JWT-Assertion`,
including successful and error responses and project reads. These are app
behaviors, not permission to
expand the DC verification route's allowlist or bypass edge IAP.

Never exercise a successful unsigned delete against legacy DC after the
delete block is enabled. The legacy handler deletes by ID without checking
`iap_subject`; protection depends on the listener block, not the legacy app.

**Plan a first-cutover API read outage.** Before the freeze, announce the
window to affected readers, prepare the production DNS change for
immediate submission after the post-promotion gates pass, and agree on the
abort criteria. Reads on the
DC verification hostname stop when its hardened app enters maintenance
to serve DC health during candidate verification. Any remaining reads on
the legacy app stop when it is shut down. Do not keep either app serving
reads, grant ordinary readers access to the pre-DNS canary backend, or
use the private tag to avoid the outage. For affected readers, the window
ends only after production DNS moves and their signed-in checks pass on
the primary Cloud Run API. If the cutover is blocked or aborted, notify
readers that the outage continues until a safe read path is verified;
do not lift any database or write fence to restore reads.

Before the production freeze, complete the
[revision-aware health preflight](#revision-aware-health-preflight)
for the approved cutover app image and the
[staging Liquibase status rehearsal](#rehearse-the-liquibase-status-job-in-staging)
and [Liquibase executor preflight](#production-liquibase-executor-preflight)
for the approved Liquibase digest, and pass the
[API rate-limit preflight](#api-rate-limit-preflight). Before the
freeze, identify which client networks use DNS64 and record the NAT64
prefix for each of their DNS64 resolvers. If none uses DNS64, record that
instead of running the NAT64 rehearsal. Otherwise, rehearse the step 6 DNS
checks and post-DNS signed-in probe on the staging primary hostname from
a representative IPv6-only network that uses DNS64 and requires NAT64 to
reach the IPv4-only staging load balancer. Record the DNS results, verified
NAT64 peer address, and successful authorized read. Do not freeze
production writes if any required check fails or a candidate digest changes.

**Cutover with browser or programmatic writers is blocked until the staging
rehearsal passes for each writer type and supported operation.** Use the
[isolated final-hostname listener](#isolated-final-hostname-writer-canaries)
for both. Pre-DNS never takes writes. Do not use pre-DNS, the private tag,
or a lift of the primary write fence as a substitute.

Start the production freeze only after the maintenance pin and
production paging preflight below pass. Pause legacy writes and drain their requests
and database transactions on the old DC app. Confirm client and project
readers have moved, then stop the old app on every host, disable automatic
restarts, and verify each old JVM has exited before promoting DMS.
Do not wait for the post-promotion production writer canaries to stop
legacy Jetty. A Quartz table check alone
does not prove the old scheduler stopped. Keep the old listener out of
service; permanently retire it only after verifying the cutover switch.
If using the optional route for an approved IAP writer canary, run it only
after this drain, on disposable data, before fencing DC MySQL. Never let
the legacy and hardened apps accept writes concurrently. Pause the
temporary IAP writers and drain their requests and transactions too.
Set `dc_writer_replacement = null`, review and apply removal of the
dedicated host mapping, backend and IAP grants, and remove its DNS record.
Remove the temporary writer JWT audience from the live hardened DC app and
`dc_failback.configured_iap_audience`. Verify the former writer hostname
can no longer reach DC, including with pinned DNS, before capturing the
database boundary. Terraform rejects this pre-cutover route with return
or failback fences, outside Cloud Run maintenance, or after
reverse-replication sign-off.

**Before the write freeze**, set `predns_hostname` in the production
foundation to a dedicated hostname distinct from the primary, retained, and
DC verification hostnames. Keep its DNS unpublished during setup. Set
`predns_iap_access_members` to only individually approved programmatic
read-probe principals or a vetted group containing only those principals.
For a browser-only inventory, use a dedicated, individually approved
programmatic verifier as the sole member for the maintenance and client
enrichment checks. Give it no other Snowman access or app-admin privileges.
Set `predns_read_probe_paths` to the exact numeric `/client/{id}` and
`/user/{id}` fixture paths required by the checks below. IAP conditions
require an exact path match and allow at most 12 probe paths per grant.
If retaining pre-DNS for return, include a
numeric `/user/{id}` fixture even for a browser-only cutover. Before the
freeze, verify in staging that an approved return probe principal can read
that fixture with the intended authorization, and verify the production
fixture and principal are available. Do not retain pre-DNS for return
without that read path and principal. The conditions
scope each grant to the pre-DNS host and those paths. IAP conditions do
not expose the request method, so Cloud Armor admits only GET on those
exact paths to the pre-DNS API. The separate `/health` backend is unchanged.
Do not grant access to ordinary readers, copy
`iap_access_members`, or reuse general access groups. On this global
external Application Load Balancer, Cloud Armor runs before IAP, so an email
header is not a trusted IAP identity at the point Armor evaluates it.
Complete the [IAP inheritance preflight](#iap-inheritance-preflight)
for the pre-DNS backend before enabling its host mapping.

Use a Cloud Run image containing PR #89 commit `edbc402` or later with
comma-separated IAP audience support and IAP checked before maintenance
draining. Before using #92 to release with
pre-DNS enabled, require its preflight to verify the main backend audience
is present and permit the explicitly configured second audience. A
singleton-only release check will reject this configuration.
If the pre-DNS backend does not
exist, temporarily set
`predns_iap_audience = "/projects/0/global/backendServices/0"` and use an
interactive apply targeting `google_compute_backend_service.predns` to
create the backend and NEG without publishing the hostname. The temporary
second audience matches no real assertion and leaves the main audience
in place. Read the backend's numeric ID:

```sh
gcloud compute backend-services describe snowman-predns --global \
  --project=PROJECT_ID --format='value(id)'
```

Set `predns_iap_audience` to its real
`/projects/PROJECT_NUMBER/global/backendServices/BACKEND_SERVICE_ID`.
Before the first full interactive apply with pre-DNS enabled, verify its
plan attaches the managed
certificate, maps only this hostname's API to the dedicated
`snowman-predns` IAP backend, and leaves exact `/health` on the same health
backend as the primary hostname. Both IAP backends reach the same Cloud
Run service through separate NEGs and have separate Cloud Armor policies
with the same baseline WAF rules. Pre-DNS has an enforced priority-10
deny for all but exact allowlisted GET probes, independent of the cutover and return
flags. Install the primary `cutover_api_read_only` deny before promotion
and keep it, and the read-only pre-DNS policy, through all post-promotion
checks. `return_api_read_only` sets the same deny on the primary; pre-DNS
keeps its permanent deny. First cutover
does not use the priority-0 forced failback deny. Where that deny is
active during recovery, leave it in place until the
[fence handoff](#hand-off-the-cloud-run-api-fence) has installed and
verified its priority-10 replacement; never remove both to run a probe.
After the apply, read the live global `snowman` and `snowman-predns`
backend IDs and confirm both have IAP enabled. Construct each assertion
audience using the live project number and backend ID. Require the main
audience to match `iap_audience` and the pre-DNS audience to match both
`predns_iap_audience` and `terraform output -raw predns_backend_iap_audience`.
Before publishing pre-DNS, have the release operator replace any
placeholder Cloud Run revision with the staging-verified app image.
Before the production write freeze, require both staging and production
to enable #89's opt-in, per-instance fairness caps for verified IAP
subjects. Set the required positive integers
`client_system_max_project_slots_per_caller` (separate limits on starting
and waiting for project enrichments) and `client_max_lookup_slots_per_caller`
(one limit on running and queued client DB lookups) in both environments'
Terraform inputs. Terraform sets `CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER`
and `CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER` on the Cloud Run API template for
normal, maintenance, recovery and canary revisions. Project slots must be
from 1 to `min(CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS, 8) - 1` (1–3
with Terraform's limit of 4). Lookup slots must be from 1 to
`min(JDBC_MAXIMUM_POOL_SIZE, 16) - 1` (1–9 with Terraform's pool
size of 10). Terraform sets both shared limits on the API template and
uses those same values to validate the caps. Zero disables only
the per-subject cap and is not allowed in deployment inputs. Do not set
these caps or override the shared limits out of band. Verify the effective
caps and both shared limits on the approved revisions in both environments
against the Terraform configuration; the image digest alone does
not prove the caps are enabled. In staging, use approved test identities and
disposable fixtures to verify that an over-limit request returns HTTP 503
and another verified subject can still complete an authorized lookup
while below the shared instance limits. Do not load-test production; verify
its revision settings before the freeze. Before shifting service traffic
in either environment, describe the exact named writable candidate
(`gcloud run revisions describe REVISION --project=PROJECT_ID --region=REGION --format=json`).
Require its API container to have both approved per-caller caps and both
Terraform-managed shared limits, `CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS`
and `JDBC_MAXIMUM_POOL_SIZE`. Do not substitute the service template,
the maintenance revision, or LATEST for this check. If any setting is
missing or differs, keep the existing traffic pin and fences. Do not freeze if
either environment is missing a cap or the staging verification fails.
Before freezing production writes, take `APP_DIGEST` (including
`sha256:`) from the passing same-run staging record. Set
`STAGING_APP_REPO` and `PROD_APP_REPO` to the full Artifact Registry
image paths without tags or digests. If the registries are separate,
have an authorized release operator copy that digest to production
without using or changing any tag:

```sh
crane copy "${STAGING_APP_REPO}@${APP_DIGEST}" "${PROD_APP_REPO}@${APP_DIGEST}"
```

Whether the registry is shared or separate, verify that the digest is
resolvable in the production repository and matches the staging record:

```sh
APPROVED_APP_IMAGE="${PROD_APP_REPO}@${APP_DIGEST}"
test "$(crane digest "$APPROVED_APP_IMAGE")" = "$APP_DIGEST"
```

Record the production image reference and verified digest. Stop before
the freeze if the copy or verification fails. Keep Terraform inputs at
`maintenance_mode = true` and `quartz_enabled = false`, and stage that
production reference without shifting traffic:

```sh
gcloud run services update snowman --image="$APPROVED_APP_IMAGE" --no-traffic \
  --update-env-vars=MAINTENANCE_MODE=true,QUARTZ_ENABLED=false \
  --project="$PROJECT_ID" --region="$REGION"
```

Verify the new revision is Ready, its resolved image digest is the
approved digest, `MAINTENANCE_MODE=true`, `QUARTZ_ENABLED=false`, and its
`IAP_AUDIENCE` contains the verified main and pre-DNS audiences in that
order, followed by the isolated browser audience if configured. Record it
as `MAINTENANCE_REVISION`, then pin 100% of Cloud Run
traffic to that exact revision and clear stale revision tags:

```sh
gcloud run services update-traffic snowman --to-revisions="${MAINTENANCE_REVISION}=100" \
  --clear-tags --project="$PROJECT_ID" --region="$REGION"
```

Confirm the live named pin before testing pre-DNS. Keep production DNS
pointing to DC and existing hostname mappings unchanged. Stop if the
revision or pin cannot be verified; a template update alone is not proof
that the pre-DNS backend serves it.

With the approved `MAINTENANCE_REVISION` verified as the sole live Cloud
Run traffic target, complete the
[production paging preflight](#production-paging-preflight), including the
probe isolation check on that pinned revision. Do not pause legacy writes
or start the freeze until this check passes.

Publish its A record using `terraform output -raw load_balancer_ip` and
wait for the certificate to be active. Verify trusted HTTPS. In staging,
send an unsigned GET on an allowlisted path through the pre-DNS load balancer
without following redirects. Require an IAP-generated HTTP 401 or an
HTTP 302 to Google sign-in. Rely on #89's maintenance tests for the
app-level 401; do not enable the default URL to test it. Verify that an
ordinary signed-in production user not approved for this canary receives
an IAP-generated HTTP 403 (`X-Goog-IAP-Generated-Response: true`) on an
allowlisted pre-DNS GET. From an approved programmatic probe identity, send a signed-in
`GET /user/{userId}` on pre-DNS without following redirects. For a browser-only
inventory, use the designated programmatic verifier and the known client
from the step 5 enrichment check instead (`GET /client/{id}`). Require
HTTP 503 with `Retry-After: 60` and correlate the request with a 503 in
the intended Cloud Run maintenance revision's request log. This verifies
that the revision accepted the IAP assertion before draining the request;
it does not verify access to the requested row.
Before the freeze, use that same pre-DNS verifier credential to send a
bodyless POST and a HEAD on its allowed probe path, then a GET on an
unlisted numeric fixture path. In staging and production require HTTP
502 for each, with a matching Cloud Armor priority-10 denial and no
matching Cloud Run request. Use the [priority-10 evidence procedure](#hand-off-the-cloud-run-api-fence)
below. Before probing, verify full pre-DNS request logging and the
password-query exclusions on all applicable sinks.
Do not freeze writes if any negative probe fails.
Require the signed-in HTTP 200 with the expected authorized data after
promotion and before DNS, as in step 5 below.
Stop before the freeze if any check fails. Leave the hostname attached
through the pre-DNS canaries. To retire it, remove its DNS record, wait
for traffic and the TTL to drain, and clear `predns_iap_access_members`,
`predns_read_probe_paths`, and
`predns_iap_audience` when moving `predns_hostname` to
`detached_certificate_domains`. Apply before deleting the certificate.

Before the same freeze, run `liquibase status --verbose` from the exact
digest-pinned cutover job image against a staging or DC-snapshot copy that
contains DC's applied changelog. Pin
`LIQUIBASE_COMMAND_CHANGELOG_FILE=src/main/resources/db/liquibase-changelog-schema.xml`
without a leading slash and `LIQUIBASE_SEARCH_PATH=/liquibase/changelog`;
preserve the source directory tree under that root. Require **no pending
changesets apart from repeatable 008** (`snowman:008-validate-quartz-jobstore`,
`runAlways=true`).

Since status only lists pending entries, run the same image and
`liquibase status --verbose` against a separate disposable MySQL schema
with no Liquibase history, using the same path and changelog filters.
Capture its stdout as `resolved-status.txt` and require both status runs
to succeed. Compare all 14 resolved changesets' IDs, authors, and exact
filenames with DC's recorded rows, including the already-applied 008.
Use an approved read-only MySQL login profile for the DC query:

```bash
(
  set -euo pipefail
  export LC_ALL=C
  mysql --login-path=dc-readonly --batch --raw --skip-column-names snowman \
    -e 'SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG' | sort > dc-changesets.tsv
  awk -F '::' 'BEGIN { OFS="\t" } NF==3 && /^[[:space:]]+/ {
    sub(/^[[:space:]]+/, "", $1); print $2, $3, $1
  }' resolved-status.txt | sort > resolved-changesets.tsv
  test "$(wc -l < dc-changesets.tsv)" -eq 14
  test "$(wc -l < resolved-changesets.tsv)" -eq 14
  diff -u dc-changesets.tsv resolved-changesets.tsv
)
```

Stop before freezing writes if status fails, any other changeset is pending,
or the comparison fails. Before freezing DC writes for either cutover or
return, run `SELECT VERSION();` on DC and the unpromoted Cloud SQL target.
Require a replication-compatible MySQL 8.0 pair and compare the numeric
major, minor and patch: Cloud SQL must be no newer than DC. If it is,
upgrade and recheck DC or reschedule. Verify the Cloud SQL maintenance
deny period is live and covers cutover (or return) through the end of
the rollback window. For a Terraform-managed target, set
`deny_maintenance_period = { start_date = "YYYY-MM-DD", end_date = "YYYY-MM-DD", time = "HH:MM:SS" }`
before starting DMS; the dates and time are UTC and the interval may not
exceed 90 days. Schedule planned maintenance outside that
period. Reschedule if this protection cannot be secured or recheck the
versions if maintenance occurs. Confirm
`snowman_replication_probe.markers` exists on both DC and the target
with the same definition, using read-only checks. Stop before freezing
writes if any of those checks fails.

Before the freeze, require
`@@GLOBAL.gtid_mode = 'ON'` and `@@GLOBAL.enforce_gtid_consistency = 'ON'`
on DC MySQL. Stop if either is not `ON`. Before freezing production
writes, rehearse the reverse channel in staging with the approved
Cloud SQL certificate hostname and pinned CA. Require the
[channel TLS metadata check](#check-reverse-channel-tls) and the
negative hostname and CA cases below to pass. Record the app and Liquibase
accounts, hosts and original write privileges at their exact scopes
using `SHOW GRANTS`. Before freezing production writes, rehearse these
exact forward revokes with equivalent accounts and grants on the same
DMS migration configuration in staging. Capture their source binlog
positions and GTIDs and verify DMS applies through them without error,
or that configured filtering excludes the grant statements while DMS
still advances through the recorded boundary. Prove the destination
GTID and applied-position checks below still pass. Do not begin the
production freeze if the rehearsal stalls or its evidence is incomplete.
At the write freeze, after the legacy JVMs have exited and any temporary
DC writer route has been removed, have the DBA revoke the app and
Liquibase write grants while retaining the read
privileges needed for health, and terminate sessions with open write
transactions. Then set `super_read_only = ON` to fence operator writes.
Verify `@@GLOBAL.super_read_only = ON` and inspect the processlist and
`information_schema.innodb_trx` to confirm no write transactions remain.
Verified read-only health connections may stay open. Do not interrupt
the DMS replication connection. Only then record the source
`Executed_Gtid_Set` and binlog coordinates with `SHOW MASTER STATUS;`.
Keep the fence active. Rehearse the following checks on the same DMS
migration configuration in staging before freezing production writes.
Immediately before promotion, require all of the following:

- The correct DMS job is in CDC, reporting fresh replication lag of zero
  with no replication errors.
- Require destination-side evidence that DMS applied events through the
  fenced DC binlog file and position. The source coordinates, a
  replication read position, and zero lag do not prove application.
  Rehearse how to obtain the applied position on the same DMS
  configuration in staging; stop if that evidence is unavailable.
- On the **unpromoted Cloud SQL destination** for that job, use an
  authorized read-only operator connection and run this query with the
  complete set recorded on DC:

  ```sql
  SELECT GTID_SUBSET('<DC_BOUNDARY_GTID_SET>', @@GLOBAL.gtid_executed)
         AS source_boundary_applied;
  ```

  Require `source_boundary_applied = 1`. Cloud SQL may have its own GTIDs;
  do not require equality here. Zero DMS lag alone does not prove the
  destination executed the boundary.
- Separately, re-read `@@GLOBAL.gtid_executed` on **DC MySQL** and require
  exact equality with the captured boundary using `GTID_SUBSET` in both
  directions. This proves the source stayed frozen, not that Cloud SQL
  caught up.

Record the job, sample time, applied binlog position evidence and both SQL results. If either SQL check
fails, the lag is unavailable or nonzero, or the destination cannot
expose the executed source GTIDs, keep the fence and stop before promotion.

Once writes are fenced and DMS has drained, export the frozen DC changelog
identities **before promotion**. Use an existing absolute
`CUTOVER_RECORD_DIR` restricted to authorized operators and retained after
promotion, not the rehearsal directory. From the directory with the
pre-freeze manifest, run this gate and retain the printed path and SHA-256
in the operator record alongside the DMS boundary. Stop if the export,
comparison, or retention check fails.

```bash
(
  set -euo pipefail
  : "${CUTOVER_RECORD_DIR:?Set the restricted, retained operator record directory}"
  [[ "$CUTOVER_RECORD_DIR" == /* && -d "$CUTOVER_RECORD_DIR" ]]
  umask 077
  manifest=$(mktemp "$CUTOVER_RECORD_DIR/dc-changelog-XXXXXX")
  mysql --login-path=dc-readonly --batch --raw --skip-column-names snowman \
    -e 'SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG' | LC_ALL=C sort > "$manifest"
  [[ $(wc -l < "$manifest") -eq 14 ]]
  diff -u dc-changesets.tsv "$manifest"
  hash=$(sha256sum < "$manifest")
  printf 'DC_CHANGESET_MANIFEST=%s\nDC_CHANGESET_SHA256=%s\n' "$manifest" "${hash%% *}"
)
```

Before promoting, have the designated cutover operator read the retained
file as themselves from the workstation that will run the post-promotion
gate. On that workstation, set `DC_CHANGESET_MANIFEST` to the retained
absolute path and `DC_CHANGESET_SHA256` to the recorded hash; require
`test -r "$DC_CHANGESET_MANIFEST"` and confirm
`sha256sum < "$DC_CHANGESET_MANIFEST"` matches the recorded hash.
Record the successful access check. If the operator cannot read the actual
file there or the hash differs, keep the fence active and stop before
promotion; the recorded hash alone is not sufficient.

Re-run status with the same image against a fresh DC-snapshot copy; require **no
pending changesets apart from repeatable 008**. Do not run Liquibase on the
unpromoted DMS destination.

Before promotion, keep `cutover_reverse_replication_verified = false`,
`cutover_reverse_replication_instance_name = null`,
`reverse_replica_retired = false`,
`maintenance_mode = true`, and `quartz_enabled = false` (the Terraform
defaults). If a maintenance rollout is needed, start time-bounded snoozes
for the Cloud Run API backend 5xx and main signed-in IAP synthetic paging
alerts after the write freeze and before applying the rollout. A service
following latest can serve the maintenance revision as soon as it is ready.
Keep public uptime and DC alerts active. End both snoozes after the
post-DNS signed-in checks pass, or immediately if cutover is abandoned.
Inventory all Cloud Run revisions that can reach the promoted
primary, including prestarted, tagged, and minimum-instance revisions.
Verify `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false` on every one,
not just the traffic target. Revision settings are immutable: changing
the Terraform template minimum only creates a new revision. Deploy a
safe replacement first, then remove all traffic and tags from every
unsafe revision and delete it. Re-read the service's traffic and tags
and the Cloud Run revision inventory and check the retired revisions'
instance counts (`run.googleapis.com/container/instance_count`). Block
promotion until all unsafe revisions are gone and none are still running.
Keep the safe settings until the DC reverse-replication check below passes.
Keep `cutover_api_read_only = true` from the pre-freeze writer sign-off.
Before promotion, verify the primary `snowman` policy still has
the non-preview priority-10 `deny(502)` for non-GET/HEAD requests and the
legacy project-delete path on any method. Verify the pre-DNS policy has
its permanent priority-10 deny and its IAP grants are still read-probe-only.

Immediately after promotion, while both apps still have writes frozen, set up
DC MySQL as the external replica of Cloud SQL per ticket 9. Its native MySQL
replication channel connects directly over private networking, not through a
Cloud SQL connector.

Before configuring reverse replication, run `SELECT VERSION();` on both
the promoted Cloud SQL source and the DC replica. Both must be on the
MySQL 8.0 minor line throughout the rollback window. Compare the numeric
major, minor, and patch components, not the version strings or vendor
suffixes. Stop if either is outside 8.0, if DC's patch is older than
Cloud SQL's, or if the version pair is not replication-compatible.
Rehearse the exact pair in staging and recheck versions after maintenance
that can change the Cloud SQL patch level.

For the targeted reverse-replication database steps below, including
recovery, use a refreshed saved plan. Target only the replica account,
its secret and version, the Cloud SQL instance, and, when registering IAM
database users, their database IAM dependencies. Complete any prerequisite
network or API provisioning separately. Do not include Cloud Run, routing,
or other resources in these database plans. The separate exceptions for
the outage-forced API fence and the PITR health-only handoffs do not apply
to these database plans. Do not use `-refresh=false`.

Before planning, pause CI deploys, wait for in-flight deploys to finish,
and record the live image digests for the Cloud Run service and both enabled
Liquibase jobs (or record that a workload does not yet exist). Keep CI paused
through planning, apply, and the digest checks below.

Review the saved plan and run this gate before applying that same file.
The gate rejects changes outside its database-resource allowlist and
changes to an existing instance's Cloud SQL database version. It rejects
deletion or replacement of app or Liquibase Cloud SQL grants and IAM
database users. Use the separate
[workload IAM restore plan](#hand-off-the-cloud-run-api-fence) for PITR
instance-condition replacements; do not combine them with a reverse-replication
apply. This gate also
rejects account or secret-version changes unless connector enforcement is
REQUIRED before and after the apply (or a new instance starts REQUIRED).
Store plans securely, and do not write or share the raw JSON.

```bash
set -o pipefail
terraform show -json reverse-replication.tfplan | jq -e -f reverse-replication-plan.jq
```

Stop if the gate exits nonzero. Otherwise apply only the checked file with
`terraform apply reverse-replication.tfplan`. Before resuming CI, verify
that the live service and jobs still reference the recorded digests and that
any previously absent workload is still absent. If a check fails, keep
CI paused and investigate. Terraform cannot inspect MySQL grants or prevent
an operator from bypassing the saved-plan workflow.

1. After promotion, set `register_iam_db_users = true` and
   `reverse_replication_host` to the exact source IPv4 address Cloud SQL sees
   for the DC replica. Keep connector enforcement on until a DBA constrains
   the new SQL account. Save the plan as `reverse-replication.tfplan` with
   `terraform plan -out=reverse-replication.tfplan` and the post-promotion
   targets above, adding
   `-target=google_sql_user.reverse_replication` and
   `-target=google_secret_manager_secret_version.reverse_replication` to create
   the built-in `snowman_reverse_replica` account and its password in
   `snowman-reverse-replication-password`. Run the gate before applying it.
   Terraform generates the password
   ephemerally and sends it through write-only arguments; new passwords are
   not stored in plans or state. Earlier state versions may still contain
   the previous password if the old configuration was applied. Restrict
   access to those versions and rotate the old credential. Do not output or
   log the password. Give only the authorized replication operator access to
   this individual secret, not the app, Liquibase, or CI.
   If provisioning fails partway, or the account, its source host, or the
   secret version must be replaced, increment
   `reverse_replication_password_version` and apply both targets together
   while replication is stopped and connector enforcement is already REQUIRED.
   Clear the DBA attestation and repeat the grant check after recovery.
   Confirm the secret authenticates as the
   intended account before starting the channel. Do not independently
   replace one side with the same version. Re-establish the verified GTID
   baseline below after any such account change before restarting replication.
   Never rotate the replication password during the failback window.
   Require the staging password recovery gate above before production cutover.
2. Cloud SQL grants `cloudsqlsuperuser` by default when its API creates a
   built-in user without database roles. Before enabling direct connections
   or retrieving the password for use, have a DBA revoke that role and grant
   only the two replication privileges. Substitute the same exact IPv4
   address for `DC_REPLICA_IP`:

   ```sql
   REVOKE 'cloudsqlsuperuser'@'%' FROM 'snowman_reverse_replica'@'DC_REPLICA_IP';
   GRANT REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'snowman_reverse_replica'@'DC_REPLICA_IP';
   SHOW GRANTS FOR 'snowman_reverse_replica'@'DC_REPLICA_IP';
   ```

   Do not proceed unless the account has only those privileges and no roles
   or grant option. Only after that verification, record the exact host and
   current password version in `reverse_replication_grants_verified` (the
   `host` and `password_version` fields). Repeat the grant check if the account
   is recreated; the attestation is not a substitute for `SHOW GRANTS`.
   Establish the reverse-replication baseline **after** the account creation,
   revoke, and grant transactions. While application writes are still frozen,
   use a consistent Cloud SQL application-data seed with its recorded GTID
   set and restore or reconcile DC MySQL to that seed before starting GTID
   auto-position. Do not import the Cloud SQL system schemas or accounts. Verify
   DC's executed set contains that verified seed baseline so neither seed
   transactions nor Cloud SQL–specific account changes are replayed on DC.
   Before starting the channel, run on DC and require a result of `1`:

   ```sql
   SELECT GTID_SUBSET('<SEED_EXECUTED_GTID_SET>', @@GLOBAL.gtid_executed) AS seed_applied;
   ```

   Do not mark
   unreconciled GTIDs as executed or reuse a baseline taken before the account
   changes. Stop if the baseline cannot be verified.
3. Have a DBA issue a dedicated Cloud SQL client certificate for the DC
   replica before opening direct connections. Store its private key in
   Secret Manager outside Terraform: the pinned `google_sql_ssl_cert`
   resource would persist the generated key in state. Grant access only
   to the authorized replication operator. In a separate, database-only
   maintenance apply, set `require_cloud_sql_connector = false` and target
   only `google_sql_database_instance.snowman` in the gated saved plan. Entering
   `TRUSTED_CLIENT_CERTIFICATE_REQUIRED` restarts Cloud SQL MySQL 8.0 and can
   cause downtime. Wait for the instance to be ready and verify an
   IAM-authenticated connector connection before starting replication. Cloud SQL
   stays private and requires trusted client certificates for direct connections.
   Use the exact replica address for the MySQL account and limit access at
   the network boundary: Cloud SQL authorized networks do not restrict
   private RFC 1918 clients. For a private non-RFC 1918 source, Terraform
   allow-lists only the replica's /32 while connector enforcement is relaxed.
   The DMS destination must be provisioned with
   `server_ca_mode = "GOOGLE_MANAGED_CAS_CA"` (Terraform sets this; Cloud SQL
   requires MySQL 8.0.30 or later). Check the mode before DMS starts. Do not
   assume that an existing per-instance CA can be changed in place at
   failback. Both workload images must use Cloud SQL Java Connector 1.21.0
   or later. Verify IAM connector access from both app and Liquibase in
   staging with the shared CA before using it in production.

   Get the instance's private services access (PSA) DNS name and private IP:

   ```sh
   SQL_INSTANCE=$(terraform output -raw cloud_sql_instance_name)
   gcloud sql instances describe "$SQL_INSTANCE" --project=PROJECT_ID \
     --format='yaml(settings.ipConfiguration.serverCaMode,dnsNames,ipAddresses)'
   ```

   From `dnsNames`, use the instance's `*.sql-psa.goog.` name (omit the
   trailing root dot in MySQL). Create a private DNS record for that exact
   name pointing to the instance's private IP, with resolution available
   from the DC replica. Confirm the name resolves to that IP from DC before
   starting the channel. Install the root and matching region's shared
   [Cloud SQL CA bundles](https://cloud.google.com/sql/docs/mysql/manage-ssl-instance#download-root-regional-ca-bundles)
   together as one pinned PEM file on the replica. Record its absolute path
   and verify its SHA-256 against the approved PEM before each channel
   configuration; do not substitute the host's general trust store.

   Retrieve the password and client key through the approved secret-handling
   procedure. On DC MySQL use `CHANGE REPLICATION SOURCE TO` with that exact
   certificate DNS name (not an IP or alias) as `SOURCE_HOST`, `SOURCE_USER =
   'snowman_reverse_replica'`, the Secret Manager value as `SOURCE_PASSWORD`,
   `SOURCE_AUTO_POSITION=1`, `SOURCE_SSL=1`, `SOURCE_SSL_CA` set to the absolute path
   of the installed server CA bundle, `SOURCE_SSL_VERIFY_SERVER_CERT=1`, and the
   dedicated client certificate and key (`SOURCE_SSL_CERT` and `SOURCE_SSL_KEY`).
   On MySQL 8.0.17–8.0.22, use `CHANGE MASTER TO` and the corresponding
   `MASTER_*` options, including `MASTER_AUTO_POSITION=1`; use
   `CHANGE REPLICATION SOURCE TO` and `SOURCE_*`
   from 8.0.23 onwards. End either statement with `FOR CHANNEL ''`, using
   the configured channel name if it is not the default.
   MySQL must verify both the CA chain and the certificate hostname. In
   staging, confirm the channel connects with the PSA name and shared CA
   bundle and rejects a mismatching hostname (resolving to the same private
   IP) and an unrelated CA. Stop on a verification error; do not bypass it.
   Do not paste the
   password into tickets, logs, or checked-in SQL. The app and Liquibase
   still use IAM-authenticated connector URLs.

   <a id="check-reverse-channel-tls"></a>
   On DC MySQL, check the live channel configuration in the staging
   rehearsal, after configuring the promoted Cloud SQL source, and when
   rebuilding for return. Substitute the configured channel name if it
   is not the default (`''`):

   ```sql
   SELECT CHANNEL_NAME, HOST, SSL_ALLOWED, SSL_CA_FILE, SSL_VERIFY_SERVER_CERTIFICATE
   FROM performance_schema.replication_connection_configuration
   WHERE CHANNEL_NAME = '';
   ```

   Require exactly one row for the intended channel, with `HOST` equal
   to the exact Cloud SQL certificate hostname, `SSL_ALLOWED = 'Yes'`,
   `SSL_CA_FILE` equal to the absolute path of the verified pinned PEM,
   and `SSL_VERIFY_SERVER_CERTIFICATE = 'Yes'`. In staging, record the
   passing check for the restored correct channel after the negative
   tests. Stop and keep writes frozen if any production check fails or
   evidence is missing; encryption without server verification does not pass.

   Before starting replication, configure and verify a filter on the stopped
   reverse-replication channel to exclude MySQL and Cloud SQL system
   schemas. Confirm the source's system schemas with the DBA and extend
   the list for any additional Cloud SQL-managed schemas. Use the
   configured channel name; `''` is the default channel.

   ```sql
   CHANGE REPLICATION FILTER
     REPLICATE_IGNORE_DB = (mysql, cloudsqladmin, information_schema, performance_schema, sys)
     FOR CHANNEL '';
   ```

   Check the filter with `SHOW SLAVE STATUS FOR CHANNEL '';` on
   8.0.17–8.0.21 or `SHOW REPLICA STATUS FOR CHANNEL '';` on 8.0.22+.
   Require `Replicate_Ignore_DB` to list all intended exclusions before
   starting the channel. Do not use the filter as a substitute for the
   post-grant GTID baseline; statement filters depend on the default
   database, so do not make account changes while reverse replication is
   active. The runtime filter does not persist across a MySQL server restart.
   Disable automatic replica startup on DC using the setting for the
   running MySQL version from
   `SELECT VERSION();`:

   | DC MySQL version | Startup setting and verification |
   | --- | --- |
   | 8.0.17–8.0.23 | Verify `skip-slave-start` in the effective MySQL server configuration or `--skip-slave-start` in the running server's launch arguments. These versions do not expose it as a system variable. |
   | 8.0.24–8.0.25 | Set `skip_slave_start=ON` at startup and require `SHOW GLOBAL VARIABLES LIKE 'skip_slave_start';` to return `ON`. |
   | 8.0.26+ | Set `skip_replica_start=ON` at startup and require `SHOW GLOBAL VARIABLES LIKE 'skip_replica_start';` to return `ON`. |

   Rehearse a DC MySQL restart in staging and verify the channel stays
   stopped. Reapply and verify the filter before starting the channel
   again after any restart. Once verified, run `START SLAVE FOR CHANNEL '';`
   on 8.0.17–8.0.21 or `START REPLICA FOR CHANNEL '';` on 8.0.22+.
   Substitute the configured channel name if it is not the default.

   Before unfreezing writes,
   confirm a controlled Cloud SQL canary write replicates to DC and the
   Quartz tables exist there. Keep Cloud Run in maintenance with Quartz
   off until the Liquibase and Quartz gates in cutover step 3 pass.
4. On failback, after removing the reverse channel **and** confirming public
   API and health traffic on DC, set `require_cloud_sql_connector = true` in a
   separate gated plan targeting only `google_sql_database_instance.snowman`
   that leaves the user and secret untouched. Leaving
   `TRUSTED_CLIENT_CERTIFICATE_REQUIRED` restarts Cloud SQL MySQL 8.0 and can
   cause downtime. Wait for the instance to recover and verify an
   IAM-authenticated connector connection while traffic remains on DC. Then set
   `reverse_replication_host = null` and `reverse_replication_grants_verified = null`
   in a separate gated plan targeting `google_sql_user.reverse_replication`,
   `google_secret_manager_secret.reverse_replication`, and
   `google_secret_manager_secret_version.reverse_replication`. Do not disable IAM user
   registration for cleanup. Revoke the replica's client certificate and
   remove its private key from the replica and Secret Manager.

For CI-managed releases, set `ci_deploy_service_account_email` to the
existing ticket 0 WIF deploy service account (the same email as #92's
`GCP_DEPLOY_SERVICE_ACCOUNT`). Terraform grants Artifact Registry Writer on
the Snowman image repository for both image pushes, `snowmanCiAppDeployer` on
the Snowman service for service and revision reads, updates and operation
polling, and Service Account User on
the app runtime account for `actAs`, regardless of whether Liquibase is
enabled. It also grants the `snowmanCiBackendReader` custom role, containing
only `compute.backendServices.get`, on the main Snowman load-balancer
backend and on each configured optional backend (`snowman-predns` or
`snowman-browser-canary`). These grants let #92 verify live IAP audiences
and that IAP is enabled. The app deployer
gets no Liquibase job grants or `actAs` on the Liquibase runtime account.
Set `ci_liquibase_publisher_service_account_email` to a separate existing
WIF service account. #92 must use that identity only to verify execution.
With `enable_liquibase_job = true`, the `snowmanCiLiquibaseExecutionReader`
role gives that identity only
`run.executions.get` and `run.executions.list` on the two Liquibase
jobs, for verifying the operator's completion record. It grants
no job update, execution, override or cancel permission. Neither CI identity
may act as the Liquibase runtime. CI pushes the image to Artifact Registry
with its existing repository grant; it never changes the stored job.
Terraform does not create or configure WIF for these identities. Restrict
their trust independently: the app deployer must not be able to impersonate
the publisher, and the publisher must not inherit app deploy access. Use
the `liquibase_job` output for #92's `LIQUIBASE_JOB` environment variable.

#### Liquibase job drift gate

Both jobs pin `/liquibase/docker-entrypoint.sh` in Terraform. The update
job pins `["update"]`; the status job pins `["status", "--verbose"]`.
Only the update job's image is ignored by Terraform. Google requires
[Service Account User on the job identity to configure its container image](https://cloud.google.com/run/docs/configuring/jobs/containers#required_roles).
Only the guarded executor receives that grant on the Liquibase runtime
and `run.jobs.update` on the update job. As the deploying principal,
it also needs [Artifact Registry Reader](https://docs.cloud.google.com/artifact-registry/docs/integrate-cloud-run#permissions)
on the Snowman image repository only. Use the update grant only to set the
reviewed image by digest; Cloud Run IAM does not restrict which fields it can update.

In staging, configure `notification_channels` before enabling the jobs. In
production, use the channels configured before the first plan. The Liquibase
job change alert counts Cloud Run UpdateJob and
ReplaceJob Admin Activity audit logs for either job in the configured
region. Set `liquibase_terraform_deployer_email` to the dedicated Terraform
apply principal to exclude it; leave it unset to audit every writer.
Expected executor image updates also generate the signal. Check the principal
and job configuration when it fires; an alert is not a substitute for
blocking an execution. Rehearse delivery in staging with an approved
image-only update.

With CI and executions paused, apply Terraform and confirm a refreshed
plan has no Liquibase job drift. From Cloud Run v2, capture each job's
full JSON configuration and store it as that environment's reviewed
baseline, outside the CI writer's control. Reapprove the baseline after
any intended Terraform configuration change. Never take a new baseline
from the live job inside a release.

Before enabling Liquibase releases, require #92 to separate publishing
from execution and replace its empty-command expectation with the
[`liquibase-job.jq`](liquibase-job.jq) guard. The sequence is:

1. In the first dispatch, CI pushes the reviewed image to Artifact Registry
   and records its full digest reference and environment. CI stops without
   updating or starting the job or rolling out the app. Keep other deploys,
   executions and Terraform changes paused through the run.
2. After publication, the approved operator impersonates
   `snowman-liquibase-executor@PROJECT_ID.iam.gserviceaccount.com` and
   checks for unfinished executions of `snowman-liquibase`. Stop if the
   job is not idle or the check fails. Check the reviewed baseline and
   live v2 job JSON with `image=""` before
   running `gcloud run jobs update ... --image REVIEWED_IMAGE_BY_DIGEST`
   with no other configuration flags. Read fresh stored v2 job JSON
   immediately before executing and check it
   against the independently reviewed baseline and the full reviewed
   image reference:

```sh
jq -es --arg job snowman-liquibase --arg image "$REVIEWED_IMAGE_BY_DIGEST" \
  -f infra/gcp/liquibase-job.jq "$REVIEWED_JOB_JSON" "$LIVE_JOB_JSON"
```

Use the path to the checker in the reviewed workflow checkout. Both checks
are blocking: on a failed read, command or args mismatch, or any non-image
configuration drift, do not execute the job. Server and CLI bookkeeping
fields are not configuration, including the `client.knative.dev/nonce`
execution-template label added by gcloud on the update job. All other
labels must match. Bind the run to the checked job version by passing its
nonempty v2 `etag` to `jobs:run` without overrides; on conflict, stop and
reverify rather than retry unconditionally. Wait for the exact execution
to succeed. The operator records the environment (project and region),
the full reviewed image digest reference and the exact successful execution
resource name in a completion record outside the publishing identity's
write access.

3. In a second dispatch, CI uses the Liquibase publisher identity to verify
   that record against the approved
   release environment and digest. Fetch the exact named execution from
   Cloud Run v2 under that environment's `snowman-liquibase` job, require
   terminal success and confirm its container image matches the reviewed
   digest. Verify the record is from this release, not an earlier execution
   of the same digest. Missing, stale, unreadable or mismatched evidence
   blocks the app rollout. The second dispatch verifies execution; it
   does not update or run a Liquibase job. Only after verification does
   the workflow use the separate app deployer to roll out the app.

Set `liquibase_executor_impersonators` only to named users or service
accounts that operate the guarded execution flow outside CI's control.
The default is empty. The executor can read, run and poll only the two
Liquibase jobs, without execution overrides. It can update only the
update job, not the status job.
IAM does not enforce the jq guard. Before enabling releases, verify
effective IAM, including inherited and group grants: CI and principals
it controls must not be able to update or execute either job or act as
the Liquibase runtime, directly or through impersonation.
Keep the guard, baseline, and executor access outside CI's
control; do not make executor credentials available to the CI publish step.

Apply the same check before running the status job, using
`--arg job snowman-liquibase-status` and the Terraform-managed status image
reference pinned by digest. Do not run a placeholder or a job that fails
this check. Use the checked job's v2 `etag` and poll the returned execution
using the operator's job-scoped permissions.

#### Production Liquibase executor preflight

Before freezing production writes, review the post-promotion Terraform
plan with a non-empty `liquibase_executor_impersonators` and confirm that
it grants a named, available operator outside CI's control impersonation
of the production executor. Do not apply this plan before promotion.
In staging, require that operator to impersonate the staging executor,
fetch the stored update job through the Cloud Run v2 API, and pass
[`liquibase-job.jq`](liquibase-job.jq) against the independently reviewed
staging baseline and exact approved digest. This is a read-only preflight;
do not start a job. Record the operator, digest and guard result without
recording credentials. Do not freeze production if the planned
impersonator list is empty or the rehearsal fails.

The production jobs and executor are provisioned after promotion.
Recheck actual production impersonation and the live guard after
provisioning and before running the update. On failure, stop with
writes fenced; do not grant execution back to CI.

#### First production Liquibase execution

1. After promotion, run the targeted apply above to register both runtime
   users on the promoted instance. Have the DB administrator apply and verify
   the runtime DML and Liquibase DDL/DML grants described above on that instance.
   Verify workload IAM login before enabling both Liquibase jobs with
   `enable_liquibase_job = true` in the project and Terraform state that
   created the DMS destination, using the impersonator list reviewed
   before the freeze. If registries are separate, follow #92's
   digest-verified copy from the same-run staging summary to the production
   repository before approval. Pin `liquibase_image` to that exact digest
   reference (not the copy tag) and set `liquibase_status_operator_member`
   to the named cutover operator, distinct from CI. Check that the
   `cloudSqlInstance` parameter in each job's `LIQUIBASE_COMMAND_URL`
   equals `terraform output -raw
   cloud_sql_connection_name` in that state and matches the promoted instance
   in DMS. Do not use the separate staging database or run either job if its
   target differs. Verify the live status job uses the approved digest and
   the pinned command and args `["status", "--verbose"]`. Verify the update job uses the
   pinned command and args `["update"]`; the executor sets its image to the same approved digest
   before the executor runs it. Do not approve production CI before the status gate.
   Set `DC_CHANGESET_MANIFEST` and `DC_CHANGESET_SHA256` from the retained
   freeze record. With an approved read-only login profile for the
   promoted application database, verify the checksum and compare the
   imported changeset identities before the guarded update:

   ```bash
   (
     set -euo pipefail
     : "${DC_CHANGESET_MANIFEST:?Set the frozen DC manifest path from the cutover record}"
     : "${DC_CHANGESET_SHA256:?Set its recorded SHA-256}"
     hash=$(sha256sum < "$DC_CHANGESET_MANIFEST")
     [[ "${hash%% *}" == "$DC_CHANGESET_SHA256" ]]
     promoted=$(mysql --login-path=snowman-promoted --batch --raw --skip-column-names snowman \
       -e 'SELECT ID, AUTHOR, FILENAME FROM DATABASECHANGELOG' | LC_ALL=C sort)
     printf '%s\n' "$promoted" | diff -u "$DC_CHANGESET_MANIFEST" -
   )
   ```

   Keep writes frozen and stop if the manifest is missing, fails its
   checksum, or differs from the promoted changelog.

2. As the cutover operator, run the fixed status job without overrides.
   The job-scoped role grants `run.jobs.run` and execution-monitoring
   permissions. Read the execution logs through the
   [scoped status log view](#read-the-liquibase-status-execution-logs).
   Clear the operator input to remove both grants and the view when
   they are no longer needed.
   Verify effective IAM on both jobs, including inherited and group grants.
   Before proceeding, remove any old `run.jobs.runWithOverrides` grants
   for the operator or CI on either job and any operator execution grant
   on the update job. The operator must not be able to modify either job.
   Follow the [Liquibase job drift gate](#liquibase-job-drift-gate) and
   require **no pending changesets apart from repeatable 008**.

3. Stop cutover if status fails or any changeset other than repeatable 008
   is pending. Compare any unexpected pending IDs, authors, and filenames
   with the verified frozen manifest; a
   differing filename for an already-applied changeset can indicate path
   drift. Reconcile the discrepancy and rerun status. Do not run
   `liquibase update` to work around an unexpected pending changeset or
   backfill `user.iap_subject` on Cloud SQL at cutover. Confirm 008 is
   recorded as `EXECUTED` or `RERAN`; the status job does not run its
   validation. Before approval, verify that 100% of traffic is pinned to the
   named `MAINTENANCE_REVISION` recorded in production's
   `CLOUD_RUN_CUTOVER_DRAIN_VERIFIED`, and that the service template is in
   maintenance with Quartz disabled. Record the tested digest as production's
   `APPROVED_LIQUIBASE_DIGEST`. Approve the separate production publication dispatch with `promote_to_production` and `first_cutover` selected. Set `staging_release_run` to the successful staging resume for the same commit; the staging run is evidence, not the dispatch to approve. Keep writes
   frozen and pause other deploys, executions and Terraform changes. Only the executor runs
   `snowman-liquibase` after the [job drift gate](#liquibase-job-drift-gate)
   passes. Require the guarded execution
   to succeed and verify in its logs that repeatable 008 ran and validated
   Quartz JobStore. Hand the exact successful execution resource to #92's
   resume dispatch to stage the approved app image without shifting traffic;
   do not enable Quartz or deploy the normal-mode candidate until these
   checks and the scheduler handoff below pass. Confirm reverse replication has
   passed the canary gate above. Confirm every DC JVM that ran Quartz has
   drained and exited and cannot restart with Quartz enabled. Record the
   legacy scheduler's configured JobStore. The legacy RAMJobStore does not
   write a `QRTZ_SCHEDULER_STATE` row; its shutdown is proven by the drain
   and JVM exit, not by a database row. If DC used a JDBC JobStore, record
   its Quartz `INSTANCE_NAME` from startup logs or the scheduler table and
   note whether a stale row for it is present on the promoted primary.
   Regardless of DC's store, require zero fresh scheduler rows on the
   promoted primary before starting Cloud Run Quartz:

   ```sql
   SELECT SCHED_NAME, INSTANCE_NAME, LAST_CHECKIN_TIME
   FROM QRTZ_SCHEDULER_STATE
   WHERE SCHED_NAME = 'snowman'
     AND LAST_CHECKIN_TIME >
         CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED) - 22500;
   ```

   A check-in newer than 22.5 seconds blocks startup. Leave older DC rows
   for Cloud Run Quartz's cluster recovery; stale rows do not prove a JVM
   stopped. Keep other CI releases paused through cutover.
   Record the verified `MAINTENANCE_REVISION` and pin 100% of traffic to
   that named revision before deploying the API revision. Add only the
   verified IAP `sub` of approved cross-user delete writers to
   `iap_admin_subjects`; Terraform sets `IAP_ADMIN_SUBJECTS`. Do not grant
   admin just to perform owner-only writes or set the env var out of band.
   Configure any required `allowed_write_origins` in Terraform before
   staging the cutover revision. Never set `ALLOWED_WRITE_ORIGINS` with
   `gcloud` or the console.
   Cache-clear is limited to subjects that already need user admin; a
   separate cache-admin list is out of scope.
   Only after all these gates pass, attest
   `cutover_reverse_replication_verified = true` with
   `cutover_reverse_replication_instance_name` set to the verified primary's
   name (matching `cloud_sql_instance_name`), and deploy the approved
   cutover revision with `maintenance_mode = false` and
   `quartz_enabled = true`. Keep routine writes frozen through the cutover
   checks. Retain the attestation while it covers the same primary. Clear
   both attestation inputs before another DMS promotion or PITR adoption.

   Before setting `return_tag_access = "prepared"`, provision the DC
   health backend using the [DC failback
   preparation](#verify-dc-failback-before-shifting-api-traffic),
   and confirm its listener serves `/health` from a maintenance-mode,
   Quartz-disabled DC app against the read-only DC database. At this
   point the DC verification hostname no longer serves API reads, even
   though health is up. Confirm that affected readers were notified of
   the planned outage. Allow the pre-DNS Host header for exact `/health`
   on the DC TLS listener. In a
   separate interactive apply, set only `dc_failback.route_health = true`;
   leave `dc_failback.route_api = false` and tag access `disabled`.
   Use the certificate-backed `predns_hostname` and pin the connection to
   the new load balancer (set `PREDNS_HOST` to that hostname):

   ```sh
   LB_IP=$(terraform output -raw load_balancer_ip)
   HEALTH_PROBE_ID="snowman-predns-health-$(date -u +%Y%m%dT%H%M%S)-$$"
   curl --silent --show-error --include --noproxy '*' \
     --resolve "${PREDNS_HOST}:443:${LB_IP}" \
     --user-agent "${HEALTH_PROBE_ID}" "https://${PREDNS_HOST}/health"
   ```

   Require trusted TLS, HTTP 200 and `{"status":"UP"}`, and match the
   User-Agent, pre-DNS Host and exact path in a fresh DC listener log.
   A response from the old primary frontend is not evidence. Do not
   change tag access unless the pinned check passes. Keep the new load
   balancer's health backend routed to DC while tag access is `prepared` or
   `private`: both phases remove the public Cloud Run invoker.

   Use the private-tag and verifier setup in [Return traffic to Cloud
   Run](#return-traffic-to-cloud-run), with `API_REVISION` as the
   verified candidate. Keep the named maintenance revision at 100%;
   require `return-check` to point to `API_REVISION` at 0% with its
   revision-level minimum instance. Verify only its running instances
   have fresh Quartz rows, matching their scheduler IDs to its startup
   logs. The #89 Cloud Run build uses a clustered JDBC JobStore when
   Quartz is enabled, so its fresh rows are required even if legacy DC used
   RAMJobStore. For a DC JDBC scheduler, confirm any recorded stale row is
   absent after recovery, using the same query without the freshness filter.
   Do not require a DC row or row recovery for RAMJobStore.
   On failure, keep maintenance pinned and do not move DNS. Clean up
   the tag and verifier grants, disable the default URL, restore the
   public invoker, then restore Cloud Run health in that order as in
   step 5. Leave health on DC if cleanup fails, or route it back to DC
   if the Cloud Run health check fails. On success, retain the tag
   through step 5.

4. Before switching production DNS, confirm the production DC failback
   backends are provisioned as described below. Apply `iap_access_members`
   for callers approved for unscoped API access. Move migrated read-only
   callers to `primary_reader_iap_members` instead. Map each principal
   to its own exact approved numeric `/user/{id}` and `/employee/{id}`
   read paths (up to 12 per principal to stay within the IAM condition
   operator limit), for example:

   ```hcl
   primary_reader_iap_members = {
     "user:alex@example.org" = ["/user/12", "/employee/34"]
     "user:jo@example.org"   = ["/employee/56"]
   }
   ```

   Replace any previous shared reader list and remove `primary_reader_paths`
   from the inputs. Verify the resulting
   `roles/iap.httpsResourceAccessor` grants on both the production main
   and DC API backends. Readers' grants match only the primary hostname
   and those exact paths. Cloud Armor permanently allows only GET and HEAD
   on the numeric user and employee read routes while the grants exist,
   independent of the cutover and return flags. Do not grant unscoped access
   to cover other read routes: in particular `DELETE /client/{id}` shares
   its path with the read, and client and project readers need their
   separately verified replacements described above. Run the
   [IAP inheritance preflight](#iap-inheritance-preflight) on both API
   backends and rule out any unscoped grant via direct, group, or inherited
   access for migrated readers. Keep the
   primary and retained API hostnames pointing at Cloud Run. Staging grants
   and test results do not carry over.
5. After Quartz preflight succeeds and before switching production DNS,
   confirm the exact verified API revision is still ready, with
   `MAINTENANCE_MODE=false`. Describe the exact writable `API_REVISION`
   and pass the fairness-cap and shared-limit check above before
   assigning it any traffic. Before moving traffic, reverify that
   `cutover_api_read_only = true`, the installed priority-10 deny is
   unchanged on the primary policy, and pre-DNS remains canary-only.
   Confirm the primary backend logs all requests for the deny probe.
   Set `API_REVISION` to the verified revision and assign
   it 100% of service traffic, not a target following `LATEST`:

   ```sh
   gcloud run services update-traffic snowman --project=PROJECT_ID --region=REGION \
     --to-revisions="${API_REVISION}=100"
   gcloud run services describe snowman --project=PROJECT_ID --region=REGION \
     --format='yaml(status.traffic)'
   ```

   Confirm the named API revision has 100% and `return-check` still points
   to it.
   Clear `return_verification_target` and remove the temporary job and its
   grants using the return cleanup procedure. Then remove only the tag
   (`gcloud run services update-traffic snowman --project=PROJECT_ID
   --region=REGION --remove-tags=return-check`) and verify it is gone and
   the named API revision still has 100%. Only then record the database
   clock in epoch milliseconds
   (`SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED);`).
   Finish restoring tag access via
   `prepared` then `disabled` as in the return cleanup. Verify the default
   URL is disabled and the public invoker is restored before setting
   `dc_failback.route_health = false` in a separate apply. Verify the live
   URL map points exact `/health` at the Cloud Run health backend, then
   repeat the pinned pre-DNS health request and require HTTP 200 and `UP`.
   Require exactly one `X-Snowman-Health-Origin: cloud-run` response
   header. Only the Cloud Run health backend sets it, so a healthy DC
   response cannot pass the legacy status-only first-cutover check.
   If that check
   fails, restore the DC health route while resolving the failure; keep
   `dc_failback.route_api = false` throughout.

   Verify health and signed-in API access. Rerun the freshness query and
   require a fresh Quartz check-in later than the recorded checkpoint
   from each serving instance, matching scheduler IDs to the
   `API_REVISION` logs, with no unexpected fresh rows. If allocation or
   any verification fails, restore 100% to the named maintenance
   revision, keep DNS unchanged and routine writes frozen.
   Before switching production DNS, repeat the normal-mode Cloud Run
   GET and HEAD checks in the [paging probe isolation check](#paging-probe-isolation-check)
   on the serving revision.
   Before switching production DNS, require an approved programmatic
   probe principal to make a successful read-only HTTP 200 call through the
   **dedicated pre-DNS IAP backend**, returning the expected authorized
   data with a Google-signed OIDC ID token using the OAuth
   client ID registered on that backend as its audience. Use the verified
   `predns_hostname` HTTPS endpoint with explicitly approved principals;
   do not use the DC verification hostname or the private Cloud Run tag.
   Do not grant ordinary readers pre-DNS access to satisfy this check.
   Stop if the endpoint is not ready or an approved read probe has not passed.
   On the same pre-DNS HTTPS endpoint, use the approved probe principal
   with its own Google-signed IAP credential to read a known client
   that has no local projects. Require the expected upstream project ID in
   the response. HTTP 200 alone is not a pass: the app can return the client
   without enrichment if the client-system call over the VPN fails. Stop
   before DNS if the expected project is absent.

   **Before moving DNS or resuming routine writes**, inventory every
   production writer and the methods and routes it uses, including
   non-`/user` routes. As an ordinary signed-in user, send a disposable
   `POST /client/new` with a unique name and no projects through the
   primary hostname, pinned to the new load balancer IP with
   `curl --noproxy '*' --resolve` so the connection uses the pinned IP
   directly while preserving the primary TLS name and Host header.
   Require trusted TLS, HTTP 502, and a matching primary load balancer
   Cloud Armor deny log for the request, not an IAP denial or application
   error. Use the [priority-10 log evidence](#hand-off-the-cloud-run-api-fence)
   below for this write and a signed project-delete GET on the same host.
   Verify zero rows with that client name in Cloud SQL before and after.
   If any result is missing or fails, keep the deny in place, re-pin
   maintenance, and stop before writer canaries or DNS.
   After promotion and before DNS, repeat the
   ordinary signed-in user's IAP-generated HTTP 403 check on the
   pre-DNS API on an allowed GET path; stop if it does not pass.
   Using the approved probe credential, repeat the pre-freeze POST,
   HEAD and unlisted GET probes and require the same Cloud Armor
   priority-10 denial evidence for all three. Stop if any non-GET or
   unlisted request can reach the app through pre-DNS. Keep DC in maintenance.
   Do not send write canaries to pre-DNS. Each writer's pre-freeze primary
   IAP sign-off and staging write rehearsal are required before DNS; run
   live writes after DNS via the isolated final-hostname listener.
   Use approved disposable data for writes and confirm the expected result.
   For each caller and operation claimed to be unsupported in both the
   legacy and hardened builds, record source evidence for both builds or
   equivalent staging evidence, the limitation, and who was notified and
   when. Review that record before sign-off. Notification is not a passing
   canary and cannot waive a check for an operation that works in either
   build.

   Signed `/employee` create and update calls return HTTP 500 on both the
   hardened build and legacy main. Record these as pre-existing failures,
   not successful writes or cutover regressions. Apply the evidence and
   notification requirements above before marking either operation unsupported.

   In the post-DNS isolated canaries, a programmatic cross-user writer uses
   `DELETE /user/{id}/delete` on
   a separate approved disposable row not bound to that writer;
   require HTTP 200 and confirm deletion. For an owner-only `/user`
   writer, require both a signed-in `GET /user/{id}` returning HTTP 200
   and its real row, and a signed-in `POST /user/update` targeting
   another user's approved disposable row returning a backend HTTP 403.
   For an owner-only delete writer, also require a backend HTTP 403 on a
   signed DELETE of that disposable row. Verify the disposable and live
   rows and their `iap_subject` values remain intact. The
   denied update checks authorization before persistence; a self-update
   is not a pass criterion because `UserDaoImpl.saveUser` is unimplemented
   in both builds. Never delete the writer's live row. Rehearse self-delete
   only in isolated Cloud Run staging, using a non-admin IAP subject
   bound only to an approved disposable row in staging. For browser
   writers, use a dedicated browser canary identity from the staging
   application's real origin without changing `Sec-Fetch-Site`.
   Require HTTP 200 and confirm deletion without granting admin access.

   If any pre-DNS check fails or routine writers cannot be kept paused,
   stop. Restore 100% to `MAINTENANCE_REVISION`, keep DNS unchanged and
   writes frozen, and do not reopen the private DC listener for writes.
   The live writer canaries have not been exercised.

6. Keep legacy writers paused after the freeze. Before moving DNS, require
   the primary IAP sign-off for every writer, the staging rehearsal for
   each browser and programmatic writer, and passing pre-DNS read and write-denial probes.
   Pre-DNS does not replace the production writer gates. Mark an operation
   not applicable only when the record above proves both builds lack
   support and documents the limitation and notification.
   No writer may delete its live row. Exercise the delete route with
   approved disposable rows in the isolated staging rehearsal.
   Any failed or missing pre-DNS check blocks DNS cutover and retirement. Keep DC
   in maintenance with writes blocked while resolving failures.

   Before submitting DNS, require **each production employee reader** to
   use its own production credential for a signed `GET /employee/{id}`
   through the **primary API hostname pinned to the production load
   balancer IP**. Keep DNS unchanged and the primary
   `cutover_api_read_only` write deny active. Set `PRIMARY_HOST` to the
   final primary API hostname and `LB_IP` to `terraform output -raw
   load_balancer_ip` from the production foundation. Use the reader's
   production IAP credential and employee ID. Use Bash and curl to read the
   Authorization header from stdin without putting the token in curl's
   process arguments:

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
   authorized employee record. A failed or missing reader check blocks
   DNS cutover and legacy listener retirement. Post-DNS checks and the
   `/user` canary do not substitute for this gate. Do not use the DC
   verification hostname or grant ordinary readers access to the
   canary-only pre-DNS backend.

   Submit the prepared production DNS change as soon as all required
   pre-DNS post-promotion read and write-denial gates pass.
   Keep the write deny active for all post-DNS writer canaries. Do not schedule
   unrelated work between sign-off and DNS submission. In that DNS change,
   replace the primary A record with the load balancer's `load_balancer_ip`
   IPv4 address and remove all legacy AAAA records for the primary hostname.
   Before sending credentials on the DNS-resolved hostname, check A and
   AAAA answers from the authoritative servers and from the resolvers used
   by the signed-in probe and migrated readers. Require the load balancer's
   IPv4 to be the only A answer in both checks. The authoritative servers
   must return no AAAA answers. A client resolver may return no AAAA
   answers or only DNS64-synthesized AAAA answers that encode exactly the
   load balancer's IPv4 according to RFC 6052 using the NAT64 prefix
   recorded for that resolver before the freeze (the well-known
   `64:ff9b::/96` if used, or its documented prefix).
   Any other AAAA answer fails the check. Wait out cached legacy answers
   and recheck; do not send IAP credentials or end the read outage until
   both checks pass.
   Then direct migrated readers to the **primary IAP-protected API hostname
   backed by Cloud Run** using only their scoped reader grants. Verify
   each reader's signed GET on its approved path returns the expected
   authorized record. Keep the public write fence on through the writer
   canaries. Do not use the DC verification
   hostname as a fallback for reads while DC is in maintenance.
   Production readers also verify their authorized reads through the
   primary hostname after DNS moves, not through the pre-DNS hostname.
   For DNS64 clients, a matching AAAA answer is not enough: make that
   signed-in probe from each affected client network over NAT64. Use
   `curl --ipv6 --noproxy '*'` with the signed request on the primary
   hostname, without `--resolve` or redirects. Use a single
   `--write-out '\nHTTP status: %{http_code}\nRemote IP: %{remote_ip}\n'`.
   Require trusted TLS, `HTTP status: 200` with the expected authorized
   record, and a `Remote IP` matching one of the validated synthesized
   AAAA answers. An IPv4 or proxied success does not count.
   End the announced read outage only after these signed-in checks pass.
   Configure programmatic writers to use their verified IAP clients on the
   primary hostname. Keep routine writes paused through step 7 and keep
   the pre-DNS route restricted to read probes until retired. Do not reopen
   the legacy writer listener.

7. After DNS and the signed-in checks pass, release the temporary named
   revision pin so later Terraform revisions (including changes to
   `IAP_AUDIENCE` after a backend replacement) can receive traffic. Keep CI
   and other revision changes paused. Confirm the latest created and latest
   ready revisions both still match the verified `API_REVISION`; if not,
   retain the pin and stop to verify the intended revision.

   ```sh
   gcloud run services describe snowman --project=PROJECT_ID --region=REGION \
     --format='yaml(status.latestCreatedRevisionName,status.latestReadyRevisionName,status.traffic)'
   gcloud run services update-traffic snowman --project=PROJECT_ID --region=REGION \
     --to-latest
   gcloud run services describe snowman --project=PROJECT_ID --region=REGION \
     --format='yaml(status.latestReadyRevisionName,status.traffic)'
   ```

   Run the update only after the first check passes. Require a single
   100% traffic target with `latestRevision: true` that resolves to
   `API_REVISION`. Recheck health and a signed-in read on the primary
   hostname and require the post-tag Quartz check to pass. Keep
   `MAINTENANCE_REVISION` available to restore the verified pin if a
   canary or listener closure check fails. Keep routine writes and CI paused.
   Keep the primary write deny in place through the preceding checks.
   Verify the serving revision has the reviewed Terraform-managed
   `ALLOWED_WRITE_ORIGINS` value, or omits it if the list is empty.
   From each browser writer's real origin, use the actual browser and
   production identity on the final primary hostname, without changing
   `Sec-Fetch-Site`. Verify an authorized read and require a disposable
   write probe to receive the expected Cloud Armor HTTP 502, not HTTP 403,
   with no data change. A pinned `curl --resolve` probe can verify routing
   and the fence but does not exercise the browser write gate.
   If there are browser or programmatic writers, keep `cutover_api_read_only = true`.
   Open only the isolated listener as described below and collect evidence
   from both listeners while production writer canaries run. Each approved
   programmatic principal uses its own production credential to exercise
   each supported method and route it uses, including the `/user` cases above.

   Under that scoped control, require each browser writer's authorized
   production write canaries on approved disposable data to pass from the
   same real origin and identity, without modifying `Sec-Fetch-Site`.
   The owner-only delete gate below has separate staging and production
   criteria. HTTP 403 is not a pass for
   an authorized write; retain the separate expected denial checks for
   unauthorized operations. Each browser-based cross-user delete writer
   must send `DELETE /user/{id}/delete` here, on the final primary hostname,
   for a separate approved disposable row not bound to that writer.
   Require HTTP 200 and confirm deletion. For an owner-only browser writer of
   `DELETE /user/{id}/delete`, do not attempt a production self-delete:
   its IAP subject cannot be bound to a second row while it owns a live row.
   Require a signed authorized GET of its live row (HTTP 200), then a
   signed DELETE of a different, approved disposable row. In the browser's
   network inspector, verify that the actual DELETE went directly to the
   final primary hostname with exactly one browser-generated
   `Sec-Fetch-Site: same-origin` value. Do not edit the header, change the
   origin, or use a CLI. Reject a missing or different value: the app's
   origin filter also returns HTTP 403 for `same-site` or `cross-site`,
   before ownership is checked. Require HTTP 403 from the Cloud Run
   backend for that same DELETE, confirmed by its matching load balancer
   log (`statusDetails: response_sent_by_backend`), and verify the
   disposable row remains. Record only non-secret request metadata, not
   cookies or tokens. A 403 alone is not a pass. Together with the
   successful staging self-delete, these checks satisfy this route's gate.
   Never delete or change the binding of the writer's live row.
   If any check fails, follow the isolated-listener failure procedure below.
   Only after all applicable production writer canaries and post-DNS
   checks pass, [close the isolated listener](#close-the-isolated-browser-listener)
   if used. Then set `cutover_api_read_only = false` in a separate
   interactive apply. Verify the temporary deny is gone and the normal
   WAF and pre-DNS IAP isolation are unchanged.
   While routine writers and CI are still paused, verify the permanent
   reader rules with the temporary fence off. Using a migrated reader's
   credential, require IAP denial for a signed disposable client write
   outside the scope and a Cloud Armor HTTP 403 for a signed non-GET/HEAD
   request on that reader's exact allowed path. For each migrated employee
   reader in staging, first verify a signed `GET /employee/{id}` returns
   the allowed disposable fixture. Then require an IAP-generated HTTP 403
   (`X-Goog-IAP-Generated-Response: true`) for a signed
   `DELETE /employee/{id}/delete` on the same fixture: the delete handler
   path is outside the reader's grant. Verify no denied request reached
   the app or changed any rows. Rehearse these checks in staging. If any
   check fails, restore the public write fence and
   follow the isolated-listener failure procedure below.
   Only after these checks pass, remove any remaining tags from
   `MAINTENANCE_REVISION`, let in-flight requests drain, delete it,
   and confirm it is absent and no longer running.
   Resume writes only through the
   verified IAP-backed replacements. Only now release the queued legacy
   `/user` deletes through those verified replacements.
   Confirm each writer makes a successful
   authorized call to the primary IAP API under its production identity
   and no caller still depends on the legacy listener. If a switch is not
   verified, pause the affected writer; do not fall back to the old listener.
   Permanently retire it only after all callers pass these checks and the
   old DNS TTL has expired. Resume CI after the cutover checks pass.

#### Isolated final-hostname writer canaries

Keep public DNS pointed at the ordinary load balancer after the switch.
Its priority-10 policy remains unchanged; Cloud Armor evaluates before
IAP and cannot match the authenticated user. The isolated listener uses
a separate IPv4 address, frontend and IAP backend for the same
`https://PRIMARY_HOST` origin. Only approved canary clients override
resolution of that hostname to the isolated IP. Never publish the
isolated IP in DNS. The IP is not a credential: IAP on that backend,
not DNS, egress IP or a caller-controlled header, admits the named principals.
Application IAP JWT and route authorization checks still apply.

1. Before the freeze, provision with individually approved
   `browser_writer_canary_members` (individual `user:` or `serviceAccount:`
   principals, no groups) and `browser_writer_canary_enabled = false`.
   For programmatic clients using Google-signed OIDC ID tokens, set
   `iap_programmatic_client_id` and verify it is allowlisted on the isolated
   backend. Use that client ID as the caller token audience, not the
   numeric backend audience used by the app.
   Confirm no forwarding rule exists and its policy denies all requests.
   Run the IAP inheritance preflight on this backend before opening
   it and after any access change. Verify full request logging and the
   password-query exclusion on all applicable sinks. Record the isolated
   address from `browser_writer_canary_endpoint` and the numeric JWT
   audience from `terraform output -raw programmatic_writer_canary_iap_audience`.
   Browser and programmatic canaries share that audience; it must match
   `browser_writer_canary_endpoint.iap_audience`. Compare it to
   `/projects/PROJECT_NUMBER/global/backendServices/BACKEND_ID` using
   the live project number and numeric ID of the backend named by
   `terraform output -raw programmatic_writer_canary_backend`
   (`snowman-browser-canary`). Supply the backend name and numeric audience
   to #92 as protected inputs `PROGRAMMATIC_WRITER_CANARY_BACKEND` and
   `PROGRAMMATIC_WRITER_CANARY_IAP_AUDIENCE`, respectively.
   Verify the live IAP policy and trusted certificate for the
   final hostname. Set
   `browser_writer_canary_iap_audience` in Terraform and
   `BROWSER_WRITER_CANARY_IAP_AUDIENCE` in the target GitHub Actions
   environment to that same value before deploying. Verify both against the
   live backend; Terraform does not set the GitHub variable.
   Confirm the serving revision's `IAP_AUDIENCE`
   contains exactly the configured audiences. Keep the listener closed.
2. Keep `cutover_api_read_only = true` for first cutover (or
   `return_api_read_only = true` for return from DC) throughout the canaries.
   After the writable revision is serving, DNS and public read checks pass,
   and the ordinary priority-10 fence is live, apply a saved plan that sets
   `browser_writer_canary_enabled = true` without changing public routing,
   IAP grants, the serving revision, or any public policy. Do not open it
   under the priority-0 forced deny or while DC still serves either route.
   Use a clean browser profile with a local hostname-to-IP override that
   bypasses DNS-over-HTTPS and proxies. Keep the URL, TLS verification,
   real application origin and browser-generated `Sec-Fetch-Site`
   unchanged. Verify the browser connected to the isolated IP.
   For a programmatic canary, use its approved IAP credential with
   `curl --noproxy '*' --resolve "${PRIMARY_HOST}:443:${CANARY_IP}"`
   and the same final HTTPS hostname. Verify the connected IP, keep TLS
   verification on, and do not synthesize browser fetch headers.
3. Before and during the approved canaries, send a signed ordinary-user
   disposable write via normal DNS. Require HTTP 502 with the matching
   `snowman` priority-10 `DENY` and `denied_by_security_policy` log and
   no data change. Repeat for retained hostnames and verify the public
   default route cannot reach the isolated backend. Through the isolated
   IP, repeat as an authenticated ordinary, unapproved user: require an
   IAP denial with matching IAP/load balancer evidence, not a priority-10
   deny, no backend write and no data change. Verify a non-primary host
   on that listener is denied by its host fence. Require each approved
   principal's authorized production write canary to succeed with a matching
   isolated backend response log and the expected disposable data change.
   For owner-only `/user` delete writers, require successful self-delete
   only on an approved disposable row in staging. In production require a
   signed read of the writer's live row and a backend HTTP 403 when the
   writer attempts to delete a different user's disposable row, with the
   browser-origin proof above where applicable. Never attempt production
   self-delete. Observe the other expected authorization denials and verify
   the target row and binding are unchanged after a denial;
   require disposable changes to match the authorized operation and verify
   the writer's live row and binding remain intact. Record results without
   cookies or assertions.

Before freezing production, rehearse this sequence end to end in staging
for both first cutover and return from DC, using the staging final hostname.
Exercise each in-scope writer type, including an unapproved programmatic
principal and the intact-row checks. Rehearse closing the listener before
lifting the public deny and the failure path.
For re-cutover, start with both routes on DC; rehearse the forced fence
handoff where applicable, route back to Cloud Run, and repeat the probes
while `return_api_read_only = true`. A configured pre-DNS route must still
return its priority-10 denial during the return rehearsal. Missing proof,
an unexpected allow, or any public fence change blocks production.

Use this same listener and authorization proof for the PITR write canary
below, regardless of whether there are routine browser writers.

If an isolated canary or closure check fails, close the listener immediately
and verify that it is unreachable. Keep or restore the public priority-10
deny and the verified maintenance pin. Keep routine writers, queued
deletes and CI paused. Reconcile ambiguous writes before changing routes.
Follow [failback](#verify-dc-failback-before-shifting-api-traffic) without
reopening DC until its readiness and database fences pass. If DC is retired
or unavailable, keep the recovery fences and follow the applicable PITR
failure procedure instead.

##### Close the isolated browser listener

After the canaries pass, set `browser_writer_canary_enabled = false`
in a separate saved plan, leaving the public write fence unchanged.
Verify the forwarding rule is gone, the isolated policy denies all
requests, and a canary client still pinned to the isolated address cannot
connect. Remove the hostname overrides and verify normal DNS again.
Only then clear the public fence in its own apply. Keep routine writes
paused if either check fails and follow the failure procedure above.

Closing the listener does not retire the backend. Whenever permanently
retiring it after cutover, return, PITR, or an aborted rehearsal, keep CI
paused. With the listener closed, clear
`browser_writer_canary_iap_audience` and `browser_writer_canary_members`
through Terraform. Review any resulting Cloud Run revision change before
shifting traffic. Verify the backend is gone and the revision intended
for release no longer includes its audience in `IAP_AUDIENCE`.
Then remove the `BROWSER_WRITER_CANARY_IAP_AUDIENCE` variable from the
matching GitHub deployment environment and verify it is absent before
resuming CI. A stale value makes the deploy workflow require the retired
backend and stop. If only closing the listener and retaining the backend
for another rehearsal, leave its configured audiences in place.

### First staging rollout after ARB approval

1. Follow the broker version and firewall checks above before permitting broker
   access over the staging VPN.
   In the staging project and state, set `enable_liquibase_job = true` together
   with `ci_deploy_service_account_email` set to the ticket 0 WIF deploy
   account email and set `ci_liquibase_publisher_service_account_email`
   to the separate publisher's email. Keep this first apply targeted: the jobs and CI
   grants are provisioned by the full apply in step 3. Keep
   `register_iam_db_users = true`. Plan and apply only
   the bootstrap targets:
   `google_artifact_registry_repository.snowman`, `google_secret_manager_secret.app`,
   `google_sql_database_instance.snowman`, `google_service_account.run`,
   `google_project_iam_member.cloud_sql`, `google_sql_user.runtime`,
   `google_project_iam_audit_config.data_access`, `google_compute_subnetwork.run`,
   `google_compute_network_peering_routes_config.private_services`, and
   `module.ha_vpn`. Terraform includes the VPC, private services range and
   peering as dependencies. Include the DC database administration client's
   source prefix in `dc_vpn.route_cidrs`. Finish this apply before publishing
   broker secrets or running Liquibase. This grants both workload service
   accounts `roles/cloudsql.client` and `roles/cloudsql.instanceUser`
   and registers both IAM database users on the staging instance.
   Do not target the Cloud Run service yet.
2. Populate the two broker secret containers and set the runtime URLs and secret
   versions. Verify that the DC learns
   the private services range and that the administration client's prefix is
   learned and exported to Cloud SQL. Before connecting from the DC:
   - Check that the principal running the Cloud SQL Auth Proxy has
     `roles/cloudsql.client` on the staging project. If using IAM database
     authentication, check that the login principal also has
     `roles/cloudsql.instanceUser` and is registered as an IAM database user.
   - From the same DC client, verify HTTPS access to `sqladmin.googleapis.com:443`
     (for example, with `curl -I https://sqladmin.googleapis.com`; any HTTP
     response confirms connectivity). Verify TCP access to the instance's
     private IP on port 3307 over the VPN with `nc -vz <private-ip> 3307`.
   The staging database operator runs `cloud-sql-proxy --version` and
   confirms 2.13.0 or later before starting
   `cloud-sql-proxy --private-ip PROJECT_ID:REGION:INSTANCE`
   and signs in to MySQL as the built-in `root` user or a dedicated MySQL
   administrator. Retrieve the admin password from Secret Manager or set a
   one-off password with `gcloud sql users set-password`. As that administrator,
   run `CREATE DATABASE` and apply and verify the MySQL grants described above
   for both registered users before the executor can run Liquibase.
   Rotate the admin password afterward or
   remove the temporary dedicated administrator.
   IAM login does not grant MySQL admin privileges. To verify IAM login,
   confirm 2.13.0 or later with `cloud-sql-proxy --version`, then run
   `cloud-sql-proxy --private-ip --auto-iam-authn PROJECT_ID:REGION:INSTANCE`
   as the IAM database user. For manual IAM login, omit `--auto-iam-authn` and
   use a fresh token from `gcloud sql generate-login-token` as the MySQL password.
3. Keep both Liquibase inputs from step 1 set and leave the optional initial
   image inputs unset. Set staging `liquibase_executor_impersonators` to
   the approved guarded release principals. Follow the IAP audience setup
   above. Review the full
   plan for the `ci_writer`, `app_ci`, and Liquibase IAM grants, then apply
   without targets. Before CI runs, verify the policies list the exact
   ticket 0 account as `serviceAccount:CI_DEPLOY_EMAIL`, with
   `roles/artifactregistry.writer` on the Snowman image repository,
   `snowmanCiAppDeployer` on the app service,
   `roles/iam.serviceAccountUser` on the app runtime account only, and the
   `snowmanCiBackendReader` custom role on the main backend and, if configured,
   on each optional backend (`snowman-predns` or `snowman-browser-canary`).
   Verify the dedicated CI publisher has only `snowmanCiLiquibaseExecutionReader`
   on both Liquibase jobs.
   Check effective IAM and WIF, including inherited grants, before proceeding.
   Verify that the
   backend role contains only `compute.backendServices.get`. Verify the app
   role can read the service, its revisions and deployment operations and
   update the service (including traffic). Verify neither CI principal can
   update or execute either job or act as the Liquibase runtime, directly
   or through another identity. Verify the executor has the execution grant
   on both jobs, an update grant on the update job only,
   `roles/artifactregistry.reader` on the Snowman image repository only, and
   `roles/iam.serviceAccountUser` on the Liquibase runtime account:

   ```sh
   gcloud artifacts repositories get-iam-policy snowman --project=PROJECT_ID --location=REGION
   gcloud compute backend-services get-iam-policy snowman --global --project=PROJECT_ID
   gcloud iam roles describe snowmanCiBackendReader --project=PROJECT_ID
   gcloud iam roles describe snowmanCiAppDeployer --project=PROJECT_ID
   gcloud iam roles describe snowmanLiquibaseExecutorUpdate --project=PROJECT_ID
   gcloud iam roles describe snowmanCiLiquibaseExecutionReader --project=PROJECT_ID
   gcloud iam roles describe snowmanLiquibaseExecutor --project=PROJECT_ID
   gcloud run services get-iam-policy snowman --project=PROJECT_ID --region=REGION
   gcloud iam service-accounts get-iam-policy \
     snowman-app@PROJECT_ID.iam.gserviceaccount.com --project=PROJECT_ID
   gcloud run jobs get-iam-policy "$(terraform output -raw liquibase_job)" \
     --project=PROJECT_ID --region=REGION
   gcloud run jobs get-iam-policy snowman-liquibase-status --project=PROJECT_ID --region=REGION
   gcloud iam service-accounts get-iam-policy \
     snowman-liquibase-executor@PROJECT_ID.iam.gserviceaccount.com --project=PROJECT_ID
   gcloud iam service-accounts get-iam-policy \
     snowman-liquibase@PROJECT_ID.iam.gserviceaccount.com --project=PROJECT_ID
   ```

   If pre-DNS is configured, also run
   `gcloud compute backend-services get-iam-policy snowman-predns --global --project=PROJECT_ID`
   and verify that `projects/PROJECT_ID/roles/snowmanCiBackendReader` is
   bound to the exact `serviceAccount:CI_DEPLOY_EMAIL`.

   If the browser canary backend is configured, also run
   `gcloud compute backend-services get-iam-policy snowman-browser-canary --global --project=PROJECT_ID`
   and verify the same binding, even if the isolated listener is closed.

   Set #92's `GCP_DEPLOY_SERVICE_ACCOUNT` and `LIQUIBASE_JOB` to that account
   and job name. Stop if any grant is missing.

   The CI app deployer can update service-level ingress as well as deploy
   revisions. Because public health uses a service-wide invoker grant,
   public ingress plus an enabled direct URL could bypass the load balancer
   and Cloud Armor. The hardened Cloud Run app still requires its own IAP
   assertion on protected paths; the direct URL does not add one.
   Before enabling the CI deploy identity, have the organization
   policy administrator verify the effective `run.allowedIngress` policy
   allows only `internal-and-cloud-load-balancing`:

   ```sh
   gcloud org-policies describe run.allowedIngress --project=PROJECT_ID --effective
   ```

   Use a centrally managed policy if available. To manage the project policy
   here, set `manage_cloud_run_ingress_policy = true` only with the policy
   owner's approval and an administrator able to manage organization policy
   and enable its API. Do not grant that access to CI. This opt-in policy
   replaces inheritance for this constraint and affects every Cloud Run
   service in the project. Check existing policies and other services first;
   coordinate ownership before importing any existing project policy.
   Wait for propagation and verify both the effective policy and the live
   Snowman service ingress before allowing CI to deploy.
   To hand ownership back without deleting the live policy, coordinate
   with the receiving policy owner and pause applies. In the correct
   workspace, have the authorized state operator run
   `terraform state rm 'google_org_policy_policy.cloud_run_ingress[0]'`
   before setting `manage_cloud_run_ingress_policy = false`. The
   `prevent_destroy` guard otherwise blocks the planned deletion.
   Verify the next plan does not change the policy, and recheck the
   effective policy before resuming CI. Do not apply between removing
   the state entry and turning off management.

   In #92's release workflow, fail closed before any deploy and again after
   operation polling if the live Cloud Run v2 service response no longer
   has the expected ingress. Use the existing `run.services.get` permission:

   ```bash
   jq --exit-status '.ingress == "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER"' <<< "$service" > /dev/null
   ```

   Fetch a fresh Cloud Run v2 service response into `service` for each check;
   a release check detects drift but does not replace the organization policy.
   Leave traffic off the service until CI deploys the real
   image. The IAP audience, client-system URL, broker URL and secret versions
   must be ready before CI releases the app.
4. With `maintenance_mode = true` and `ENABLE_GCP_DEPLOY=true`, manually
   dispatch #92's `dc-smoke.yml` workflow from `master` with
   `staging_bootstrap: true`. Leave `promote_to_production`, `first_cutover`,
   and `prepare_dc_return` false, and leave `verify_dc_return_digest` empty.
   The dispatcher selects staging; `target` is an internal reusable-workflow input.
   Run the staging release with the Liquibase execution verification
   step authenticated by WIF as the dedicated CI publisher.
   Use the app deployer for image repository pushes and app rollout,
   without broader Cloud Run roles for either identity. Verify from workflow
   and audit logs that neither CI identity updates a job or acts as the
   Liquibase runtime, and that the separate executor updates only the image,
   follows the drift gate and polls its execution to success.
   Verify that the first dispatch stops after publishing. Before the
   second dispatch, check that a missing or incorrect completion record
   blocks rollout. Verify that CI accepts only the exact successful
   execution in the approved record and then deploys the app, polls its update to completion,
   reads the resulting revision and verifies traffic. Save the workflow
   run link as evidence. If deploy or polling is denied, stop production
   rollout and investigate the denied permission and scope; an IAM policy
   read or mocked plan alone is not a pass. Verify VPN, DNS, HTTPS and IAP.
   The default revision serves only health.
   Bootstrap ends after the Liquibase execution and health checks. Do not
   enable normal mode or Quartz, or run the post-migration smoke, against
   the reserved DMS destination during bootstrap.

### Rehearse the Liquibase status job in staging

For the separate [release-container rehearsal from #89](https://github.com/COG-GTM/monolith-enterprise-application/blob/edbc4023ce717c673f4f37e277a970f0f8cfd320/README.md),
choose authentication per JDBC URL for both `status --verbose` and `update`.
For any Cloud SQL socket-factory URL, set `LIQUIBASE_ADC_FILE` to an
absolute path readable by the container user and usable without host-only
paths and mount it read-only even when authenticating to MySQL with a
password. With `enableIamAuth=true`, use the Cloud SQL socket factory and
do not pass a password. Otherwise export `LIQUIBASE_COMMAND_PASSWORD`;
a direct password-authenticated URL does not need the ADC mount:

```bash
release_liquibase() (
  local url=$1
  local -a auth_args=()
  shift
  shopt -s nocasematch
  local cloud_sql_socket='[?&]socketFactory=com\.google\.cloud\.sql\.mysql\.SocketFactory(&|$)'
  if [[ "$url" =~ $cloud_sql_socket ]]; then
    [[ "${LIQUIBASE_ADC_FILE:-}" == /* && -r "$LIQUIBASE_ADC_FILE" ]] || return 1
    auth_args=(--mount "type=bind,source=$LIQUIBASE_ADC_FILE,target=/run/liquibase-adc.json,readonly"
      -e GOOGLE_APPLICATION_CREDENTIALS=/run/liquibase-adc.json)
  fi
  if [[ "$url" =~ [\?\&]enableIamAuth=true(\&|$) ]]; then
    if [[ ! "$url" =~ $cloud_sql_socket ]]; then
      echo 'Cloud SQL IAM authentication requires the Cloud SQL socket factory' >&2
      return 1
    fi
    unset LIQUIBASE_COMMAND_PASSWORD
  else
    : "${LIQUIBASE_COMMAND_PASSWORD:?Export the rehearsal database password}"
    auth_args+=(-e LIQUIBASE_COMMAND_PASSWORD)
  fi
  docker run --rm "${auth_args[@]}" \
    -e "LIQUIBASE_COMMAND_URL=$url" -e LIQUIBASE_COMMAND_USERNAME \
    -e LIQUIBASE_SEARCH_PATH=/liquibase/changelog \
    -e LIQUIBASE_COMMAND_CHANGELOG_FILE=src/main/resources/db/liquibase-changelog-schema.xml \
    "$LIQUIBASE_IMAGE" "$@"
)
```

Use the digest-pinned release image and dedicated rehearsal schemas, never
production. Do not bake ADC into the image. The managed Cloud Run jobs
instead use ADC from their assigned Liquibase runtime service account;
neither the status operator nor the guarded executor mounts local ADC there.

After staging CI publishes the approved Liquibase digest, set
`liquibase_image` in the staging Terraform inputs to that exact image
reference by digest. Set `liquibase_status_operator_member` to the approved
cutover operator, distinct from CI, and apply in staging with deploys paused.
Verify that `snowman-liquibase-status` no longer uses the placeholder, has
the pinned command and args, and targets staging Cloud SQL.

As the cutover operator, follow the
[Liquibase job drift gate](#liquibase-job-drift-gate), run the checked job
without overrides, and wait for its execution to succeed.

Use the [scoped status log view](#read-the-liquibase-status-execution-logs)
as the same operator and verify the output against the staging changeset
manifest. During rehearsal, also verify the operator cannot query other
project logs, including the Liquibase update job, through separate direct
or inherited grants. Record the operator, digest, execution and result.
A denied execution, polling failure,
unreadable logs, broader log access, or an unexpected changeset blocks
the production freeze.
Repeat for a changed digest. This rehearsal does not replace the status
check on the promoted production database.

#### Read the Liquibase status execution logs

Before applying the operator grant in either project, have the logging
owner confirm that the existing `_Default` bucket receives the status
job's logs. Set `liquibase_status_log_bucket_location` to that bucket's
location if it is not `global`; this is not necessarily the Cloud Run
region. Terraform grants `roles/logging.viewAccessor` with a
[condition on the exact view name](https://cloud.google.com/logging/docs/logs-views#about-iam-policies).
The view includes only logs from the status job in this project and
Cloud Run region. The plan removes the previous project-wide
`roles/logging.viewer` grant if it was managed by this root. If the
old binding adopted a pre-existing grant, stop and have the IAM owner
verify its ownership and approve its removal before applying. Review
and remove any separate broad grant to the operator as well.

As the operator, query the view explicitly. The Logging API accepts the
view as a resource name; this does not require project-wide log access
or permissions to discover log scopes in the console. Do not add
`roles/logging.viewer` to make an unscoped CLI or console query work.
Set `LOG_PROJECT_ID` to the staging or production project,
`LOG_BUCKET_LOCATION` to the configured bucket location, and
`STATUS_EXECUTION` to the short execution name reported by the job
command (the last path component if shown as a full resource name):

```bash
(
  set +x
  set -e
  set -o pipefail
  VIEW="projects/${LOG_PROJECT_ID}/locations/${LOG_BUCKET_LOCATION}/buckets/_Default/views/snowman-liquibase-status"
  QUERY=$(jq -n --arg view "$VIEW" --arg execution "$STATUS_EXECUTION" \
    '{resourceNames: [$view], filter: ("labels.\"run.googleapis.com/execution_name\" = " + ($execution | @json)), orderBy: "timestamp asc"}')
  TOKEN=$(gcloud auth print-access-token)
  printf 'Authorization: Bearer %s\n' "$TOKEN" |
    curl --silent --show-error --fail-with-body --header @- \
      --header 'Content-Type: application/json' --data "$QUERY" \
      https://logging.googleapis.com/v2/entries:list
)
```

Inspect the execution output. If the response has a `nextPageToken`,
pass it as `pageToken` in the next request and continue until the output
has been checked. If logs are missing or unreadable, stop and have the
logging owner check routing and view access before proceeding.

### Verify DC failback before shifting API traffic

**Production prerequisite:** rehearse failback in staging with a stranded
Quartz trigger in the staging database. Strand the first trigger during
the write-capable rehearsal in step 4, after pinning Quartz-off
maintenance traffic. Record that every older Cloud Run
revision stopped before DC started, and that the DC scheduler removed the old
fired-trigger row and fired the reporting job as described below. Require
the second, mid-execution kill and peer recovery in step 5 to pass. After the
staging API switch, record successful main-host reads by an ordinary caller
granted access via `iap_access_members`, not a verification operator or probe.
In staging only, also rehearse routing to the read-only DC API backend.
Start with `dc_failback.route_health = false` and
`dc_failback.route_api = false`, and record those routes, the normal Cloud Run
revision, image digest, and Quartz setting. Save the Cloud Run v2 service's
configured `traffic` array in the staging operator record, including every
percentage, target type, named revision, and tag. Compare it with the live
`trafficStatuses` and verify the original targets and tags
can be restored safely; retain the recorded named revisions and do not
start the rehearsal if any target cannot be restored. Use the staging
project, region, and a new path in the operator record for
`STAGING_TRAFFIC_RECORD`:

```bash
staging_run_api() (
  { set +x; } 2>/dev/null
  local token
  token=$(gcloud auth print-access-token) || return
  curl --fail --silent --show-error --max-time 30 --header @- "$@" <<< "Authorization: Bearer $token"
)
set -o pipefail
STAGING_SERVICE_API="https://run.googleapis.com/v2/projects/${PROJECT_ID:?Set the staging project}/locations/${REGION:?Set the staging region}/services/snowman"
staging_run_api "$STAGING_SERVICE_API" | jq -e 'if .traffic == null then [] else .traffic end | select(type == "array")' > "${STAGING_TRAFFIC_RECORD:?Set the staging traffic record path}"
```

Stop if this command fails. Keep the staging service URL and record
available through restoration. Pause routine writers and use the planned
maintenance pin in step 4 (`maintenance_mode = true`, `quartz_enabled = false`).
Keep `cloud_sql_failback_fence = false`, `forced_failback_fence = false`,
`dc_failback.api_read_only = true`, `dc_failback.write_canary_verified = false`,
and `dc_writer_replacement = null`. Keep DC MySQL read-only and the DC app
in normal mode with Quartz off so it can serve signed reads. Keep the
existing Cloud SQL reverse-replication attestation unchanged and the DC
reverse channel running. Branch before the database fence in step 5;
restore both staging routes and monitoring in step 6 before starting a
separate write-capable rehearsal.
Do not run production failback until that rehearsal passes.

Prepare DNS and TLS **before the failback window**; do not wait for the API
traffic switch to provision the verification hostname.
For the write-capable rehearsal and production failback, keep DC read-only
while preparing the canary. Set `dc_failback.api_read_only = true` with
`write_canary_verified = false`. Configure `dc_writer_replacement` with a
distinct hostname, `failback_canary = true`, and exactly one dedicated
IAP principal in `iap_members`. Use the temporary writer backend setup
above for DNS, TLS, IAP OAuth client, and the DC app's updated audience
(do not change Cloud Run's audience). Complete the
[IAP inheritance preflight](#iap-inheritance-preflight) for the canary
backend and stop if anyone other than the canary principal has access.

1. Set `dc_failback` with the DC app's private IPv4 address, HTTP port and a NEG
   zone in `region`. When verification is enabled, all three DC backend services
   use the same NEG endpoint over HTTPS on `dc_failback.tls_port` (443 by
   default). Serve exact `/health` for both the primary hostname and the
   verification hostname: public health traffic keeps the primary Host header,
   while the HTTPS health probe sends the verification hostname. Use a #89
   build that returns HTTP 503 when health is DOWN. Before enabling either
   route, configure the private HTTPS listener and its certificate on the DC
   side, outside Terraform. Install a publicly trusted certificate and its
   chain with the stable `dc_failback.verification_domain` in its DNS SANs.
   Make it the default certificate on the DC listener so it is served
   without SNI. The DC backends use that hostname for SNI and certificate
   validation, independently of the public API hostname. Keep the
   verification hostname stable while DC serves traffic, and configure the
   DC listener to accept the primary and retained HTTP Host headers over
   that TLS connection. Use a same-host Jetty upstream with
   `HTTP_BIND_ADDRESS=127.0.0.1` and repeat the
   [loopback and forwarded-header overwrite checks](#before-cutover-to-the-promoted-cloud-sql-instance)
   before routing traffic.
   HTTPS load-balancer health probes themselves do not authenticate certificates.
   Leave `route_health` and `route_api` false while preparing. Include the app
   endpoint in the exact DC BGP routes and permit TCP to the serving port from
   `35.191.0.0/16` and `130.211.0.0/22` on the DC side. Terraform enables global
   dynamic routing and advertises those return ranges over both VPN tunnels.
   Restrict direct access to those load-balancer ranges except for a temporary
   designated ops host. On the DC HTTP layer (outside Terraform), allow that
   host to access only exact `/health`; deny API requests and writes.
2. Set `dc_failback.verification_domain` to a dedicated hostname (for example,
   `failback-check.snowman.example.org`). The hostname is off by default;
   when enabled it can reach only `GET` or `HEAD` on
   `/user/{numeric userId}` and `/app/info` on the separate IAP-protected DC
   backend. Other requests receive HTTP 403, not a redirect to the primary API.
   Set `dc_verification_iap_members` only to migration operators, including
   any dedicated operator test service account as `serviceAccount:EMAIL`.
   Put approved pre-cutover direct readers in the separate
   `dc_verification_reader_iap_members` set, never in the operator set.
   Grants for `iap_access_members` and the primary-host-only conditional
   grants for `primary_reader_iap_members` are on the separate DC API
   backend, not the verification backend. Terraform requires
   both `iap_synthetic_probe_service_account_email`
   (the dedicated same-project probe account) and `iap_programmatic_client_id`
   (the shared OAuth client) when the verification hostname is enabled.
   The probe receives its own grants and does not replace the migration-operator
   list. The DC operator grants apply only to verification; the probe gets
   a separate DC API grant before that backend serves API traffic.
   Set `manage_dc_iap_settings = true` after reviewing the DC backends' existing
   settings. Terraform also requires `manage_app_iap_settings = true` for
   this shared client. If the main API backend does not already register it,
   complete the main-backend settings review above and declare any existing
   non-default settings before opting in there. For DC, declare any non-default settings
   that must survive in `google_iap_settings.dc_programmatic_access` and
   `google_iap_settings.dc_api_programmatic_access` instead of editing them
   out of band. The same destruction guard applies.
   Complete the [IAP inheritance preflight](#iap-inheritance-preflight)
   for the DC verification backend before enabling its host mapping.

   Do not publish verification
   DNS yet. Apply to provision both DC IAP backends and read
   `terraform output -raw dc_app_iap_audience`. The output contains the
   Cloud Run API, DC verification, and DC API audiences in that order.
   If the temporary pre-cutover DC writer backend is configured, its
   assertion audience is appended.
   Use the #89 build with comma-separated audience
   support (at least `72e3419`) on the DC app. This is the DC app's list,
   not Cloud Run's: the Cloud Run service uses `iap_audience` alone when
   pre-DNS is disabled, or `iap_audience,predns_iap_audience` in that order
   when pre-DNS is configured, followed by the isolated browser audience
   if configured. Neither temporary Cloud Run audience belongs in the
   DC app's list.
3. Set that exact output as the DC app's `IAP_AUDIENCE` and record the
   deployed value as `dc_failback.configured_iap_audience`. The Terraform
   check warns on an unset or stale recorded value; it does not read the
   running DC app. If any backend is replaced, update the DC app and
   the recorded value before use. Apply the configuration and read
   `terraform output -json dc_verification_endpoint`. In the authoritative
   DNS zone, create its A record pointing to the load-balancer IP. Terraform
   attaches a separate managed certificate to the same HTTPS proxy without
   replacing the main hostname's certificate. Before starting failback,
   confirm the name resolves to the output IP, the certificate is `ACTIVE`,
   and HTTPS presents a valid certificate for the verification hostname:

   ```sh
   dig +short A VERIFICATION_DOMAIN
   gcloud compute ssl-certificates describe CERTIFICATE_NAME --global \
     --project=PROJECT_ID --format='value(managed.status)'
   curl -sS -o /dev/null https://VERIFICATION_DOMAIN/user/USER_ID
   ```

   The last check is for TLS only; it does not replace the signed-in check.
   Before changing either route, compare the output with the live numeric
   backend IDs in order. Run this as a migration operator with project and
   backend read access; #92's deploy preflight for Cloud Run does not
   verify the DC app's audience list.

   ```bash
   (
     set -euo pipefail
     project_number=$(gcloud projects describe "$PROJECT_ID" --format='value(projectNumber)')
     [[ $project_number =~ ^[0-9]+$ ]]
     expected=()
     backends=(snowman snowman-dc-verification snowman-dc-api)
     if terraform output -json | jq -e '.dc_writer_replacement_endpoint.value != null' >/dev/null; then
       backends+=(snowman-dc-writer)
     fi
     for backend in "${backends[@]}"; do
       id=$(gcloud compute backend-services describe "$backend" --global \
         --project="$PROJECT_ID" --format='value(id)')
       [[ $id =~ ^[0-9]+$ ]]
       expected+=("/projects/${project_number}/global/backendServices/${id}")
     done
     actual=$(terraform output -raw dc_app_iap_audience)
     test "$actual" = "$(IFS=,; echo "${expected[*]}")"
   )
   ```

   Stop on any mismatch, including an out-of-order or extra entry. Confirm
   the running DC app has that exact audience list. Recheck before routing
   if a backend is replaced or the deployment changes.

   **Before Cloud Run enters maintenance**, keep DC MySQL read-only and
   still replicating. Start or restart the DC app with
   `MAINTENANCE_MODE=false`, `QUARTZ_ENABLED=false`, and
   `USER_OWNERSHIP_ENFORCED=true` so it can serve reads without scheduling jobs.
   Set `HTTP_BIND_ADDRESS=127.0.0.1` on the TLS listener's host.
   Set DC's `IAP_ADMIN_SUBJECTS` to the comma-separated subjects in the
   applied production Terraform `iap_admin_subjects` input, with no extras;
   an empty input means an empty value. Verify the running DC process has
   that exact value, not just the launch configuration. Before routing,
   repeat the comparison if the DC process or the approved list changes.
   Keep both production route flags off and the verification hostname read-only.
   From the designated ops host, check the private listener directly once
   for the verification, primary, and each retained API hostname. Set
   `API_HOST` to each hostname in turn, keeping verification-host SNI:

   ```sh
   curl --silent --show-error --include --noproxy '*' \
     --resolve 'VERIFICATION_DOMAIN:DC_TLS_PORT:DC_PRIVATE_IP' \
     --header "Host: ${API_HOST}" 'https://VERIFICATION_DOMAIN:DC_TLS_PORT/health'
   ```

   Require normal certificate validation and HTTP 200 with
   `{"status":"UP"}` for every hostname; verify the ops host cannot reach a
   non-health route directly. If the listener, certificate or hostnames
   change, repeat these checks before routing. This does not expose
   unauthenticated public `/health` on retained hostnames.

   Through the IAP-protected DC verification hostname, require HTTP 200
   and the expected user data for `GET /user/USER_ID` both as a permitted
   signed-in browser user and separately as an authorized service caller.
   For the service call, use a Google-signed OIDC ID token including the
   caller's email with `iap_programmatic_client_id` as its audience.
   Do not follow redirects; verify the request reached the DC app, not just
   the frontend TLS endpoint. Keep production main and retained hosts
   routed to Cloud Run. A main-host read at this point tests the Cloud Run
   backend, not DC. Exercise the DC API audience through the main and
   retained hosts in the staging routing rehearsal and again after the
   production API route moves; no production host points to the DC API
   backend before that move.

   For the app-info recovery smoke, close both original app-info
   connections before opening replacement connections. This avoids
   treating either original connection as evidence that the recovered
   path is healthy.

   Before freezing writes, confirm that the probe account and shared client ID
   are configured in the applied failback environment, that the dedicated
   exact-path probe grant is present and the shared client is registered on
   Cloud Run, DC verification, and DC API. Do not freeze writes
   if any prerequisite is missing.
   As the dedicated probe service account, mint a Google-signed OIDC ID token
   with the account email included and the `iap_programmatic_client_id` output
   as audience. Send it as an Authorization bearer token on `GET /app/info`
   to both the live main hostname backed by Cloud Run and the verification
   hostname backed by the read-only DC. Do not probe the main hostname while
   it serves the Cloud Run maintenance revision, which returns HTTP 503
   with `Retry-After: 60` on `/app/info`. On each host require HTTP 200 and
   app-info JSON with an integer `id` and string or null `version`, without following
   redirects. For a planned failback, stop before maintenance if any preflight
   check fails. In an outage that prevents Cloud Run from rolling a
   maintenance revision, a failed Cloud Run-side probe does not replace
   any of the DC checks; all DC checks must still pass.
4. **In both paths, move public health to the verified read-only DC app
   before applying either fence.** Require the DC preflight in step 3
   to have passed and still be current. With DC MySQL read-only and DC
   Quartz off, apply only `dc_failback.route_health = true` in a separate
   interactive plan; keep `dc_failback.route_api = false`. Verify the
   plan changes only exact `/health` routing and its URL-map tests, not
   API routing. On the primary hostname and any configured pre-DNS
   hostname, make an unauthenticated `GET /health`, require HTTP 200 and
   `{"status":"UP"}`, and match a unique non-secret User-Agent, Host, and
   exact path in a fresh DC listener access log. If verification fails
   after moving health but before applying either fence or rolling a
   maintenance revision, stop before fencing. Pause CI and drain any
   deploys, set only `dc_failback.route_health = false`, and apply a
   reviewed, untargeted saved plan that changes only exact `/health`
   routing and its URL-map tests. Use
   `gcloud compute url-maps describe snowman --global --project=PROJECT_ID`
   to verify the configured public health rules point to `snowman-health`
   and the API still points to Cloud Run. Before declaring rollback
   complete, send an unauthenticated HTTPS `GET /health` through the
   primary hostname without following redirects (set `PRIMARY_HOST` to
   that hostname). Pin the request to the load balancer and bypass proxies:

   ```sh
   LB_IP=$(terraform output -raw load_balancer_ip)
   curl --silent --show-error --include --connect-timeout 10 --max-time 10 \
     --noproxy '*' \
     --resolve "${PRIMARY_HOST}:443:${LB_IP}" "https://${PRIMARY_HOST}/health"
   ```

   Whenever `predns_hostname` is configured, repeat the probe on that
   hostname, setting `PREDNS_HOST`
   to its configured value and pinning the request to the load balancer:

   ```sh
   curl --silent --show-error --include --connect-timeout 10 --max-time 10 \
     --noproxy '*' \
     --resolve "${PREDNS_HOST}:443:${LB_IP}" "https://${PREDNS_HOST}/health"
   ```

   For each required probe, require trusted TLS, HTTP 200, JSON
   `status: UP`, and exactly one `X-Snowman-Health-Origin: cloud-run`
   response header. For a build that supports revision-aware health,
   require the JSON `revision` to match a revision currently serving
   traffic, as shown by the Cloud Run service's live `status.traffic`.
   If any required probe times out or otherwise fails, treat rollback as
   incomplete even if the URL map is correct. No maintenance pin exists to
   clean up. Stop the failback and investigate. If the original DC health
   verification succeeds,
   keep health on DC for the remainder of failback; fenced Cloud Run cannot
   reliably serve database-backed health.

   If Cloud Run cannot roll a maintenance revision, use the
   [outage-forced fence](#outage-forced-failback-fence) below instead of
   the maintenance rollout and drain; still use the shared database fence
   in step 5. Otherwise pause CI deployments and use a Snowman image built
   from PR #89 commit `edbc402` or later that retains the maintenance and
   Quartz switches.
   Before applying the maintenance revision, start time-bounded Cloud Monitoring snoozes for
   the Cloud Run API backend 5xx alert and the main signed-in IAP synthetic
   paging alert. Keep public uptime and DC alerts active. End both snoozes
   if the failback is abandoned; do not leave them running until expiry.
   Announce the freeze and pause writers before applying: when traffic
   follows latest, the apply itself can start serving HTTP 503 as soon as
   the maintenance revision is ready, before the explicit pin.
   In Terraform set `maintenance_mode = true` and `quartz_enabled = false`,
   then apply with `dc_failback.route_health = true`. Verify that the latest ready revision has `MAINTENANCE_MODE=true`
   and `QUARTZ_ENABLED=false`, and record it as `MAINTENANCE_REVISION`.
   Pin 100% of Cloud Run traffic to the maintenance revision by name.
   In maintenance, Cloud Run checks IAP assertions on protected paths
   before draining requests; missing assertions that reach the app get
   HTTP 401. Requests that reach the drain get HTTP 503 with
   `Retry-After: 60` and `{"status":"DRAINED"}`, while `/health` still
   checks the database. Record and remove old revision tags so
   tagged URLs cannot restart old instances:

   ```sh
   gcloud run services update-traffic snowman --to-revisions="${MAINTENANCE_REVISION}=100" --clear-tags \
     --project=PROJECT_ID --region=REGION
   gcloud run services describe snowman --project=PROJECT_ID --region=REGION \
     --format='yaml(status.latestReadyRevisionName,status.traffic)'
   ```

   Confirm a single 100% traffic target pinned to the named maintenance
   revision with Quartz off, not following latest.
   In the write-capable staging rehearsal, verify this maintenance pin,
   remove all old tags, and verify the main service's older revisions
   have drained. Do not try to terminate an individual managed Cloud Run
   instance through a traffic change. Use a separate, private staging-only
   Cloud Run service with one instance, using the same staging Cloud SQL
   Quartz tables and a rehearsal image instrumented for a one-shot crash
   inside the reporting job. Do not add any fault endpoint to the app or
   promote this image. Require the rehearsal instance to be the only
   Quartz-enabled instance, and hold the job in flight after Quartz
   persists the fired row. While it is held, record its exact Cloud SQL
   `QRTZ_FIRED_TRIGGERS` row for `SCHED_NAME = 'snowman'`, including
   `ENTRY_ID`, `INSTANCE_NAME`, `FIRED_TIME`, `SCHED_TIME`, and the trigger
   name and group. Have the staging DBA release the hook using a one-shot
   staging database control keyed to the recorded `ENTRY_ID`. The hook
   must persist consumption of that control and immediately call
   `Runtime.getRuntime().halt(137)` inside the running job, skipping JVM
   shutdown hooks. A replacement instance must leave Quartz off after
   consumption. Verify the process exit while that job was in flight,
   remove the rehearsal service, and verify the exact row remains in
   Cloud SQL. If the hook or its evidence is unavailable, the owner has
   already drained, or the row is gone, the drill has not passed; rerun
   with a new row. Keep the Quartz-off pin in place and
   leave old tags removed through the DC row check and scheduler startup.
   Keep the main API on the Cloud Run maintenance revision and public
   `/health` on the verified read-only DC app. Before promoting DC
   MySQL to writable or enabling Quartz on DC, confirm older Cloud Run
   revisions have drained and no Quartz run remains in flight:

   - In Metrics Explorer, confirm zero active **and** idle instances for
     every older revision. Use `run.googleapis.com/container/instance_count`
     for the project, region and `snowman` service, grouped by revision.
     Allow for monitoring lag and use data sampled after the traffic shift.
   - Check the Cloud Run app logs for no new `ReportingSnapshotJob` starts
     after the drain. The app caps its shutdown wait at 8.5 seconds; elapsed
     time alone is not proof that the instances stopped or their jobs ended.
     On Cloud SQL, inspect `QRTZ_FIRED_TRIGGERS` for
     `SCHED_NAME = 'snowman'` and record the
     `INSTANCE_NAME` and trigger key (`SCHED_NAME`, `TRIGGER_NAME`,
     `TRIGGER_GROUP`) for any remaining Cloud Run rows. A row from a
     confirmed stopped instance is stranded, not a live execution, and
     does not block DC startup. If the owner is still running or cannot be
     confirmed stopped, do not proceed. Quartz cannot coordinate across
     Cloud SQL and DC MySQL.

5. **Read-only staging branch — stop before the database fence.** Do not
   restore DC workload write grants, apply the
   Cloud SQL database fence, stop or reset reverse replication, make DC
   MySQL writable, or start a Quartz-enabled DC instance or switch the
   listener to it. Verify the DC reverse channel is running, both
   `read_only` and `super_read_only` are ON, and the serving DC process has
   Quartz disabled. Keep the read-only DC listener and the Cloud Run
   maintenance pin. Skip directly to the IAP verification-reader cleanup
   below and then use the read-only branch of step 6.

   For the write-capable rehearsal or production failback, with public
   health verified on DC in step 4 and all DC workloads except
   read-only health still stopped or blocked, have the DBA re-grant the
   exact app and Liquibase write privileges recorded at cutover to the same
   accounts and scopes. If MySQL requires lifting `super_read_only` for the
   grant statements, keep `read_only = ON` and restrict writes to the
   authorized DBA for that operation only, then restore `super_read_only = ON`
   immediately. Compare `SHOW GRANTS` for both accounts with the cutover
   record and stop if any grant is missing or broader than recorded.
   Do not change the replication user's grants. With the DC write fence
   active, complete the [Cloud SQL database
   fence](#cloud-sql-database-fence-for-both-failback-paths), including the
   binlog/GTID audit before channel removal and the final Cloud SQL recheck.
   Keep the applicable API fence active throughout: the named maintenance
   pin for planned failback, or the verified Cloud Armor deny for forced.
   Leave connector enforcement and SSL mode unchanged during route cutover.
   Confirm Cloud SQL remains fenced and the stopped DC reverse channel
   was reset. Keep DC API traffic off and routine writers paused.
   Only then
   set DC MySQL `super_read_only = OFF` and `read_only = OFF`, and verify
   `@@GLOBAL.super_read_only = 0` and `@@GLOBAL.read_only = 0`. Stop if
   either check fails. Start or restart the DC app with `MAINTENANCE_MODE=false`
   and `QUARTZ_ENABLED=true`; keep Liquibase runs paused.
   In both paths, keep the Quartz-disabled DC instance serving
   health while starting the Quartz-enabled replacement on the same TLS
   listener host, with `HTTP_BIND_ADDRESS=127.0.0.1` and a separate loopback
   port. Verify its health and loopback-only bind before switching the
   listener to `http://127.0.0.1:<replacement-port>`. Keep the NEG unchanged,
   recheck the forwarded-header overwrite, and verify public health
   through the listener before shifting API traffic.
   After the DC scheduler starts, check **DC MySQL**, not Cloud SQL:
   `QRTZ_FIRED_TRIGGERS` must have no rows with `SCHED_NAME = 'snowman'`
   for the recorded Cloud Run
   instances, and the DC scheduler must log a new reporting job fire.
   Do not require observing `WAITING`: the DC scheduler can reacquire a
   recovered trigger immediately. DC cluster recovery
   releases the stranded triggers without replaying the lost ticks
   (`requestsRecovery=false`). If recovery cannot be verified, stop and
   keep the existing health route; do not move API traffic.

   **Staging only:** After the first recovery succeeds, run two clustered
   DC Quartz instances against the same staging MySQL JobStore with distinct
   scheduler instance IDs. Keep routine writers paused. Verify the TLS
   listener routes to the healthy peer that will survive; do not kill its
   upstream instance. Poll the primary hostname's public `GET /health`
   through the listener before the kill, during recovery, and after the peer
   clears the row. Require HTTP 200 with `status: UP` throughout and record
   the probe results. Wait until the non-upstream instance is executing a
   reporting job. Before killing it, record the exact fired row from
   `QRTZ_FIRED_TRIGGERS` (`SCHED_NAME = 'snowman'`), including
   `ENTRY_ID`, `INSTANCE_NAME`, `FIRED_TIME`, `SCHED_TIME`, and the job
   and trigger names and groups. Record `PREV_FIRE_TIME` and
   `NEXT_FIRE_TIME` on the reporting job's matching `QRTZ_TRIGGERS` row.
   Record a DC row-based binlog position before the kill and verify the
   binlog captures changes to both tables with those fields. Kill the
   non-upstream instance mid-execution and keep it stopped. Verify its
   fired row was stranded and the surviving peer clears that exact row.
   Review the binlog from the recorded position through row cleanup and
   a subsequent normal fire, so short-lived fired rows are not missed.
   Require no new fired row for the interrupted job at the original
   `SCHED_TIME`, no fired row for that job in the Quartz recovery trigger
   group, and no regression of the reporting trigger's recorded fire
   times. Confirm the subsequent normal fire has a later
   `SCHED_TIME`. Record the database evidence and stop if health, row
   cleanup, or no-replay verification fails or the evidence is incomplete.

   Before moving API traffic, set `dc_verification_reader_iap_members = []`
   and remove any former reader grants still in `dc_verification_iap_members`.
   Before applying the removals, use an authorized test credential for
   each reader grant being removed to confirm a signed-in HTTP 200 on the
   verification hostname's `GET /user/USER_ID` for an approved record.
   Apply those removals separately and read the
   live policy:

   ```sh
   gcloud iap web get-iam-policy --resource-type=backend-services \
     --service=snowman-dc-verification --project=PROJECT_ID
   ```

   Require only approved migration operators and the dedicated probe
   (still restricted to exact `/app/info`). Check that former readers
   cannot inherit access through operator groups or broader IAP grants
   listed above. Stop if any unexpected access remains.
   Allow time for IAP to propagate and poll that same read with each
   removed reader credential, without following redirects. Require an
   IAP-generated HTTP 403 (`X-Goog-IAP-Generated-Response: true`), not an
   application 403, 401, or redirect. Also require that an approved
   migration operator still gets HTTP 200. If the negative probes do not
   pass within the change window, stop. The verification hostname remains
   read-only throughout.

6. **Only after all applicable gates above pass**, including a fresh comparison
   of the running DC app's `IAP_ADMIN_SUBJECTS` with `iap_admin_subjects`,
   leave the verified DC health route in place and repeat the step 4
   public probe. Do not
   move API traffic without DC log proof: uptime alone does not identify
   which backend served the request.
   For a planned failback, keep `maintenance_mode = true` and
   `quartz_enabled = false` on Cloud Run. For a forced failback, leave the
   Cloud Run template unchanged and keep `forced_failback_fence = true`.
   Recheck the admin subjects if the list or process changed since the
   health switch. Keep routine writers paused. Verify the live priority-10
   HTTP 502 deny for non-GET/HEAD and for the legacy project-delete path on
   any method on `snowman-dc-api` before switching.
   Stop if the fence is not live. For the write-capable rehearsal and
   production failback only, also require the canary principal's signed
   read to succeed and an ordinary API caller's signed read to receive an
   IAP-generated 403 on the canary host. Stop if that isolation fails.
   Then set `dc_failback.route_api = true` and apply in Terraform.
   Confirm the plan leaves Cloud Run unchanged, moves the primary and retained
   hostnames' API defaults and URL-map tests to the DC API backend, keeps
   exact `/health` unauthenticated only on the primary and configured
   pre-DNS hostname, and leaves the verification hostname read-only. Require
   the URL map's top-level default to follow the same fenced DC API backend
   so unmatched hostnames cannot fall through to Cloud Run. Do not edit these routes
   outside Terraform as part of ticket 9.
   The pre-provisioned `iap_access_members` grants on the DC API backend
   serve the primary and retained API hostnames. Migrated read-only
   callers keep the same conditional primary-host and exact read-path
   grants during this route switch; verify their approved signed reads
   and the permanent method rule even after lifting the DC write fence.
   Keep the separate Cloud
   Armor policies attached: the DC API backend uses the production WAF,
   with a GET/HEAD-only `/app/info` rule, and the verification backend retains its
   read-only method and path limits.
   The Cloud Run API backend's 5xx alert is always enabled, including during
   failback, and its policy does not change when routing switches. While
   `route_api` is on, a separate policy covers the DC API backend. Each
   divides 5xx responses by all requests to its backend
   in one-minute windows and fires when the ratio stays above 5% for five minutes
   by default. Tune `app_backend_5xx_ratio_threshold` (a fraction) and
   `app_backend_5xx_duration_seconds` (in whole minutes) as needed. The alert
   uses live load-balancer traffic, so it does not detect outages with no
   requests. Load-balancer request metrics can take up to 210 seconds to
   appear after sampling. Time to page is roughly the configured duration
   plus metric lag, with additional time possible for evaluation and
   notification delivery. Review incidents in Cloud Monitoring. Before cutover,
   verify that the policy uses the on-call `notification_channels` configured
   before the first production plan. An empty list is allowed only outside
   production and sends no notifications.
   Before rehearsing in staging, configure and apply at least one staging
   `notification_channels` entry and verify the live 5xx policy lists it.
   Generate a sustained 5xx rate above the threshold and measure time to
   notification before relying on this alert during failback.
   Once the switch has propagated, require passing public uptime and DC
   load-balancer backend health results both timestamped after propagation.
   Through the main hostname, now serving the DC app, run a browser
   `GET /user/USER_ID` and `GET /app/info` as a signed-in ordinary API caller
   authorized to read that record and granted IAP access via
   `iap_access_members`, not a migration operator or the synthetic probe.
   Require HTTP 200 for both requests without following redirects, and the
   expected app-info JSON for `/app/info`. Confirm retained hostnames also
   serve authenticated API requests from DC. After the switch, confirm the
   dedicated paging probe also gets HTTP 200 and app-info JSON from the
   primary hostname now routed to DC. If not verified during the routed
   staging rehearsal, check that approved read requests over the limit
   get HTTP 429 from the DC API Cloud Armor policy. Use a designated test
   source IP that does not share a NAT quota with routine callers. Before
   resuming writers, record the source IP, request count, interval, and
   HTTP results both below and above the threshold: approved requests
   succeed below it and receive HTTP 429 above it. DC API backend request
   logging is disabled; load-balancer logs are not required as evidence.
   Once the DC API 5xx alert is active,
   end the Cloud Run API 5xx snooze. End the synthetic paging snooze after
   a fresh passing primary-host probe through DC. Keep the pre-switch synthetic checks
   on the live Cloud Run host and on the read-only DC verification hostname
   before the freeze; do not target the Cloud Run maintenance revision.
   If any post-switch verification fails in the write-capable rehearsal
   or production failback, freeze DC writes and immediately
   set `dc_failback.route_api = false`, clear
   `dc_failback.write_canary_verified`, and remove the temporary canary
   route if present. In both paths, keep public
   `/health` on DC; do not route it to the fenced Cloud SQL workload.
   Before applying the rollback, end both
   failback snoozes if still active. Confirm in Cloud Monitoring that the
   Cloud Run API backend 5xx and main signed-in IAP synthetic paging
   policies are enabled and no longer snoozed. Apply without restoring
   Cloud SQL access. Verify the canary route is gone and let in-flight
   canary writes drain before looking up the exact disposable record.
   Keep the Cloud SQL database fence in place for either path. The restored
   API must return the maintenance response on planned failback or HTTP 502
   on forced failback. Cloud Run health may be down without database access.
   Do not reopen Cloud Run writes until the return procedure below is complete.
   Stop the cutover and investigate before retrying.

   For the read-only staging rehearsal, require a signed harmless non-GET/HEAD
   request on the primary and each retained API hostname to receive the Cloud
   Armor HTTP 502. Whether these checks pass or the rehearsal is aborted,
   do not continue to step 7 or later failback steps. Keep writers and CI
   paused. With the named maintenance
   pin still at 100%, apply `maintenance_mode = false` and restore the
   recorded normal `quartz_enabled` value, leaving the routes unchanged.
   Verify the Ready normal-mode revision uses the recorded digest and Quartz
   setting. Pin 100% of Cloud Run traffic to that revision by name, then
   set both `dc_failback.route_health` and `dc_failback.route_api` to
   `false` in an interactive apply. Leave DC MySQL read-only with Quartz
   off and the canary unset. Verify the primary's HTTPS health returns
   `UP` for the normal Cloud Run revision, the primary and retained API
   hosts serve signed reads from Cloud Run, and the primary paging probe
   passes. Recheck that the DC reverse channel is running, both DC MySQL
   read-only settings remain ON, and DC Quartz is still off.
   With CI paused, restore the exact recorded traffic policy, not just
   the temporary 100% normal-revision pin. Apply the full Cloud Run v2
   `traffic` array in one traffic-only update so both positive and zero
   shares stay attached to their recorded tags. An empty array represents
   Cloud Run's default of 100% following latest. Preserve a recorded named
   pin; never switch it to latest. Do not assign shares to
   untagged revisions and add the tags afterward. Before restoring any
   latest target, set `STAGING_NORMAL_REVISION` to the verified normal
   revision and require it to be both the latest created and latest ready
   revision. A newer pending revision must not inherit traffic.

   ```bash
   (
     set -euo pipefail
     TRAFFIC_BODY=$(jq -ce 'select(type == "array") | {traffic: .}' "${STAGING_TRAFFIC_RECORD:?Set the staging traffic record path}")
     if jq -e '.traffic | length == 0 or any(.[]; .type == "TRAFFIC_TARGET_ALLOCATION_TYPE_LATEST")' <<< "$TRAFFIC_BODY" >/dev/null; then
       gcloud run services describe snowman --project="$PROJECT_ID" --region="$REGION" --format=json |
         jq -e --arg revision "${STAGING_NORMAL_REVISION:?Set the verified normal revision}" '
           .status | .latestCreatedRevisionName == $revision and .latestReadyRevisionName == $revision
         ' >/dev/null
     fi
     staging_run_api --request PATCH --json "$TRAFFIC_BODY" "${STAGING_SERVICE_API:?Set the staging service URL}?updateMask=traffic"
   )
   ```

   If either revision check fails, keep the verified pin, CI and writers
   paused; do not apply the traffic update. Stop on any other error.
   Wait for the returned operation to complete successfully
   and re-read `traffic` and `trafficStatuses` on the same service; require
   the recorded percentages, target types,
   named revisions, and tags, with any latest target resolving to the
   verified normal revision. Recheck public health, signed reads, and the
   primary paging probe on the restored policy. If anything differs or
   a probe fails, keep writers and CI paused and investigate.
   End both snoozes if still active and verify the Cloud Run API 5xx and
   main signed-in synthetic paging policies are enabled and unsnoozed,
   with a fresh passing public uptime check. Resume staging CI and writers
   only after restoration is verified. This branch ends here; a failed
   rehearsal blocks production failback.

7. **Actual failback only, including a write-capable rehearsal:** Once
   the primary API route is verified on DC, keep routine writers
   paused. Require a signed harmless non-GET/HEAD request on the primary
   and every retained API hostname to receive the Cloud Armor HTTP 502,
   while signed reads still succeed. Recheck that the canary host rejects
   an ordinary IAP caller. Run the write and exact-row cleanup only on
   the dedicated canary hostname using its approved programmatic IAP
   principal. Do not use the primary or verification hostname. Generate and
   record an approved, run-specific name of at most 30 characters; verify
   no row in DC MySQL has that name. Send one `POST /client/new` with
   `Content-Type: application/json` and the exact recorded name:

   ```json
   {"clientId":0,"clientName":"failback-20261201T120000Z","projects":[]}
   ```

   Require HTTP 200 and exactly one matching row in DC MySQL. Record the
   generated ID. If the response is lost or either check fails, never
   resend the POST. Keep writes paused, roll back the API route as in step
   6, and use the DBA cleanup below. Do not use `POST /project/create`:
   it leaves the required `project.client_id` unset.

   Verify that the recorded ID still matches the disposable client
   by name and that no projects reference it; client deletion cascades to
   projects. Send `DELETE /client/{id}` for that ID, require HTTP 200, and
   verify that the row is gone in DC MySQL. If the response was lost,
   failback was aborted, or API cleanup is unavailable, have the DC DBA
   look up the exact recorded name with
   `SELECT id, client_name FROM client WHERE client_name = ?`. If one row
   matches, verify its name exactly and confirm no projects reference it,
   then delete only that row by its verified ID and name. If multiple
   rows match or the name differs, stop and reconcile without deleting
   any rows. Repeat the lookup and require zero rows. Do not resume routine
   writes unless the authenticated canary and cleanup both pass.

   After both checks pass, first clear `dc_writer_replacement` and apply
   removal of the temporary host, backend and grants with the public DC
   deny still live. Verify the host no longer routes to the canary backend
   and remove its audience from the DC app and recorded configuration.
   Then review a separate interactive apply with `dc_failback.api_read_only = false` and
   `dc_failback.write_canary_verified = true`. Apply only after confirming it
   removes the priority-10 DC API rule without changing routes or Cloud Run
   fences. Verify the live policy and signed reads before resuming writers.
   If `primary_reader_iap_members` is nonempty, confirm the permanent
   priority-20 reader rule is still enforced on the DC API and that
   migrated readers have no unscoped grant there. With an empty map, expect
   no priority-20 reader rule. If migrating employee readers, rehearse the
   signed `DELETE /employee/{id}/delete` on the routed staging DC API
   after removing its temporary fence. First require a signed GET on that
   reader's exact allowed `/employee/{id}` disposable fixture. Require an
   IAP-generated HTTP 403 (`X-Goog-IAP-Generated-Response: true`) for the
   DELETE, no matching request in the DC listener log, and an intact fixture.

8. **Only after health and API traffic are on DC and the post-switch checks
   pass**, restore Cloud SQL connector enforcement in the separate
   database-only apply described under reverse replication. The SSL mode
   change restarts Cloud SQL; keep both DC routes in place. Wait for Cloud SQL
   to recover and verify IAM connector access using an authorized operator
   identity, not a fenced workload. Then use the separate cleanup plan to
   remove the reverse-replication user and secret and clear the attestation.
   Keep Cloud Run in maintenance or fenced, and Cloud SQL Liquibase runs
   paused, while DC is authoritative.

### Outage-forced failback fence

Rehearse this path and its return in staging. For failback, use this API
fence only if Cloud Run cannot roll a maintenance revision. Rollback-window
PITR uses the same deny for IAM adoption regardless of rollout availability.
The API fence is not
permission to promote DC: Cloud SQL must be reachable to complete the
final GTID/binlog audit and source recheck in the
[shared database fence](#cloud-sql-database-fence-for-both-failback-paths).
If Cloud SQL is unreachable, keep DC MySQL read-only and do not switch
the API to DC. Keep any active write fences in place and recover in GCP
using Cloud SQL HA failover or point-in-time recovery (PITR) into a fresh
instance. HA failover preserves the same Cloud SQL instance and connection
name, so it does not require Terraform adoption.

For PITR during the rollback window, pause routine writers and CI, and
confirm in-flight deployments and Liquibase executions have finished.
Before changing any maintenance inputs, test the read-only DC health
listener as in [DC failback step 4](#verify-dc-failback-before-shifting-api-traffic).
If the listener is healthy and public health is not already there, set only
`dc_failback.route_health = true` and keep `dc_failback.route_api = false`.
Save and inspect a separate untargeted plan; approve only exact `/health` routing and
its URL-map tests. Reject any Cloud Run service or revision change. Apply
only the reviewed plan, then confirm public `GET /health` returns HTTP 200
with `status: UP` and correlates to a fresh DC listener log entry. Stop if
the plan or live check fails; do not proceed on an unverified DC route.

If the read-only DC listener itself cannot serve healthy `/health` (for
example, a destructive schema change already replicated), record the
failure and take the [Cloud Run-only branch](#recover-when-dc-cannot-serve-health).
Complete its step 1 before continuing here. Do not route public health
to the failed listener.

Only after verifying public health on DC or selecting that branch, set
`maintenance_mode = true` and `quartz_enabled = false` before clearing
`cutover_reverse_replication_verified` and setting
`cutover_reverse_replication_instance_name = null` before changing
`cloud_sql_instance_name`. Keep maintenance on, Quartz off, and traffic
off the restored instance until it passes the
[return-target adoption checks](#adopt-and-verify-the-return-target).
Use the restored instance as the target for the import, IAM, connector,
and maintenance revision steps only; do not run DMS promotion or switch
the API to DC. In both the healthy-DC and Cloud Run-only PITR branches,
stop the linked adoption procedure after verifying the new maintenance
pin and both workload logins. Do not follow its final instruction to
complete fence handoff steps 2 and 3;
follow the applicable PITR branch below. Keep priority 0 live until
reverse replication is re-attested (healthy DC), or until reconciliation
is complete and the pinned recovery revision is verified (Cloud Run-only).
If the unconditional deny is not already live, apply
just the Cloud Armor policy change in
[step 1 below](#apply-the-forced-api-deny) and verify the priority-0 deny
on every configured Cloud Run API policy. Do not run the shared database
fence or switch the API to DC. With that deny live, set
`cloud_sql_instance_name` and import the restored instance into the existing
Terraform resource address. Recreate or import the app and Liquibase IAM
database users. Restore and verify workload IAM using step 1 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence), with writers paused
and the forced deny still live, before applying the connector and revision
changes that depend on those grants. Repoint both connectors. Before
serving traffic, verify and pin a new Cloud Run maintenance revision with
Quartz off that targets the restored instance, and verify both workloads
can connect and log in there.

If using the Cloud Run-only branch, continue at
[Recover when DC cannot serve health, step 2](#recover-when-dc-cannot-serve-health)
instead of rebuilding DC reverse replication now.

Before capturing the final GTID sets or staging a Quartz-on revision,
follow step 3 of [post-retirement PITR](#recover-with-pitr-after-dc-retirement)
to remove former-primary revision tags and verify the revision and
scheduler drain. This shares only the drain check, not the retirement
settings. Keep the maintenance pin and denies in place until it passes.
Do not create a Quartz-on recovery revision before the verified drain,
even with `--no-traffic`. Cloud Run uses revision-level minimum instances
and always-allocated CPU; a revision referenced in a traffic split or
assigned a tag can start without a request and run its scheduler.

Before any reseed or channel reset, stop the DC reverse-replication channel
and confirm it is idle: both replication threads must be stopped, no
queued relay work may remain, and the channel status must show no active
apply. Only then capture the executed GTID sets on the fenced DC and on
the restored Cloud SQL instance. On DC, record
`GTID_SUBTRACT('<DC_EXECUTED_GTID_SET>', '<RESTORED_GTID_SET>')` and take a
verified backup that preserves the DC data and available binlogs for that
delta.

With former-primary writes stopped, if the former Cloud SQL primary is
reachable, also capture its final executed GTID set. Identify commits
absent from both the restored instance and DC using
`GTID_SUBTRACT(GTID_SUBTRACT('<FORMER_PRIMARY_EXECUTED_GTID_SET>', '<RESTORED_GTID_SET>'), '<DC_EXECUTED_GTID_SET>')`.
Preserve available binlogs or exports for that primary-only delta; a DC
backup cannot account for writes that never replicated. If the former
primary is unreachable, record what could not be verified and obtain
explicit, recorded data-owner approval of the unknown loss before
reseeding DC. Stop if approval is missing.

With application writers fenced, reconcile or reapply valid missing
changes from both deltas and verify the restored data against the
preserved evidence. Do not blindly replay the transaction that triggered
recovery, mark unapplied GTIDs as executed, or overwrite the only copy of
later commits. Before reseeding, require every missing valid commit to be
reconciled or covered by explicit, recorded data-owner approval for its
loss. Even with a known final GTID boundary, any post-restore-point
transaction that cannot be read and reconciled is an unknown loss.
Record the affected GTIDs and obtain explicit, recorded data-owner
approval of that unknown loss before reseeding or continuing recovery.
If either delta is unaccounted for, stop and preserve DC untouched.

Before rebuilding DC reverse replication, complete step 2 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence) to install and verify
the priority-10 write deny on the primary and any configured pre-DNS
Cloud Run API policies. Keep the priority-0 deny live through the rebuild
and re-attestation.

Before leaving maintenance or enabling Quartz, rebuild DC reverse
replication from a consistent seed and fresh GTID boundary from the
reconciled Cloud SQL instance. Do not reuse the former primary's channel
or evidence. Require both replication threads healthy,
the new boundary applied, and zero lag as in the
[return replication checks](#rebuild-reverse-replication-for-the-return-target).
With routine writes still fenced, run the
[reverse-replication marker check](#verify-live-reverse-replication)
from the restored instance. Require DC to execute both the insert and
delete GTIDs and verify the corresponding row changes before re-attesting.
Verify the DC scheduler is stopped and the restored instance has no Quartz
check-ins newer than 22.5 seconds. Only then set
`cutover_reverse_replication_verified = true` with
`cutover_reverse_replication_instance_name` equal to the restored
`cloud_sql_instance_name`. Do not start a DC failback or route API traffic
to DC before this fresh attestation. Keep fences in place if any check fails.

After re-attesting, keep routine writers and CI paused. Keep
`dc_failback.route_api = false`. With the verified maintenance pin in
place, complete step 3 of the
[API fence handoff](#hand-off-the-cloud-run-api-fence) without changing
either route or opening writes. Use the PITR canaries below instead of
the shared handoff's HTTP canaries; do not send PITR writes to pre-DNS.
Require the verified DC health route before setting `return_tag_access`
to `prepared` or `private`, and keep it there until tag access is
`disabled` and the public Cloud Run invoker is restored. Complete the
[PITR isolated listener preflight](#verify-pitr-recovery-on-the-primary-hostname)
before staging the recovery revision. Adapt the
[return candidate checks](#return-traffic-to-cloud-run)
to the restored Cloud SQL target: stage the approved digest with
`MAINTENANCE_MODE=false` and Quartz enabled, without shifting traffic.
Verify the exact revision, database target and Quartz startup through the
restricted tag and pinned verifier. Pin 100% of Cloud Run traffic to that
verified non-maintenance revision by name, clean up the tag and verifier
access, and move public health to Cloud Run. Do not switch the API to DC.

#### Recover when DC cannot serve health

1. Before the shared maintenance, forced-deny, and IAM adoption steps
   above, confirm `dc_failback.route_api = false` and keep any live write
   deny in place. If private return tag access was prepared or enabled,
   close it using the [return cleanup](#return-traffic-to-cloud-run) without
   changing either route, and verify that the default URL is disabled
   and the public health invoker is restored.
   If public `/health` already points to DC, move it back before setting
   `forced_failback_fence` if the forced API deny is not yet live. If the
   targeted forced API deny
   was already applied with `restore_workload_iam_under_forced_deny = false`,
   its workload IAM removals can still be pending. Keep both routes and
   the live deny unchanged. With writers, CI and Liquibase paused and
   drained, complete the pending removals in a separate interactive
   `terraform apply -target=google_project_iam_member.cloud_sql` before
   changing the health route input. Approve only deletion of the
   still-present Snowman app and Liquibase Cloud SQL IAM grants for the
   former primary, or no changes if already removed. Verify the priority-0
   deny remains live and the grants are gone. Do not run SQL REVOKEs,
   modify reverse replication, or set `cloud_sql_failback_fence` here.
   For the route move, set only `dc_failback.route_health = false`, leaving
   `pitr_cloud_run_only = false`. Defer adoption and any new maintenance
   settings until after the route is verified.
   Save and inspect a separate untargeted health plan; approve only the exact
   `/health` route and its URL-map tests moving to the Cloud Run health
   backend. Reject changes to API routing, fences, or the Cloud Run service
   or revisions. Apply only the reviewed plan. Inspect the live URL map
   (`gcloud compute url-maps describe snowman --global --project=PROJECT_ID`)
   and verify that the primary host's exact `/health` rule points to
   `snowman-health` and its API still points to the Cloud Run API backend.
   Stop if routing is not verified; a healthy response from the old
   revision is not required before recovery.
   With both public routes confirmed on Cloud Run, set
   `pitr_cloud_run_only = true`. Keep `return_tag_access = "disabled"`
   and the default Cloud Run URL disabled; skip private tag verification.
   Keep the rollback window open and the reverse-replication attestation
   cleared after adoption. Confirm DC is isolated from writes and Quartz
   is stopped; do not enable its scheduler or reseed it as part of this
   branch. Record that DC failback is unavailable, then perform the
   shared maintenance, forced-deny, and IAM adoption steps above.
2. After adoption, keep the verified Quartz-off maintenance revision
   pinned with the priority-0 deny live. Public `GET /health` on the
   primary hostname must report `UP` and that exact Cloud Run revision.
   A signed primary API GET must still be denied with HTTP 502.
   Follow steps 3 and 4 of
   [post-retirement PITR](#recover-with-pitr-after-dc-retirement) to
   drain former-primary Quartz revisions, establish the final post-drain
   commit boundary, and then reconcile valid post-restore commits.
   Use any available DC evidence without overwriting DC.
   Do not set `reverse_replica_retired` or perform the retirement path's
   IAM restore. Workload IAM was already restored under the forced deny.
3. Install and verify the priority-10 write deny in
   [API fence handoff](#hand-off-the-cloud-run-api-fence) step 2 with
   priority 0 still live. Set `APPROVED_RETURN_IMAGE` to the full image
   reference pinned to the approved app digest. Complete the
   [PITR isolated listener preflight](#verify-pitr-recovery-on-the-primary-hostname)
   before staging the normal-mode
   recovery revision without a tag or traffic shift:

   ```sh
   gcloud run services update snowman --image="$APPROVED_RETURN_IMAGE" --no-traffic \
     --update-env-vars=MAINTENANCE_MODE=false,QUARTZ_ENABLED=true \
     --project="$PROJECT_ID" --region="$REGION"
   ```

   Inspect the new Ready revision's resolved digest, exact restored
   connector target and runtime configuration. Pin it by name as in
   step 5 of post-retirement PITR, retaining priority 0.
   Leave Terraform in maintenance with Quartz off until
   removing the forced deny, as required by IAM restoration mode.
   Verify the exact serving revision, Cloud SQL target, public health and
   Quartz check-ins. Save the separate handoff step 3 plan to remove only
   the priority-0 deny, leaving the verified priority-10 deny in place.
   Set `maintenance_mode = false` and `quartz_enabled = true` in its inputs
   to match the serving revision; reject any Cloud Run service or revision
   change in the refreshed saved plan. Immediately before applying it,
   describe the live Cloud Run service and the named pinned revision.
   Require 100% traffic still pinned by name to that Ready revision,
   with the service template and revision still matching the approved
   digest, restored connector target, and verified environment, including
   `MAINTENANCE_MODE=false` and `QUARTZ_ENABLED=true`. If there is drift,
   leave priority 0 live and stop. Otherwise apply only the reviewed plan.
   Run the
   primary-host PITR canaries below. Do not send writes to pre-DNS.
4. When Cloud Run resumes normal traffic, leave `pitr_cloud_run_only`
   enabled. The one-hour Cloud Run recovery objective ends here;
   reverse-replication re-attestation is outside that hour. DC failback
   remains unavailable. Before restoring it, repair
   DC, schedule a separate freeze, and pause writers and CI again. Return
   Cloud Run to maintenance with Quartz off, drain its schedulers, and
   rebuild and re-attest DC reverse replication from the current Cloud SQL
   primary using the fresh boundary, marker GTIDs, zero-lag and Quartz
   checks above. Clear `pitr_cloud_run_only` only after those checks pass
   and the fresh attestation names the current instance. If retiring DC
   instead of restoring failback, keep the flag enabled until the
   [retirement plan](#upgrade-to-mysql-84-lts-after-the-rollback-window)
   clears it together with closing the rollback window and attesting
   retirement. Do not clear it on its own with the recovery revision active.

#### Verify PITR recovery on the primary hostname

Before staging and pinning the normal-mode recovery revision, provision
the isolated listener closed, complete its IAP preflight, and configure
its verified audience through Terraform. Verify the recovery revision
includes that audience before sending it traffic.

With the write deny still live, require public health to report the
recovered revision as UP and require fresh Quartz check-ins from only
that revision. Run the PITR canaries through the **primary IAP API
hostname only**: use the normal public listener for reads and deny probes,
and the [isolated listener](#isolated-final-hostname-writer-canaries)
for writes. Do not use pre-DNS or the DC verification hostname.
Keep routine writers and CI paused throughout:

1. With the deny in place, require a signed `GET /user/{id}` to return
   HTTP 200 with the expected authorized record. Use an approved IAP
   identity authorized to create and delete clients for the write
   canary. Record a unique disposable client name of at most 30
   characters and verify it is absent from restored Cloud SQL. Send a
   signed JSON `POST /client/new` with `clientId: 0`, that
   `clientName`, and `projects: []`, without `Sec-Fetch-Site`. Require
   HTTP 502 from the primary Cloud Armor write rule and verify the name
   remains absent. Use the
   [priority-10 log evidence](#hand-off-the-cloud-run-api-fence) below
   for this write and a signed project-delete GET on the primary only.
2. Keep the recovery revision pinned and `return_api_read_only = true`.
   After health and API are on Cloud Run, tag access is disabled, and
   the forced and Cloud SQL fences are off, open only the isolated
   listener. Reject a plan that changes Cloud Run or the live public
   fence. Require the priority-10 public deny and an IAP deny for an
   unapproved identity on the isolated listener.
3. As an approved user pinned to the isolated IP in a browser, repeat the
   signed read and require HTTP 200 with the expected record. Reconfirm
   the name is absent, then send the same JSON write once from the
   primary origin without editing the browser-generated fetch metadata.
   Require HTTP 200 and exactly one matching row in restored Cloud SQL; record
   its generated ID. Verify the ID still matches the exact recorded name
   and no projects reference it, then send signed `DELETE /client/{id}`
   for that ID. Require HTTP 200 and verify the row is gone.

4. After the signed canary and exact-row cleanup pass,
[close the isolated listener](#close-the-isolated-browser-listener)
while keeping the public write deny in place. Require that both
the latest created and latest ready revision names still match the verified
recovery revision. Run `gcloud run services update-traffic snowman
--to-latest --project="$PROJECT_ID" --region="$REGION"`, then describe the
service and require 100% `LATEST` traffic resolves to that same revision.
Run health, the signed read, and the ordinary public write-deny checks
again through the primary hostname. Only then review and apply removal
of the recovery write denies, with no changes to Cloud Run or routing.
If the handoff or any check fails, restore the write deny and verified
recovery pin; keep CI paused and stop.

If any other check fails, close the isolated listener, keep or restore
the public write deny and restore the verified maintenance pin;
keep writers paused and, if it has not been retired, DC fenced.
Never retry a POST whose outcome is unknown. If a POST gets no response,
close the isolated listener and verify the public write deny is still live,
then wait for in-flight write work to drain. Only then rerun the lookup
for the exact recorded name on
restored Cloud SQL; an earlier absence does not rule out a late commit.
If the response was lost or API cleanup is unavailable, have the DBA
delete only the verified ID and name after confirming a single match
with no referencing projects. If identity or uniqueness is uncertain,
stop without deleting anything. Resume routine writes and CI only after
all canary and cleanup checks pass.

Before production cutover, run two separate timed staging rehearsals
with the rollback window open:

- **Healthy DC:** Use a restore point behind the DC replica's already-applied
  transactions and keep DC MySQL read-only and fenced. Record evidence
  that DC was ahead. Preserve and reconcile the DC delta, rebuild reverse
  replication, and verify and re-attest it before restoring normal traffic.
- **[Cloud Run-only](#recover-when-dc-cannot-serve-health):** Start with
  public `/health` routed to the read-only DC listener, then make that
  listener unavailable. Include the separate health-only saved-plan
  apply back to Cloud Run and verify the live URL map. Keep the public API
  on Cloud Run and private tag access disabled. With the priority-0
  forced deny still live, record primary `GET /health` returning `UP`
  for the exact pinned maintenance and recovery revisions in turn, and a
  signed primary API GET returning HTTP 502. DC re-attestation takes
  place later, outside this path's recovery time objective.

For each rehearsal, record the recovery time (RTO): start at the
simulated outage and stop only after the scoped primary-host canaries and
`LATEST` handoff pass, the isolated listener is closed, and Cloud Run
serves normal traffic. Prepare the isolated backend before injecting
either outage and record the public and isolated authorization evidence,
start and end times, and route, revision, and fence evidence.
Before injecting the outage, pause all other staging writers and verify
their in-flight writes have drained. In the healthy-DC rehearsal,
stop the DC reverse-replication channel before writing the final marker,
verify apply is stopped, and keep the channel stopped through reconciliation.
Use a restore point before the marker so it is absent from both DC and the
restored instance. Write the rehearsal marker on the
Cloud SQL primary and record its acknowledgment timestamp. Keep the
other writers paused through the outage and record evidence that the
primary acknowledged no later write. Inject the outage immediately after
the acknowledgment and record the injection timestamp and the elapsed
time since the acknowledgment. Before any reconciliation, calculate the
rehearsal RPO as the gap from the selected restore point to the marker's
acknowledgment plus that measured elapsed time. Do not use a DC replica
timestamp. Missing evidence, a total RPO over five minutes, or an RTO
over one hour on either path blocks production cutover.
For the healthy-DC drill, keep the former primary accessible for
post-outage inspection and verify the marker's GTID appears in the final
former-primary boundary and not in DC or the restored instance. Recover
that exact marker row from the former-primary evidence and verify its
identifier and contents on the restored instance before reseeding DC.
Missing or mismatched marker evidence fails the drill; do not use
data-owner loss approval for this synthetic marker. The approval path
above remains available for actual PITR data loss.

Promoting DC without the completed audit is outside this
runbook and requires an explicit decision by the owner. There is no
unaudited promotion procedure here.

First verify public health
on read-only DC as described in failback step 4. Keep DC MySQL read-only and
pause CI deployments and all Cloud SQL Liquibase runs. Confirm in-flight
Liquibase executions have finished. Stop if Cloud Armor cannot enforce the
deny.

#### Apply the forced API deny

1. Set `forced_failback_fence = true` and
   `restore_workload_iam_under_forced_deny = false` in the environment's
   Terraform inputs.
   With both routes unchanged, save a refreshed plan targeting only the
   primary Cloud Run API policy. If pre-DNS is configured, add
   `-target='google_compute_security_policy.app["predns"]'` to the same
   plan command:

   ```sh
   terraform plan -out=forced-api-fence.tfplan \
     -target='google_compute_security_policy.app["app"]'
   terraform show forced-api-fence.tfplan
   ```

   Reject the plan unless the only resource changes are in-place updates
   to the selected policy instances (`snowman` and, if enabled,
   `snowman-predns`) to add the priority-0 deny. A policy already fenced
   may be unchanged. Reject any other changes, including to health or DC
   policies, routes, IAM, or the database. Store the plan securely and
   apply only the reviewed file with `terraform apply forced-api-fence.tfplan`.
   Verify each live policy has
   a priority-0, non-preview `deny(502)` for all sources. A permitted IAP
   caller sending a signed GET through each API hostname must receive HTTP **502**, with **no
   `Retry-After` header**, rather than the normal maintenance response. The
   separate health and DC backend policies do not change.

### Recover with PITR after DC retirement

Use this path only after the rollback window is closed and
`reverse_replica_retired = true`. Leave that attestation set and the live
reverse-replication attestation cleared. Do not perform any DC
GTID, channel, or scheduler checks, route health or API traffic to DC, or
enable private tag verification. Keep `return_tag_access = "disabled"`
and verify through the primary hostname.

1. Pause CI deployments, Liquibase runs, and routine writers;
   wait for in-flight deploys and migrations to finish. Set
   `maintenance_mode = true`, `quartz_enabled = false`, and
   `return_api_read_only = true`. Save and apply a targeted API policy
   plan that adds only the priority-10 write deny to the primary policy.
   Verify it is live, and that the permanent pre-DNS deny is unchanged if
   configured, before adopting the restored instance;
   leave both DC routes and both failback fences off.
2. Restore Cloud SQL into a fresh instance. Use only the instance import
   and IAM database user steps of
   [return-target adoption](#adopt-and-verify-the-return-target). Restore
   MySQL grants and narrowly retarget workload IAM with
   [handoff step 1](#hand-off-the-cloud-run-api-fence), using the live
   priority-10 write deny instead of the forced deny. Repoint both
   connectors, verify the exact target and workload logins, and verify and
   pin a Quartz-off maintenance revision against the restored instance.
   Verify primary `GET /health` reports `UP` and that exact revision.
3. Have the DBA preserve available binlogs and exports from the former
   Cloud SQL primary and record the restore point. Do not start
   reconciliation yet. Clear all tags pointing to revisions that use the
   former primary. Remove their
   traffic and minimum instances, or delete the revisions. Inventory
   all former-primary revisions, including ones that were never tagged.
   Require zero active and idle instances per revision in
   `run.googleapis.com/container/instance_count` after the drain. Check
   former-primary app logs for no new Quartz starts. If the former primary
   is reachable, confirm `QRTZ_SCHEDULER_STATE` has no fresh `snowman`
   check-ins and `QRTZ_FIRED_TRIGGERS` has no live `snowman` executions.
   Treat a stale row as stranded only if its owning instance is confirmed
   stopped. If the former primary is unreachable, record instead that
   every former-primary revision was removed or has zero live instances,
   with post-drain Cloud Run metrics and logs, and verify it has no
   remaining workload connector path: the workload IAM grants are scoped
   only to the restored instance with no equivalent inherited access, or
   the former primary is stopped. Keep writes fenced and Quartz off
   unless the applicable drain evidence is complete.

4. After the verified drain, confirm no other writers can still commit on the former
   primary and record its final executed GTID set or committed binlog
   position. If the former primary is unreachable, use preserved logs only
   if they establish the final committed boundary. If the boundary is
   known, compare it with the restore point and account for every commit
   through the boundary, including late Quartz commits. With writes fenced
   and Quartz off, reconcile or reapply the valid changes to the restored
   instance and verify the result against the preserved evidence. Do not
   blindly replay the transaction that triggered recovery. Reconcile again
   and recheck if coverage is incomplete. Stop unless each identifiable
   valid change is reconciled or covered by recorded data-owner approval
   for its loss. A post-restore-point transaction that cannot be read
   and reconciled is an unknown loss even with a known final boundary.
   Record the affected GTIDs or binlog positions and stop until the data
   owner explicitly approves that unknown loss and the approval is recorded.
   If the final boundary
   cannot be established, record what could not be verified and stop unless
   the data owner explicitly approves the unbounded loss beyond the verified
   evidence. Record that approval; an approval for a known delta does not
   cover it. Do not enable Quartz or serve normal traffic until the final
   check passes.
5. With the write deny still live, complete the
   [PITR isolated listener preflight](#verify-pitr-recovery-on-the-primary-hostname).
   Stage the approved digest with normal mode and Quartz on, without
   shifting traffic. Inspect its resolved
   digest, exact connector target and configuration; then pin it by name.
   The primary API can now serve reads; routine writers and CI stay paused.
   Before any full apply, set `maintenance_mode = false` and
   `quartz_enabled = true` in the Terraform inputs to match the pinned
   recovery revision. Save an untargeted plan with `terraform plan -out=FILE`
   and inspect it with `terraform show FILE`. Stop unless Cloud Run is a
   no-op. Review only; do not apply the saved plan. When opening and
   closing the isolated listener or removing the recovery deny, stop
   unless each plan leaves Cloud Run unchanged.
   Run the [primary-host PITR canaries and LATEST handoff](#verify-pitr-recovery-on-the-primary-hostname):
   verify the exact serving revision and Quartz before opening the
   isolated listener, then require the signed checks, cleanup and closure
   before lifting the public deny or resuming. If a check
   fails, keep or restore the write deny and verified maintenance pin; do
   not fall back to DC.

### Cloud SQL database fence for both failback paths

With either API fence verified, keep DC MySQL read-only and keep CI and
Cloud SQL Liquibase paused. Verify in-flight Liquibase runs have finished.
Rehearse the database fence, binary-log audit, and return in staging with
an approved TLS audit connection and the MySQL 8.0 `mysqlbinlog` client.
Do not repurpose the reverse-replication user. Stop if any required Cloud
SQL control or audit evidence is unavailable. If Cloud SQL becomes
unreachable at any point, keep DC fenced and follow the GCP recovery
path above; do not remove the channel or make DC writable without the
completed audit and final live source checks.

1. For planned failback, set `cloud_sql_failback_fence = true` and leave
   `forced_failback_fence = false` only after step 4 verifies public
   health on DC. Preserve the verified maintenance pin.
   For outage-forced failback, keep `forced_failback_fence = true`.
   Apply the workload IAM revocations separately:

   ```sh
   terraform apply -target=google_project_iam_member.cloud_sql
   ```

   Approve only removal of `roles/cloudsql.client` and
   `roles/cloudsql.instanceUser` for the app and Liquibase service accounts.
   Do not change the runtime database accounts, replication user or secret,
   connector enforcement, or routes. Wait for IAM propagation and confirm
   neither workload retains equivalent access through other grants,
   including inherited grants or group memberships.
2. As DBA on Cloud SQL, identify the two exact MySQL accounts and record
   their `SHOW GRANTS` output securely for restoration. Inspect all
   sessions, including sleeping ones:

   ```sql
   SELECT ID, USER, HOST, DB, COMMAND
   FROM information_schema.PROCESSLIST
   WHERE USER IN ('APP_MYSQL_USER', 'LIQUIBASE_MYSQL_USER');
   ```

   Use a DBA account that can see and terminate other users' sessions
   (`PROCESS` and `CONNECTION_ADMIN` privileges). Substitute the actual
   MySQL usernames from Cloud SQL, not the full service account emails.
   Run `KILL CONNECTION <ID>;` for each matching session after verifying
   its identity. Wait for rollback of in-flight transactions and repeat
   the query; require zero app and Liquibase connections and no
   reconnections. Require no unresolved prepared transactions and no
   transactions still rolling back. Record any stranded Cloud Run
   Quartz trigger owners and keys as in the planned path. A still-running
   Cloud Run instance does not count as drained, and the fence does not
   stop any in-flight non-database work; verify no conflicting external
   work remains before starting the DC scheduler.
3. With the API and IAM fences active and the workload sessions gone,
   fence direct operator and other non-replication writers, and verify
   they have disconnected with no open or prepared transactions. Keep
   only the required read-only inspection and replication sessions
   before the intentional DBA revokes below. On Cloud SQL, use
   `SHOW MASTER STATUS;` to record the
   current binary-log file and position together with its
   `Executed_Gtid_Set` as the candidate boundary. Wait for
   `GTID_SUBSET('<BOUNDARY_GTID_SET>', @@GLOBAL.gtid_executed) = 1` on DC.
   Stop only the Cloud SQL channel on DC. On 8.0.17–8.0.21, use
   `STOP SLAVE FOR CHANNEL '';` and `SHOW SLAVE STATUS FOR CHANNEL '';`.
   On 8.0.22+, use `STOP REPLICA FOR CHANNEL '';` and
   `SHOW REPLICA STATUS FOR CHANNEL '';`. Substitute the configured channel
   name if it is not the default. Confirm both threads are stopped. Recheck
   the version-specific startup setting
   from reverse-replication setup; stop if you cannot verify that automatic
   startup is disabled. Do not restart production MySQL for this check.
   Recheck that DC contains the boundary,
   Cloud SQL's executed set still equals the boundary, and the workload
   processlist is still empty. In the write-capable staging drill, query
   **DC MySQL** while the reverse channel is stopped but still configured
   and DC Quartz is off. Require the exact first fired-trigger row recorded
   on Cloud SQL. If it is absent or differs, do not revoke grants, remove the
   channel, make DC writable, or start DC Quartz. Restore staging workload
   access and verify reverse replication is healthy before rerunning the
   drill with a new stranded row. If any check fails, do not proceed to
   revokes. **Do not reset the channel yet.** Retain its configuration for
   investigation or recovery if the next checks fail.
4. **With the channel stopped and DC still read-only**, revoke the
   app IAM database user's write privileges and the Liquibase IAM database
   user's write and schema-change privileges on Cloud SQL. This
   procedure treats grant changes as logged; it does not depend on disabling
   `sql_log_bin`, skipping GTIDs, or replicating account statements.
   A logged `REVOKE` can fail on DC if the Cloud SQL IAM account is absent
   there. Do not restart the channel or let it auto-start after a DC
   restart once revokes have begun.

   Revoke at the exact scopes recorded above. For example, for schema-level
   app DML use `REVOKE INSERT, UPDATE, DELETE ON snowman.* FROM 'APP_MYSQL_USER'@'ACCOUNT_HOST';`
   with the actual account and privileges. For Liquibase, include DDL and
   changelog writes. Remove write-capable role memberships and verify that
   neither account retains a direct or inherited way to write. Do not
   change privileges or sessions for the reverse-replication user.
5. Confirm zero workload connections again and no unresolved transactions.
   On Cloud SQL, capture `SHOW MASTER STATUS;` again. On the source,
   compare the two captured sets:

   ```sql
   SELECT GTID_SUBSET('<BOUNDARY_GTID_SET>', '<POST_REVOKE_GTID_SET>') AS baseline_preserved,
          GTID_SUBTRACT('<POST_REVOKE_GTID_SET>', '<BOUNDARY_GTID_SET>') AS delta;
   ```

   Require `baseline_preserved = 1`. Audit the Cloud SQL binary logs
   between the two captured positions, including every rotated file.
   Use `mysqlbinlog --read-from-remote-server --base64-output=DECODE-ROWS -vv`
   with the approved TLS audit connection. For each revoke, record the
   individual GTID of the transaction that contains exactly the matching
   account or role `REVOKE` and no other changes. Do not infer that a GTID
   is a revoke from its position, a count, or the delta alone. From the
   Terraform directory, pass the entire source delta and one argument per
   audited revoke GTID:

   ```sh
   python3 verify-fence-gtids.py --delta "$DELTA" \
     --revoke "$APP_REVOKE_GTID" --revoke "$LIQUIBASE_REVOKE_GTID"
   ```

   Add `--revoke` for each additional audited revoke. A late application
   commit, missing evidence, or any other unexplained GTID blocks
   promotion. Keep DC read-only and leave the channel stopped but intact
   on failure. Reconcile the missing writes before attempting promotion;
   do not blindly resume replication over the revoke transactions.
6. Verify Cloud SQL's live executed set still equals the audited
   post-revoke set (use `GTID_SUBSET` in both directions) and the processlist
   still shows zero workload connections. Only then remove the stopped
   channel on DC using `RESET SLAVE ALL FOR CHANNEL '';` on 8.0.17–8.0.21
   or `RESET REPLICA ALL FOR CHANNEL '';` on 8.0.22+. Substitute the
   configured channel name if needed. Repeat the source
   executed-set and processlist checks immediately before making DC
   writable in step 5 of the failback section. If either has changed, do
   not promote; reconcile before proceeding. Keep the fence active while
   DC is authoritative.

### Upgrade to MySQL 8.4 LTS after the rollback window

Keep `cloud_sql_database_version = "MYSQL_8_0"` and
`rollback_window_open = true` throughout the rollback window, including
when no reverse-replication account is configured yet. Terraform blocks
`MYSQL_8_4` while the window is open or either DC failback or reverse
replication is configured. It does not inspect DC's live MySQL version.

After formally closing the rollback window, confirm Cloud SQL remains
authoritative and API and health routes point to Cloud Run. Retire any DC
reverse replica before permanent DC shutdown, including one rebuilt after
a return to Cloud Run. For any remaining Snowman channel, stop it, verify
both threads are stopped, and remove it. On DC MySQL 8.0.17–8.0.21, use
`STOP SLAVE FOR CHANNEL '';` and `RESET SLAVE ALL FOR CHANNEL '';`.
On 8.0.22+, use `STOP REPLICA FOR CHANNEL '';` and
`RESET REPLICA ALL FOR CHANNEL '';`. Substitute the configured Snowman
channel name if it is not the default. Verify that the channel is absent
using the version-specific status command above; do not shut down DC
until retirement is verified. If connector enforcement was
relaxed, restore it in a database-only maintenance apply and verify that
Cloud SQL recovers; the SSL mode change can restart the active database.
Then remove the replication account and secret by clearing
`reverse_replication_host` and `reverse_replication_grants_verified`, and
revoke the replica certificate. Keep Cloud SQL on 8.0 through cleanup.

Retire the DC failback resources in a separate interactive apply:

1. Confirm both DC route flags are off,
   then clear both `dc_verification_reader_iap_members` and
   `dc_verification_iap_members`. Set `dc_failback = null` and
   `manage_dc_iap_settings = false`. Keep the app's IAP client and
   `manage_app_iap_settings` unchanged.
2. In the retirement working copy only, temporarily remove the
   `prevent_destroy` lifecycle blocks from
   `google_iap_settings.dc_programmatic_access` and
   `google_iap_settings.dc_api_programmatic_access` in `failback.tf`.
   Terraform cannot disable those guards through variables. Leave the
   Cloud Run API IAP guard in `edge.tf` intact. Pause CI and review the
   interactive apply before approval: only DC-specific resources,
   attachments and routes should be removed; production API and health
   must still route to Cloud Run. Reject any Cloud Run workload or
   Cloud SQL changes.
3. Verify no DC failback or reverse-replication resources remain in
   state and verify the live main API IAP and public health responses.
   Restore the two local lifecycle blocks immediately, whether the
   retirement apply succeeds or fails. Do not commit the temporary edits.
4. Confirm the rollback window is formally closed, the DC reverse channel
   and access are gone and cannot restart, and Cloud Run serves both API
   and health. Clear any cutover, failback, or return fences and temporary
   writer or tag access through their respective cleanup steps. In a
   separate saved plan, set `pitr_cloud_run_only = false`,
   `rollback_window_open = false`, and
   `reverse_replica_retired = true` together, and clear
   both `cutover_reverse_replication_verified` and
   `cutover_reverse_replication_instance_name`. Inspect the saved plan and
   stop unless it shows no Cloud Run or URL-map changes. Apply only that
   reviewed plan. This permits normal Cloud Run
   operation, including Quartz, without an attestation for a live channel.
   Do not use retirement to bypass Quartz checks or to perform a DC
   failback or tagged return. Reset `reverse_replica_retired = false`
   before any new migration.

Then rehearse the upgrade in staging and follow the
[Cloud SQL in-place major upgrade procedure](https://cloud.google.com/sql/docs/mysql/upgrade-major-db-version-inplace),
including prechecks, backup, and a maintenance window. Set
`cloud_sql_database_version = "MYSQL_8_4"`
for a separate interactive upgrade apply, not a reverse-replication saved
plan. Verify the new version, app and Liquibase IAM database access, and
application health after the upgrade.

### Rotate the Cloud SQL shared-CA server certificate

The shared-CA server certificate is valid for one year. The pinned Google
and Google Beta providers (7.5.0) do not expose Cloud SQL's automatic
server certificate rotation setting, so plan for manual rotation.

At instance provisioning, assign the Cloud SQL on-call a monthly reminder
to check the active server certificate's expiration in **Connections >
Security > Manage certificates**. Record the expiration of the active
server certificate, not that of its CA, and schedule rotation at least
60 days before expiry. Rehearse in staging and schedule a maintenance
window outside migration or failback.

1. Create a replacement certificate if Cloud SQL does not already have
   one available:

   ```sh
   SQL_INSTANCE=$(terraform output -raw cloud_sql_instance_name)
   gcloud sql ssl server-certs create --instance="$SQL_INSTANCE" --project=PROJECT_ID
   ```

2. Before rotating, verify client trust for the new certificate. Refresh
   the root and regional shared CA bundle on the DC replica if needed.
   Keep hostname verification enabled and use the instance's PSA DNS name.
3. Activate the replacement and check the new active expiration:

   ```sh
   gcloud sql ssl server-certs rotate --instance="$SQL_INSTANCE" --project=PROJECT_ID
   ```

   Verify IAM Connector access for the app and Liquibase and, if a DC
   replica is active, reconnect and confirm replication using the PSA DNS
   name with `MASTER_SSL_VERIFY_SERVER_CERT=1` on DC MySQL 8.0.17–8.0.22 or
   `SOURCE_SSL_VERIFY_SERVER_CERT=1` on 8.0.23+. If clients cannot connect,
   follow Google's [shared-CA rollback procedure](https://cloud.google.com/sql/docs/mysql/manage-ssl-instance#rollback-certificate-rotation-cas).
   Update the next rotation deadline after verification.

### Return traffic to Cloud Run

Rehearse the `return-check` sequence below in staging before production
return. For a return with browser or programmatic writers, also require the passing
[isolated listener rehearsal](#isolated-final-hostname-writer-canaries)
before pausing production writes. Do not start an outage-forced return until Cloud Run can create
revisions again. While waiting, leave both public routes on DC and keep
the Cloud Run API and former database fences in place. After verifying
and pinning a maintenance revision as described below, keep 100% of Cloud
Run traffic on that named revision. During the return freeze, keep both
DC load-balancer routes on a live, read-only DC app until the tagged
revision passes the in-VPC HTTP and Quartz checks. Set
`return_verification_image` to an approved, digest-pinned Python 3 image
with CA certificates. The temporary `snowman-return-verification` job
uses the app's Direct VPC egress subnet and Private Google Access. Its
dedicated service account gets Invoker only on the Snowman service and
only during verification; Cloud Run does not scope service IAM to tags.
The designated job operator gets the same job-scoped execution and
execution-read permissions as the configured CI deploy account.
Do not grant that operator job updates, execution overrides, or act-as
access to the verifier service account; check for equivalent inherited
grants before using the job.

Provision a fresh Cloud SQL destination for a new continuous DMS job from
DC. Leave the former Cloud SQL primary fenced and out of service. Let the
new job complete the initial load and enter CDC. Apply the same pre-freeze
MySQL version, maintenance and probe-table checks from the cutover above.
The foundation manages one active instance and does not provision the
second target or the DMS job. Before the return, agree on and rehearse
the Terraform state handoff with the database owner. The
`cloud_sql_instance_name` input defaults to `snowman-mysql`; changing it
while the former instance is still bound in state would plan a replacement.
Keep the old target fenced.

Before pausing production writes, complete the
[revision-aware health preflight](#revision-aware-health-preflight)
for the approved return app image. Set `APPROVED_RETURN_IMAGE` to the
production registry's full image reference by that digest. Pause CI and
other Cloud Run changes. Inspect the **live service template** for that
exact image; checking only an older serving revision is insufficient.
Setting `app_image` alone does not update an existing service because
Terraform ignores changes to its image.

For outage-forced return, once Cloud Run can create revisions again,
verify that the live forced API deny is still active on the primary and,
if provisioned, pre-DNS Cloud Run policies. Keep it in place while
preparing the maintenance pin. Do not assume there is a verified pin
from before the outage.

As part of preparing the maintenance revision, set `maintenance_mode =
true` and `quartz_enabled = false` in the environment's Terraform inputs
before running the refreshed preflight plan. The live rollout below does
not change these inputs. Keep the failback fences and both DC routes in
place; do not apply unrelated changes.

For either return path, reuse an existing verified maintenance pin only
if it and the live template already use the approved digest. Otherwise,
before the freeze, have the authorized Cloud Run release operator stage
the approved image as a maintenance revision, with no traffic shift and
Quartz disabled. Keep both public routes on DC and the existing fences
in force:

```sh
gcloud run services update snowman --image="$APPROVED_RETURN_IMAGE" --no-traffic \
  --update-env-vars=MAINTENANCE_MODE=true,QUARTZ_ENABLED=false \
  --project="$PROJECT_ID" --region="$REGION"
```

Verify the selected maintenance revision is Ready, its resolved digest is approved, and
its settings are `MAINTENANCE_MODE=true` and `QUARTZ_ENABLED=false`. If
revision creation or verification fails, stop the return and leave DC
serving. Set `MAINTENANCE_REVISION` to the verified revision's exact name,
pin 100% of Cloud Run traffic to it, and clear old tags. Do not move either
public route off DC:

```sh
gcloud run services update-traffic snowman --to-revisions="${MAINTENANCE_REVISION}=100" \
  --clear-tags --project="$PROJECT_ID" --region="$REGION"
```

Verify the live named pin, both DC routes, and the unchanged fences.
Do not stage the return candidate until the verified maintenance
revision is recorded as `MAINTENANCE_REVISION` and pinned. Only after
verifying the pin continue with the refreshed Terraform plan check
before freezing writes, even if no staging update was needed. In the
production workspace with the current environment inputs and fences
still in place, run:

```bash
set -o pipefail
terraform plan -out=return-image-check.tfplan &&
  terraform show -json return-image-check.tfplan | jq -e --arg image "$APPROVED_RETURN_IMAGE" '
    [.planned_values.root_module.resources[]? |
      select(.address == "google_cloud_run_v2_service.app") |
      .values.template[0].containers[0].image] == [$image]'
```

Keep the plan secure; it is evidence only. Do not apply it or save its
raw JSON. If the image is unknown or different, or the check fails, do
not freeze writes. Repeat the preflight if the digest or live template
changes.

Pause routine writers and Liquibase and block direct DC writers. Keep the
public DC listener serving only health and reads. If its app has Quartz enabled, start a
separate hardened DC instance on the TLS listener's host at a separate port
with `HTTP_BIND_ADDRESS=127.0.0.1`, `MAINTENANCE_MODE=false`, and
`QUARTZ_ENABLED=false` with read-only database access. Verify its health,
signed-in reads, and loopback-only bind; switch the existing TLS listener's
upstream to that loopback port without changing the listener or NEG. Recheck
the forwarded-header overwrite and verify public health and signed-in reads
again. Drain and stop
only the former scheduler-enabled JVM. Confirm it exited, cannot restart
with Quartz enabled, and no DC Quartz run is in flight. Stop the return
if DC cannot keep serving without its scheduler.

After DC Quartz is stopped and drained, have the DBA set and verify
`@@GLOBAL.read_only = ON` and `@@GLOBAL.super_read_only = ON`.
Drain all in-flight DC writes and confirm no write transactions remain.
Then capture the complete DC `Executed_Gtid_Set` and binlog file and
position with `SHOW MASTER STATUS;`. Keep DC fenced against local
writes through the return, including the final DC app drain.

Wait for the new DMS job to apply DC's final writes to the fresh target.
Rehearse how to obtain its destination applier coordinates before the
production freeze. Use the SQL applier's
`Relay_Master_Log_File` and `Exec_Master_Log_Pos` fields (or
`Relay_Source_Log_File` and `Exec_Source_Log_Pos` on newer MySQL) from
the destination replication channel status if exposed. Before promotion,
and therefore before taking the Cloud SQL seed, rebuilding reverse
replication, or moving either public route to Cloud Run, record all of
the following against the same final DC boundary:

- Require the new DMS job to be in CDC, with fresh zero lag and no
  replication errors.
- On Cloud SQL, require
  `SELECT GTID_SUBSET('<FINAL_DC_GTID_SET>', @@GLOBAL.gtid_executed);`
  to return `1`. Cloud SQL may have additional GTIDs.
- Require destination-side evidence that Cloud SQL applied through the
  recorded DC binlog file and position. Source or receiver read positions,
  zero lag, and GTID containment alone do not prove application through
  those coordinates.

Recheck that the DC source boundary has not moved before promoting the
new DMS destination. If any check fails, the evidence is unavailable,
or the DC boundary has changed, keep writes frozen and do not proceed.

#### Adopt and verify the return target

Before adopting the fresh destination, confirm the Terraform inputs
still set `maintenance_mode = true` and `quartz_enabled = false`, then set
`cutover_reverse_replication_verified = false` and
`cutover_reverse_replication_instance_name = null`. Clearing the
attestation while keeping the former normal-mode inputs would fail
Terraform validation. Pause concurrent Terraform runs and
back up state via the approved backend workflow. Detach the former instance
from state without deleting it. Reconcile its instance-scoped SQL user
state too: do not let Terraform delete users from the fenced former
instance. Import users already present on the new primary at their intended
addresses; review any missing user creation separately while writes remain
frozen. Set `cloud_sql_instance_name` to the promoted instance name in the
environment's Terraform inputs and import that instance into the existing
resource address:

```sh
terraform state rm 'google_sql_database_instance.snowman'
terraform import 'google_sql_database_instance.snowman' "projects/${PROJECT_ID}/instances/${PROMOTED_INSTANCE}"
```

Use the same environment inputs on import and plan. Before any apply,
require the reviewed plan to show no replacement or deletion of either
instance. Verify that the instance and connection name outputs, both
workload IAM database users, and both connector URLs name the promoted
instance. Keep the former primary fenced and stop if the handoff or
workload target cannot be verified.

A logical copy alone cannot satisfy the applied-position gate. If a logical
copy is used to prepare a new replication baseline, verify destination
GTID containment and capture a fresh fenced DC boundary for the replication
applier to prove before proceeding. Do not mark unapplied GTIDs as executed.

Before any maintenance revision apply or route change that can expose
maintenance on the main API, start time-bounded Cloud Monitoring snoozes
for the Cloud Run API backend 5xx and main signed-in IAP synthetic paging
alerts. Keep public uptime and DC alerts active, and continue checking
signed-in reads while the main hostname still serves DC. End both snoozes
if return is abandoned, before any route rollback. Complete step 1 of the
API fence handoff below before applying the connector and revision changes
that depend on workload IAM.
In both planned and forced return, keep both DC routes and any active
API deny in place while deploying a **new** Cloud Run maintenance revision
with `maintenance_mode = true` and `quartz_enabled = false`. The revision
previously pinned during planned failback still points to the former
database, even after the state import. Review the interactive plan and
reject unrelated changes or changes to the fences. Confirm the new revision
is ready and inspect its live `JDBC_URL` against the promoted instance's
`cloud_sql_connection_name`; require `MAINTENANCE_MODE=true` and
`QUARTZ_ENABLED=false`. Replace `MAINTENANCE_REVISION` with that revision's
name, pin it to 100% of Cloud Run traffic, clear older tags, and verify the
live pin and that older revisions and Quartz work have drained as in the
planned failback. Stop if the new revision cannot be deployed, verified or
pinned. Verify both workloads can connect and log in to the adopted
instance, then complete steps 2 and 3 of the API fence handoff below.

#### Hand off the Cloud Run API fence

Before using this handoff in production, rehearse it in staging on the
primary Cloud Run API policy and, if configured for the return, the
pre-DNS policy. The #92 release workflow (first cutover and DC return)
and the operator promotion helper must check the exact expression for
each backend independently. Keep the primary expression below for
`snowman`; for `snowman-predns`, supply the nonempty value of
`terraform output -raw predns_priority_10_expression` from the applied
workspace to both gates as their expected expression. Keep their live
policy attachment, enforced priority-10 `deny(502)`, and no higher-priority
enforced rule checks. If pre-DNS is present and either #92 gate still
expects the primary expression there, stop before release or promotion
and use a reviewed #92 revision that supports the separate expectation.
Do not weaken the pre-DNS fence to make an older gate pass.

In the Cloud Run-only PITR rehearsal, enter step 2 with
`forced_failback_fence = true`,
`cutover_reverse_replication_verified = false`, and
`cutover_reverse_replication_instance_name = null`. Record live policy
evidence from each applicable policy after step 2 and again after step 3:
each must show a non-preview priority-10 `deny(502)`. On the primary,
require the exact expression
`(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')`.
The path clause also denies legacy project deletes sent with GET or HEAD;
it does not affect ordinary reads. On pre-DNS require
`request.method != 'GET' || !request.path.matches('^(PATH1|PATH2)$')`
with the alternation containing only the configured exact
`predns_read_probe_paths`. Confirm priority 0
is present in the first check and absent in the second, with priority 10
unchanged. Rehearse the return-from-DC checks in step 3 and retain the
matching request logs. Do not proceed in production without passing
staging evidence for the primary and for pre-DNS if configured for
the return.

**Priority-10 log evidence:** Send a signed `GET /project/{id}/delete`
using a verified unused numeric project ID, and a signed non-GET/HEAD
write canary with disposable data. Require HTTP 502 and a matching load
balancer request log for each denial. On pre-DNS also exercise HEAD on an
allowed probe path and GET on an unlisted numeric fixture path. Correlate the exact hostname,
method, path, and a unique non-secret User-Agent for each probe.
Require `jsonPayload.enforcedSecurityPolicy.outcome="DENY"`,
`jsonPayload.enforcedSecurityPolicy.name` equal to `snowman` on the
primary or `snowman-predns` on pre-DNS,
`jsonPayload.enforcedSecurityPolicy.priority=10`, and
`jsonPayload.statusDetails="denied_by_security_policy"`. A 502 by itself
does not prove that Cloud Armor enforced this rule. Keep routine writers
and CI paused and the fence in place if either log is missing or differs.

Keep maintenance on, Quartz off, both routes unchanged,
and routine Liquibase runs, client writes and CI paused. For each step,
save a fresh plan with `terraform plan -out=FILE`, inspect it with
`terraform show FILE`, and apply only the reviewed file with
`terraform apply FILE`. Use separate files, store them securely and stop
if a plan or live check does not match the step.

1. **Restore workload IAM.** Have the DBA restore the recorded workload
   MySQL grants at their original scopes and verify them with
   `SHOW GRANTS`. Clear `cloud_sql_failback_fence`. If the forced deny
   is active, keep `forced_failback_fence = true` and set
   `restore_workload_iam_under_forced_deny = true`. Verify the live
   priority-0 deny on the primary and configured pre-DNS policies before
   and after the IAM apply. Save a plan with
   `-target=google_project_iam_member.cloud_sql`. The only permitted
   resource changes are creating missing grants or, with maintenance on,
   Quartz off and the forced deny live (or the priority-10 write deny
   live after DC retirement), replacing any of the four grants
   still scoped to the former instance. Such replacements may change only
   the condition's instance name, not the project, member, role, condition
   title or description. Do not allow standalone deletes, SQL user changes,
   or any other resource change. Set `FORMER_INSTANCE` to the recorded
   former instance name and run this gate before applying the reviewed file:

   ```bash
   set -o pipefail
   terraform show -json workload-iam-restore.tfplan |
     jq -e --arg former "$FORMER_INSTANCE" -f workload-iam-restore-plan.jq
   ```

   Stop if the gate fails. After IAM propagates, verify all four grant
   conditions name only the adopted instance, with no effective access
   to the former primary through any direct, inherited or group grant.
2. **Install and verify the priority-10 write deny.** After verifying the
   new maintenance pin and both workloads' login to the adopted instance, set
   `return_api_read_only = true` without changing the forced fence or
   IAM restoration input. The only permitted changes are adding the
   priority-10 rule on the primary and adding the temporary CI policy-read
   access if configured. The permanent pre-DNS rule must not change. Describe
   each live policy, confirm any forced deny is unchanged, and record the
   non-preview `deny(502)` with
   the exact expression for each policy above. Verify the primary rule
   leaves ordinary GET/HEAD reads to the normal policy and the pre-DNS
   rule leaves only the exact GET probes; while the
   priority-0 rule is present it still denies all methods, so a request
   cannot prove enforcement of priority 10 yet.
3. **Remove only the forced edge deny, if active.** After recording step
   2, set `forced_failback_fence = false` and reset
   `restore_workload_iam_under_forced_deny = false`. In the saved plan,
   require the verified priority-10 rule to exist both before and after
   on every affected policy. Reject a plan that installs it while removing
   the priority-0 rule, or changes IAM, routing, or anything else. After
   applying, confirm the priority-0 rule is absent and the priority-10
   rule is unchanged. For PITR, use the primary-host-only recovery
   canaries in the [PITR procedure](#outage-forced-failback-fence) instead
   of the HTTP checks here. For a return from DC in either the staging
   rehearsal or production, once each applicable API hostname reaches
   its Cloud Run policy and serves the verified non-maintenance revision,
   collect the priority-10 log evidence above and require a signed
   `GET /user/{id}` to return HTTP 200 with the expected record. Use a
   configured read-probe fixture path and principal for the pre-DNS read.
   A hostname still routed to DC cannot exercise the Cloud Run policy.
   For a primary-only return (`predns_hostname` is unset or the pre-DNS
   hostname has been retired), require only primary evidence and skip
   all pre-DNS fence probes.
   If pre-DNS is configured for the return, require evidence from both
   hosts. Before the pre-DNS probes, verify the password-query exclusions
   above cover the load balancer on all applicable sinks and keep routine
   traffic paused. Describe the pre-DNS backend and require
   `logConfig.enable = true` and `logConfig.sampleRate = 1.0`
   before probing. Terraform keeps full request logging enabled for
   the life of that backend.
   If any check fails, stop with routine writes and CI paused. Keep the
   return deny active through all shift and post-switch checks.

#### Rebuild reverse replication for the return target

While the priority-10 API deny is live on each configured Cloud Run
API policy and before starting Cloud Run Quartz,
rebuild DC reverse replication. Confirm DC local and operator writes
remain frozen and DC Quartz is still off. Recreate or verify the
dedicated Cloud SQL replication account, Secret Manager version and grants,
using the reverse-replication procedure under
[Before cutover](#before-cutover-to-the-promoted-cloud-sql-instance).
After reconciliation and account grant changes, capture the executed GTID
set of a consistent Cloud SQL application-data seed as the return boundary.
Restore or reconcile DC to that seed and verify the baseline; do not reuse
the previous cutover GTIDs or mark unreconciled GTIDs as executed. Use the
same version-specific channel configuration, system-schema filter and GTID
auto-positioning. Use the return target's exact Cloud SQL certificate
hostname and verified pinned CA, and pass the
[channel TLS metadata check](#check-reverse-channel-tls)
before starting the rebuilt channel. Require both threads running without
errors, DC `GTID_SUBSET('<RETURN_BOUNDARY_GTID_SET>', @@GLOBAL.gtid_executed) = 1`,
and zero lag. If any evidence is missing, stop and keep writes frozen.
When a CI deploy account is configured, installing the priority-10 deny grants it
`compute.securityPolicies.get` while the return write block is enabled.
Cloud Armor policies do not expose resource-level IAM or a supported
resource-name condition for policy gets, so this one read permission is
bound at project scope. CI can describe the `snowman` policy and check for
the non-preview priority-10 `deny(502)`; it cannot list or modify policies.

The return job calls a tagged `run.app` URL; do not assume it works with
the default URL disabled. First verify `dc_failback.route_health = true`
and that public health reaches DC. Keep that route until tag access is
`disabled` and the public Cloud Run invoker is restored. Set
`return_tag_access = "prepared"` in a
separate interactive apply. This removes the `allUsers` invoker used by
Cloud Run's public health route while leaving its default URL disabled.
Check the live service policy and effective invocation access:

```sh
gcloud run services get-iam-policy snowman --project="$PROJECT_ID" --region="$REGION"
gcloud asset analyze-iam-policy --organization="$ORG_ID" \
  --full-resource-name="//run.googleapis.com/projects/${PROJECT_ID}/locations/${REGION}/services/snowman" \
  --permissions=run.routes.invoke --expand-roles --expand-groups --format=json
```

Terraform checks direct service bindings in `private`: the IAP service
agent and the configured verifier are the only allowed invokers. The
configured CI deploy-only binding is also allowed; other direct roles
are rejected, including unreviewed custom roles. The service policy does
not show grants inherited from the project, folders, or organization.
Have an operator with organization-wide IAM and group visibility check
those grants using the analyzer, including custom roles, group membership,
and any conditions that could grant invocation while the tag is open.
The only expected inherited grants are these documented Google-managed
service agents on the **same Snowman project**, if present:

| Service agent (`PROJECT_NUMBER` is the live numeric project number) | Default project role |
| --- | --- |
| `service-PROJECT_NUMBER@gcf-admin-robot.iam.gserviceaccount.com` | `roles/cloudfunctions.serviceAgent` |
| `service-PROJECT_NUMBER@serverless-robot-prod.iam.gserviceaccount.com` | `roles/run.serviceAgent` |
| `service-PROJECT_NUMBER@gcp-sa-monitoring-notification.iam.gserviceaccount.com` | `roles/monitoring.notificationServiceAgent` |

These roles include `run.routes.invoke`; see Google's
[service agents reference](https://cloud.google.com/iam/docs/service-agents).
This exception does not grant any permissions. Do not accept other roles,
accounts from other projects, or grants on a parent even for the listed
agents. Keep the direct-service policy check unchanged.

Archive the analyzer result. After confirming the analysis is complete,
record **every** effective inherited invocation grant (including through
expanded groups) in `inherited-invokers.json`: an array of objects with
`member` (full IAM identity, including the prefix), `role` (full role
name), and `scope` (attachment as `projects/NUMBER`, `folders/NUMBER`, or
`organizations/NUMBER`). Do not omit unexpected grants or include direct
service bindings in this file. Use `[]` only if a complete analysis finds
no inherited grants. From this Terraform root, require exit zero from:

```sh
jq -e --arg project_number "$PROJECT_NUMBER" -f return-tag-inherited-invokers.jq inherited-invokers.json
```

Stop if the analysis is incomplete, any grant cannot be verified, or the
allowlist check fails. Keep public health routed to DC and do not set
`return_tag_access = "private"` until both checks pass.

The fixed verifier job sends only `GET /health` and `GET /app/info` to
the exact `return-check` origin, without following redirects. Run it
without execution overrides. Never put the dedicated verifier account
in any IAP, admin or writer allowlist, directly or through a group or
inherited grant. Keep it separate from CI, the job operator and the
synthetic probe. Do not issue service account keys or grant anyone
token creation or impersonation for the verifier except the platform
access required to run the fixed job. Verify these restrictions before
opening tag access.

The verifier connects directly from the VPC and bypasses Cloud Armor.
Cloud Run Invoker is service-wide and cannot restrict methods, paths, or
tags. Use a build containing #89 at `edbc402` or its equivalent: on Cloud
Run, the app requires a verified IAP JWT on every path except exact
`/health`, `/health/` and `/app/info`. That includes reads on protected
paths and writes to `/employee`. A Cloud Run invoker token is not an IAP
assertion, so the app rejects an unsigned direct call to a protected route
on `return-check`, including `POST /client/new`. The exceptions do not
depend on IAP at the app; keep the direct tag protected by Cloud Run ingress
and IAM. Remove the temporary verifier invocation grant and disable private
tag access after verification and promotion as described below.

The verifier's `GET /app/info` carries a Cloud Run invoker token but no
IAP assertion. The app's shared `API_UNSIGNED_MAX_CONCURRENT_READS`
limit (default 4) covers unsigned DC `/project` and `/app/info` reads,
not Cloud Run requests. Excess DC reads return HTTP 503 with
`Retry-After: 1`; signed reads and `/health` are exempt. The pinned
job does not retry internally: any 503 fails the execution. Leave public
routing and write fences unchanged. After investigating, run the same
fixed job again without overrides within the verification deadline.
Require a fresh, successful execution against the same candidate.

Keep the read-only DC listener serving public traffic. Before starting
Cloud Run with Quartz enabled, record the stopped DC scheduler's
`INSTANCE_NAME` and use the cutover freshness query on Cloud SQL above.
Require zero check-ins newer than 22.5 seconds; leave stale DC rows for
Quartz recovery. Keep CI and client writes paused. Terraform does not
configure Cloud Run traffic allocation. Before the Terraform apply, pin 100% of
traffic to the exact, verified maintenance revision (not `LATEST`) and
clear revision tags so the next revision is deployed with no serving traffic:

```sh
gcloud run services update-traffic snowman --to-revisions="${MAINTENANCE_REVISION}=100" \
  --clear-tags --project=PROJECT_ID --region=REGION
gcloud run services describe snowman --project=PROJECT_ID --region=REGION \
  --format='yaml(status.latestCreatedRevisionName,status.latestReadyRevisionName,status.traffic)'
```

Confirm the only traffic target is the named maintenance revision at 100%,
not a target following latest. Only after the rebuilt reverse channel has
passed the GTID and zero-lag checks and the pre-start Quartz checks above
pass, set `cutover_reverse_replication_verified = true` with
`cutover_reverse_replication_instance_name` equal to the promoted return
instance's `cloud_sql_instance_name`. Set `maintenance_mode = false`, `quartz_enabled = true`,
and `return_tag_access = "private"`. Repeat the saved-plan image check
above with these candidate inputs, then use a fresh interactive apply
without a plan file. Keep
the return API write deny and both DC routes in place. This temporarily enables
`run.app` without changing internal-and-load-balancer ingress or
restoring the public invoker. Reject a plan that changes traffic allocation.
Recheck that traffic
still goes only to the maintenance revision, and that the latest created
and latest ready revisions are the same new revision. With
`RETURN_REVISION` set to that exact revision, inspect its resolved
image digest and runtime settings:

```sh
gcloud run revisions describe "$RETURN_REVISION" --project=PROJECT_ID --region=REGION \
  --format='yaml(status.imageDigest,spec.containers[0].env)'
```

Require the approved app image digest, `MAINTENANCE_MODE=false` and
`QUARTZ_ENABLED=true`. Then
add a temporary tag so its revision-level minimum instance starts without
receiving production traffic:

```sh
gcloud run services update-traffic snowman --update-tags="return-check=${RETURN_REVISION}" \
  --project=PROJECT_ID --region=REGION
```

Confirm the tag has no traffic allocation and the maintenance revision
still has 100%. Do not route any load-balancer hostname to the tag. Read
`TAG_URL` from the exact `return-check` traffic target and `SERVICE_URL`
from the live untagged service URL corresponding to that tag URL
(the same hostname without the `return-check---` prefix).
Check the live tag-to-revision mapping using the Cloud Run API, not the
health response. Run the following immediately before and after executing
the job; require it to print `true` both times:

```sh
gcloud run services describe snowman --project=PROJECT_ID --region=REGION \
  --format=json | jq -e --arg revision "$RETURN_REVISION" --arg url "$TAG_URL" '
  [.status.traffic[] | select(.tag == "return-check")] |
  length == 1 and (.[0] | .revisionName == $revision and .url == $url and (.percent // 0) == 0)'
```

Cloud Run routes that tag URL only to the mapped revision. Keep CI paused
and have no other operators or automation modify the tag until the
verification completes. In the Terraform inputs, set:

```hcl
return_verification_target = {
  tag_url           = "EXACT_TAG_URL"
  service_url       = "EXACT_SERVICE_URL"
  expected_revision = "EXACT_RETURN_REVISION"
  invoker_member    = "user:APPROVED_OPERATOR_EMAIL"
}
```

Review this targeted interactive apply; it must only provision the
verifier job and its dependencies and IAM grants, not modify the app
revision, routing, traffic allocation, or edge policy:

```sh
terraform apply \
  -target='google_cloud_run_v2_job_iam_member.return_verification' \
  -target='google_cloud_run_v2_job_iam_member.ci_return_verification' \
  -target='google_cloud_run_v2_service_iam_member.return_verification'
```

After IAM propagation and the pre-execution tag check, the designated
operator or configured CI deploy account runs the stored job without
overrides via the Cloud Run v2 API. Use the execution named in the response,
not a project-scoped CLI list or a wait on the regional long-running
operation. Start one execution only:

```bash
run_api() (
  { set +x; } 2>/dev/null
  local token
  token=$(gcloud auth print-access-token) || return
  curl --fail --silent --show-error --max-time 30 --header @- "$@" \
    <<< "Authorization: Bearer $token"
)
RUN_API=https://run.googleapis.com/v2
JOB_RESOURCE="projects/$PROJECT_ID/locations/$REGION/jobs/snowman-return-verification"
RUN_BODY=
JOB_CONFIG=$(run_api "$RUN_API/$JOB_RESOURCE") &&
  RUN_BODY=$(jq -ce --arg revision "$RETURN_REVISION" --arg tag_url "$TAG_URL" \
    --arg service_url "$SERVICE_URL" --rawfile probe verify-return-revision.py \
    -f return-verification-job.jq <<< "$JOB_CONFIG") || { RUN_BODY=; false; }
```

Run this from the Terraform directory. Require the job configuration gate
to pass: its stored literal `EXPECTED_REVISION`, `TAG_URL` and `SERVICE_URL`
must match the intended revision and the two URLs read from the live
service above. Its Python command and inline script must also match the
fixed verifier in this checkout. The gate returns only the nonempty etag
from that checked configuration as the run request body. If the read or
comparison fails, do not execute it; fix the target and repeat both checks.
After the gate passes:

```sh
set -o pipefail
EXECUTION=$(run_api --json "${RUN_BODY:?Read and verify the current job first}" "$RUN_API/$JOB_RESOURCE:run" |
  jq -er --arg project_id "$PROJECT_ID" --arg project_number "$PROJECT_NUMBER" --arg region "$REGION" -f return-verification-execution.jq)
```

Use the live numeric `PROJECT_NUMBER` verified above. The response may name
the execution with either the project ID or that project number; preserve
the returned resource name and require the same region and job.
On an etag conflict, repeat the read and gate; never retry without the
checked etag. Stop and investigate if the run command fails or the execution name is
missing; do not substitute a previous execution. Poll the exact execution
with `run_api "$RUN_API/$EXECUTION"`, allowing for initial propagation.
Require the named execution's `completionTime`, `taskCount = 1`,
`succeededCount = 1`, and a `Completed` condition with
`state = CONDITION_SUCCEEDED`. A failed execution or no successful
terminal status by the verification deadline blocks the return.
The v2 execution GET checks `run.executions.get` on the execution, which
inherits the job grant. The v2 job's `/executions` LIST checks
`run.executions.list` on its parent job; that is not the project-scoped
list used by the CLI. No override, cancel, job update, or operations
polling permission is granted. An observer with existing logs access can
inspect the probe logs.
Require job success: authenticated HTTPS `GET /health` returns HTTP 200,
`status: UP`, and a `revision` equal to `EXPECTED_REVISION`. Use an app
image that reports Cloud Run's `K_REVISION` in that response, as in #92
at `e25648d`; a status-only image cannot pass. `GET /app/info` returns HTTP 200 and the
expected app-info JSON (integer `id` and string or null `version`), with
no redirects. Also verify startup and
Quartz initialization in revision-scoped logs. Use the freshness query
to confirm one fresh `snowman` row per running Quartz-enabled instance of
that revision, matching `INSTANCE_NAME` to the startup logs, and no other
fresh rows. Confirm the recorded DC scheduler row is gone after recovery
by inspecting `QRTZ_SCHEDULER_STATE` with `SCHED_NAME = 'snowman'` but
without the freshness filter. Verify
in staging that a caller outside the VPC cannot invoke the direct tag or
service URL. If any check fails, leave both public routes on the live
DC app, keep Cloud Run traffic pinned to maintenance and writes frozen,
and perform the verifier, tag, and IAM cleanup below without invoking
promotion or moving routes. End both paging snoozes if return is abandoned.
Do not stop the serving DC app or resume its scheduler while the Cloud Run
scheduler could be active.

On success, keep the verifier job, exact successful execution, and
`return-check` mapping live while promoting. Leave both public routes on
DC, keep routine writes and CI paused, and keep the priority-10 write
deny live. Pass the fairness-cap and shared-limit check on the exact
writable `RETURN_REVISION` before invoking the traffic-shifting helper.
Save the exact execution response and run #92's operator
helper from its checked-out revision. Set `APP_DIGEST` to the approved app
digest, `APPROVED_RETURN_VERIFIER_DIGEST` to the independently approved
`sha256:…` digest used in `return_verification_image`, and `PR92_CHECKOUT`
to the checkout path. Read the adopted Cloud SQL instance name from the
current Terraform workspace; it must match the recorded return target:

```sh
SQL_INSTANCE=$(terraform output -raw cloud_sql_instance_name) &&
  run_api "$RUN_API/$EXECUTION" > return-verifier-execution.json &&
  CLOUD_RUN_SERVICE=snowman GCP_PROJECT_ID="$PROJECT_ID" GCP_REGION="$REGION" \
  APPROVED_RETURN_VERIFIER_DIGEST="$APPROVED_RETURN_VERIFIER_DIGEST" CLOUD_SQL_INSTANCE_NAME="$SQL_INSTANCE" \
  HEALTH_HOST="$PRIMARY_HOST" bash "$PR92_CHECKOUT/scripts/cloud-run-promote-return.sh" \
  --operator-verified "$MAINTENANCE_REVISION" "$RETURN_REVISION" "$APP_DIGEST" \
  return-verifier-execution.json
```

1. The helper re-reads the live execution and tag, checks the exact
   revision and digest and the live deny on each configured backend
   against its own expression from the [API fence handoff](#hand-off-the-cloud-run-api-fence),
   and pins 100% of Cloud Run
   traffic to `RETURN_REVISION` while retaining the tag. Only at its
   `verifier-removed` prompt, clear `return_verification_target` and apply
   with the same cleanup targets above, adding
   `-target=google_cloud_run_v2_job.return_verification` explicitly.
   Verify the job and its live grants are gone, then acknowledge the
   prompt. On a failed preflight, do the same job cleanup and remove the
   tag manually without unpinning maintenance.
2. After confirming the tag is gone, record the database clock in epoch
   milliseconds with
   `SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3)) * 1000 AS SIGNED);`.
   Set `return_tag_access = "prepared"` and apply to disable the default
   URL before restoring the public invoker. Verify no tags remain and the
   default URL is disabled, then apply `return_tag_access = "disabled"`
   to restore the health invoker. If promotion passed and
   `RETURN_REVISION` still has 100%, set both `dc_failback.route_health`
   and `dc_failback.route_api` to false and clear
   `dc_failback.write_canary_verified` in an interactive apply. Acknowledge
   `routes-ready` only after the routes are on Cloud Run. Do not route the
   public API to the maintenance revision during promotion.
3. Require the helper's HTTPS health check to report `UP` for the exact
   revision. Run the signed GET and write-deny canaries from the
   [API fence handoff](#hand-off-the-cloud-run-api-fence), and require a
   fresh Quartz check-in from every serving instance, strictly later than
   the checkpoint and within 22.5 seconds, before
   acknowledging `checks-passed`. If the helper, route change, or any
   check fails, keep the rule enabled and writes frozen, confirm the
   maintenance pin is restored, and restore both public routes to the
   still-running DC app. In the same interactive apply, set
   `dc_failback.route_health = true`, `dc_failback.route_api = true`,
   `dc_failback.api_read_only = true`, and
   `dc_failback.write_canary_verified = false`, even if the failed switch
   left the prior canary attestation in place. End both snoozes before
   applying the rollback; confirm DC health and signed-in reads before
   investigating.
4. After the main hostname serves the verified revision and all checks
   pass, use the same helper with
   `--restore-latest-after-dns "$RETURN_REVISION"` and the same environment.
   It requires that the latest created and ready revision names both equal
   the verified revision, and confirms that 100% latest-ready traffic still
   resolves to it. If the check fails, keep the verified pin, maintenance
   available, and writes frozen. Recheck public health, signed-in reads,
   and the write deny before ending both snoozes. Then drain and stop
   the DC app and confirm its JVM has exited.

#### Verify live reverse replication

For either return or PITR, keep routine writes frozen and use
`snowman_replication_probe.markers`. Repeat the
[channel TLS metadata check](#check-reverse-channel-tls) on the live DC
channel before this marker test. Verify the table is present on both Cloud
SQL and DC MySQL and is not excluded by the live reverse channel's
filters using the version-specific status command above.
Confirm a run-specific marker is absent
on both databases. In one transaction, insert and commit just that marker
on Cloud SQL. Record the transaction's GTID from the source binlog and require
DC MySQL to have executed it and contain the exact marker row. Then delete
only that marker on Cloud SQL in a separate committed transaction. Record
its GTID, verify DC executed both GTIDs with `GTID_SUBSET` against
`@@GLOBAL.gtid_executed`, and confirm the marker is absent on both databases.
Do not treat GTID execution alone as proof that the row change replicated.

Recheck that both reverse-replication threads are running without errors,
DC still contains the fresh GTID boundary, and lag is zero. Keep writes
frozen and the write denies on if any marker or replication check fails.

For a return from DC, keep `return_api_read_only = true` through this
check. If browser or programmatic writers are in scope, run their production canaries
using the isolated final-hostname listener after this check passes.
After all applicable canaries pass,
[close the isolated listener](#close-the-isolated-browser-listener) if used.
Only then set
`return_api_read_only = false`
and interactively apply the Cloud Run API policy change and remove the
temporary Cloud Armor read grant. Then resume
client writes and CI. Restore any needed revision tags only after verifying
which revisions they expose.
