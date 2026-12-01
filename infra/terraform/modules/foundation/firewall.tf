# Default posture: GCP denies all ingress implicitly; egress is denied explicitly at the
# lowest priority so only the allow rules below (all logged) can carry traffic.

resource "google_compute_firewall" "deny_all_egress" {
  project            = var.project_id
  name               = "${local.name}-deny-all-egress"
  network            = google_compute_network.vpc.id
  direction          = "EGRESS"
  priority           = 65000
  destination_ranges = ["0.0.0.0/0"]

  deny {
    protocol = "all"
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_firewall" "deny_all_ingress" {
  project       = var.project_id
  name          = "${local.name}-deny-all-ingress"
  network       = google_compute_network.vpc.id
  direction     = "INGRESS"
  priority      = 65000
  source_ranges = ["0.0.0.0/0"]

  deny {
    protocol = "all"
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_firewall" "allow_googleapis_egress" {
  project            = var.project_id
  name               = "${local.name}-allow-googleapis-egress"
  network            = google_compute_network.vpc.id
  direction          = "EGRESS"
  priority           = 1000
  target_tags        = [local.runtime_tag, local.migration_tag]
  destination_ranges = [local.restricted_googleapis_cidr]

  allow {
    protocol = "tcp"
    ports    = ["443"]
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_firewall" "allow_cloudsql_egress" {
  project            = var.project_id
  name               = "${local.name}-allow-cloudsql-egress"
  network            = google_compute_network.vpc.id
  direction          = "EGRESS"
  priority           = 1000
  target_tags        = [local.runtime_tag, local.migration_tag]
  destination_ranges = ["${google_compute_global_address.psa.address}/${var.psa_cidr_prefix_length}"]

  allow {
    protocol = "tcp"
    ports    = ["3306", "3307"]
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_firewall" "allow_broker_egress" {
  project            = var.project_id
  name               = "${local.name}-allow-broker-egress"
  network            = google_compute_network.vpc.id
  direction          = "EGRESS"
  priority           = 1000
  target_tags        = [local.runtime_tag]
  destination_ranges = [var.broker_subnet_cidr]

  allow {
    protocol = "tcp"
    ports    = ["61617"]
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_firewall" "allow_broker_ingress" {
  project       = var.project_id
  name          = "${local.name}-allow-broker-ingress"
  network       = google_compute_network.vpc.id
  direction     = "INGRESS"
  priority      = 1000
  source_tags   = [local.runtime_tag]
  target_tags   = ["snowman-broker"]
  source_ranges = [var.subnet_cidr]

  allow {
    protocol = "tcp"
    ports    = ["61617"]
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_firewall" "allow_client_system_egress" {
  project            = var.project_id
  name               = "${local.name}-allow-client-system-egress"
  network            = google_compute_network.vpc.id
  direction          = "EGRESS"
  priority           = 1000
  target_tags        = [local.runtime_tag]
  destination_ranges = [var.client_system_cidr]

  allow {
    protocol = "tcp"
    ports    = ["443"]
  }

  log_config {
    metadata = "INCLUDE_ALL_METADATA"
  }
}
