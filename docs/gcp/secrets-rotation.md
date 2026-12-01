# Secret scope and rotation (AB-661)

Terraform creates only the Secret Manager containers (CMEK, `us-central1` user-managed replica).
Values are never in Terraform, tfvars, state or Git.

| Secret | Readers | Rotation | Procedure owner |
| --- | --- | --- | --- |
| `snowman-db-runtime-password` | runtime | 90 days | App owner |
| `snowman-broker-producer-password` | runtime | 90 days | App owner |
| `snowman-client-system-token` | runtime | 90 days, or on Client System change | App owner |
| `snowman-db-migration-password` | migration | 90 days | App owner |

Interval is the `secret_rotation_days` variable, also stored as the `rotation-days` label.
KMS keys rotate automatically every 90 days (`rotation_period`).

## Rotation procedure (not executed: requires GCP project)

1. Create a new credential at the source (Cloud SQL, broker or Client System). Keep the old credential valid throughout the rollback window; use a second scoped account if the source cannot keep both credentials valid for one account.
2. Add a version: `printf %s "$NEW" | gcloud secrets versions add <secret> --data-file=- --project <project>`.
3. Cloud Run services and jobs pin explicit Secret Manager version numbers, not `latest`. Deploy a new service revision or update the job specification, pinning it to the new version number. Record both version numbers.
4. Verify health and the connectivity probe. Keep the previous version enabled until the rollback window closes; then revoke the old credential at the source.
5. Disable the old version: `gcloud secrets versions disable <n> --secret <secret>`; destroy it after 7 days.
6. Audit: Data Access logs for `secretmanager.googleapis.com` show `AccessSecretVersion` only by the expected identity.

Rollback, before revoking the old credential: route service traffic to the previous revision or redeploy a revision pinned to the previous, still-enabled version. For a job, redeploy its previous specification with that version pin. Verify the rollback before retrying rotation.

## Adding a secret

Pass `runtime_secret_ids` / `migration_secret_ids` to the `foundation` module call in
`infra/terraform/envs/<env>/main.tf` (the module defaults list the secrets above). The module creates the
container and a per-secret accessor grant, never a project-level grant. Pass the full list (defaults plus the new ID):
an omitted ID is planned for deletion together with its stored versions.
