locals {
  health_path = "/health"

  run_scope = join(" AND ", [
    "resource.type = \"cloud_run_revision\"",
    "resource.labels.project_id = \"${var.project_id}\"",
    "resource.labels.location = \"${google_cloud_run_v2_service.app.location}\"",
    "resource.labels.service_name = \"${google_cloud_run_v2_service.app.name}\"",
  ])
  requests          = "metric.type = \"run.googleapis.com/request_count\" AND ${local.run_scope}"
  server_errors     = "${local.requests} AND metric.labels.response_code_class = \"5xx\""
  request_latencies = "metric.type = \"run.googleapis.com/request_latencies\" AND ${local.run_scope}"
  uptime_result     = "metric.type = \"monitoring.googleapis.com/uptime_check/check_passed\" AND resource.type = \"uptime_url\" AND metric.labels.check_id = \"${google_monitoring_uptime_check_config.health.uptime_check_id}\""

  latency_aggregation = {
    alignment_period     = "300s"
    per_series_aligner   = "ALIGN_SUM"
    cross_series_reducer = "REDUCE_PERCENTILE_95"
  }
  request_aggregation = {
    alignment_period     = "300s"
    per_series_aligner   = "ALIGN_SUM"
    cross_series_reducer = "REDUCE_SUM"
  }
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

resource "google_monitoring_custom_service" "snowman" {
  service_id   = "${google_cloud_run_v2_service.app.name}-${google_cloud_run_v2_service.app.location}-slo"
  display_name = "Snowman Cloud Run (${google_cloud_run_v2_service.app.location})"

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}

resource "google_monitoring_slo" "availability" {
  service             = google_monitoring_custom_service.snowman.service_id
  slo_id              = "availability"
  display_name        = "Snowman request availability (99.5%)"
  goal                = 0.995
  rolling_period_days = 30

  request_based_sli {
    good_total_ratio {
      good_service_filter  = "${local.requests} AND metric.labels.response_code_class != \"5xx\""
      total_service_filter = local.requests
    }
  }
}

resource "google_monitoring_slo" "latency" {
  service             = google_monitoring_custom_service.snowman.service_id
  slo_id              = "latency"
  display_name        = "Snowman request latency (95% within ${var.request_latency_threshold_ms} ms)"
  goal                = 0.95
  rolling_period_days = 30

  request_based_sli {
    distribution_cut {
      distribution_filter = local.request_latencies
      range {
        max = var.request_latency_threshold_ms
      }
    }
  }
}

locals {
  burn_objectives = {
    availability = {
      slo   = google_monitoring_slo.availability.id
      steps = "Look for Cloud Run 5xx responses, recent revisions and Cloud SQL connectivity failures. Check the HTTPS uptime signal to distinguish an edge or database failure."
    }
    latency = {
      slo   = google_monitoring_slo.latency.id
      steps = "Compare p95 by revision and inspect Cloud SQL and client-system timings. Check for REST retries, JMS reconnect warnings and recent rollouts."
    }
  }
  burn_windows = {
    fast = {
      long      = "3600s"
      short     = "300s"
      threshold = 14.4
    }
    slow = {
      long      = "21600s"
      short     = "1800s"
      threshold = 6
    }
  }
}

resource "google_monitoring_alert_policy" "slo_burn" {
  for_each = {
    for pair in setproduct(keys(local.burn_objectives), keys(local.burn_windows)) :
    join("-", pair) => {
      objective = pair[0]
      tier      = pair[1]
      slo       = local.burn_objectives[pair[0]].slo
      steps     = local.burn_objectives[pair[0]].steps
      windows   = local.burn_windows[pair[1]]
    }
  }

  display_name          = "Snowman ${each.value.objective} SLO burn (${each.value.tier})"
  combiner              = "AND"
  notification_channels = var.monitoring_notification_channels

  dynamic "conditions" {
    for_each = [each.value.windows.long, each.value.windows.short]
    content {
      display_name = "${each.value.objective} error budget burn above ${each.value.windows.threshold}x over ${conditions.value}"
      condition_threshold {
        filter          = "select_slo_burn_rate(\"${each.value.slo}\", \"${conditions.value}\")"
        comparison      = "COMPARISON_GT"
        threshold_value = each.value.windows.threshold
        duration        = "0s"
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Snowman's 30-day ${each.value.objective} SLO burned budget above ${each.value.windows.threshold}x the sustainable rate across both the ${each.value.windows.long} and ${each.value.windows.short} lookback windows. ${each.value.steps} Open the **Snowman Cloud Run observability** dashboard and filter Cloud Logging to service `${google_cloud_run_v2_service.app.name}` in `${var.region}` (project `${var.project_id}`). Correlate with the incident start time; do not include request bodies or credentials in Slack."
  }
}

resource "google_monitoring_alert_policy" "uptime" {
  display_name          = "Snowman HTTPS health probe failed"
  combiner              = "OR"
  notification_channels = var.monitoring_notification_channels

  conditions {
    display_name = "At least two locations fail the health probe"
    condition_threshold {
      filter          = local.uptime_result
      comparison      = "COMPARISON_GT"
      threshold_value = 1
      duration        = "120s"
      aggregations {
        alignment_period     = "60s"
        per_series_aligner   = "ALIGN_NEXT_OLDER"
        cross_series_reducer = "REDUCE_COUNT_FALSE"
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Probe `https://${lower(var.domain)}${local.health_path}` through the load balancer. HTTP 503 with DOWN points to application readiness; check Cloud SQL, the JDBC connector and recent Cloud Run revisions. For DNS/TLS errors, 403 or 429, check the certificate and health backend/Cloud Armor rule before changing IAM. If failback is active, this URL probes the DC backend instead."
  }
}

resource "google_monitoring_alert_policy" "latency" {
  display_name          = "Snowman Cloud Run p95 latency"
  combiner              = "OR"
  notification_channels = var.monitoring_notification_channels

  conditions {
    display_name = "p95 exceeds ${var.request_latency_threshold_ms} ms for five minutes"
    condition_threshold {
      filter          = local.request_latencies
      comparison      = "COMPARISON_GT"
      threshold_value = var.request_latency_threshold_ms
      duration        = "300s"
      aggregations {
        alignment_period     = local.latency_aggregation.alignment_period
        per_series_aligner   = local.latency_aggregation.per_series_aligner
        cross_series_reducer = local.latency_aggregation.cross_series_reducer
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Cloud Run container request p95 exceeded ${var.request_latency_threshold_ms} ms. Open **Snowman Cloud Run observability** in project `${var.project_id}`, compare request latency by revision, then check Cloud SQL and client-system timings and retry activity. This signal excludes load balancer and container startup latency."
  }

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}

resource "google_monitoring_alert_policy" "error_rate" {
  display_name          = "Snowman Cloud Run 5xx rate"
  combiner              = "OR"
  notification_channels = var.monitoring_notification_channels

  conditions {
    display_name = "5xx exceeds 5% of requests for five minutes"
    condition_threshold {
      filter             = local.server_errors
      denominator_filter = local.requests
      comparison         = "COMPARISON_GT"
      threshold_value    = 0.05
      duration           = "300s"
      aggregations {
        alignment_period     = local.request_aggregation.alignment_period
        per_series_aligner   = local.request_aggregation.per_series_aligner
        cross_series_reducer = local.request_aggregation.cross_series_reducer
      }
      denominator_aggregations {
        alignment_period     = local.request_aggregation.alignment_period
        per_series_aligner   = local.request_aggregation.per_series_aligner
        cross_series_reducer = local.request_aggregation.cross_series_reducer
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Over 5% of requests reaching the Snowman Cloud Run service returned 5xx. In project `${var.project_id}`, compare the 5xx chart and request volume, then inspect failing revisions in Cloud Logging and check Cloud SQL and the HTTPS health probe. Edge failures rejected before Cloud Run are not included."
  }

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}

resource "google_logging_metric" "retries" {
  for_each = {
    jms = {
      description = "ActiveMQ failover transport warnings that report ongoing reconnect attempts"
      predicate = join(" AND ", [
        "jsonPayload.loggerName = \"org.apache.activemq.transport.failover.FailoverTransport\"",
        "jsonPayload.formattedMessage : \"continuing to retry.\"",
      ])
    }
    rest = {
      description = "Client-system REST retry events, one log entry per retry"
      predicate = join(" AND ", [
        "jsonPayload.loggerName = \"com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl\"",
        "jsonPayload.formattedMessage = \"client_system_rest_retry\"",
      ])
    }
  }

  name        = "${google_cloud_run_v2_service.app.name}_${each.key}_retries"
  description = each.value.description
  filter      = "${local.run_scope} AND ${each.value.predicate}"

  metric_descriptor {
    metric_kind = "DELTA"
    value_type  = "INT64"
    unit        = "1"
  }

  depends_on = [google_project_service.foundation["logging.googleapis.com"]]
}

resource "google_monitoring_alert_policy" "app_backend_5xx" {
  display_name          = "Snowman Cloud Run API backend 5xx"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.monitoring_notification_channels

  conditions {
    display_name = "5xx responses on the Cloud Run API backend"

    condition_threshold {
      filter = join(" AND ", [
        "resource.type = \"https_lb_rule\"",
        "metric.type = \"loadbalancing.googleapis.com/https/request_count\"",
        "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"",
        "metric.label.response_code_class = \"500\"",
      ])
      comparison      = "COMPARISON_GT"
      threshold_value = 0
      duration        = "0s"

      aggregations {
        alignment_period     = "300s"
        per_series_aligner   = "ALIGN_SUM"
        cross_series_reducer = "REDUCE_SUM"
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "The load balancer observed a 5xx on the IAP-protected Snowman Cloud Run API backend in project `${var.project_id}`. Check backend health, recent revisions and Cloud Run 5xx; errors that never reach the container may not appear in Cloud Run metrics. During health-only failback the HTTPS probe tests the DC, so an UP response does not rule out a Cloud Run outage."
  }

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}
