mock_provider "google" {
  mock_data "google_project" {
    override_during = plan
    defaults        = { number = "123456789012" }
  }

  mock_data "google_cloud_run_v2_service_iam_policy" {
    override_during = plan
    defaults        = { policy_data = "{\"bindings\":[]}" }
  }

  mock_data "google_monitoring_uptime_check_ips" {
    override_during = plan
    defaults = {
      uptime_check_ips = [
        { ip_address = "192.0.2.1" },
        { ip_address = "192.0.2.2" },
        { ip_address = "192.0.2.3" },
        { ip_address = "192.0.2.4" },
        { ip_address = "192.0.2.5" },
        { ip_address = "192.0.2.6" },
        { ip_address = "192.0.2.7" },
        { ip_address = "192.0.2.8" },
        { ip_address = "192.0.2.9" },
        { ip_address = "192.0.2.10" },
        { ip_address = "2001:db8::17" },
      ]
    }
  }

  mock_resource "google_compute_backend_service" {
    override_during = plan
    defaults        = { generated_id = 987654321 }
  }
}
mock_provider "google-beta" {}
mock_provider "external" {}
mock_provider "time" {}
mock_provider "archive" {
  mock_data "archive_file" {
    defaults = {
      output_md5    = "d41d8cd98f00b204e9800998ecf8427e"
      output_sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
  }
}

provider "archive" {
  alias = "real"
}

override_resource {
  target = google_storage_bucket_object.iap_probe["read"]
  values = { md5hash = "1B2M2Y8AsgTpgAmY7PhCfg==" }
}

override_resource {
  target          = google_project_service_identity.iap
  override_during = plan
  values = {
    project = "snowman-test"
    id      = "projects/snowman-test/services/iap.googleapis.com"
    email   = "service-123456789012@gcp-sa-iap.iam.gserviceaccount.com"
    member  = "serviceAccount:service-123456789012@gcp-sa-iap.iam.gserviceaccount.com"
  }
}

override_resource {
  target          = google_compute_backend_service.dc_api
  override_during = plan
  values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-api", generated_id = 987654324 }
}

override_resource {
  target          = google_service_account.iap_probe_build["read"]
  override_during = plan
  values = {
    id        = "projects/snowman-test/serviceAccounts/snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
    name      = "projects/snowman-test/serviceAccounts/snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
    member    = "serviceAccount:snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
    project   = "snowman-test"
    email     = "snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
    unique_id = "123456789012345678901"
  }
}

override_resource {
  target = google_compute_backend_service.predns[0]
  values = { id = "projects/snowman-test/global/backendServices/snowman-predns", generated_id = 987654325 }
}

variables {
  deployment_environment      = "staging"
  project_id                  = "snowman-test"
  app_image                   = "us-central1-docker.pkg.dev/snowman-test/snowman/app@sha256:${strrev(format("%064d", 1))}"
  liquibase_image             = "us-central1-docker.pkg.dev/snowman-test/snowman/liquibase@sha256:${strrev(format("%064d", 2))}"
  domain                      = "snowman.example.org"
  iap_access_members          = ["group:snowman@example.org"]
  dc_verification_iap_members = ["group:snowman-migration@example.org"]
  iap_audience                = "/projects/123456789012/global/backendServices/987654321"
  jms_broker_url              = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&maxReconnectAttempts=3"
  client_system_projects_url  = "https://client-system.example.org/client-system/client/{clientId}/projects"
  broker_secret_versions = {
    JMS_USERNAME = "2"
    JMS_PASSWORD = "5"
  }
  dc_vpn = {
    gateway_ips    = ["192.0.2.10", "192.0.2.11"]
    bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
    peer_asn       = 64515
    route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
    broker_version = "5.19.11"
  }
  dc_vpn_shared_secrets                     = ["test-fixture-tunnel-0", "test-fixture-tunnel-1"]
  api_rate_limit                            = { count = 1200, interval_sec = 60 }
  iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
  iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
  manage_app_iap_settings                   = true
  manage_dc_iap_settings                    = true
  predns_hostname                           = "preflight.snowman.example.org"
  predns_iap_access_members                 = ["user:snowman-canary@example.org"]
  predns_read_probe_paths                   = ["/user/34"]
  predns_iap_audience                       = "/projects/123456789012/global/backendServices/987654325"
  dc_failback = {
    ip_address              = "10.80.2.25"
    port                    = 8090
    zone                    = "us-central1-a"
    verification_domain     = "verify.snowman.example.org"
    configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    route_health            = true
  }
}

run "archive_signed_in_probe_source" {
  command = plan

  providers = { archive = archive.real }

  plan_options {
    target = [data.archive_file.iap_probe["read"]]
  }
}

run "seed_dc_health_before_cloud_run_only_pitr" {
  command   = apply
  state_key = "cloud_run_only_pitr_health"

  override_resource {
    target = google_compute_network.snowman
    values = { id = "projects/snowman-test/global/networks/snowman" }
  }

  override_resource {
    target = google_service_account.run["app"]
    values = { member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target = google_service_account.run["liquibase"]
    values = { member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target = google_compute_backend_service.app
    values = { id = "projects/snowman-test/global/backendServices/snowman", generated_id = 987654321 }
  }

  override_resource {
    target = google_compute_backend_service.dc_verification[0]
    values = { generated_id = 987654322 }
  }

  override_resource {
    target = google_compute_backend_service.dc_api[0]
    values = { id = "projects/snowman-test/global/backendServices/snowman-dc-api", generated_id = 987654324 }
  }

  override_resource {
    target = google_compute_backend_service.dc_health[0]
    values = { id = "projects/snowman-test/global/backendServices/snowman-dc-health", generated_id = 987654327 }
  }

  override_resource {
    target = google_compute_backend_service.health
    values = { id = "projects/snowman-test/global/backendServices/snowman-health" }
  }

  override_resource {
    target = google_cloud_run_v2_service.app
    values = { latest_created_revision = "snowman-00001-aaa", latest_ready_revision = "snowman-00001-aaa" }
  }

  assert {
    condition     = one(flatten([for matcher in google_compute_url_map.app.path_matcher : [for rule in matcher.path_rule : rule.service if one(rule.paths) == "/health"] if matcher.name == "snowman"])) == google_compute_backend_service.dc_health[0].id
    error_message = "The staged PITR starts with the live health route on DC."
  }
}

run "apply_forced_api_deny_only" {
  command   = apply
  state_key = "cloud_run_only_pitr_health"

  plan_options {
    target = [google_compute_security_policy.app["app"], google_compute_security_policy.app["predns"]]
  }

  variables {
    forced_failback_fence = true
  }
}

run "inspect_pending_workload_grant_removals" {
  command   = plan
  state_key = "cloud_run_only_pitr_health"

  variables {
    forced_failback_fence = true
  }
}

run "remove_pending_workload_grants" {
  command   = apply
  state_key = "cloud_run_only_pitr_health"

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  variables {
    forced_failback_fence = true
  }
}

run "return_health_to_cloud_run_before_enabling_cloud_run_only_pitr" {
  command   = plan
  state_key = "cloud_run_only_pitr_health"

  variables {
    pitr_cloud_run_only   = false
    forced_failback_fence = true
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
      route_health            = false
      route_api               = false
    }
  }

  assert {
    condition = (
      length(google_compute_backend_service.dc_health) == 1 &&
      google_cloud_run_v2_service.app.latest_created_revision == "snowman-00001-aaa" &&
      google_cloud_run_v2_service.app.latest_ready_revision == "snowman-00001-aaa" &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman"]) == google_compute_backend_service.app.id &&
      one(flatten([for matcher in google_compute_url_map.app.path_matcher : [for rule in matcher.path_rule : rule.service if one(rule.paths) == "/health"] if matcher.name == "snowman"])) == google_compute_backend_service.health.id &&
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([0])
    )
    error_message = "The preparatory plan must route health back to Cloud Run while keeping the API on Cloud Run and its forced deny live."
  }
}
