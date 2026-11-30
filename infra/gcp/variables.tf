variable "project_id" {
  description = "ID of the existing GCP project for this environment."
  type        = string
}

variable "region" {
  description = "Region for the VPC subnets, artifacts, database, and Cloud Run workloads."
  type        = string
  default     = "us-central1"
}

variable "app_image" {
  description = "Fully qualified Snowman image with the Cloud SQL Java connector, published before workload provisioning."
  type        = string
}

variable "liquibase_image" {
  description = "Fully qualified Liquibase image, including changelogs and the Cloud SQL Java connector."
  type        = string
}

variable "domain" {
  description = "Public DNS hostname for the HTTPS load balancer's Google-managed certificate."
  type        = string
}

variable "iap_access_members" {
  description = "Google Workspace users or groups allowed to access Snowman through IAP."
  type        = set(string)

  validation {
    condition     = length(var.iap_access_members) > 0 && alltrue([for member in var.iap_access_members : can(regex("^(user|group):[^@ ]+@[^@ ]+$", member))])
    error_message = "At least one IAP principal is required; use user: or group: followed by an email address."
  }
}

variable "subnet_cidrs" {
  description = "Subnet ranges for Direct VPC egress. Choose non-overlapping ranges for future VPN connectivity."
  type = object({
    app       = string
    liquibase = string
  })
  default = {
    app       = "10.72.0.0/24"
    liquibase = "10.72.1.0/24"
  }
}
