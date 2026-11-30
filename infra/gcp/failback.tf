locals {
  hybrid_lb_source_ranges = ["35.191.0.0/16", "130.211.0.0/22"]
}

resource "google_compute_network_endpoint_group" "dc_health" {
  count                 = var.dc_failback == null ? 0 : 1
  name                  = "snowman-dc-health"
  zone                  = var.dc_failback.zone
  network               = google_compute_network.snowman.id
  network_endpoint_type = "NON_GCP_PRIVATE_IP_PORT"
}

resource "google_compute_network_endpoint" "dc_health" {
  count                  = var.dc_failback == null ? 0 : 1
  network_endpoint_group = google_compute_network_endpoint_group.dc_health[0].name
  zone                   = google_compute_network_endpoint_group.dc_health[0].zone
  ip_address             = var.dc_failback.ip_address
  port                   = var.dc_failback.port
}

resource "google_compute_health_check" "dc" {
  count = var.dc_failback == null ? 0 : 1
  name  = "snowman-dc-health"

  http_health_check {
    request_path       = local.health_path
    port_specification = "USE_SERVING_PORT"
  }
}

resource "google_compute_backend_service" "dc_health" {
  count                 = var.dc_failback == null ? 0 : 1
  name                  = "snowman-dc-health"
  protocol              = "HTTP"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["health"].id
  health_checks         = [google_compute_health_check.dc[0].id]

  backend {
    group                 = google_compute_network_endpoint_group.dc_health[0].id
    balancing_mode        = "RATE"
    max_rate_per_endpoint = 100
  }

  iap {
    enabled = false
  }

  depends_on = [google_compute_network_endpoint.dc_health]
}
