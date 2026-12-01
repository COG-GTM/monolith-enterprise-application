# Private connectivity and denial evidence (AB-661)

## Design

Two Cloud Run jobs (`probes.tf`, enabled with `enable_connectivity_probes = true`) run the same image
(`infra/probe/`), which resolves `mysql`, `activemq` and `client-system` under `snowman.internal` and
opens TCP connections, emitting one JSON line per target.

| Probe | Identity | Network tag | Expected |
| --- | --- | --- | --- |
| `snowman-<env>-probe-authorized` | runtime SA | `snowman-runtime` | every target `resolved` + `open` |
| `snowman-<env>-probe-unauthorized` | `snowman-probe-unauthorized` SA (no grants) | `snowman-untrusted` | every target `closed` at TCP despite resolving via the same VPC |

Unauthorized callers are also blocked by: internal-only Cloud Run ingress (org policy), per-secret IAM
(the unauthorized SA gets `PERMISSION_DENIED`), and the WIF attribute condition (only this repo's `gcp-<env>`
GitHub environment can exchange tokens).

## Executed locally

`infra/probe/local-test.sh` (also run in CI by `.github/workflows/terraform.yml`) uses docker networks to
stand in for the firewall boundary: real MySQL 8.0, ActiveMQ Classic 5.18.6 and an nginx Client System stub.
Result on 2026-11-30:

```
--- authorized workload (same network as dependencies)
{"probe":"authorized","target":"mysql.snowman.internal","port":3306,"dns":"resolved:172.18.0.2","tcp":"open","expect":"reachable","result":"PASS"}
{"probe":"authorized","target":"activemq.snowman.internal","port":61616,"dns":"resolved:172.18.0.3","tcp":"open","expect":"reachable","result":"PASS"}
{"probe":"authorized","target":"client-system.snowman.internal","port":80,"dns":"resolved:172.18.0.4","tcp":"open","expect":"reachable","result":"PASS"}
--- unauthorized workload (isolated network)
{"probe":"unauthorized","target":"mysql.snowman.internal","port":3306,"dns":"unresolved","tcp":"closed","expect":"blocked","result":"PASS"}
{"probe":"unauthorized","target":"activemq.snowman.internal","port":61616,"dns":"unresolved","tcp":"closed","expect":"blocked","result":"PASS"}
{"probe":"unauthorized","target":"client-system.snowman.internal","port":80,"dns":"unresolved","tcp":"closed","expect":"blocked","result":"PASS"}
--- negative control: authorized expectation from the isolated network must fail
... three FAIL lines ...
LOCAL PROBE REHEARSAL PASSED
```

This proves the probe logic only, not GCP firewall, DNS or IAM behaviour.

## Not executed: requires GCP project

Run `scripts/gcp/connectivity-check.sh <project> <env>` after an ARB-approved apply. The operator needs `roles/run.developer`, `roles/logging.viewer`, `roles/compute.networkViewer`, `roles/dns.reader` and a temporary `roles/iam.serviceAccountTokenCreator` on `snowman-probe-unauthorized` (revoke after the check). It executes both
probes, collects probe logs, checks for a Secret Manager `PERMISSION_DENIED` after confirming the
operator can impersonate the unauthorized identity, requires HTTP 404 (internal-only ingress) from every service URL requested from the internet, keeps going after a failed probe so all evidence is exported,
and collects route/firewall/DNS snapshots for the [support record](foundation-support.md). Attach its
output directory to the AB-661 evidence. The unauthorized probe's TCP result is authoritative;
the firewall deny log query is supplemental and best-effort because Cloud Run Direct VPC egress may not
emit firewall-rule logs.
