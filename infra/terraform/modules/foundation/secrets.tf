# Secret containers only; values are added out of band (see docs/gcp/secrets-rotation.md).
resource "google_secret_manager_secret" "snowman" {
  for_each = local.all_secret_ids

  project   = var.project_id
  secret_id = each.value

  labels = {
    rotation-days = tostring(var.secret_rotation_days)
  }

  replication {
    user_managed {
      replicas {
        location = var.region
        customer_managed_encryption {
          kms_key_name = google_kms_crypto_key.key["secret-manager"].id
        }
      }
    }
  }

  depends_on = [google_kms_crypto_key_iam_member.service_agent]
}

resource "google_secret_manager_secret_iam_member" "runtime" {
  for_each = var.runtime_secret_ids

  project   = var.project_id
  secret_id = google_secret_manager_secret.snowman[each.value].secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.runtime.email}"
}

resource "google_secret_manager_secret_iam_member" "migration" {
  for_each = var.migration_secret_ids

  project   = var.project_id
  secret_id = google_secret_manager_secret.snowman[each.value].secret_id
  role      = "roles/secretmanager.secretAccessor"
  member    = "serviceAccount:${google_service_account.migration.email}"
}
