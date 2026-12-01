locals {
  dashboard_charts = merge({
    "HTTPS health check pass fraction" = {
      timeSeriesFilter = {
        filter = local.uptime_result
        aggregation = {
          alignmentPeriod    = "300s"
          perSeriesAligner   = "ALIGN_FRACTION_TRUE"
          crossSeriesReducer = "REDUCE_MEAN"
        }
      }
    }
    "Cloud Run requests (5m count)" = {
      timeSeriesFilter = {
        filter = local.requests
        aggregation = {
          alignmentPeriod    = local.request_aggregation.alignment_period
          perSeriesAligner   = local.request_aggregation.per_series_aligner
          crossSeriesReducer = local.request_aggregation.cross_series_reducer
        }
      }
    }
    "Cloud Run p95 latency (ms)" = {
      timeSeriesFilter = {
        filter = local.request_latencies
        aggregation = {
          alignmentPeriod    = local.latency_aggregation.alignment_period
          perSeriesAligner   = local.latency_aggregation.per_series_aligner
          crossSeriesReducer = local.latency_aggregation.cross_series_reducer
        }
      }
    }
    "Cloud Run p95 latency by revision (ms)" = {
      timeSeriesFilter = {
        filter = local.request_latencies
        aggregation = {
          alignmentPeriod    = local.latency_aggregation.alignment_period
          perSeriesAligner   = local.latency_aggregation.per_series_aligner
          crossSeriesReducer = local.latency_aggregation.cross_series_reducer
          groupByFields      = ["resource.label.revision_name"]
        }
      }
    }
    "Cloud Run 5xx fraction" = {
      prometheusQuery = format(local.server_error_ratio, "5m", "5m", "5m")
    }
    "API backend request rate (req/s)" = {
      prometheusQuery = format(local.api_request_rate, "5m")
    }
    "API backend 5xx fraction" = {
      prometheusQuery = format(local.api_error_ratio, "5m", "5m", "5m")
    }
    "API backend p95 latency (ms)" = {
      prometheusQuery = "histogram_quantile(0.95, ${format(local.api_latency_histogram, "5m")})"
    }
    }, {
    for metric, title in {
      jms_transport_interrupted = "JMS transport interruptions (5m count)"
      jms_transport_resumed     = "JMS transport resumed (includes initial connects; 5m count)"
      rest_retries              = "Client-system REST retries (5m count)"
      dual_publish_unconfirmed  = "Pub/Sub dual publishes unconfirmed (5m count)"
      } : title => {
      timeSeriesFilter = {
        filter = metric == "dual_publish_unconfirmed" ? local.dual_publish_harness_metric : "metric.type = \"logging.googleapis.com/user/${google_logging_metric.integration_events[metric].name}\" AND ${local.run_scope}"
        aggregation = {
          alignmentPeriod    = "300s"
          perSeriesAligner   = "ALIGN_SUM"
          crossSeriesReducer = "REDUCE_SUM"
        }
      }
    } if metric != "dual_publish_unconfirmed" || local.dual_publish_harness_enabled
  })
}

resource "google_monitoring_dashboard" "snowman" {
  dashboard_json = jsonencode({
    displayName = "Snowman Cloud Run observability"
    gridLayout = {
      columns = 2
      widgets = [
        for title, query in local.dashboard_charts : {
          title = title
          xyChart = {
            dataSets = [{
              timeSeriesQuery = query
              plotType        = "LINE"
            }]
          }
        }
      ]
    }
  })

  depends_on = [google_project_service.foundation["monitoring.googleapis.com"]]
}
