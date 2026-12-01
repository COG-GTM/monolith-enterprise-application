terraform {
  required_version = ">= 1.9.0, < 2.0.0"

  required_providers {
    google = {
      source  = "hashicorp/google"
      version = "~> 6.12"
    }
  }

  # Partial configuration: bucket and prefix are passed with -backend-config (see infra/terraform/README.md).
  backend "gcs" {}
}
