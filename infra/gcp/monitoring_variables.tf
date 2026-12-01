variable "request_latency_threshold_ms" {
  description = "Provisional Cloud Run container latency target in milliseconds, shared by the 95% latency SLO and p95 alert."
  type        = number
  default     = 1000

  validation {
    condition     = var.request_latency_threshold_ms > 0
    error_message = "The request latency threshold must be positive."
  }
}
