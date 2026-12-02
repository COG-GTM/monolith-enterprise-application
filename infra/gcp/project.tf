resource "google_project_service" "foundation" {
  for_each = toset(concat([
    "artifactregistry.googleapis.com",
    "compute.googleapis.com",
    "iam.googleapis.com",
    "iap.googleapis.com",
    "logging.googleapis.com",
    "run.googleapis.com",
    "secretmanager.googleapis.com",
    "servicenetworking.googleapis.com",
    "sqladmin.googleapis.com",
    ], local.dc_verification_domain == null ? [] : [
    "certificatemanager.googleapis.com",
    "networksecurity.googleapis.com",
    "networkservices.googleapis.com",
    ], var.manage_cloud_run_ingress_policy ? ["orgpolicy.googleapis.com"] : [],
  length(var.liquibase_executor_impersonators) > 0 ? ["iamcredentials.googleapis.com"] : []))

  project            = var.project_id
  service            = each.key
  disable_on_destroy = false
}

resource "google_project_service" "monitoring" {
  project            = var.project_id
  service            = "monitoring.googleapis.com"
  disable_on_destroy = false
}

moved {
  from = google_project_service.foundation["monitoring.googleapis.com"]
  to   = google_project_service.monitoring
}

data "google_project" "cloud_run_ingress_policy" {
  count      = var.manage_cloud_run_ingress_policy ? 1 : 0
  project_id = var.project_id
}

resource "google_org_policy_policy" "cloud_run_ingress" {
  count  = var.manage_cloud_run_ingress_policy ? 1 : 0
  parent = "projects/${data.google_project.cloud_run_ingress_policy[0].number}"
  name   = "projects/${data.google_project.cloud_run_ingress_policy[0].number}/policies/run.allowedIngress"

  spec {
    rules {
      values {
        allowed_values = ["internal-and-cloud-load-balancing"]
      }
    }
  }

  lifecycle {
    prevent_destroy = true
  }

  depends_on = [google_project_service.foundation]
}

locals {
  snowman_name = "snowman"
  password_key_hex_digit_patterns = merge(
    { for digit in range(10) : tostring(digit) => "(?:${digit}|%3${digit})" },
    { for index, digit in split("", "abcdef") : digit => "(?:${digit}|%[46]${index + 1})" }
  )
  password_key_character_encodings = {
    p   = ["50", "70"]
    a   = ["41", "61"]
    s   = ["53", "73", "c5 bf"]
    w   = ["57", "77"]
    o   = ["4f", "6f"]
    r   = ["52", "72"]
    d   = ["44", "64"]
    "1" = ["31"]
    "2" = ["32"]
    "3" = ["33"]
  }
  password_key_character_patterns = {
    for character, encodings in local.password_key_character_encodings : character => "(?:${join("|", concat([character], [
      for encoding in encodings : join("", [
        for byte in split(" ", encoding) :
        "%(?:${byte}|25${join("", [for digit in split("", byte) : local.password_key_hex_digit_patterns[digit]])})"
      ])
    ]))})"
  }
  password_key_prefix        = join("", [for character in split("", "password") : local.password_key_character_patterns[character]])
  password_key_suffix        = join("|", [for digit in ["1", "2", "3"] : local.password_key_character_patterns[digit]])
  password_key_pattern       = "${local.password_key_prefix}(?:${local.password_key_suffix})?"
  password_query_url_pattern = "(?i)^[^?#]*[?](?:[^#]*[&;])?${local.password_key_pattern}=[^&#]+"
  audit_log_services         = toset(["secretmanager.googleapis.com", "cloudsql.googleapis.com"])
  audit_log_types            = toset(["ADMIN_READ", "DATA_READ", "DATA_WRITE"])
}

resource "google_logging_project_exclusion" "password_query_requests" {
  project     = var.project_id
  name        = "password-query-requests"
  description = "Exclude password queries in request URLs for every method and in referers for GET and HEAD, regardless of status."
  disabled    = false

  filter = <<-EOT
    ((resource.type="http_load_balancer" AND resource.labels.url_map_name=("${local.snowman_name}" OR "snowman-browser-canary")) OR
     (resource.type="cloud_run_revision" AND resource.labels.service_name="${local.snowman_name}" AND log_id("run.googleapis.com/requests")))
    AND (httpRequest.requestUrl =~ "${local.password_query_url_pattern}" OR
         ((httpRequest.requestMethod="GET" OR httpRequest.requestMethod="HEAD") AND
          httpRequest.referer =~ "${local.password_query_url_pattern}"))
  EOT

  depends_on = [google_project_service.foundation["logging.googleapis.com"]]
}

resource "google_project_iam_audit_config" "data_access" {
  for_each = local.audit_log_services
  project  = var.project_id
  service  = each.key

  dynamic "audit_log_config" {
    for_each = local.audit_log_types
    content {
      log_type         = audit_log_config.value
      exempted_members = lookup(lookup(var.audit_log_exempted_members, each.key, {}), audit_log_config.value, [])
    }
  }
}

resource "google_artifact_registry_repository" "snowman" {
  repository_id = "snowman"
  description   = "Snowman and Liquibase container images"
  location      = var.region
  format        = "DOCKER"

  depends_on = [google_project_service.foundation["artifactregistry.googleapis.com"]]
}
