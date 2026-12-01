# Three separate identities; none has keys (key creation is disabled by org policy below).

resource "google_service_account" "runtime" {
  project      = var.project_id
  account_id   = "snowman-runtime"
  display_name = "Snowman API and Quartz worker runtime (${var.environment})"
}

resource "google_service_account" "migration" {
  project      = var.project_id
  account_id   = "snowman-migration"
  display_name = "Snowman Liquibase migration job (${var.environment})"
}

resource "google_service_account" "ci" {
  project      = var.project_id
  account_id   = "snowman-ci-deployer"
  display_name = "Snowman CI deployer via GitHub workload identity federation (${var.environment})"
}

resource "google_project_iam_member" "runtime" {
  for_each = toset([
    "roles/cloudsql.client",
    "roles/cloudsql.instanceUser",
    "roles/logging.logWriter",
    "roles/monitoring.metricWriter",
    "roles/cloudtrace.agent",
  ])

  project = var.project_id
  role    = each.value
  member  = "serviceAccount:${google_service_account.runtime.email}"
}

resource "google_project_iam_member" "migration" {
  for_each = toset([
    "roles/cloudsql.client",
    "roles/cloudsql.instanceUser",
    "roles/logging.logWriter",
  ])

  project = var.project_id
  role    = each.value
  member  = "serviceAccount:${google_service_account.migration.email}"
}

# CI deploys Cloud Run revisions and jobs; it cannot change IAM, networks or secrets.
resource "google_project_iam_member" "ci" {
  for_each = toset([
    "roles/run.developer",
  ])

  project = var.project_id
  role    = each.value
  member  = "serviceAccount:${google_service_account.ci.email}"
}

resource "google_artifact_registry_repository_iam_member" "ci_writer" {
  project    = var.project_id
  location   = google_artifact_registry_repository.images.location
  repository = google_artifact_registry_repository.images.name
  role       = "roles/artifactregistry.writer"
  member     = "serviceAccount:${google_service_account.ci.email}"
}

resource "google_artifact_registry_repository_iam_member" "runtime_reader" {
  for_each = {
    runtime   = google_service_account.runtime.email
    migration = google_service_account.migration.email
  }

  project    = var.project_id
  location   = google_artifact_registry_repository.images.location
  repository = google_artifact_registry_repository.images.name
  role       = "roles/artifactregistry.reader"
  member     = "serviceAccount:${each.value}"
}

# CI may attach only the runtime and migration identities to what it deploys.
resource "google_service_account_iam_member" "ci_act_as" {
  for_each = {
    runtime   = google_service_account.runtime.name
    migration = google_service_account.migration.name
  }

  service_account_id = each.value
  role               = "roles/iam.serviceAccountUser"
  member             = "serviceAccount:${google_service_account.ci.email}"
}
