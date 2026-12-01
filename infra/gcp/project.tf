resource "google_project_service" "foundation" {
  for_each = toset(concat([
    "artifactregistry.googleapis.com",
    "compute.googleapis.com",
    "iam.googleapis.com",
    "iap.googleapis.com",
    "logging.googleapis.com",
    "monitoring.googleapis.com",
    "run.googleapis.com",
    "secretmanager.googleapis.com",
    "servicenetworking.googleapis.com",
    "sqladmin.googleapis.com",
    ], local.dc_verification_domain == null ? [] : [
    "certificatemanager.googleapis.com",
    "networksecurity.googleapis.com",
    "networkservices.googleapis.com",
  ], var.manage_cloud_run_ingress_policy ? ["orgpolicy.googleapis.com"] : []))

  service            = each.key
  disable_on_destroy = false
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
  snowman_name               = "snowman"
  password_query_url_pattern = "(?i)^[^?#]*[?](?:[^#]*[&;])?(?:p|%(?:25)?[57]0)(?:a|%(?:25)?[46]1)(?:s|%(?:25)?[57]3|%(?:25)?c5%(?:25)?bf)(?:s|%(?:25)?[57]3|%(?:25)?c5%(?:25)?bf)(?:w|%(?:25)?[57]7)(?:o|%(?:25)?[46]f)(?:r|%(?:25)?[57]2)(?:d|%(?:25)?[46]4)=[^&#]+"
  audit_log_services         = toset(["secretmanager.googleapis.com", "cloudsql.googleapis.com"])
  audit_log_types            = toset(["ADMIN_READ", "DATA_READ", "DATA_WRITE"])
}

resource "google_logging_project_exclusion" "password_query_requests" {
  project     = var.project_id
  name        = "password-query-requests"
  description = "Exclude password queries in request URLs for every method and in referers for GET and HEAD, regardless of status."
  disabled    = false

  filter = <<-EOT
    ((resource.type="http_load_balancer" AND resource.labels.url_map_name="${local.snowman_name}") OR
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
