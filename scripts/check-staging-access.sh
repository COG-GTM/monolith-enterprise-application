#!/usr/bin/env bash
set +x
set -euo pipefail
umask 077

: "${SNOWMAN_URL:?set the private staging Cloud Run service URL}"
: "${SNOWMAN_TOKEN_AUDIENCE:?set the configured application audience}"
: "${SNOWMAN_OPERATOR_SA:?set the operator service account email}"
: "${SNOWMAN_ADMIN_SA:?set the administrator service account email}"
: "${SNOWMAN_UNASSIGNED_SA:?set an invoker without an application role}"
: "${SNOWMAN_NON_INVOKER_SA:?set an identity without Cloud Run invoker}"
: "${SNOWMAN_FIXTURE_ID:?set the expected synthetic user id}"
: "${SNOWMAN_FIXTURE_USERNAME:?set the expected synthetic username}"
: "${SNOWMAN_MISSING_USER_ID:?set a positive user id confirmed absent from the staging database}"

[[ $SNOWMAN_URL =~ ^https://[a-zA-Z0-9.-]+$ && $SNOWMAN_FIXTURE_ID =~ ^[0-9]+$ ]]
[[ $SNOWMAN_MISSING_USER_ID =~ ^[1-9][0-9]{0,9}$ ]]
(( SNOWMAN_MISSING_USER_ID <= 2147483647 ))
[[ $SNOWMAN_MISSING_USER_ID != "$SNOWMAN_FIXTURE_ID" ]]
wave4_checks=${SNOWMAN_CHECK_WAVE4-1}
case "$wave4_checks" in
    0|1) ;;
    *) printf 'SNOWMAN_CHECK_WAVE4 must be 0 or 1\n' >&2; exit 2 ;;
esac
body=$(mktemp)
trap 'rm -f "$body"' EXIT

token() {
    gcloud auth print-identity-token --quiet --impersonate-service-account="$1" --audiences="$2"
}

check() {
    local label=$1 expected=$2 method=$3 path=$4 platform=$5 application=$6 status
    status=$(
        {
            if [[ -n $platform ]]; then
                printf 'header = "X-Serverless-Authorization: Bearer %s"\n' "$platform"
            fi
            if [[ -n $application ]]; then
                printf 'header = "Authorization: Bearer %s"\n' "$application"
            fi
        } | curl --disable --config - --silent --show-error --max-time 30 --output "$body" \
            --request "$method" --write-out '%{http_code}' "$SNOWMAN_URL$path"
    )
    printf '%s: HTTP %s\n' "$label" "$status"
    [[ $status =~ ^($expected)$ ]]
}

probe_paths=()
docs_paths=()
if [[ $wave4_checks == 1 ]]; then
    probe_paths=(/actuator/health /actuator/health/liveness /actuator/health/readiness)
    docs_paths=(/v3/api-docs /v3/api-docs.yaml)
fi
wave4_paths=("${probe_paths[@]}" "${docs_paths[@]}")

check anonymous '401|403' GET /health '' ''
non_invoker=$(token "$SNOWMAN_NON_INVOKER_SA" "$SNOWMAN_URL")
check missing_invoker 403 GET /health "$non_invoker" ''
for path in "${wave4_paths[@]}"; do
    check "anonymous $path" '401|403' GET "$path" '' ''
    check "missing_invoker $path" 403 GET "$path" "$non_invoker" ''
done
unset non_invoker

operator_ingress=$(token "$SNOWMAN_OPERATOR_SA" "$SNOWMAN_URL")
operator_app=$(token "$SNOWMAN_OPERATOR_SA" "$SNOWMAN_TOKEN_AUDIENCE")
check missing_app_token 401 GET /health "$operator_ingress" ''
check invalid_app_token 401 GET /health "$operator_ingress" 'invalid.token.signature'
check wrong_app_audience 401 GET /health "$operator_ingress" "$operator_ingress"
check operator_health 200 GET /health "$operator_ingress" "$operator_app"
jq -e '.status == "UP"' "$body" >/dev/null
for path in "${wave4_paths[@]}"; do
    check "missing_app_token $path" 401 GET "$path" "$operator_ingress" ''
done
for path in "${probe_paths[@]}"; do
    check "operator $path" 200 GET "$path" "$operator_ingress" "$operator_app"
    jq -e '. == {status: "UP"}' "$body" >/dev/null
done
for path in "${docs_paths[@]}"; do
    check "operator_denied $path" 403 GET "$path" "$operator_ingress" "$operator_app"
done
check operator_user_denied 403 GET "/user/$SNOWMAN_FIXTURE_ID" "$operator_ingress" "$operator_app"
check operator_cache_denied 403 GET /cache/ab660-probe/clear "$operator_ingress" "$operator_app"
unset operator_ingress operator_app

unassigned_ingress=$(token "$SNOWMAN_UNASSIGNED_SA" "$SNOWMAN_URL")
unassigned_app=$(token "$SNOWMAN_UNASSIGNED_SA" "$SNOWMAN_TOKEN_AUDIENCE")
check unassigned_role 403 GET /health "$unassigned_ingress" "$unassigned_app"
for path in "${wave4_paths[@]}"; do
    check "unassigned_role $path" 403 GET "$path" "$unassigned_ingress" "$unassigned_app"
done
unset unassigned_ingress unassigned_app

admin_ingress=$(token "$SNOWMAN_ADMIN_SA" "$SNOWMAN_URL")
admin_app=$(token "$SNOWMAN_ADMIN_SA" "$SNOWMAN_TOKEN_AUDIENCE")
for path in "${probe_paths[@]}"; do
    check "admin $path" 200 GET "$path" "$admin_ingress" "$admin_app"
    jq -e '. == {status: "UP"}' "$body" >/dev/null
done
if [[ $wave4_checks == 1 ]]; then
    check admin_openapi_json 200 GET /v3/api-docs "$admin_ingress" "$admin_app"
    jq -e '(.openapi | startswith("3.")) and ([.servers[].url] == ["/"])' "$body" >/dev/null
    check admin_openapi_yaml 200 GET /v3/api-docs.yaml "$admin_ingress" "$admin_app"
    grep -qE '^openapi: 3\.' "$body"
fi
check admin_user 200 GET "/user/$SNOWMAN_FIXTURE_ID" "$admin_ingress" "$admin_app"
jq -e --argjson id "$SNOWMAN_FIXTURE_ID" --arg username "$SNOWMAN_FIXTURE_USERNAME" \
    '. == {userId: $id, username: $username}' "$body" >/dev/null
check admin_missing_user 404 GET "/user/$SNOWMAN_MISSING_USER_ID" "$admin_ingress" "$admin_app"
check admin_invalid_user_id 400 GET /user/ab660-malformed "$admin_ingress" "$admin_app"
check admin_existing_save_stub 500 POST /user/create "$admin_ingress" "$admin_app"
if grep -Eqi 'Not Yet Implemented|Exception|stacktrace|password|authorization|canary' "$body"; then
    printf 'Unexpected diagnostic in error response\n' >&2
    exit 1
fi
unset admin_ingress admin_app
printf 'Staging ingress, role and response checks passed; verify audit logs separately.\n'
