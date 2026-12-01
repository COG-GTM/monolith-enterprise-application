variable "request_latency_threshold_ms" {
  description = "Provisional latency target in milliseconds for the API backend latency SLO and the separate Cloud Run container p95 alert."
  type        = number
  default     = 1000

  validation {
    condition     = var.request_latency_threshold_ms > 0
    error_message = "The request latency threshold must be positive."
  }

  validation {
    condition     = var.request_latency_threshold_ms < 3600000
    error_message = "The request latency threshold must be below 3,600,000 ms (one hour) so it stays below the latency histogram ceiling used for burn alerts."
  }
}
