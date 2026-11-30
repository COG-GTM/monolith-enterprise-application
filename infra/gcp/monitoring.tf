locals {
  health_path = "/health"
}

resource "google_project_service_identity" "monitoring" {
  provider = google-beta
  service  = google_project_service.foundation["monitoring.googleapis.com"].service
}

resource "google_cloud_run_v2_service_iam_member" "monitoring" {
  location = google_cloud_run_v2_service.app.location
  name     = google_cloud_run_v2_service.app.name
  role     = "roles/run.invoker"
  member   = google_project_service_identity.monitoring.member
}

resource "google_monitoring_uptime_check_config" "health" {
  display_name = "Snowman HTTPS health"
  timeout      = "10s"
  period       = "60s"

  monitored_resource {
    type = "uptime_url"
    labels = {
      project_id = var.project_id
      host       = lower(var.domain)
    }
  }

  http_check {
    request_method = "GET"
    path           = local.health_path
    port           = 443
    use_ssl        = true
    validate_ssl   = true

    service_agent_authentication {
      type = "OIDC_TOKEN"
    }
  }

  depends_on = [
    google_cloud_run_v2_service_iam_member.monitoring,
    google_compute_global_forwarding_rule.https,
  ]
}
