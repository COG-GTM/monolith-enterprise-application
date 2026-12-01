resource "google_compute_network" "vpc" {
  project                         = var.project_id
  name                            = "${local.name}-vpc"
  auto_create_subnetworks         = false
  routing_mode                    = "REGIONAL"
  delete_default_routes_on_create = true

  depends_on = [google_project_service.enabled]
}

# No default internet route exists (deleted above) and no Cloud NAT is created:
# the only egress paths are the routes below plus VPC-local and peered ranges.
resource "google_compute_route" "restricted_googleapis" {
  project          = var.project_id
  name             = "${local.name}-restricted-googleapis"
  network          = google_compute_network.vpc.id
  dest_range       = local.restricted_googleapis_cidr
  next_hop_gateway = "default-internet-gateway"
  priority         = 1000
  description      = "Private Google Access to restricted.googleapis.com only"
}

resource "google_compute_subnetwork" "workload" {
  project                  = var.project_id
  name                     = "${local.name}-workload"
  region                   = var.region
  network                  = google_compute_network.vpc.id
  ip_cidr_range            = var.subnet_cidr
  private_ip_google_access = true

  log_config {
    aggregation_interval = "INTERVAL_5_SEC"
    flow_sampling        = 0.5
    metadata             = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_subnetwork" "broker" {
  project                  = var.project_id
  name                     = "${local.name}-broker"
  region                   = var.region
  network                  = google_compute_network.vpc.id
  ip_cidr_range            = var.broker_subnet_cidr
  private_ip_google_access = true

  log_config {
    aggregation_interval = "INTERVAL_5_SEC"
    flow_sampling        = 0.5
    metadata             = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_global_address" "psa" {
  project       = var.project_id
  name          = "${local.name}-psa"
  purpose       = "VPC_PEERING"
  address_type  = "INTERNAL"
  prefix_length = var.psa_cidr_prefix_length
  network       = google_compute_network.vpc.id
}

resource "google_service_networking_connection" "psa" {
  network                 = google_compute_network.vpc.id
  service                 = "servicenetworking.googleapis.com"
  reserved_peering_ranges = [google_compute_global_address.psa.name]
}
