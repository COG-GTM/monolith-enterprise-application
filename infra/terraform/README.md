# Snowman GCP foundation (AB-661)

**Proposal only. Never applied. Blocked by the policy gate pending ARB (ticket TO BE CREATED).**
See [ADR 0004](../../docs/adr/0004-gcp-foundation-environments-and-identities.md).

- `modules/foundation` — network, firewall, DNS, IAM, WIF, KMS, Artifact Registry, Secret Manager, audit logs, budget, org policies, optional probes.
- `envs/staging`, `envs/pilot` — one root per environment, separate project, state prefix and CIDRs. No production root (ADR 0001).

## Local checks

```sh
terraform fmt -check -recursive infra/terraform
(cd infra/terraform/envs/staging && terraform init -backend=false && terraform validate)
scripts/iac-guard/offline-plan.sh staging /tmp/plan-staging
python3 scripts/iac-guard/check_tfplan.py /tmp/plan-staging/plan.json --policy policy/approved-infra.yaml --stage nonprod
```

The offline plan swaps the GCS backend for a local one and uses `-refresh=false`; it never calls GCP.

## Before any apply (not done)

1. ARB approves the exceptions in ADR 0004; Architecture records them in `policy/exceptions.yaml`.
2. Cloud Platform provides projects, billing account, a GCS state bucket, a read-only plan identity
   and real `<env>.tfvars` (replace every `REPLACE_ME` in `example.tfvars`).
3. Apply only from a pipeline job that depends on `iac-policy-gate`. Never apply locally.
