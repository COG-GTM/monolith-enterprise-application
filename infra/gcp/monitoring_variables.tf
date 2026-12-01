variable "monitoring_notification_channels" {
  description = "Existing Cloud Monitoring notification channel resource names, including the staging Slack channel used by the on-call bot. An empty set creates policies without notification delivery."
  type        = set(string)
  default     = []

  validation {
    condition = alltrue([
      for channel in var.monitoring_notification_channels :
      can(regex("^projects/[^/]+/notificationChannels/[0-9]+$", channel))
    ])
    error_message = "Use full Cloud Monitoring notification channel names: projects/PROJECT/notificationChannels/ID."
  }
}

variable "request_latency_threshold_ms" {
  description = "Provisional Cloud Run container latency target in milliseconds, shared by the 95% latency SLO and p95 alert."
  type        = number
  default     = 1000

  validation {
    condition     = var.request_latency_threshold_ms > 0
    error_message = "The request latency threshold must be positive."
  }
}
