resource "google_compute_network" "snowman" {
  name                    = "snowman"
  auto_create_subnetworks = false
  routing_mode            = var.dc_failback == null ? "REGIONAL" : "GLOBAL"

  depends_on = [google_project_service.foundation["compute.googleapis.com"]]
}

resource "google_compute_subnetwork" "run" {
  for_each                 = var.subnet_cidrs
  name                     = "snowman-${each.key}"
  region                   = var.region
  network                  = google_compute_network.snowman.id
  ip_cidr_range            = each.value
  private_ip_google_access = true

  log_config {
    aggregation_interval = "INTERVAL_5_SEC"
    flow_sampling        = 0.5
    metadata             = "INCLUDE_ALL_METADATA"
  }
}

resource "google_compute_router" "snowman" {
  name    = "snowman"
  region  = var.region
  network = google_compute_network.snowman.id
}

resource "google_compute_router_nat" "snowman" {
  name                               = "snowman"
  region                             = var.region
  router                             = google_compute_router.snowman.name
  nat_ip_allocate_option             = "AUTO_ONLY"
  source_subnetwork_ip_ranges_to_nat = "LIST_OF_SUBNETWORKS"

  dynamic "subnetwork" {
    for_each = google_compute_subnetwork.run
    content {
      name                    = subnetwork.value.id
      source_ip_ranges_to_nat = ["PRIMARY_IP_RANGE"]
    }
  }

  log_config {
    enable = true
    filter = "ERRORS_ONLY"
  }
}

resource "google_compute_global_address" "services" {
  name          = "snowman-service-networking"
  address_type  = "INTERNAL"
  purpose       = "VPC_PEERING"
  address       = var.private_services_range == null ? null : var.private_services_range.address
  prefix_length = var.private_services_range == null ? 16 : var.private_services_range.prefix_length
  network       = google_compute_network.snowman.id
}

resource "google_service_networking_connection" "private_services" {
  network                 = google_compute_network.snowman.id
  service                 = "servicenetworking.googleapis.com"
  reserved_peering_ranges = [google_compute_global_address.services.name]

  depends_on = [google_project_service.foundation["servicenetworking.googleapis.com"]]
}

resource "google_compute_network_peering_routes_config" "private_services" {
  network              = google_compute_network.snowman.name
  peering              = google_service_networking_connection.private_services.peering
  export_custom_routes = true
  import_custom_routes = false
  import_subnet_routes_with_public_ip = var.private_services_range == null ? false : !anytrue([
    for cidr in ["10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"] :
    var.private_services_range.prefix_length >= tonumber(split("/", cidr)[1]) &&
    cidrhost("${var.private_services_range.address}/${split("/", cidr)[1]}", 0) == cidrhost(cidr, 0)
  ])
}

module "ha_vpn" {
  source = "./modules/ha-vpn"
  providers = {
    google-beta = google-beta
  }

  network = google_compute_network.snowman.id
  region  = var.region
  peer    = var.dc_vpn
  advertised_cidrs = concat(
    values(var.subnet_cidrs),
    var.dc_failback == null ? [] : local.hybrid_lb_source_ranges,
    ["${google_compute_global_address.services.address}/${google_compute_global_address.services.prefix_length}"],
  )
  shared_secrets  = var.dc_vpn_shared_secrets
  secret_versions = var.dc_vpn_secret_versions

  depends_on = [google_project_service.foundation["compute.googleapis.com"]]
}
