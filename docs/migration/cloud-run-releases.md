# Cloud Run release setup

No Google Cloud project or Workload Identity Federation (WIF) provider exists
yet. Leave the repository variable `ENABLE_GCP_DEPLOY` unset until staging is
ready. The organization’s GCP exception to its AWS-only policy must be approved
before merging or deploying this migration (ADR 0001 in [#85](https://github.com/COG-GTM/monolith-enterprise-application/pull/85)).

## GitHub and GCP configuration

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
| `GCP_DEPLOY_SERVICE_ACCOUNT` | Ticket 0 deployer service account email, not the runtime account. |
| `ARTIFACT_REGISTRY_REPOSITORY` | [#86](https://github.com/COG-GTM/monolith-enterprise-application/pull/86) output `artifact_registry_repository`: `REGION-docker.pkg.dev/PROJECT/snowman`. |
| `CLOUD_RUN_SERVICE` | Output `cloud_run_service` (`snowman`). |
| `LIQUIBASE_JOB` | Output `liquibase_job` (`snowman-liquibase` after enabling the job). |
| `HEALTH_HOST` | Terraform `domain`: the load balancer hostname, with working DNS and a valid TLS certificate. |
| `JMS_BROKER_URL` | A reachable `ssl://` broker endpoint or a fixed `failover:(ssl://broker1:61617,ssl://broker2:61617)` list. The runtime must trust each certificate. Keep credentials in the Terraform-managed `JMS_USERNAME` and `JMS_PASSWORD` secret references. |
| `CLIENT_SYSTEM_PROJECTS_URL` | Reachable `https://` endpoint template including `{clientId}`. |
| `IAP_AUDIENCE` | IAP JWT audience for the protected load balancer backend service. |

Ticket 0 must bind `roles/iam.workloadIdentityUser` on each deployer account
to its corresponding GitHub identity. Restrict the provider and binding to
this repository (prefer immutable repository/owner IDs), `refs/heads/master`
and the corresponding GitHub environment. The deployer needs Artifact Registry
Writer on the repository, permission to read and update the existing Cloud Run
service and job and execute the job, and Service Account User on the respective
`snowman-app` and `snowman-liquibase` runtime accounts. Do not issue
service-account keys or grant permission to change IAM bindings. The workflow
does not change ingress; enforce the required ingress through GCP policy.

## First rollout and ongoing releases

1. Follow the first staging rollout sequence in [#86's Terraform README](https://github.com/COG-GTM/monolith-enterprise-application/blob/devin/task-3-terraform-gcp-foundation/infra/gcp/README.md#first-staging-rollout-after-arb-approval).
   For bootstrap, build the `app` and `liquibase` targets from the reviewed
   commit and publish both images using an approved identity. Use their digests
   as `app_image` and `liquibase_image`. This pipeline updates existing
   resources; it does not provision the service or job. The staging database
   must be separate from the empty DMS destination.
2. Once staging is provisioned and configured, set the repository variable
   `ENABLE_GCP_DEPLOY` to `true`. A push to `master` deploys staging; a manual
   run with production promotion disabled can also deploy staging. If a newer
   commit has reached `master` before staging or production starts, the stale
   release stops before making cloud changes. Start a new run from current
   `master` to promote.
3. Each release pins the digests returned by pushing the tested images.
   Production must match both staging digests before making any Cloud Run
   changes. The release updates and executes the existing Liquibase job by
   digest, waits for it to succeed, then updates the app by digest. A release
   routes all traffic to the new revision and verifies that it is serving
   before probing the load balancer. The post-deploy check requires HTTP 200 and JSON
   `"status": "UP"` from the load balancer’s public `/health`. Do not run
   releases while `/health` is routed to the DC failback backend. The check
   is not a test of IAP, broker delivery or client-system connectivity. After
   the probe passes, the workflow restores latest-revision routing so future
   Terraform changes such as secret rotations can roll out. If the tested
   revision is no longer the latest ready revision, the release fails and
   leaves traffic pinned. Avoid concurrent Terraform applies during releases.
4. The workflow changes image digests and the three rollout environment
   variables; the existing network, runtime accounts, database config and
   secret references are preserved. Reconcile the digests from the run
   summary with Terraform before the next apply and review the plan so it
   doesn't remove the rollout configuration. An unsuccessful health check
   fails the workflow and blocks promotion; it does not roll back a revision
   or a completed schema change.
