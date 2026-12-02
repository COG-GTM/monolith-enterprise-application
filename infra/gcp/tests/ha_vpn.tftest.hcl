mock_provider "google-beta" {}

run "replace_import_policy_without_detaching_it_first" {
  command = plan

  module {
    source = "./modules/ha-vpn"
  }

  variables {
    network          = "projects/snowman-test/global/networks/snowman"
    region           = "us-central1"
    advertised_cidrs = ["10.72.0.0/24"]
    shared_secrets   = ["test-fixture-tunnel-0", "test-fixture-tunnel-1"]
    secret_versions  = [1, 1]
    peer = {
      gateway_ips = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs   = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn    = 64515
      router_asn  = 64516
      route_cidrs = ["10.80.2.0/24", "10.80.0.0/24"]
    }
  }

  assert {
    condition = (
      google_compute_router_route_policy.dc.name == "snowman-dc-import-${substr(sha256(jsonencode(["10.80.0.0/24", "10.80.2.0/24"])), 0, 12)}" &&
      alltrue([
        for peer in google_compute_router_peer.dc :
        one(peer.import_policies) == google_compute_router_route_policy.dc.name
      ])
    )
    error_message = "The DC prefix set must determine a distinct policy name that both peers use."
  }

  assert {
    condition = google_compute_router_route_policy.dc.type == "ROUTE_POLICY_TYPE_IMPORT" && can(regex(
      "(?m)^  lifecycle[[:blank:]]*[{]\\s*create_before_destroy[[:blank:]]*=[[:blank:]]*true[[:blank:]]*$",
      one([
        for block in split("\nresource ", file("modules/ha-vpn/main.tf")) : block
        if startswith(block, "\"google_compute_router_route_policy\" \"dc\"")
      ])
    ))
    error_message = "The DC route policy must set create_before_destroy; the mocked plan cannot observe replacement ordering."
  }
}
