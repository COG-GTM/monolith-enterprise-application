# IaC policy gate

`.github/workflows/iac-policy-gate.yml` runs on every PR touching IaC, per environment:

1. Plan: with GCP WIF variables (`GCP_WIF_PROVIDER`, `GCP_PLAN_SERVICE_ACCOUNT`, `TF_STATE_BUCKET`) a real plan;
   otherwise `scripts/iac-guard/offline-plan.sh` (no credentials). Cloud Platform must commit the non-secret
   `<env>.tfvars` in each environment root before setting these WIF variables. Missing files fail the live
   plan preflight before authentication.
2. `scripts/iac-guard/check_tfplan.py` against `policy/approved-infra.yaml` (authoritative).
3. `scripts/iac-guard/devin_review.py` when `DEVIN_API_KEY` is set.
4. Gate: BLOCK and reviewer errors fail; ESCALATE fails unless the PR has `arb-approved`. Adding or
   removing the label reruns the gate on the PR.

`policy/` and `scripts/iac-guard/` are vendored unmodified from the iac-pipeline-guard plugin and owned
by Architecture (`.github/CODEOWNERS`). Make `IaC policy gate` a required check. Exceptions only via
`policy/exceptions.yaml` with an `ARB-xxxx` ticket.

**Current state:** the gate fails on the GCP foundation (88 BLOCK per environment) because the policy
approves AWS only. This is expected until ARB acts; see ADR 0004.
