locals {
  health_path = "/health"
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
  }

  depends_on = [
    google_cloud_run_v2_service_iam_member.public,
    google_project_service.foundation["monitoring.googleapis.com"],
    google_compute_global_forwarding_rule.https,
  ]
}
