variable "dual_publish_harness_resource_type" {
  description = "Messaging harness monitored resource type: cloud_run_job or gce_instance. Null disables the dual-publish counters and alert."
  type        = string
  default     = null

  validation {
    condition     = var.dual_publish_harness_resource_type == null ? true : contains(["cloud_run_job", "gce_instance"], var.dual_publish_harness_resource_type)
    error_message = "Set dual_publish_harness_resource_type to cloud_run_job or gce_instance."
  }
}

variable "dual_publish_harness_job_name" {
  description = "Exact Cloud Run job_name resource label, required for a cloud_run_job messaging harness."
  type        = string
  default     = null

  validation {
    condition = var.dual_publish_harness_resource_type == "cloud_run_job" ? (
      can(regex("^[a-z]([a-z0-9-]{0,47}[a-z0-9])?$", var.dual_publish_harness_job_name))
    ) : var.dual_publish_harness_job_name == null
    error_message = "Set dual_publish_harness_job_name to a valid Cloud Run job name only when the harness resource type is cloud_run_job."
  }
}

variable "dual_publish_harness_instance_id" {
  description = "Exact numeric Compute Engine instance_id resource label, required for a gce_instance messaging harness."
  type        = string
  default     = null

  validation {
    condition = var.dual_publish_harness_resource_type == "gce_instance" ? (
      can(regex("^[1-9][0-9]{0,19}$", var.dual_publish_harness_instance_id))
    ) : var.dual_publish_harness_instance_id == null
    error_message = "Set dual_publish_harness_instance_id to a numeric Compute Engine instance ID only when the harness resource type is gce_instance."
  }
}

variable "dual_publish_harness_location" {
  description = "Exact Cloud Run location or Compute Engine zone resource label, required when a messaging harness is configured."
  type        = string
  default     = null

  validation {
    condition = (
      var.dual_publish_harness_resource_type == "cloud_run_job" ? can(regex("^[a-z]+-[a-z]+[0-9]+$", var.dual_publish_harness_location)) :
      var.dual_publish_harness_resource_type == "gce_instance" ? can(regex("^[a-z]+-[a-z]+[0-9]+-[a-z]$", var.dual_publish_harness_location)) :
      var.dual_publish_harness_location == null
    )
    error_message = "Set dual_publish_harness_location to the Cloud Run region or GCE zone for the configured harness."
  }
}

variable "dual_publish_harness_service_account_email" {
  description = "Approved service account that writes harness logs. Required when a messaging harness is configured."
  type        = string
  default     = null

  validation {
    condition = var.dual_publish_harness_resource_type == null ? var.dual_publish_harness_service_account_email == null : (
      can(regex("^[a-z0-9-]+@[a-z0-9-]+[.]iam[.]gserviceaccount[.]com$", var.dual_publish_harness_service_account_email))
    )
    error_message = "Set the approved harness writer service account email when configuring a messaging harness."
  }

  validation {
    condition = var.dual_publish_harness_service_account_email == null ? true : !contains([
      "${local.iap_probe_build_account_id}@${var.project_id}.iam.gserviceaccount.com",
      lower(coalesce(var.iap_synthetic_probe_service_account_email, "-")),
    ], var.dual_publish_harness_service_account_email)
    error_message = "The harness writer service account must differ from the IAP probe build and runtime service accounts."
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
