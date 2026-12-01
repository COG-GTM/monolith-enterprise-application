variable "environment" {
  description = "Environment name. ADR 0001 approves only private staging and a separate synthetic pilot."
  type        = string

  validation {
    condition     = contains(["staging", "pilot"], var.environment)
    error_message = "environment must be staging or pilot; production is out of scope (ADR 0001)."
  }
}

variable "project_id" {
  description = "Existing, platform-provisioned GCP project for this environment (one project per environment)."
  type        = string
}

variable "project_number" {
  description = "Numeric project number, used to address Google-managed service agents for CMEK grants."
  type        = string
}

variable "region" {
  description = "Single region for compute, data, keys, secrets and logs (ADR 0001 proposes us-central1, pending ARB)."
  type        = string
  default     = "us-central1"
}

variable "billing_account_id" {
  description = "Billing account that owns the budget (format 000000-000000-000000)."
  type        = string
}

variable "monthly_budget_usd" {
  description = "Monthly budget for the environment in USD. ADR 0001 estimates ~162 USD/month for the pilot."
  type        = number
  default     = 200
}

variable "budget_alert_emails" {
  description = "Email addresses notified at budget thresholds (Snowman application owner and Cloud Platform duty)."
  type        = list(string)
}

variable "github_repository" {
  description = "GitHub repository (owner/name) allowed to federate into the CI identity."
  type        = string
  default     = "COG-GTM/monolith-enterprise-application"
}

variable "github_repository_id" {
  description = "Immutable numeric GitHub repository ID; prevents trust transfer if the owner/name is reused."
  type        = string
  default     = "1167236433"
}

variable "github_repository_owner_id" {
  description = "Immutable numeric GitHub owner (organization) ID."
  type        = string
  default     = "211054393"
}

variable "github_deploy_environment" {
  description = "GitHub Actions environment whose jobs may impersonate the CI deployer (protected with required reviewers)."
  type        = string
}

variable "subnet_cidr" {
  description = "Primary range of the workload subnet used by Cloud Run Direct VPC egress."
  type        = string
}

variable "broker_subnet_cidr" {
  description = "Range of the isolated broker subnet (ActiveMQ Classic, AB-663)."
  type        = string
}

variable "psa_cidr_prefix_length" {
  description = "Prefix length of the private services access range reserved for Cloud SQL."
  type        = number
  default     = 20
}

variable "client_system_cidr" {
  description = "Private range where the Client System (or its contract stub) is reachable."
  type        = string
}

variable "private_dns_domain" {
  description = "Private DNS domain for Snowman dependencies (trailing dot)."
  type        = string
  default     = "snowman.internal."
}

variable "cloudsql_private_ip" {
  description = "Private IP of the Cloud SQL instance (created by AB-662). Null until it exists."
  type        = string
  default     = null
}

variable "broker_private_ip" {
  description = "Private IP of the ActiveMQ broker (AB-663). Null until it exists."
  type        = string
  default     = null
}

variable "client_system_private_ip" {
  description = "Private IP of the Client System or its contract stub (AB-663). Null until it exists."
  type        = string
  default     = null
}

variable "runtime_secret_ids" {
  description = "Secret Manager secret IDs the runtime identity may read. Anything not listed here is denied to the runtime."
  type        = set(string)
  default = [
    "snowman-db-runtime-password",
    "snowman-broker-producer-password",
    "snowman-client-system-token",
  ]
}

variable "migration_secret_ids" {
  description = "Secret Manager secret IDs the Liquibase migration identity may read."
  type        = set(string)
  default     = ["snowman-db-migration-password"]
}

variable "secret_rotation_days" {
  description = "Documented rotation interval for each secret, recorded as a label and in docs/gcp/secrets-rotation.md."
  type        = number
  default     = 90
}

variable "log_retention_days" {
  description = "Retention of the _Default log bucket (ADR 0001: 30-day application telemetry)."
  type        = number
  default     = 30
}

variable "labels" {
  description = "Required labels applied to every resource via provider default_labels in the root module."
  type        = map(string)
}

variable "enable_connectivity_probes" {
  description = "Create the authorized and unauthorized Cloud Run probe jobs used by scripts/gcp/connectivity-check.sh."
  type        = bool
  default     = false
}

variable "probe_image" {
  description = "Image digest for the connectivity probe jobs (pushed to this environment's Artifact Registry)."
  type        = string
  default     = null
}
