# AB-660: Snowman pilot authorization and data handling

## Scope and consumer sign-off

The repository and [AB-658 discovery](ab-658-baseline-inventory.md) establish no
live workload, traffic or known REST consumers. Treat staging and pilot as
synthetic-only; do not copy a legacy database. If a consumer or live workload is
identified, stop and have the owner confirm the auth flow and the contract below
before shared-environment sign-off. Application and platform owners and Security
must sign off on both the subject assignments and staging evidence; no external
consumer or staging approval is claimed.

`GET /user/{id}` now returns exactly `userId` and `username` to administrators.
`password`, `email`, `firstName` and `secondName` are omitted, not null.
The narrowed SQL projection no longer reads the password or the incorrect
`lastname` column. Invalid numeric IDs return 400; missing users return 404.
Writes retain their existing input binding; create/update have no persistence
implementation and must not be used for account provisioning. No login, local
password verification or reset endpoint exists. Use pseudonymous usernames.

## Caller authorization matrix

Cloud Run must use internal-only ingress, IAM invoker checks enabled, and no
`allUsers` or `allAuthenticatedUsers` binding. Grant `roles/run.invoker` on the
specific **service** only to named, platform-approved workload identities
impersonated by approved operators or runners. Application roles are not Cloud
Run IAM/administrative roles. Cloud Run deployment and DB migrations use separate
least-privilege identities with no application administrator assignment.

| Caller | Cloud Run ingress | Exact probe and OpenAPI/Swagger UI GETs | Exact `GET /health` and `GET /app/info` | All other application requests, including `/user`, `/cache`, employee/client/project records and mutations |
| --- | --- | --- | --- | --- |
| Unauthenticated at Cloud Run, non-invoker, or outside approved ingress | Denied before application | — | — | — |
| Invoker with missing, invalid, expired, or wrong-audience app token | Allowed | App 200; no app token required | App 401 | App 401 |
| Invoker with verified app identity but no role | Allowed | App 200; no app token required | App 403 | App 403 |
| Assigned status operator | Allowed | App 200; no app token required | Allowed | App 403 |
| Assigned app administrator | Allowed | App 200; no app token required | Allowed | Authorized; normal route and method handling still applies |

The unauthenticated application GETs are `/actuator/health/liveness` and
`/actuator/health/readiness`, `/v3/api-docs` and its Swagger config, and the
Swagger UI entry and exact required assets listed in `SnowmanAccessFilter`.
HTTP 200 is the normal success status; an unhealthy probe can return 503,
and the Swagger UI entry redirects to its index. These routes do not make
Cloud Run public. Keep the current pilot probe and ingress settings until
Platform and Security approve the new exposure.

Populate `SNOWMAN_OPERATOR_SUBJECTS` and `SNOWMAN_ADMIN_SUBJECTS` with disjoint
comma-separated numeric IAM service account unique IDs (not emails). Get each
ID via `gcloud iam service-accounts describe ACCOUNT --format='value(uniqueId)'`
and record the binding for review. Empty allowlists grant no role. The app
verifies Google ID token issuer, RS256 signature, time claims and audience
using Google's HTTPS public certificate endpoint; a key-fetch failure denies
the request with 503. Grant only the runtime egress required to use this endpoint.

For application routes that require authentication, use two audience-bound
tokens minted for the same approved service account:
`X-Serverless-Authorization: Bearer <Cloud Run service URL audience>` for IAM,
and `Authorization: Bearer <SNOWMAN_TOKEN_AUDIENCE>` for the app. Set
`SNOWMAN_TOKEN_AUDIENCE` to a stable HTTPS identifier unique to the environment
and distinct from the service URL; it need not resolve. Cloud Run checks only
the first header when both are present and may strip its token signature before
forwarding; the servlet only trusts the separately signed application token.
It does not infer roles from caller-supplied identity headers, names, or emails.
Audit subject is the application token's verified subject, not an assertion
that the two tokens' subjects were compared; possession of each token is a
separate requirement. Do not share or forward either token to another service.

Privileged access attempts produce `event=snowman_access` with a fixed action
category, verified subject (or `unverified`), outcome and HTTP status. The app
also records denied status checks. Neither URI parameters, query, body, tokens
nor exceptions are included. Restrict access to logs that include principal IDs,
and correlate with Cloud Run IAM/configuration audit and request logs.
Reporting emits outcome and optional aggregate counts, never raw records or
exception values. The existing reporting provider is a stub and logs
`outcome=unavailable`; this is not evidence of a completed report.

## Database credentials and fixtures

- Use separate, least-privilege app and Liquibase DB identities (no runtime DDL);
  prefer approved Cloud SQL IAM DB authentication when supported by all clients,
  otherwise use independently rotated credentials from Secret Manager.
  Keep JDBC and migration credentials out of build arguments, images, checked-in
  config, logs, shell history and evidence. Verify TLS and encryption at rest
  with the platform owner. The legacy JDBC and Maven local defaults are demo
  values and **not deployable settings**. Moving raw JDBC and all DB entrypoints
  off these defaults, injecting secrets and restricting DB permissions are
  shared-deployment gates with the AB-657 runtime/data workstreams.
- The legacy nullable `user.password` column is short and not a password store
  suitable for real users. Leave it null, never import passwords, and use IAM
  for pilot authentication. Any future local authentication requires a separate
  reviewed design with per-user salted password KDF (e.g. Argon2id), rotation
  and reset controls; do not re-enable plaintext account seeding or reuse the
  legacy column length.
- Shared releases run only `db/liquibase-changelog-schema.xml` (schema and app
  version). Legacy demo employees, clients, projects, role lookup and accounts
  are exclusively in `db/liquibase-changelog-local-demo.xml`, for disposable
  local DBs only. Do not use it in staging. An old database that ran the fixture
  changesets still contains those rows; changing the root does not delete
  anything. For the pilot provision a fresh empty database; stop if old demo
  changesets or unexpected data are present. Add approved non-personal lookup
  rows explicitly if exercising employee/project flows.
- Use a dedicated synthetic user for staging with a pseudonymous username and
  null password. If desired, set email/first/last fields to distinct **fabricated**
  canaries which end in `.invalid` for emails, with no resemblance to a real
  person. Set no request credentials in paths or query parameters: platform
  access logs can record URLs. Keep body/header/debug tracing disabled everywhere.

## Staging ingress and logging — not executed: requires GCP project

After ARB and platform configuration, from an approved internal runner:

1. Record the candidate image digest, revision, internal ingress, IAM check
   enabled, and sanitized service IAM policy. Verify that anonymous identities
   are absent and the runner may impersonate only the four test service
   accounts. The non-invoker must have no inherited `run.routes.invoke`;
   the unassigned account needs a temporary service invoker binding but no
   application role. Repeat an authenticated probe from outside an approved
   network; it must not reach Jetty. Check for the absence of an app audit event.
2. Apply the shared schema with the separate migration runner; validate zero
   demo users/employees/clients/projects and no demo changesets. With the
   authorized DB fixture operator insert a unique numeric id, pseudonymous
   username and sanitized canaries as described above. Record only the ID and
   row counts. Pick a different positive 32-bit user ID and confirm no row
   exists for it; reserve it for the missing-user probe. Ensure reporting is exercised in the appropriate worker role,
   not by enabling the scheduler on the shared API.
3. Set `SNOWMAN_URL`, `SNOWMAN_TOKEN_AUDIENCE`, `SNOWMAN_OPERATOR_SA`,
   `SNOWMAN_ADMIN_SA`, `SNOWMAN_UNASSIGNED_SA`,
   `SNOWMAN_NON_INVOKER_SA`, `SNOWMAN_FIXTURE_ID`, `SNOWMAN_FIXTURE_USERNAME`
   and `SNOWMAN_MISSING_USER_ID` (the confirmed absent ID). Run
   `bash scripts/check-staging-access.sh` with
   `gcloud`, `curl` and `jq` installed. It captures response bodies only in a
   private temporary file (deleted on exit) and emits HTTP status evidence.
4. Inspect only that time window and candidate revision/worker in Cloud
   Logging, e.g. using
   `gcloud logging read 'resource.type="cloud_run_revision" AND resource.labels.service_name="SERVICE" AND timestamp >= "UTC_FROM"' --project=PROJECT --format=json`
   into a restricted scratch file. Check that IAM denies never became app
   calls, that the expected operator/unassigned denies and administrator
   success/failure events have the documented category and status, and that
   reporting only emits metadata. Search app, platform and worker output for
   the synthetic canaries, any auth headers/bearer tokens, connection strings
   containing secret values, raw names, emails or records, and exception stacks
   from the induced request failure. Record counts and a redacted sample only;
   any positive match is a release blocker. Do not export raw logs or secrets.
5. Delete the fixture record by its exact ID, revoke the two temporary
   test-only identity permissions, and record approvers and evidence. Revoke
   grants and take the pilot offline on unexpected authorization or disclosure.
   Never roll back to a publicly callable or data-leaking revision.
