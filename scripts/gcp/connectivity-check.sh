#!/usr/bin/env bash
# Runs the AB-661 connectivity evidence against a real project. NOT EXECUTED: requires a GCP project.
# Prereqs: foundation applied with enable_connectivity_probes=true and probe_image pushed to Artifact Registry;
# AB-662/AB-663 dependencies running and registered in private DNS. Caller needs run.developer.
# Usage: scripts/gcp/connectivity-check.sh <project-id> <env> [region]
set -euo pipefail
PROJECT="$1"; ENV_NAME="$2"; REGION="${3:-us-central1}"
OUT="connectivity-evidence-${ENV_NAME}-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT"
gc() { gcloud --project "$PROJECT" "$@"; }

echo "1. Authorized workload (runtime SA, runtime tag) must resolve and reach every dependency"
gc run jobs execute "snowman-${ENV_NAME}-probe-authorized" --region "$REGION" --wait | tee "$OUT/authorized.txt"

echo "2. Unauthorized workload (no-grant SA, untrusted tag) must be blocked"
gc run jobs execute "snowman-${ENV_NAME}-probe-unauthorized" --region "$REGION" --wait | tee "$OUT/unauthorized.txt"

echo "3. Probe output"
gc logging read "resource.type=cloud_run_job AND resource.labels.job_name:snowman-${ENV_NAME}-probe AND jsonPayload.result:*" \
  --freshness 1h --format json > "$OUT/probe-logs.json"

echo "4. Firewall deny evidence for the unauthorized probe"
gc logging read "logName:compute.googleapis.com%2Ffirewall AND jsonPayload.rule_details.reference:snowman-${ENV_NAME}-deny-all-egress" \
  --freshness 1h --format json > "$OUT/firewall-denies.json"

echo "5. IAM denial: the unauthorized probe identity cannot read a runtime secret"
if gc secrets versions access latest --secret snowman-db-runtime-password \
     --impersonate-service-account "snowman-probe-unauthorized@${PROJECT}.iam.gserviceaccount.com" >/dev/null 2>"$OUT/secret-deny.txt"; then
  echo "FAIL: unauthorized identity read a runtime secret"; exit 1
fi
grep -q PERMISSION_DENIED "$OUT/secret-deny.txt" && echo "PASS: PERMISSION_DENIED"

echo "6. Ingress: internal-only services are not reachable from the internet"
for url in $(gc run services list --region "$REGION" --format 'value(status.url)'); do
  code="$(curl -s -o /dev/null -w '%{http_code}' "$url" || true)"
  echo "$url -> $code" | tee -a "$OUT/public-ingress.txt"   # expect 404/403 from the Google front end
done

echo "7. Support snapshot: routes, firewall rules, DNS records"
gc compute routes list --filter "network:snowman-${ENV_NAME}-vpc" > "$OUT/routes.txt"
gc compute firewall-rules list --filter "network:snowman-${ENV_NAME}-vpc" > "$OUT/firewall.txt"
gc dns record-sets list --zone "snowman-${ENV_NAME}-internal" > "$OUT/dns.txt"
echo "Evidence written to $OUT"
