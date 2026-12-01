variable "request_latency_threshold_ms" {
  description = "Provisional latency target in milliseconds for the API backend latency SLO and the separate Cloud Run container p95 alert."
  type        = number
  default     = 1000

  validation {
    condition     = var.request_latency_threshold_ms > 0
    error_message = "The request latency threshold must be positive."
  }
}

variable "pause_uptime_alert_for_dc_startup" {
  description = "Temporarily disable public /health paging while the DC app starts after routing /health to DC. The probe and API alerting continue to run."
  type        = bool
  default     = false
}
