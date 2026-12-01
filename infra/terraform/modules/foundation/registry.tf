resource "google_artifact_registry_repository" "images" {
  project       = var.project_id
  location      = var.region
  repository_id = "snowman"
  description   = "Snowman OCI images, promoted by digest"
  format        = "DOCKER"
  kms_key_name  = google_kms_crypto_key.key["artifact-registry"].id

  docker_config {
    immutable_tags = true
  }

  depends_on = [google_kms_crypto_key_iam_member.service_agent]
}
