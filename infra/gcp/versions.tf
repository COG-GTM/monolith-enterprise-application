terraform {
  required_version = "~> 1.11.0"

  backend "gcs" {
    prefix = "snowman/foundation"
  }

  required_providers {
    archive = {
      source  = "hashicorp/archive"
      version = "~> 2.7.0"
    }
    external = {
      source  = "hashicorp/external"
      version = "~> 2.3.0"
    }
    google = {
      source  = "hashicorp/google"
      version = "~> 7.5.0"
    }
    google-beta = {
      source  = "hashicorp/google-beta"
      version = "~> 7.5.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7.0"
    }
    time = {
      source  = "hashicorp/time"
      version = "~> 0.13.0"
    }
  }
}

provider "google" {
  project = var.project_id
  region  = var.region
}

provider "google-beta" {
  project = var.project_id
  region  = var.region
}
