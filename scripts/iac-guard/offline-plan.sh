#!/usr/bin/env bash
# Offline Terraform plan for the policy gate when no GCP credentials exist.
# Copies an environment root to a scratch dir, swaps the GCS backend for a local one, and plans with
# -refresh=false and a dummy access token. No GCP API is called because every resource is a create
# and the configuration has no data sources. The plan is for policy evaluation only; never apply it.
# Usage: scripts/iac-guard/offline-plan.sh <env> <out-dir>
set -euo pipefail
ENV_NAME="$1"
OUT="$(mkdir -p "$2" && cd "$2" && pwd)"
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

mkdir -p "$WORK/envs"
cp -r "$ROOT/infra/terraform/modules" "$WORK/"
cp -r "$ROOT/infra/terraform/envs/$ENV_NAME" "$WORK/envs/"
rm -rf "$WORK/envs/$ENV_NAME/.terraform"
printf 'terraform {\n  backend "local" {}\n}\n' > "$WORK/envs/$ENV_NAME/backend_override.tf"

cd "$WORK/envs/$ENV_NAME"
terraform init -input=false -no-color >/dev/null
GOOGLE_OAUTH_ACCESS_TOKEN=offline-plan-no-credentials \
  terraform plan -refresh=false -input=false -no-color -lock=false \
  -var-file=example.tfvars -out plan.out > "$OUT/plan.txt"
terraform show -json plan.out > "$OUT/plan.json"
grep -E '^Plan:' "$OUT/plan.txt"
