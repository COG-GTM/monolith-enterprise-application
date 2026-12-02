mock_provider "google" {}
mock_provider "google-beta" {}

variables {
  project_id         = "snowman-test"
  domain             = "snowman.example.org"
  iap_access_members = ["group:snowman@example.org"]
  dc_vpn = {
    gateway_ips    = ["192.0.2.10", "192.0.2.11"]
    bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
    peer_asn       = 64515
    route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
    broker_version = "5.19.11"
  }
  dc_vpn_shared_secrets = ["test-fixture-tunnel-0", "test-fixture-tunnel-1"]
}

run "reject_connector_only_production_without_paging_channels" {
  command = plan

  variables {
    deployment_environment = "production"
    notification_channels  = []
  }

  plan_options {
    target = [google_sql_database_instance.snowman]
  }

  expect_failures = [var.project_id]
}

run "allow_connector_only_production_with_paging_channels" {
  command = plan

  variables {
    deployment_environment = "production"
    notification_channels  = ["projects/snowman-test/notificationChannels/123"]
  }

  plan_options {
    target = [google_sql_database_instance.snowman]
  }

  assert {
    condition     = var.client_system_max_project_slots_per_caller == null && var.client_max_lookup_slots_per_caller == null
    error_message = "Production DB-only bootstrap must plan successfully before either API fairness cap is set."
  }
}

run "allow_connector_only_staging_without_paging_channels" {
  command = plan

  variables {
    deployment_environment = "staging"
    notification_channels  = []
  }

  plan_options {
    target = [google_sql_database_instance.snowman]
  }
}
