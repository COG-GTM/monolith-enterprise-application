locals {
  health_path                       = "/health"
  app_backend_5xx_alignment_seconds = 60
  api_backend_names = {
    app = google_compute_backend_service.app.name
    dc  = try(google_compute_backend_service.dc_api[0].name, null)
  }
  api_backend_requests_filters = {
    for backend, name in local.api_backend_names : backend => join(" AND ", [
      "resource.type = \"https_lb_rule\"",
      "resource.label.project_id = \"${var.project_id}\"",
      "metric.type = \"loadbalancing.googleapis.com/https/request_count\"",
      "resource.label.backend_target_name = \"${name}\"",
    ]) if name != null
  }

  run_scope = join(" AND ", [
    "resource.type = \"cloud_run_revision\"",
    "resource.labels.project_id = \"${var.project_id}\"",
    "resource.labels.location = \"${google_cloud_run_v2_service.app.location}\"",
    "resource.labels.service_name = \"${google_cloud_run_v2_service.app.name}\"",
  ])
  dual_publish_harness_enabled = var.dual_publish_harness_resource_type != null
  dual_publish_harness_label   = var.dual_publish_harness_resource_type == "cloud_run_job" ? "job_name" : "instance_id"
  dual_publish_harness_value   = var.dual_publish_harness_resource_type == "cloud_run_job" ? var.dual_publish_harness_job_name : var.dual_publish_harness_instance_id
  dual_publish_harness_scope   = local.dual_publish_harness_enabled ? "resource.type = ${jsonencode(var.dual_publish_harness_resource_type)}" : null
  dual_publish_harness_labels = {
    (local.dual_publish_harness_label)                                                = local.dual_publish_harness_value
    (var.dual_publish_harness_resource_type == "cloud_run_job" ? "location" : "zone") = var.dual_publish_harness_location
  }
  dual_publish_harness_log_scope = local.dual_publish_harness_enabled ? join(" AND ", concat(
    [local.dual_publish_harness_scope],
    [for label, value in local.dual_publish_harness_labels : "resource.labels.${label} = ${jsonencode(value)}"],
  )) : null
  dual_publish_harness_metric = local.dual_publish_harness_enabled ? join(" AND ", concat([
    "metric.type = \"logging.googleapis.com/user/${google_logging_metric.integration_events["dual_publish_unconfirmed"].name}\"",
    local.dual_publish_harness_scope,
    ], [for label, value in local.dual_publish_harness_labels : "resource.label.${label} = ${jsonencode(value)}"], [
    "project = \"${var.project_id}\"",
  ])) : null
  requests          = "metric.type = \"run.googleapis.com/request_count\" AND ${local.run_scope}"
  request_latencies = "metric.type = \"run.googleapis.com/request_latencies\" AND ${local.run_scope}"
  uptime_result     = "metric.type = \"monitoring.googleapis.com/uptime_check/check_passed\" AND resource.type = \"uptime_url\" AND metric.labels.check_id = \"${google_monitoring_uptime_check_config.health.uptime_check_id}\""

  run_promql_scope   = "monitored_resource=\"cloud_run_revision\", project_id=\"${var.project_id}\", location=\"${google_cloud_run_v2_service.app.location}\", service_name=\"${google_cloud_run_v2_service.app.name}\""
  request_rate       = "sum(rate({\"run.googleapis.com/request_count\", ${local.run_promql_scope}}[%s]))"
  server_error_rate  = "sum(rate({\"run.googleapis.com/request_count\", ${local.run_promql_scope}, response_code_class=\"5xx\"}[%s]))"
  server_error_ratio = "(${local.server_error_rate} or 0 * ${local.request_rate}) / (${local.request_rate} > 0)"

  api_backend_scope = join(" AND ", [
    "resource.type = \"https_lb_rule\"",
    "resource.label.project_id = \"${var.project_id}\"",
    "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"",
  ])
  api_request_count_metric = "loadbalancing.googleapis.com/https/backend_request_count"
  api_latency_metric       = "loadbalancing.googleapis.com/https/backend_latencies"
  api_requests             = "metric.type = \"${local.api_request_count_metric}\" AND ${local.api_backend_scope}"
  api_latencies            = "metric.type = \"${local.api_latency_metric}\" AND ${local.api_backend_scope}"

  api_promql_scope      = "monitored_resource=\"https_lb_rule\", project_id=\"${var.project_id}\", backend_target_name=\"${google_compute_backend_service.app.name}\""
  api_ingestion_offset  = "4m"
  api_request_rate      = "sum(rate({\"${local.api_request_count_metric}\", ${local.api_promql_scope}}[%s] offset ${local.api_ingestion_offset}))"
  api_error_rate        = "sum(rate({\"${local.api_request_count_metric}\", ${local.api_promql_scope}, response_code_class=\"500\"}[%s] offset ${local.api_ingestion_offset}))"
  api_error_ratio       = "(${local.api_error_rate} or 0 * ${local.api_request_rate}) / (${local.api_request_rate} > 0)"
  api_latency_histogram = "sum by (le) (rate({\"${local.api_latency_metric}_bucket\", ${local.api_promql_scope}}[%s] offset ${local.api_ingestion_offset}))"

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

data "google_monitoring_uptime_check_ips" "public" {}

resource "google_logging_metric" "liquibase_job_changes" {
  count   = var.enable_liquibase_job ? 1 : 0
  name    = "snowman_liquibase_job_changes"
  project = var.project_id
  filter = join("\n", concat([
    "log_id(\"cloudaudit.googleapis.com/activity\")",
    "resource.type = \"cloud_run_job\"",
    "resource.labels.location = ${jsonencode(var.region)}",
    "resource.labels.job_name = (${jsonencode(one(google_cloud_run_v2_job.liquibase).name)} OR ${jsonencode(one(google_cloud_run_v2_job.liquibase_status).name)})",
    "protoPayload.serviceName = \"run.googleapis.com\"",
    "protoPayload.methodName =~ \"^google[.]cloud[.]run[.]v[0-9]+[.]Jobs[.](UpdateJob|ReplaceJob)$\"",
    ], var.liquibase_terraform_deployer_email == null ? [] : [
    "NOT protoPayload.authenticationInfo.principalEmail = ${jsonencode(var.liquibase_terraform_deployer_email)}",
  ]))

  metric_descriptor {
    metric_kind = "DELTA"
    value_type  = "INT64"
  }

  depends_on = [google_project_service.foundation["logging.googleapis.com"]]
}

resource "google_monitoring_alert_policy" "liquibase_job_changes" {
  count                 = var.enable_liquibase_job ? 1 : 0
  display_name          = "Snowman Liquibase job change: verify configuration drift"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.notification_channels

  conditions {
    display_name = "Liquibase job update by a non-Terraform principal"

    condition_threshold {
      filter          = "resource.type = \"cloud_run_job\" AND metric.type = \"logging.googleapis.com/user/${one(google_logging_metric.liquibase_job_changes).name}\""
      comparison      = "COMPARISON_GT"
      threshold_value = 0
      duration        = "0s"

      aggregations {
        alignment_period   = "60s"
        per_series_aligner = "ALIGN_SUM"
      }
    }
  }

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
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
  display_name = "Snowman Cloud Run API backend (${google_cloud_run_v2_service.app.location})"

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}

resource "google_monitoring_slo" "availability" {
  service             = google_monitoring_custom_service.snowman.service_id
  slo_id              = "availability"
  display_name        = "Snowman API backend availability (99.5%)"
  goal                = 0.995
  rolling_period_days = 30

  request_based_sli {
    good_total_ratio {
      bad_service_filter   = "${local.api_requests} AND metric.label.response_code_class = \"500\""
      total_service_filter = local.api_requests
    }
  }
}

resource "google_monitoring_slo" "latency" {
  service             = google_monitoring_custom_service.snowman.service_id
  slo_id              = "latency"
  display_name        = "Snowman API backend latency (95% within ${var.request_latency_threshold_ms} ms)"
  goal                = 0.95
  rolling_period_days = 30

  request_based_sli {
    distribution_cut {
      distribution_filter = local.api_latencies
      range {
        max = var.request_latency_threshold_ms
      }
    }
  }
}

locals {
  burn_objectives = {
    availability = {
      goal  = google_monitoring_slo.availability.goal
      steps = "Inspect 5xx responses on the load balancer's Cloud Run API backend. During the planned failback drain, the maintenance revision's HTTP 503 responses count against this SLO. Check Cloud Run revisions and Cloud SQL connectivity, and compare the separate HTTPS uptime signal."
    }
    latency = {
      goal  = google_monitoring_slo.latency.goal
      steps = "Compare API backend latency with Cloud Run p95 by revision to help localize the slowdown. Inspect Cloud SQL and client-system timings, REST retries, JMS transport interruptions, and recent rollouts."
    }
  }
  burn_windows = {
    fast = {
      long      = "1h"
      short     = "5m"
      threshold = 14.4
    }
    slow = {
      long      = "6h"
      short     = "30m"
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
      goal      = local.burn_objectives[pair[0]].goal
      steps     = local.burn_objectives[pair[0]].steps
      windows   = local.burn_windows[pair[1]]
    }
  }

  display_name          = "Snowman ${each.value.objective} SLO burn (${each.value.tier})"
  combiner              = "OR"
  enabled               = !contains(var.startup_maintenance_pending_snooze_policies, each.key)
  notification_channels = var.notification_channels

  conditions {
    display_name = "${each.value.objective} error budget burn above ${each.value.windows.threshold}x in both windows"
    condition_prometheus_query_language {
      query = join("\nand\n", [
        for window in [each.value.windows.long, each.value.windows.short] :
        each.value.objective == "availability" ? format(
          "(%s) > %.8f",
          format(local.api_error_ratio, window, window, window),
          (1 - each.value.goal) * each.value.windows.threshold,
          ) : format(
          "histogram_quantile(%.8f, %s) > %g",
          1 - (1 - each.value.goal) * each.value.windows.threshold,
          format(local.api_latency_histogram, window),
          var.request_latency_threshold_ms,
        )
      ])
      duration            = "0s"
      evaluation_interval = "60s"
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Snowman's 30-day API backend ${each.value.objective} SLO burned budget above ${each.value.windows.threshold}x the sustainable rate across both the ${each.value.windows.long} and ${each.value.windows.short} lookback windows. ${each.value.steps} Application maintenance returns HTTP 503 from Cloud Run and can consume error budget. The cutover write block (cutover_api_read_only) denies writes only on the primary Cloud Run API backend; the return block (return_api_read_only) also covers the pre-DNS backend when configured. These blocks and the outage fence return HTTP 502 at the edge without reaching the SLO backend. Cloud Armor API throttle 429s also stop at the edge and do not enter either backend SLO. Check Cloud Armor logs and frontend request counts for throttled callers. Correlate primary 502s with Cloud Armor deny logs; the separate API backend 5xx policy uses the frontend request metric. For cutover, failback, or return maintenance, keep the policy enabled and use the time-boxed snooze for every policy in maintenance_snooze_policy_names. If unexpected errors coincide with Cloud SQL maintenance, check database operations and the configured maintenance deny period; follow the runbook's version checks before the freeze and after promotion. If failback is aborted, end the failback snooze before applying the route rollback; do not wait for a passing API read. After successful cutover or return, before ending the snooze, require a fresh passing public uptime check and successful manual signed-in GET /app/info through production IAP on the primary hostname. After failback to DC, require the read from an ordinary API caller; on return to Cloud Run, require it from every production API caller. If the main signed-in monitor is configured, also require a fresh passing monitor result on the serving API. Public uptime and DC API backend 5xx remain unsnoozed. A passing return probe does not clear the write deny: keep it until the DC app has exited and the reverse replica has applied both marker transactions. Check whether the lookback windows still include the drain. Open the **Snowman Cloud Run observability** dashboard and filter Cloud Logging to service `${google_cloud_run_v2_service.app.name}` in `${var.region}` (project `${var.project_id}`). Correlate with the incident start time; do not include request bodies or credentials in Slack."
  }
}

moved {
  from = google_monitoring_alert_policy.uptime
  to   = google_monitoring_alert_policy.health_uptime
}

resource "google_monitoring_alert_policy" "health_uptime" {
  display_name          = "Snowman HTTPS health uptime"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.notification_channels

  conditions {
    display_name = "Snowman public HTTPS health check failing"

    condition_threshold {
      filter          = "resource.type = \"uptime_url\" AND metric.type = \"monitoring.googleapis.com/uptime_check/check_passed\" AND metric.label.check_id = \"${google_monitoring_uptime_check_config.health.uptime_check_id}\""
      comparison      = "COMPARISON_GT"
      threshold_value = 1
      duration        = "60s"

      aggregations {
        alignment_period     = "60s"
        per_series_aligner   = "ALIGN_NEXT_OLDER"
        cross_series_reducer = "REDUCE_COUNT_FALSE"
        group_by_fields      = ["metric.label.check_id"]
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Probe `https://${lower(var.domain)}${local.health_path}` through the load balancer. For HTTP 503 with DOWN, check readiness and database connectivity on the backend serving /health. During pre-DNS revision verification, the primary hostname's /health must route to DC before the Cloud Run public invoker is removed. Keep public health on DC while return tag access is prepared or private. For either failback path, move exact /health on the primary and configured pre-DNS hosts to verified read-only DC before revoking Cloud SQL workload access, and before applying the Cloud Armor fence on the forced path. Before moving the API, match a public /health request in the DC listener access log; uptime checks the JSON status, not the origin header. Only the Cloud Run health backend sets X-Snowman-Health-Origin: cloud-run; use it for manual verification after routing back. If post-switch verification fails, follow the rollback procedure in the runbook's **Verify DC failback before shifting API traffic** section: freeze DC writes and keep the Cloud SQL database fence active. End the failback snooze before applying the route rollback. For either rollback, apply dc_failback.route_api = false and leave /health on DC. Expect the API maintenance response for planned rollback or HTTP 502 for forced rollback with the Cloud Armor fence active. Do not reopen Cloud Run writes until the return procedure is complete. If /health points to DC, check the DC app and MySQL; otherwise check Cloud SQL, the JDBC connector and recent Cloud Run revisions. For DNS/TLS errors or 403, check the certificate and the health backend before changing IAM. Published Cloud Monitoring uptime checker IPs share a separate 10 requests per minute per source IP throttle on Cloud Run and DC; other sources share the 60 requests per minute aggregate quota per backend. If this uptime check reports HTTP 429, check which health rule matched, current published checker ranges and deployed rule priority, and whether traffic from the same shared checker IP exhausted its quota. A 429 from the public aggregate quota does not by itself imply uptime failed. Health 429s do not count in the API backend SLOs or API 5xx alerts."
  }
}

resource "google_monitoring_alert_policy" "latency" {
  display_name          = "Snowman Cloud Run p95 latency"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.notification_channels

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

resource "google_logging_metric" "integration_events" {
  for_each = { for key, event in {
    jms_transport_interrupted = {
      description = "ActiveMQ transport interruptions"
      logger      = "com.mycompany.entapp.snowman.infrastructure.messaging.BrokerConnectionFactory"
      event       = "activemq_transport_interrupted"
    }
    jms_transport_resumed = {
      description = "ActiveMQ transport resumed callbacks, including initial connections"
      logger      = "com.mycompany.entapp.snowman.infrastructure.messaging.BrokerConnectionFactory"
      event       = "activemq_transport_resumed"
    }
    rest_retries = {
      description = "Client-system REST retry events, one log entry per retry"
      logger      = "com.mycompany.entapp.snowman.domain.service.impl.ClientServiceImpl"
      event       = "client_system_rest_retry"
    }
    dual_publish_unconfirmed = {
      description = "Pub/Sub publishes not confirmed after ActiveMQ accepted the message"
      logger      = "com.mycompany.entapp.snowman.messaging.DualPublishUnconfirmed"
      severity    = "ERROR"
      harness     = true
    }
    dual_publish_confirmed = {
      description = "Pub/Sub publishes confirmed after ActiveMQ accepted the message"
      logger      = "com.mycompany.entapp.snowman.messaging.DualPublishConfirmed"
      severity    = "INFO"
      harness     = true
    }
  } : key => event if local.dual_publish_harness_enabled || !try(event.harness, false) }

  name        = "${google_cloud_run_v2_service.app.name}_${each.key}"
  description = each.value.description
  filter      = "${try(each.value.harness, false) ? local.dual_publish_harness_log_scope : local.run_scope} AND jsonPayload.loggerName = \"${each.value.logger}\" AND ${try("jsonPayload.formattedMessage = \"${each.value.event}\"", "severity = ${each.value.severity}")}"

  label_extractors = try(each.value.harness, false) ? { port = "REGEXP_EXTRACT(jsonPayload.formattedMessage, \"^(payroll|invoice|notification) message \")" } : null

  metric_descriptor {
    metric_kind = "DELTA"
    value_type  = "INT64"
    unit        = "1"

    dynamic "labels" {
      for_each = try(each.value.harness, false) ? ["port"] : []
      content {
        key         = labels.value
        value_type  = "STRING"
        description = "Messaging port"
      }
    }
  }

  depends_on = [google_project_service.foundation["logging.googleapis.com"]]
}

moved {
  from = google_logging_metric.retries["rest"]
  to   = google_logging_metric.integration_events["rest_retries"]
}

moved {
  from = google_monitoring_alert_policy.dual_publish_unconfirmed
  to   = google_monitoring_alert_policy.dual_publish_unconfirmed[0]
}

resource "google_monitoring_alert_policy" "dual_publish_unconfirmed" {
  count                 = local.dual_publish_harness_enabled ? 1 : 0
  display_name          = "Snowman Pub/Sub dual publish unconfirmed"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.notification_channels

  conditions {
    display_name = "A Pub/Sub copy was not confirmed after ActiveMQ accepted it"

    condition_threshold {
      filter          = local.dual_publish_harness_metric
      comparison      = "COMPARISON_GT"
      threshold_value = 0
      duration        = "0s"

      aggregations {
        alignment_period   = "300s"
        per_series_aligner = "ALIGN_SUM"
      }
    }
  }

  documentation {
    mime_type = "text/markdown"
    content   = "Do not switch production consumers to Pub/Sub. Investigate the unconfirmed copy in Cloud Logging before rerunning the rehearsal. An unconfirmed copy may still arrive; do not assume it is safe to replay."
  }

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}

resource "google_monitoring_alert_policy" "app_backend_5xx" {
  display_name          = "Snowman API backend 5xx"
  combiner              = "OR"
  enabled               = !contains(var.startup_maintenance_pending_snooze_policies, "app-backend-5xx")
  notification_channels = var.notification_channels

  conditions {
    display_name = "Sustained 5xx rate on the Cloud Run API backend"

    condition_threshold {
      filter                  = "${local.api_backend_requests_filters.app} AND metric.label.response_code_class = \"500\""
      denominator_filter      = local.api_backend_requests_filters.app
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

resource "google_monitoring_alert_policy" "dc_api_backend_5xx" {
  count                 = try(var.dc_failback.route_api, false) && local.dc_verification_domain != null ? 1 : 0
  display_name          = "Snowman DC API backend 5xx"
  combiner              = "OR"
  enabled               = true
  notification_channels = var.notification_channels

  conditions {
    display_name = "Sustained 5xx rate on the DC API backend"

    condition_threshold {
      filter                  = "${local.api_backend_requests_filters.dc} AND metric.label.response_code_class = \"500\""
      denominator_filter      = local.api_backend_requests_filters.dc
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
