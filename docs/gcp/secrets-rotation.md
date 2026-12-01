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

1. Create the new credential at the source (Cloud SQL user password, broker user, Client System token).
2. Add a version: `printf %s "$NEW" | gcloud secrets versions add <secret> --data-file=- --project <project>`.
3. Workloads reference `latest`. Roll a new Cloud Run revision (or wait for the next job execution) so it reads the new version.
4. Verify health and the connectivity probe, then revoke the old credential at the source.
5. Disable the old version: `gcloud secrets versions disable <n> --secret <secret>`; destroy it after 7 days.
6. Audit: Data Access logs for `secretmanager.googleapis.com` show `AccessSecretVersion` only by the expected identity.

Rollback: re-enable the previous version and roll back the Cloud Run revision before revoking the old credential.

## Adding a secret

Add the ID to `runtime_secret_ids` or `migration_secret_ids` in the environment root; the accessor
grant is created per secret, never at project level.
