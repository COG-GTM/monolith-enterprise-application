output "network_id" {
  value = google_compute_network.vpc.id
}

output "workload_subnet_id" {
  value = google_compute_subnetwork.workload.id
}

output "broker_subnet_id" {
  value = google_compute_subnetwork.broker.id
}

output "psa_range" {
  value = "${google_compute_global_address.psa.address}/${var.psa_cidr_prefix_length}"
}

output "private_dns_zone" {
  value = google_dns_managed_zone.snowman.name
}

output "network_tags" {
  value = {
    runtime   = local.runtime_tag
    migration = local.migration_tag
  }
}

output "service_accounts" {
  value = {
    runtime   = google_service_account.runtime.email
    migration = google_service_account.migration.email
    ci        = google_service_account.ci.email
  }
}

output "workload_identity_provider" {
  description = "Value for google-github-actions/auth workload_identity_provider."
  value       = google_iam_workload_identity_pool_provider.github.name
}

output "artifact_registry" {
  value = "${var.region}-docker.pkg.dev/${var.project_id}/${google_artifact_registry_repository.images.repository_id}"
}

output "kms_keys" {
  value = { for k, v in google_kms_crypto_key.key : k => v.id }
}

output "secret_ids" {
  value = sort([for s in google_secret_manager_secret.snowman : s.secret_id])
}
