locals {
  dashboard_charts = {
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
      timeSeriesFilterRatio = {
        numerator = {
          filter = local.server_errors
          aggregation = {
            alignmentPeriod    = local.request_aggregation.alignment_period
            perSeriesAligner   = local.request_aggregation.per_series_aligner
            crossSeriesReducer = local.request_aggregation.cross_series_reducer
          }
        }
        denominator = {
          filter = local.requests
          aggregation = {
            alignmentPeriod    = local.request_aggregation.alignment_period
            perSeriesAligner   = local.request_aggregation.per_series_aligner
            crossSeriesReducer = local.request_aggregation.cross_series_reducer
          }
        }
      }
    }
    "JMS reconnect warnings (5m count)" = {
      timeSeriesFilter = {
        filter = "metric.type = \"logging.googleapis.com/user/${google_logging_metric.retries["jms"].name}\" AND ${local.run_scope}"
        aggregation = {
          alignmentPeriod    = "300s"
          perSeriesAligner   = "ALIGN_SUM"
          crossSeriesReducer = "REDUCE_SUM"
        }
      }
    }
    "Client-system REST retries (5m count)" = {
      timeSeriesFilter = {
        filter = "metric.type = \"logging.googleapis.com/user/${google_logging_metric.retries["rest"].name}\" AND ${local.run_scope}"
        aggregation = {
          alignmentPeriod    = "300s"
          perSeriesAligner   = "ALIGN_SUM"
          crossSeriesReducer = "REDUCE_SUM"
        }
      }
    }
  }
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
