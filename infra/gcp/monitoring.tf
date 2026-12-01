locals {
  health_path                       = "/health"
  app_backend_5xx_alignment_seconds = 60
  app_backend_requests_filter = join(" AND ", [
    "resource.type = \"https_lb_rule\"",
    "resource.label.project_id = \"${var.project_id}\"",
    "metric.type = \"loadbalancing.googleapis.com/https/request_count\"",
    "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"",
  ])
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

  content_matchers {
    matcher = "MATCHES_JSON_PATH"
    content = jsonencode("UP")

    json_path_matcher {
      json_path    = "$.status"
      json_matcher = "EXACT_MATCH"
    }
  }

  depends_on = [
    google_cloud_run_v2_service_iam_member.public,
    google_project_service.foundation["monitoring.googleapis.com"],
    google_compute_global_forwarding_rule.https,
  ]
}

resource "google_monitoring_alert_policy" "app_backend_5xx" {
  display_name          = "Snowman Cloud Run API backend 5xx"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.notification_channels

  conditions {
    display_name = "Sustained 5xx rate on the Cloud Run API backend"

    condition_threshold {
      filter                  = "${local.app_backend_requests_filter} AND metric.label.response_code_class = \"500\""
      denominator_filter      = local.app_backend_requests_filter
      comparison              = "COMPARISON_GT"
      threshold_value         = var.app_backend_5xx_ratio_threshold
      duration                = "${var.app_backend_5xx_duration_seconds}s"
      evaluation_missing_data = "EVALUATION_MISSING_DATA_INACTIVE"

      aggregations {
        alignment_period     = "${local.app_backend_5xx_alignment_seconds}s"
        per_series_aligner   = "ALIGN_SUM"
        cross_series_reducer = "REDUCE_SUM"
      }

      denominator_aggregations {
        alignment_period     = "${local.app_backend_5xx_alignment_seconds}s"
        per_series_aligner   = "ALIGN_SUM"
        cross_series_reducer = "REDUCE_SUM"
      }
    }
  }

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}
