#!/usr/bin/env bash
# Runs the AB-661 connectivity evidence against a real project. NOT EXECUTED: requires a GCP project.
# Prereqs: foundation applied with enable_connectivity_probes=true and probe_image pushed to Artifact Registry;
# AB-662/AB-663 dependencies running and registered in private DNS. Operator needs roles/run.developer,
# roles/logging.viewer, roles/compute.networkViewer, roles/dns.reader and a temporary roles/iam.serviceAccountTokenCreator on snowman-probe-unauthorized
# (grant for the check only, revoke afterwards).
# Usage: scripts/gcp/connectivity-check.sh <project-id> <env> [region]
set -euo pipefail
PROJECT="$1"; ENV_NAME="$2"; REGION="${3:-us-central1}"
OUT="connectivity-evidence-${ENV_NAME}-$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT"
gc() { gcloud --project "$PROJECT" "$@"; }
failures=0
STARTED="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
AUTH_EXEC=none; UNAUTH_EXEC=none

echo "1. Authorized workload (runtime SA, runtime tag) must resolve and reach every dependency"
AUTH_EXEC="$(gc run jobs execute "snowman-${ENV_NAME}-probe-authorized" --region "$REGION" --wait --format 'value(metadata.name)' 2>"$OUT/authorized.err" | tee "$OUT/authorized.txt")" \
  || { echo "FAIL: authorized probe"; failures=$((failures + 1)); }

echo "2. Unauthorized workload (no-grant SA, untrusted tag) must be blocked"
UNAUTH_EXEC="$(gc run jobs execute "snowman-${ENV_NAME}-probe-unauthorized" --region "$REGION" --wait --format 'value(metadata.name)' 2>"$OUT/unauthorized.err" | tee "$OUT/unauthorized.txt")" \
  || { echo "FAIL: unauthorized probe"; failures=$((failures + 1)); }

echo "3. Probe output for these two executions only"
gc logging read "resource.type=cloud_run_job AND timestamp>=\"${STARTED}\" AND (labels.\"run.googleapis.com/execution_name\"=\"${AUTH_EXEC}\" OR labels.\"run.googleapis.com/execution_name\"=\"${UNAUTH_EXEC}\")" \
  --freshness 1h --format json > "$OUT/probe-logs.json"

echo "4. Firewall deny logs (best-effort; the unauthorized probe TCP result is authoritative)"
gc logging read "logName:compute.googleapis.com%2Ffirewall AND jsonPayload.rule_details.reference:snowman-${ENV_NAME}-deny-all-egress" \
  --freshness 1h --format json > "$OUT/firewall-denies.json" || echo "WARN: firewall deny logs unavailable"

echo "5. IAM denial: the unauthorized probe identity cannot read a runtime secret"
UNAUTHORIZED_SA="snowman-probe-unauthorized@${PROJECT}.iam.gserviceaccount.com"
if ! gc auth print-access-token --impersonate-service-account "$UNAUTHORIZED_SA" >/dev/null 2>"$OUT/impersonation.txt"; then
  echo "FAIL: cannot impersonate $UNAUTHORIZED_SA"; failures=$((failures + 1))
elif gc secrets versions access latest --secret snowman-db-runtime-password \
     --impersonate-service-account "$UNAUTHORIZED_SA" >/dev/null 2>"$OUT/secret-deny.txt"; then
  echo "FAIL: unauthorized identity read a runtime secret"; failures=$((failures + 1))
elif ! grep -q PERMISSION_DENIED "$OUT/secret-deny.txt" || ! grep -qF secretmanager.versions.access "$OUT/secret-deny.txt"; then
  echo "FAIL: expected Secret Manager PERMISSION_DENIED; see $OUT/secret-deny.txt"; failures=$((failures + 1))
else
  echo "PASS: PERMISSION_DENIED"
fi

echo "6. Ingress: internal-only services are not reachable from the internet"
urls="$(gc run services list --region "$REGION" --format 'value(status.url)')"
if [[ -z "$urls" ]]; then
  echo "NOT TESTED: no Cloud Run services deployed yet; ingress evidence is collected once the AB-664 service exists" | tee "$OUT/public-ingress.txt"
fi
while IFS= read -r url; do
  [[ -n "$url" ]] || continue
  code="$(curl -sS -o /dev/null -w '%{http_code}' "$url")"
  echo "$url -> $code" | tee -a "$OUT/public-ingress.txt"
  case "$code" in
    404) ;;  # internal-only ingress rejects internet requests with 404 before IAM
    *) echo "FAIL: $url answered HTTP $code from the internet (expected 404 from internal-only ingress)"; failures=$((failures + 1)) ;;
  esac
done <<< "$urls"

echo "7. Support snapshot: routes, firewall rules, DNS records"
gc compute routes list --filter "network:snowman-${ENV_NAME}-vpc" > "$OUT/routes.txt"
gc compute firewall-rules list --filter "network:snowman-${ENV_NAME}-vpc" > "$OUT/firewall.txt"
gc dns record-sets list --zone "snowman-${ENV_NAME}-internal" > "$OUT/dns.txt"
echo "Evidence written to $OUT"
if [ "$failures" -gt 0 ]; then echo "FAIL: $failures check(s) failed; evidence kept in $OUT"; exit 1; fi
