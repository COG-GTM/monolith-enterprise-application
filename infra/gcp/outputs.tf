output "artifact_registry_repository" {
  description = "Docker repository URL for the Snowman and Liquibase images."
  value       = "${var.region}-docker.pkg.dev/${var.project_id}/${google_artifact_registry_repository.snowman.repository_id}"
}

output "cloud_run_service" {
  description = "Cloud Run service name for release automation."
  value       = google_cloud_run_v2_service.app.name
}

output "liquibase_job" {
  description = "Cloud Run job name for release automation, or null if the job is disabled."
  value       = one(google_cloud_run_v2_job.liquibase[*].name)
}

output "iap_programmatic_client_id" {
  description = "OAuth audience for caller ID tokens on the main API and enabled pre-DNS and DC backends, or null when not configured."
  value       = var.iap_programmatic_client_id
}

output "predns_backend_iap_audience" {
  description = "Numeric IAP JWT audience of the pre-DNS API backend, or null when disabled."
  value       = local.predns_backend_audience
}


locals {
  api_maintenance_snooze_policy_names = concat(
    [for policy in google_monitoring_alert_policy.slo_burn : policy.name],
    [google_monitoring_alert_policy.app_backend_5xx.name],
  )
}

output "maintenance_snooze_policy_names" {
  description = "Create one cutover, failback, or return snooze per policy name: Cloud Run API backend 5xx, all SLO burn policies, and the main signed-in probe policy if configured."
  value = concat(
    local.api_maintenance_snooze_policy_names,
    [for key, policy in google_monitoring_alert_policy.iap_probe : policy.name if key == "read"],
  )
}

output "ticket_8_staging_snooze_policy_names" {
  description = "Create one staging-only Ticket 8 snooze per policy name: API backend 5xx and all SLO burn policies, excluding the main signed-in probe so it can page."
  value       = var.deployment_environment == "staging" ? local.api_maintenance_snooze_policy_names : []
}

output "dual_publish_harness_service_account_email" {
  description = "Compare authenticated log writer evidence against this approved harness service account before counting an entry."
  value       = var.dual_publish_harness_service_account_email
}

output "cloud_sql_instance_name" {
  description = "Name of the active Cloud SQL instance for administration."
  value       = google_sql_database_instance.snowman.name
}
output "cloud_sql_connection_name" {
  description = "Cloud SQL instance connection name for administration through a connector."
  value       = google_sql_database_instance.snowman.connection_name
}

output "data_access_audit_log_types" {
  description = "Project IAM audit log types configured for Cloud SQL and Secret Manager."
  value = {
    for service, config in google_project_iam_audit_config.data_access :
    service => toset(config.audit_log_config[*].log_type)
  }
}

output "load_balancer_ip" {
  description = "IPv4 address to publish as the HTTPS hostname's DNS A record."
  value       = google_compute_global_address.app.address
}

output "browser_writer_canary_endpoint" {
  description = "Isolated listener IPv4 address (never publish in DNS) and IAP audience for final-hostname browser writer canaries."
  sensitive   = true
  value = local.browser_canary_audience == null ? null : {
    ip_address   = one(google_compute_global_address.browser_canary).address
    iap_audience = local.browser_canary_audience
  }
}

output "dc_verification_endpoint" {
  description = "DNS A record to create and managed certificate to verify for the DC verification hostname, or null when disabled."
  value = local.dc_verification_domain == null ? null : {
    dns_record = {
      name  = local.dc_verification_domain
      type  = "A"
      value = google_compute_global_address.app.address
    }
    certificate_name = google_compute_managed_ssl_certificate.app[local.dc_verification_domain].name
  }
}

output "dc_app_iap_audience" {
  description = "DC app IAP_AUDIENCE: Cloud Run API, DC verification, DC API, and temporary DC writer (if enabled), or null when DC verification is disabled."
  value       = local.dc_iap_audiences == null ? null : join(",", local.dc_iap_audiences)
}

output "dc_writer_replacement_endpoint" {
  description = "DNS, certificate, and IAP JWT audience for the temporary DC writer backend; null when disabled."
  value = local.dc_writer_domain == null ? null : {
    dns_record = {
      name  = local.dc_writer_domain
      type  = "A"
      value = google_compute_global_address.app.address
    }
    certificate_name = google_compute_managed_ssl_certificate.app[local.dc_writer_domain].name
    iap_audience     = local.dc_writer_audience
  }
}

output "vpn_gateway_interfaces" {
  description = "Public GCP HA VPN interface IDs and IP addresses to configure on the DC gateway."
  value       = module.ha_vpn.gateway_interfaces
}

output "vpn_tunnel_names" {
  description = "GCP tunnel names to use when verifying VPN health."
  value       = [for tunnel in module.ha_vpn.tunnels : tunnel.name]
}

output "vpn_advertised_cidrs" {
  description = "CIDR ranges to verify that the DC learns from the HA VPN Cloud Router."
  value       = module.ha_vpn.advertised_cidrs
}
