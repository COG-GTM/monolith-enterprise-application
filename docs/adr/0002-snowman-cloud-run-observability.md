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
triage. When a programmatic OAuth client is configured, a Cloud Monitoring
synthetic monitor also checks a signed-in read through IAP. The Cloud Run
function mints a Google-signed OIDC ID token from the metadata server using its
dedicated same-project runtime identity supplied through the foundation's
`iap_synthetic_probe_service_account_email` input, and the foundation's
`iap_programmatic_client_id` output as the audience. Foundation grants the
identity access only to exact `/app/info` on the main IAP backend and on the
optional DC verification backend, where Cloud Armor allows only GET on that
path. The main monitor targets the main API hostname. Terraform requires
both probe inputs to configure DC verification, which adds a second monitor
using the same source and identity to check the DC hostname without paging.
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
  Rejections before backend dispatch are outside the SLOs. Cloud Run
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
backend-scoped IAP grants on the main API and, when configured, DC verification
backends; no new public path, log export or retention policy
is introduced. The Terraform applying identity needs project Role Administrator
(`roles/iam.roleAdmin`) or equivalent permissions, including
`iam.roles.create` and `iam.roles.get`, to manage the probe's custom build
role. The build account has only log entry creation at project scope; its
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
include two SLOs, seven other policies (including the foundation's API
backend 5xx policy), one dashboard
and three project log-based counters; check pricing for condition evaluation and
time series volume using expected log and request rates. No new Snowman app
instances or log sinks are planned.

## Operations

The Snowman service owner and on-call rotation are TBD as in ADR 0001. The
[Terraform README](../../infra/gcp/README.md#cloud-run-observability) documents
signals and staging verification using the cloud-ready build's log events. To stop
delivery without changing application traffic or the existing probe, remove the
channel IDs and review the resulting policy-only plan.

During health-only failback the public probe reports DC readiness, while the
IAP-protected API still goes to the Quartz-off Cloud Run revision. Public
uptime paging stays enabled during drain and DC startup: `/health` still
uses Cloud Run until DC passes its Quartz recovery, direct health, canary
write, and both hosts' IAP checks. Use the Quartz-off revision from PR #89 `b3b6c95` or later and
confirm older revisions and in-flight Quartz jobs have drained before
starting DC. The IAP synthetic read checks Cloud Run at the main hostname until
API cutback. Check fresh results from both monitors, then follow the pre-handoff
runbook to verify authenticated `GET /app/info` on both hosts as the probe
account and `GET /user/USER_ID` on DC as an authorized caller. API burn alerts and
the Cloud Run p95 alert stay active. A green public probe
does not prove that the API is healthy. The independent Cloud Run API backend 5xx policy routes
to the same on-call channels. It depends on API traffic, not on the probe, and
defaults to alerting when the 5xx rate exceeds 5% for five minutes; both values
are configurable.

If post-switch verification fails, return `/health` to Cloud Run immediately.
When returning traffic to Cloud Run, restore and verify public uptime and any
shifted API routes on the healthy Quartz-off revision before stopping DC.
Confirm the DC app and its Quartz reporting job have stopped before
re-enabling Cloud Run Quartz; then verify health and IAP again.

## Policy exceptions requested

| Rule | Resources | Justification | Expiry |
| --- | --- | --- | --- |
| Approved infrastructure is AWS-only | GCP Cloud Monitoring, Cloud Logging, and the signed-in synthetic monitor's Cloud Run function, build, storage and IAP grant | Use native telemetry and the existing migration/on-call integration | As determined by ARB for the migration exception |
