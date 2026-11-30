variable "network" {
  description = "VPC network ID for the HA gateway and VPN router."
  type        = string
}

variable "region" {
  description = "Region of the HA VPN gateway and Cloud Router."
  type        = string
}

variable "peer" {
  description = "DC gateway endpoints, per-tunnel BGP ranges, ASNs, and allowed advertisements."
  type = object({
    gateway_ips = tuple([string, string])
    bgp_cidrs   = tuple([string, string])
    peer_asn    = number
    router_asn  = number
    route_cidrs = set(string)
  })
}

variable "advertised_cidrs" {
  description = "Local subnets announced to the DC on both BGP sessions."
  type        = set(string)
}

variable "shared_secrets" {
  description = "Ephemeral preshared IKE keys for both tunnels."
  type        = tuple([string, string])
  sensitive   = true
  ephemeral   = true
}

variable "secret_versions" {
  description = "Non-secret VPN key revisions tracked by Terraform."
  type        = tuple([number, number])
}
