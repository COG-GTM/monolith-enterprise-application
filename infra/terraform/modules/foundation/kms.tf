resource "google_kms_key_ring" "snowman" {
  project  = var.project_id
  name     = "${local.name}-keys"
  location = var.region

  depends_on = [google_project_service.enabled]
}

resource "google_kms_crypto_key" "key" {
  for_each = toset(["artifact-registry", "secret-manager", "cloud-sql"])

  name            = each.value
  key_ring        = google_kms_key_ring.snowman.id
  rotation_period = "7776000s"
  purpose         = "ENCRYPT_DECRYPT"

  lifecycle {
    prevent_destroy = true
  }
}

resource "google_kms_crypto_key_iam_member" "service_agent" {
  for_each = {
    artifact-registry = local.service_agents.artifact_registry
    secret-manager    = local.service_agents.secret_manager
    cloud-sql         = local.service_agents.cloud_sql
  }

  crypto_key_id = google_kms_crypto_key.key[each.key].id
  role          = "roles/cloudkms.cryptoKeyEncrypterDecrypter"
  member        = "serviceAccount:${each.value}"
}
