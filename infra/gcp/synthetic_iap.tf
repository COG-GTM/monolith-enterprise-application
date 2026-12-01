locals {
  iap_probe      = var.iap_programmatic_client_id == null || var.iap_synthetic_probe_service_account_email == null ? toset([]) : toset(["read"])
  iap_probe_name = "snowman-iap-probe"
  iap_probe_hosts = length(local.iap_probe) == 0 ? {} : merge(
    { read = lower(var.domain) },
    local.dc_verification_domain == null ? {} : { dc = local.dc_verification_domain },
  )
  iap_probe_names            = { read = local.iap_probe_name, dc = "${local.iap_probe_name}-dc" }
  iap_probe_build_account_id = "snowman-iap-probe-build"
  iap_probe_sources = {
    for filename in ["index.js", "read.js", "package.json", "package-lock.json"] :
    filename => file("${path.module}/synthetics/iap-read/${filename}")
  }
  iap_probe_source_sha256 = sha256(jsonencode(local.iap_probe_sources))
}

resource "google_project_service" "iap_probe" {
  for_each = length(local.iap_probe) == 0 ? toset([]) : toset([
    "cloudbuild.googleapis.com",
    "cloudfunctions.googleapis.com",
    "pubsub.googleapis.com",
    "storage.googleapis.com",
  ])

  service            = each.key
  disable_on_destroy = false
}

resource "google_service_account" "iap_probe_build" {
  for_each     = local.iap_probe
  account_id   = local.iap_probe_build_account_id
  display_name = "Snowman signed-in synthetic build"

  lifecycle {
    precondition {
      condition     = var.iap_synthetic_probe_service_account_email != "${local.iap_probe_build_account_id}@${var.project_id}.iam.gserviceaccount.com"
      error_message = "Use a separate service account for the signed-in synthetic probe runtime; its email must not match the Terraform-managed build account."
    }
  }

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "random_id" "iap_probe_build_role" {
  for_each    = local.iap_probe
  byte_length = 8
}

moved {
  from = google_project_iam_custom_role.iap_probe_build
  to   = google_project_iam_custom_role.iap_probe_build["read"]
}

resource "google_project_iam_custom_role" "iap_probe_build" {
  for_each    = local.iap_probe
  project     = var.project_id
  role_id     = "snowmanIapProbeBuilder_${random_id.iap_probe_build_role[each.key].hex}"
  title       = "Snowman IAP probe builder"
  permissions = ["logging.logEntries.create"]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_project_iam_member" "iap_probe_build" {
  for_each = local.iap_probe
  project  = var.project_id
  role     = google_project_iam_custom_role.iap_probe_build[each.key].name
  member   = google_service_account.iap_probe_build[each.key].member
}

resource "google_artifact_registry_repository" "iap_probe" {
  for_each      = local.iap_probe
  repository_id = local.iap_probe_name
  description   = "Snowman signed-in synthetic function images"
  location      = var.region
  format        = "DOCKER"
  project       = var.project_id

  depends_on = [google_project_service.foundation["artifactregistry.googleapis.com"]]
}

resource "google_artifact_registry_repository_iam_member" "iap_probe_build" {
  for_each   = local.iap_probe
  project    = google_artifact_registry_repository.iap_probe[each.key].project
  location   = google_artifact_registry_repository.iap_probe[each.key].location
  repository = google_artifact_registry_repository.iap_probe[each.key].repository_id
  role       = "roles/artifactregistry.writer"
  member     = google_service_account.iap_probe_build[each.key].member
}

data "archive_file" "iap_probe" {
  for_each    = local.iap_probe
  type        = "zip"
  output_path = "${path.root}/.terraform/${local.iap_probe_name}-${local.iap_probe_source_sha256}.zip"

  dynamic "source" {
    for_each = local.iap_probe_sources
    content {
      filename = source.key
      content  = source.value
    }
  }
}

locals {
  base64_alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
  # The archive provider emits hex MD5; each 12-bit chunk maps to two Base64 characters.
  iap_probe_archive_base64md5 = {
    for key, archive in data.archive_file.iap_probe : key => "${join("", [
      for chunk in regexall("...", "${archive.output_md5}0") : format("%s%s",
        substr(local.base64_alphabet, floor(parseint(chunk, 16) / 64), 1),
        substr(local.base64_alphabet, parseint(chunk, 16) % 64, 1),
      )
    ])}=="
  }
}

resource "google_storage_bucket" "iap_probe" {
  for_each                    = local.iap_probe
  name                        = "${var.project_id}-${local.iap_probe_name}"
  location                    = var.region
  uniform_bucket_level_access = true
  public_access_prevention    = "enforced"

  depends_on = [google_project_service.iap_probe]
}

resource "google_storage_bucket_iam_member" "iap_probe_build" {
  for_each = local.iap_probe
  bucket   = google_storage_bucket.iap_probe[each.key].name
  role     = "roles/storage.objectViewer"
  member   = google_service_account.iap_probe_build[each.key].member
}

resource "google_project_iam_member" "iap_probe_staged_source" {
  for_each = local.iap_probe_hosts
  project  = var.project_id
  role     = "roles/storage.objectViewer"
  member   = google_service_account.iap_probe_build["read"].member

  condition {
    title      = "${local.iap_probe_names[each.key]}-staged-source"
    expression = "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('projects/_/buckets/gcf-v2-sources-${data.google_project.iap_programmatic_access[0].number}-${var.region}/objects/${local.iap_probe_names[each.key]}/')"
  }
}

resource "google_storage_bucket_object" "iap_probe" {
  for_each = local.iap_probe
  name     = "${data.archive_file.iap_probe[each.key].output_sha256}.zip"
  bucket   = google_storage_bucket.iap_probe[each.key].name
  source   = data.archive_file.iap_probe[each.key].output_path

  lifecycle {
    postcondition {
      condition     = self.md5hash == local.iap_probe_archive_base64md5[each.key]
      error_message = "The uploaded signed-in probe source ZIP does not match the planned archive checksum. Regenerate, review, and apply a fresh plan with refresh enabled to re-upload the archive before building the probe."
    }
  }
}

resource "time_sleep" "iap_probe_build_iam" {
  for_each        = local.iap_probe
  create_duration = "120s"

  triggers = {
    logs          = google_project_iam_member.iap_probe_build[each.key].id
    images        = google_artifact_registry_repository_iam_member.iap_probe_build[each.key].id
    source        = google_storage_bucket_iam_member.iap_probe_build[each.key].id
    staged_source = jsonencode([for grant in google_project_iam_member.iap_probe_staged_source : grant.id])
  }
}

resource "google_cloudfunctions2_function" "iap_probe" {
  for_each = local.iap_probe_hosts
  name     = local.iap_probe_names[each.key]
  location = var.region

  build_config {
    runtime           = "nodejs22"
    entry_point       = "snowmanIapRead"
    service_account   = google_service_account.iap_probe_build["read"].name
    docker_repository = google_artifact_registry_repository.iap_probe["read"].id

    source {
      storage_source {
        bucket     = google_storage_bucket_object.iap_probe["read"].bucket
        object     = google_storage_bucket_object.iap_probe["read"].name
        generation = google_storage_bucket_object.iap_probe["read"].generation
      }
    }
  }

  service_config {
    service_account_email = var.iap_synthetic_probe_service_account_email
    available_memory      = "2Gi"
    max_instance_count    = 1
    timeout_seconds       = 20
    ingress_settings      = "ALLOW_INTERNAL_AND_GCLB"
    environment_variables = {
      IAP_AUDIENCE = var.iap_programmatic_client_id
      IAP_LB_IP    = google_compute_global_address.app.address
      IAP_READ_URL = "https://${each.value}${local.synthetic_probe_path}"
    }
  }

  depends_on = [
    google_project_service.iap_probe,
    google_project_service.foundation["artifactregistry.googleapis.com"],
    google_project_service.foundation["run.googleapis.com"],
    time_sleep.iap_probe_build_iam,
  ]
}

resource "google_monitoring_uptime_check_config" "iap_probe" {
  for_each     = local.iap_probe_hosts
  display_name = each.key == "read" ? "Snowman signed-in IAP read" : "Snowman signed-in IAP read (DC verification)"
  timeout      = "30s"
  period       = "60s"

  synthetic_monitor {
    cloud_function_v2 {
      name = google_cloudfunctions2_function.iap_probe[each.key].id
    }
  }

  depends_on = [
    google_iap_settings.app_programmatic_access,
    google_iap_settings.dc_programmatic_access,
    google_iap_settings.dc_api_programmatic_access,
    google_iap_web_backend_service_iam_member.synthetic_probe,
    google_iap_web_backend_service_iam_member.dc_synthetic_probe,
    google_iap_web_backend_service_iam_member.dc_api_synthetic_probe,
    google_project_service.foundation["monitoring.googleapis.com"],
    google_compute_global_forwarding_rule.https,
  ]
}

resource "google_monitoring_alert_policy" "iap_probe" {
  for_each              = local.iap_probe
  display_name          = "Snowman signed-in IAP read failed"
  combiner              = "OR"
  enabled               = !contains(var.startup_maintenance_pending_snooze_policies, "iap-probe")
  notification_channels = var.iap_synthetic_probe_paging_enabled ? var.notification_channels : []

  conditions {
    display_name = "Signed-in API read failed or stopped reporting"

    condition_threshold {
      filter                  = "resource.type = \"cloud_run_revision\" AND metric.type = \"monitoring.googleapis.com/uptime_check/check_passed\" AND metric.label.check_id = \"${google_monitoring_uptime_check_config.iap_probe[each.key].uptime_check_id}\""
      comparison              = "COMPARISON_LT"
      threshold_value         = 1
      duration                = "120s"
      evaluation_missing_data = "EVALUATION_MISSING_DATA_ACTIVE"

      aggregations {
        alignment_period     = "60s"
        per_series_aligner   = "ALIGN_FRACTION_TRUE"
        cross_series_reducer = "REDUCE_MIN"
        group_by_fields      = ["metric.label.check_id"]
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "The paging signed-in GET ${local.synthetic_probe_path} failed or stopped reporting. It checks the main hostname whether Cloud Run or the DC API backend serves it. The separate DC verification monitor does not page. Missing data can open an incident only after the check has emitted its first result; verify a fresh passing result after deployment. Compare with the separate public /health check. Inspect Snowman signed-in IAP read execution logs in project `${var.project_id}`: a redirect or HTTP 401/403 suggests checking the registered programmatic OAuth client ID and the probe account's IAP grant for this exact path and host. For HTTP 429, confirm the probe log says `Protected API returned HTTP 429` and correlate its timestamp with frontend `https/request_count` if available. Check the serving API policy's live per-source-IP threshold. For a controlled manual check, use approved signed-in reads from a designated test IP that does not share routine callers' NAT: record the IP, counts, interval and HTTP results below and above the threshold. During failback, test the primary hostname only after it routes to the DC API. DC API backend request logging is disabled; do not require a Cloud Armor request log. Public health uses separate policies. The Cloud Run maintenance revision intentionally returns HTTP 503 DRAINED. Do not run the manual app-info check against that revision. Cloud Armor returns HTTP 502 on the main hostname while the outage fence blocks the Cloud Run API. Keep the policy enabled and follow the runbook's time-boxed snooze for this policy, Cloud Run API backend 5xx, and the burn policies. On a successful switch, before ending the snooze, require a successful direct main-host read as an ordinary API caller and a fresh passing result from this monitor on the serving backend. If failback is aborted, end the snooze before applying the route rollback; do not wait for a passing read. Public uptime and DC API backend 5xx remain unsnoozed. For other 5xx, check the monitored backend and its database. Do not share tokens or response bodies."
  }
}
