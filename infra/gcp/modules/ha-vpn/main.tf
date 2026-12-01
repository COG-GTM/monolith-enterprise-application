terraform {
  required_version = "~> 1.11.0"

  required_providers {
    google-beta = {
      source  = "hashicorp/google-beta"
      version = "~> 7.5.0"
    }
  }
}

locals {
  dc_route_cidrs = sort(tolist(var.peer.route_cidrs))
  links = {
    for index, cidr in var.peer.bgp_cidrs : tostring(index) => {
      index     = index
      local_ip  = "${cidrhost(cidr, 1)}/30"
      remote_ip = cidrhost(cidr, 2)
    }
  }
}

resource "google_compute_ha_vpn_gateway" "dc" {
  provider = google-beta
  name     = "snowman-ha-vpn"
  network  = var.network
  region   = var.region
}

resource "google_compute_external_vpn_gateway" "dc" {
  provider        = google-beta
  name            = "snowman-dc"
  redundancy_type = "TWO_IPS_REDUNDANCY"

  dynamic "interface" {
    for_each = local.links
    content {
      id         = interface.value.index
      ip_address = var.peer.gateway_ips[interface.value.index]
    }
  }
}

resource "google_compute_router" "vpn" {
  provider = google-beta
  name     = "snowman-vpn"
  network  = var.network
  region   = var.region

  bgp {
    asn            = var.peer.router_asn
    advertise_mode = "CUSTOM"

    dynamic "advertised_ip_ranges" {
      for_each = var.advertised_cidrs
      content {
        range = advertised_ip_ranges.value
      }
    }
  }
}

resource "google_compute_vpn_tunnel" "dc" {
  provider                        = google-beta
  for_each                        = local.links
  name                            = "snowman-dc-${each.key}"
  region                          = var.region
  router                          = google_compute_router.vpn.id
  vpn_gateway                     = google_compute_ha_vpn_gateway.dc.id
  vpn_gateway_interface           = each.value.index
  peer_external_gateway           = google_compute_external_vpn_gateway.dc.id
  peer_external_gateway_interface = each.value.index
  ike_version                     = 2
  shared_secret_wo                = var.shared_secrets[each.value.index]
  shared_secret_wo_version        = tostring(var.secret_versions[each.value.index])
}

resource "google_compute_router_interface" "dc" {
  provider   = google-beta
  for_each   = local.links
  name       = "snowman-dc-${each.key}"
  region     = var.region
  router     = google_compute_router.vpn.name
  vpn_tunnel = google_compute_vpn_tunnel.dc[each.key].name
  ip_range   = each.value.local_ip
}

resource "google_compute_router_route_policy" "dc" {
  provider = google-beta
  name     = "snowman-dc-import-${substr(sha256(jsonencode(local.dc_route_cidrs)), 0, 12)}"
  region   = var.region
  router   = google_compute_router.vpn.name
  type     = "ROUTE_POLICY_TYPE_IMPORT"

  dynamic "terms" {
    for_each = local.dc_route_cidrs
    content {
      priority = terms.key + 1

      match {
        expression = "destination == '${terms.value}'"
      }

      actions {
        expression = "accept()"
      }
    }
  }

  terms {
    priority = 2147483647

    match {
      expression = "true"
    }

    actions {
      expression = "drop()"
    }
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "google_compute_router_peer" "dc" {
  provider                  = google-beta
  for_each                  = local.links
  name                      = "snowman-dc-${each.key}"
  region                    = var.region
  router                    = google_compute_router.vpn.name
  interface                 = google_compute_router_interface.dc[each.key].name
  peer_ip_address           = each.value.remote_ip
  peer_asn                  = var.peer.peer_asn
  advertised_route_priority = 100
  import_policies           = [google_compute_router_route_policy.dc.name]
}

output "gateway_interfaces" {
  value       = google_compute_ha_vpn_gateway.dc.vpn_interfaces
  description = "Public VPN gateway interfaces for configuring the DC peer."
}

output "advertised_cidrs" {
  value       = toset([for route in one(google_compute_router.vpn.bgp).advertised_ip_ranges : route.range])
  description = "CIDR ranges advertised by the VPN Cloud Router."
}

output "tunnels" {
  value = {
    for key, tunnel in google_compute_vpn_tunnel.dc : key => {
      name              = tunnel.name
      gateway_interface = tunnel.vpn_gateway_interface
      peer_interface    = tunnel.peer_external_gateway_interface
      bgp_peer_ip       = google_compute_router_peer.dc[key].peer_ip_address
    }
  }
  description = "VPN tunnels, interface pairing, and BGP peer addresses."
}
