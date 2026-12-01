variable "project_id" {
  description = "Platform-provisioned project for Snowman pilot."
  type        = string
}

variable "project_number" {
  type = string
}

variable "billing_account_id" {
  type = string
}

variable "monthly_budget_usd" {
  type    = number
  default = 200
}

variable "budget_alert_emails" {
  type = list(string)
}

variable "cost_center" {
  type = string
}

variable "owner" {
  description = "Label value for the accountable owner (TBD-owner-confirm in ADR 0001)."
  type        = string
}

variable "client_system_cidr" {
  description = "Private range of the Client System or its contract stub."
  type        = string
  default     = "10.30.2.0/28"
}

variable "cloudsql_private_ip" {
  type    = string
  default = null
}

variable "broker_private_ip" {
  type    = string
  default = null
}

variable "client_system_private_ip" {
  type    = string
  default = null
}

variable "enable_connectivity_probes" {
  type    = bool
  default = false
}

variable "probe_image" {
  type    = string
  default = null
}
