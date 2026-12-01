# 0004. GCP foundation: private environments, network boundaries and workload identities

- **Status:** Proposed
- **Date:** 2026-11-30
- **ARB ticket:** TO BE CREATED
- **Authors:** AB-661 migration workstream
- **Owning team:** Cloud Platform (network, identity, keys, budgets); Snowman application owner — TBD-owner-confirm
- **Related ADRs:** [0001](0001-private-gcp-synthetic-pilot.md) (target architecture; this ADR implements its foundation)

## Context

ADR 0001 selects Cloud Run, private Cloud SQL for MySQL 8.0 and a preserved
ActiveMQ/Client System contract in **two private environments: staging and a
separate synthetic pilot. Production and live cutover are out of scope.** AB-661
defines the foundation those workloads land on. Discovery (AB-658) found no live
workload or consumers, so the scope is a synthetic pilot (finding recorded again
here). No GCP project or credentials are available, so this change is a
**reviewable Terraform proposal that has never been applied**.

## Decision

Terraform in `infra/terraform` (one module, two roots `envs/staging` and
`envs/pilot`) defines, per environment:

- **Projects/region:** one existing platform-provisioned project per environment
  (project creation stays with Cloud Platform); single region `us-central1`,
  enforced by `gcp.resourceLocations`.
- **Network:** custom VPC, no default internet route, no Cloud NAT, no external IPs
  (`compute.vmExternalIpAccess`). Workload subnet (Cloud Run Direct VPC egress),
  isolated broker subnet, private services access range for Cloud SQL. Google APIs
  only via `restricted.googleapis.com` (route + private DNS zone).
- **Firewall:** explicit logged deny-all ingress and egress at priority 65000;
  narrow logged allows keyed on network tags (`snowman-runtime`, `snowman-migration`).
- **Ingress:** `run.allowedIngress = is:internal` at project level; every Cloud Run
  service in the project is internal-only.
- **Private DNS:** `snowman.internal.` with `mysql`, `activemq`, `client-system`
  records (IPs supplied by AB-662/AB-663).
- **Identity:** three keyless service accounts — runtime, migration, CI deployer.
  Key creation and upload disabled by org policy. CI federates from GitHub OIDC,
  limited to this repository (name plus immutable numeric repository/owner IDs) and a protected GitHub environment (`gcp-<env>`).
- **Data protection:** CMEK keys (90-day rotation) for Artifact Registry, Secret
  Manager and Cloud SQL; immutable-tag Artifact Registry; Secret Manager secrets
  with per-secret IAM; `sql.restrictPublicIp`.
- **Audit and cost:** Data Access audit logs for IAM, STS, Secret Manager, KMS,
  Cloud SQL, Artifact Registry and Cloud Run; 30-day `_Default` log retention;
  monthly budget (default 200 USD) with 50/90/100% actual and 100% forecast alerts.

Deployment path: CI only, through the `iac-policy-gate` workflow and a protected
GitHub environment. There is no apply job in this change, and none may be added
until ARB approves the exceptions below.

## Alternatives considered

| Alternative | Pros | Cons | Why rejected |
| --- | --- | --- | --- |
| Do nothing | No new boundary | AB-662–667 have nowhere private to run | Does not meet AB-661 |
| Selected: per-env project, tag-scoped firewall, WIF, no NAT | Smallest blast radius, no keys, no public egress | Every new dependency needs an explicit route/firewall change | Selected |
| Shared VPC host project | Central network ownership | Needs an org-level host project that doesn't exist; widens blast radius | Revisit if Cloud Platform mandates Shared VPC |
| Cloud NAT for egress | Simple outbound access | Opens public egress the pilot does not need | Rejected; no public dependencies identified |
| Service account keys in GitHub secrets | Simple | Long-lived credential; violates AC | Rejected |
| VPC Service Controls perimeter | Strong data exfiltration control | Needs an org access policy; no org access | Follow-up for Cloud Platform |

## Architecture

```mermaid
flowchart LR
  GH[GitHub Actions env gcp-ENV] -- OIDC → STS → impersonate --> CI[snowman-ci-deployer]
  CI -- push by digest --> AR[(Artifact Registry CMEK)]
  CI -- deploy revisions --> RUN[Cloud Run internal-only]
  RUN -- runs as --> RT[snowman-runtime + tag snowman-runtime]
  JOB[Liquibase job] -- runs as --> MG[snowman-migration + tag snowman-migration]
  subgraph VPC [snowman-ENV-vpc no internet route]
    RT -- 3306/3307 --> PSA[(PSA range: Cloud SQL)]
    MG -- 3306/3307 --> PSA
    RT -- 61617 --> BRK[broker subnet: ActiveMQ]
    RT -- 443 --> CS[Client System range]
    RT -- 443 --> API[restricted.googleapis.com]
  end
  RT -. per-secret IAM .-> SM[(Secret Manager CMEK)]
  MG -. migration secret only .-> SM
```

## Non-functional requirements

| NFR | Target | How met / measured |
| --- | --- | --- |
| Availability / latency / RPO / RTO | Inherited from ADR 0001 | Foundation adds no request-path component |
| Isolation | Unauthorized workloads cannot reach SQL, broker or Client System | Firewall tags + IAM; `scripts/gcp/connectivity-check.sh` (not executed) |
| Credential lifetime | No long-lived GCP keys | Org policy disables keys; CI tokens ≤1 h via WIF |
| Scaling | n/a | Subnet /24 supports Direct VPC egress for ADR 0001 instance limits |
| Retention | 30-day logs; 90-day key rotation | `google_logging_project_bucket_config`, `rotation_period` |

## Security & compliance

- **Data classification:** internal synthetic data only (ADR 0001).
- **Encryption at rest:** CMEK for Artifact Registry and Secret Manager; Cloud SQL key provisioned for AB-662.
- **Encryption in transit:** Google APIs over TLS; Cloud SQL and broker TLS ports only (3307 for the Cloud SQL connector, 61617 for OpenWire+TLS).
- **AuthN / AuthZ:** no anonymous ingress (internal-only); CI limited to `run.developer`, AR writer on one repo and `actAs` on the two workload identities only.
- **Secrets:** containers only in Terraform; values added out of band; rotation in [secrets-rotation](../gcp/secrets-rotation.md).
- **Audit logging:** Admin Activity (always on) plus Data Access logs for the services listed above.
- **Data residency / regions:** `us-central1`, not on the available allowlist; ARB exception needed.
- **Policy sections satisfied:** private DB (no public IP by org policy), no public ingress, least privilege, no keys, labels via `default_labels` (`costcenter`, `owner`, `dataclassification`, `environment`), bounded log retention, CMEK.
- **Threats considered:** key leakage (no keys), forked-repo / other-repo token exchange (attribute condition), lateral movement from an untagged workload (deny-all + tag allows), data exfiltration to the internet (no route, no NAT), public Cloud Run exposure (org policy).

## Cost

Foundation-only cost is small: KMS keys (~3 × 0.06 USD), secrets (~4 × 0.06 USD),
private DNS zones (~2 × 0.20 USD), flow and firewall logs (volume-based, estimate
<10 USD/month at pilot traffic). Budgets alert per environment; ADR 0001's
~162 USD/month workload estimate is unchanged.

## Operations

- **Support record:** [foundation-support.md](../gcp/foundation-support.md) lists routes, firewall rules, DNS records, identities and owners.
- **Runbook:** [connectivity check](../gcp/connectivity-check.md); [secret rotation](../gcp/secrets-rotation.md); [infra/terraform/README.md](../../infra/terraform/README.md).
- **Rollback:** revert the Terraform change through the same pipeline. KMS key resources are never removed from configuration (keys cannot be deleted in GCP, and removing the block drops its `prevent_destroy` guard); a rollback that would destroy or replace a key is rejected in plan review.
- **Dependencies:** project, billing account and `orgpolicy.policyAdmin` from Cloud Platform; Cloud SQL (AB-662); broker and Client System stub (AB-663); deploy pipeline (AB-665).

## Policy exceptions requested

The enterprise policy (`policy/approved-infra.yaml`) approves AWS resource
prefixes and AWS regions only. The offline plan of each environment produces
**88 BLOCK findings** (1 × IAC-REG, 87 × IAC-SVC); verbatim output in
[ab-661-policy-gate-report.txt](../gcp/ab-661-policy-gate-report.txt). Requested
exceptions (to be recorded in `policy/exceptions.yaml` only after ARB issues a ticket):

| Rule | Resource | Justification | Compensating control | Expiry |
| --- | --- | --- | --- | --- |
| IAC-REG | `provider.google` region `us-central1` | Region proposed in ADR 0001 | `gcp.resourceLocations` org policy pins one region | ≤12 months, pilot only |
| IAC-SVC | `google_project_service`, `google_org_policy_policy`, `google_project_iam_audit_config`, `google_logging_project_bucket_config` | Project baseline and guardrails | Each one tightens the project | ≤12 months |
| IAC-SVC | `google_compute_network`, `google_compute_subnetwork`, `google_compute_route`, `google_compute_firewall`, `google_compute_global_address`, `google_service_networking_connection` | Private network and PSA for Cloud SQL | No internet route, deny-all firewall, flow logs | ≤12 months |
| IAC-SVC | `google_dns_managed_zone`, `google_dns_record_set` | Private DNS for dependencies and restricted Google APIs | Private visibility, one VPC | ≤12 months |
| IAC-SVC | `google_service_account`, `google_service_account_iam_member`, `google_project_iam_member`, `google_iam_workload_identity_pool`, `google_iam_workload_identity_pool_provider` | Separate keyless workload identities and CI federation | No keys; repo + environment attribute condition | ≤12 months |
| IAC-SVC | `google_kms_key_ring`, `google_kms_crypto_key`, `google_kms_crypto_key_iam_member` | CMEK | 90-day rotation, `prevent_destroy` | ≤12 months |
| IAC-SVC | `google_artifact_registry_repository`, `google_artifact_registry_repository_iam_member` | Immutable image registry | CMEK, immutable tags, repo-scoped IAM | ≤12 months |
| IAC-SVC | `google_secret_manager_secret`, `google_secret_manager_secret_iam_member` | Runtime and migration secrets | CMEK, per-secret IAM | ≤12 months |
| IAC-SVC | `google_billing_budget`, `google_monitoring_notification_channel` | Cost guardrail | — | ≤12 months |
| IAC-SVC | `google_cloud_run_v2_job` (optional probes, disabled by default) | Connectivity evidence | Created only for the check; no grants for the negative probe | ≤12 months |

## Consequences

- Positive: the later tickets inherit a private, keyless, audited, budgeted foundation; isolation is testable.
- Negative / risks: nothing can be applied until ARB approves; every new dependency needs a firewall/DNS change; the project-level org policies need an org-level role.
- Follow-ups: ARB ticket; VPC Service Controls; owners; Cloud Platform to supply real tfvars, state bucket and the read-only plan identity.

## Open questions

- Will Cloud Platform require Shared VPC or VPC-SC instead of per-project VPCs?
- Who owns the `owner`/`costcenter` labels and budget recipients?
- Is `us-central1` approved for residency?

## Architecture review

**Disposition: Pending. ARB ticket: TO BE CREATED. No approval granted. Never applied.**

**ARB triage (manual, from `rules/arb-triggers.md`): ARB_REQUIRED.**

| Trigger | Result and evidence |
| --- | --- |
| T1 New service/component | Yes — optional Cloud Run probe jobs; foundation for ADR 0001 services |
| T2 New data store | Yes — Secret Manager secrets, Artifact Registry, PSA for Cloud SQL |
| T3 New external dependency/vendor | Yes — GCP provider and services |
| T4 API/contract change | No |
| T5 Unapproved infrastructure/region | Yes — 87 IAC-SVC and 1 IAC-REG BLOCK findings per environment |
| T6 Auth/network boundary change | Yes — VPC, firewall, private DNS, WIF, IAM, internal-only ingress |
| T7 Major framework change | No |
| T8 Cross-team ownership | Yes — Cloud Platform owns network/identity/keys; app team owns workloads |
| T9 Cost | No — foundation <15 USD/month per environment |

The AC "plans pass the approved infrastructure policy gate" is an **open gap
pending ARB**, not done. The policy was not edited and no exceptions, allowlist
entries, ignore markers or `.iac-policy-pass` were added.
