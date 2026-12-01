# Snowman GCP foundation — support record (AB-661)

Proposal only: defined in `infra/terraform`, **never applied** (ARB ticket: TO BE CREATED).
`<env>` is `staging` or `pilot`; names below are `snowman-<env>-*`.

## Ownership and escalation

| Area | Owner | Escalation |
| --- | --- | --- |
| Projects, billing, org policies, VPC, firewall, DNS, KMS, WIF | Cloud Platform team (TBD-owner-confirm) | Cloud Platform on-call |
| Runtime/migration identities, secret values, probes | Snowman application owner (TBD-owner-confirm) | App owner |
| Cloud SQL instance (AB-662), broker and Client System stub (AB-663) | Snowman application owner | App owner, then Cloud Platform for network |
| Policy and gate (`policy/`, `scripts/iac-guard/`) | Architecture / ARB (`.github/CODEOWNERS`) | ARB |

## CIDR plan

| Range | staging | pilot | Purpose |
| --- | --- | --- | --- |
| Workload subnet | 10.20.0.0/24 | 10.30.0.0/24 | Cloud Run Direct VPC egress, jobs |
| Broker subnet | 10.20.1.0/28 | 10.30.1.0/28 | ActiveMQ (AB-663) |
| PSA range | /20 (`psa_cidr_prefix_length`) | /20 | Cloud SQL private IP |
| Client System | `client_system_cidr` tfvar | `client_system_cidr` tfvar | Synthetic stub (AB-663) |

## Routes

| Name | Destination | Next hop | Note |
| --- | --- | --- | --- |
| `snowman-<env>-restricted-googleapis` | 199.36.153.4/30 | default internet gateway | Only way to reach Google APIs (VPC-SC VIP) |
| (subnet routes) | subnet and PSA ranges | VPC / peering | Automatic |
| default 0.0.0.0/0 | — | — | **Deleted** (`delete_default_routes_on_create`); no Cloud NAT |

## Firewall rules (all log metadata)

| Name | Dir | Priority | Targets | Peer | Ports | Action |
| --- | --- | --- | --- | --- | --- | --- |
| `-allow-googleapis-egress` | egress | 1000 | `snowman-runtime`, `snowman-migration` | 199.36.153.4/30 | tcp/443 | allow |
| `-allow-cloudsql-egress` | egress | 1000 | `snowman-runtime`, `snowman-migration` | PSA range | tcp/3306, 3307 | allow |
| `-allow-broker-egress` | egress | 1000 | `snowman-runtime` | broker subnet | tcp/61617 | allow |
| `-allow-broker-ingress` | ingress | 1000 | `snowman-broker` | workload subnet | tcp/61617 | allow |
| `-allow-client-system-egress` | egress | 1000 | `snowman-runtime` | Client System CIDR | tcp/443 | allow |
| `-deny-all-egress` | egress | 65000 | all | 0.0.0.0/0 | all | deny |
| `-deny-all-ingress` | ingress | 65000 | all | 0.0.0.0/0 | all | deny |

The migration identity can reach Cloud SQL and Google APIs only, not the broker or Client System.

## Private DNS

| Zone | Record | Type | Value |
| --- | --- | --- | --- |
| `snowman.internal.` | `mysql` | A | Cloud SQL private IP (`private_dns_records` tfvar, AB-662) |
| `snowman.internal.` | `activemq` | A | Broker IP (AB-663) |
| `snowman.internal.` | `client-system` | A | Client System stub IP (AB-663) |
| `googleapis.com.` | `restricted` | A | 199.36.153.4–7 |
| `googleapis.com.` | `*` | CNAME | `restricted.googleapis.com.` |

## Identities

| Service account | Used by | Grants |
| --- | --- | --- |
| `snowman-runtime` | Cloud Run API and Quartz worker | `cloudsql.client`, `cloudsql.instanceUser`, `logging.logWriter`, `monitoring.metricWriter`, `cloudtrace.agent`; AR reader; `secretAccessor` on runtime secrets only |
| `snowman-migration` | Liquibase job | `cloudsql.client`, `cloudsql.instanceUser`, `logging.logWriter`; AR reader; `secretAccessor` on `snowman-db-migration-password` only |
| `snowman-ci-deployer` | GitHub Actions in env `gcp-<env>` via WIF | `run.developer`; AR writer on one repo; `iam.serviceAccountUser` on runtime and migration SAs only |
| `snowman-probe-unauthorized` | Negative probe job (optional) | none |

No service account keys exist; `iam.disableServiceAccountKeyCreation` and `...KeyUpload` are enforced.

## Org policies (project level)

`iam.disableServiceAccountKeyCreation`, `iam.disableServiceAccountKeyUpload`,
`sql.restrictPublicIp`, `compute.requireOsLogin`, `compute.vmExternalIpAccess` (deny all),
`run.allowedIngress` (`is:internal`), `gcp.resourceLocations` (`in:us-central1-locations`).
