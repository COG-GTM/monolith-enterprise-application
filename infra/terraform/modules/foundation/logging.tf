resource "google_project_iam_audit_config" "data_access" {
  for_each = toset([
    "secretmanager.googleapis.com",
    "cloudsql.googleapis.com",
    "iam.googleapis.com",
    "sts.googleapis.com",
    "cloudkms.googleapis.com",
    "artifactregistry.googleapis.com",
    "run.googleapis.com",
  ])

  project = var.project_id
  service = each.value

  audit_log_config {
    log_type = "ADMIN_READ"
  }
  audit_log_config {
    log_type = "DATA_READ"
  }
  audit_log_config {
    log_type = "DATA_WRITE"
  }
}

resource "google_logging_project_bucket_config" "default" {
  project        = var.project_id
  location       = "global"
  bucket_id      = "_Default"
  retention_days = var.log_retention_days
}
