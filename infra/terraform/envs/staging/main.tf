provider "google" {
  project = var.project_id
  region  = "us-central1"

  default_labels = {
    costcenter         = var.cost_center
    owner              = var.owner
    dataclassification = "internal-synthetic"
    environment        = "staging"
    app                = "snowman"
    managed-by         = "terraform"
  }
}

module "foundation" {
  source = "../../modules/foundation"

  environment        = "staging"
  project_id         = var.project_id
  project_number     = var.project_number
  region             = "us-central1"
  billing_account_id = var.billing_account_id

  monthly_budget_usd  = var.monthly_budget_usd
  budget_alert_emails = var.budget_alert_emails

  github_deploy_environment = "gcp-staging"

  subnet_cidr            = "10.20.0.0/24"
  broker_subnet_cidr     = "10.20.1.0/28"
  psa_cidr_prefix_length = 20
  client_system_cidr     = var.client_system_cidr

  cloudsql_private_ip      = var.cloudsql_private_ip
  broker_private_ip        = var.broker_private_ip
  client_system_private_ip = var.client_system_private_ip

  enable_connectivity_probes = var.enable_connectivity_probes
  probe_image                = var.probe_image

  labels = {
    costcenter         = var.cost_center
    owner              = var.owner
    dataclassification = "internal-synthetic"
    environment        = "staging"
  }
}
