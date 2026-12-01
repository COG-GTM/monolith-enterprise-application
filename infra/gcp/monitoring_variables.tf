variable "dual_publish_harness_resource_type" {
  description = "Cloud Logging monitored resource type for the messaging harness in the rehearsal project (for example, cloud_run_job or gce_instance)."
  type        = string
  default     = "cloud_run_job"
  nullable    = false

  validation {
    condition     = can(regex("^[a-z][a-z0-9_]*$", var.dual_publish_harness_resource_type))
    error_message = "Set dual_publish_harness_resource_type to a Cloud Logging monitored resource type."
  }
}

variable "startup_maintenance_pending_snooze_policies" {
  description = "Temporarily create these missing first-cutover policies disabled, then clear the set once the live policies are covered by the maintenance snooze."
  type        = set(string)
  default     = []
  nullable    = false

  validation {
    condition = length(var.startup_maintenance_pending_snooze_policies) == 0 || (
      var.deployment_environment == "production" && var.maintenance_mode && var.rollback_window_open &&
      !local.api_cutover_controls_enabled && !var.iap_synthetic_probe_dns_handoff_verified &&
      length(setsubtract(var.startup_maintenance_pending_snooze_policies, [
        "app-backend-5xx", "availability-fast", "availability-slow", "latency-fast", "latency-slow", "iap-probe"
      ])) == 0
    )
    error_message = "Stage only missing snooze-listed policies during first-cutover production startup maintenance, before setting handoff attestation or migration fences."
  }
}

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
    error_message = "The request latency threshold must be below the Cloud Run maximum request timeout of 3,600,000 ms (one hour)."
  }
}
