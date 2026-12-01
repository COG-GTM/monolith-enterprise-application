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
mock_provider "time" {}
mock_provider "external" {}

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

variables {
  deployment_environment      = "staging"
  project_id                  = "snowman-test"
  app_image                   = "us-central1-docker.pkg.dev/snowman-test/snowman/app@sha256:${strrev(format("%064d", 1))}"
  liquibase_image             = "us-central1-docker.pkg.dev/snowman-test/snowman/liquibase@sha256:${strrev(format("%064d", 2))}"
  domain                      = "snowman.example.org"
  iap_access_members          = ["group:snowman@example.org"]
  dc_verification_iap_members = ["group:snowman-migration@example.org"]
  iap_audience                = "/projects/123456789012/global/backendServices/987654321"
  predns_read_probe_paths     = ["/client/12", "/user/34"]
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
  dc_vpn_shared_secrets = ["test-fixture-tunnel-0", "test-fixture-tunnel-1"]
}

run "leave_cloud_run_ingress_policy_unmanaged_by_default" {
  command = plan

  assert {
    condition = (
      length(google_org_policy_policy.cloud_run_ingress) == 0 &&
      !contains(keys(google_project_service.foundation), "orgpolicy.googleapis.com")
    )
    error_message = "Do not manage organization policy or enable its API by default."
  }
}

run "restrict_cloud_run_ingress_with_project_policy" {
  command = plan

  variables {
    manage_cloud_run_ingress_policy = true
  }

  assert {
    condition = (
      google_org_policy_policy.cloud_run_ingress[0].name == "projects/123456789012/policies/run.allowedIngress" &&
      toset(one(one(one(google_org_policy_policy.cloud_run_ingress[0].spec).rules).values).allowed_values) == toset(["internal-and-cloud-load-balancing"]) &&
      google_cloud_run_v2_service.app.ingress == "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER" &&
      contains(keys(google_project_service.foundation), "orgpolicy.googleapis.com")
    )
    error_message = "The opt-in project policy must allow only internal and Cloud Load Balancing ingress."
  }
}

run "exclude_request_logs_with_password_query" {
  command = plan

  assert {
    condition = (
      google_logging_project_exclusion.password_query_requests.project == var.project_id &&
      !google_logging_project_exclusion.password_query_requests.disabled &&
      trimspace(google_logging_project_exclusion.password_query_requests.filter) == trimspace(<<-EOT
        ((resource.type="http_load_balancer" AND resource.labels.url_map_name=("${google_compute_url_map.app.name}" OR "snowman-browser-canary")) OR
         (resource.type="cloud_run_revision" AND resource.labels.service_name="${google_cloud_run_v2_service.app.name}" AND log_id("run.googleapis.com/requests")))
        AND (httpRequest.requestUrl =~ "${local.password_query_url_pattern}" OR
             ((httpRequest.requestMethod="GET" OR httpRequest.requestMethod="HEAD") AND
              httpRequest.referer =~ "${local.password_query_url_pattern}"))
      EOT
      )
    )
    error_message = "Exclude matching request URLs at any method and status, but apply the Referer exclusion only to GET and HEAD."
  }

  assert {
    condition = alltrue([
      for url in [
        "https://snowman.example.org/user/1?password=example",
        "https://snowman.example.org/user/1?id=1&PASSWORD=example",
        "https://snowman.example.org/user/1?id=1;%50a%73s%77%6Fr%64=example",
        "https://snowman.example.org/user/1?%70%61%73%73%77%6f%72%64=example",
        "https://snowman.example.org/user/1?pa%C5%BFsword=example&other=value",
        "https://snowman.example.org/projects?password=&password=example",
        "https://snowman.example.org/projects?password=;example",
        "https://snowman.example.org/projects?password=%26example",
        "https://example.test/user/1?p%61ssword=x",
        "https://example.test/user/1?passw%4Frd=x",
        "https://snowman.example.org/projects?%2570assword=example",
        "https://snowman.example.org/projects?pass%2577ord=example",
        "https://snowman.example.org/projects?%2570a%73s%2557%6Fr%2564=example",
        "https://example.test/user/1?%25%37%30assword=x",
        "https://example.test/user/1?pa%25%37%33sword=x",
        "https://example.test/user/1?%25%37%30%25%36%31ssword=x",
        "https://example.test/user/1?id=1;%25%370%61%2573s%257%37%25%34%46r%256%34=x",
        "https://example.test/user/1?passw%254%66rd=x",
        "https://example.test/user/1?pa%25%635%25b%46sword=x",
        "https://example.test/user/1?password1=x",
        "https://example.test/user/1?PASSWORD2=x",
        "https://example.test/user/1?id=1;password3=x",
        "https://example.test/user/1?password%31=x",
        "https://example.test/user/1?password%2531=x",
        "https://example.test/user/1?p%61ssword%32=x",
        "https://example.test/user/1?%2570a%73s%2557%6Fr%2564%2532=x",
        "https://example.test/user/1?pass%2577ord%25%33%33=x",
        "https://example.test/user/1?%25%37%30asswor%256%34%25%333=x",
      ] : can(regex(local.password_query_url_pattern, url))
      ]) && alltrue([
      for url in [
        "https://snowman.example.org/password=example",
        "https://snowman.example.org/user/1?old_password=example",
        "https://snowman.example.org/user/1?password_hint=example",
        "https://snowman.example.org/user/1?id=1#?password=example",
        "https://snowman.example.org/user/1?search=password%3Dexample",
        "https://snowman.example.org/user/1?id=1&PASSWORD=",
        "https://snowman.example.org/user/1?%70%61%73%73%77%6f%72%64",
        "https://snowman.example.org/user/1?pa%C5%BFsword&other=value",
        "https://snowman.example.org/projects?password=&other=value",
        "https://snowman.example.org/projects?password=#fragment",
        "https://snowman.example.org/projects?%2570assword=",
        "https://snowman.example.org/projects?old_%2570assword=example",
        "https://example.test/user/1?%25%37%30assword=",
        "https://example.test/user/1?pa%25%37%33sword",
        "https://example.test/user/1?%25%37%31assword=x",
        "https://example.test/user/1?password4=x",
        "https://example.test/user/1?password%2534=x",
        "https://example.test/user/1?passwordx=x",
        "https://example.test/user/1?password10=x",
        "https://example.test/user/1?password%31=",
        "https://example.test/user/1#?password3=x",
      ] : !can(regex(local.password_query_url_pattern, url))
    ])
    error_message = "Match a non-empty password value, including encoded or mixed-case keys, but not bare or empty keys, paths, fragments, other values or other keys."
  }

  assert {
    condition = alltrue([
      for example in [
        { referer = "https://snowman.example.org/user?PASSWORD=example", excluded = true },
        { referer = "https://snowman.example.org/user?id=1;%50a%73s%77%6Fr%64=example", excluded = true },
        { referer = "https://snowman.example.org/user?%2570assword=example", excluded = true },
        { referer = "https://snowman.example.org/user?%2570assword=&other=value", excluded = false },
        { referer = "https://snowman.example.org/user?password", excluded = false },
        { referer = "https://snowman.example.org/user?old_password=example", excluded = false },
        { referer = "https://snowman.example.org/user#?password=example", excluded = false },
      ] :
      can(regex(regex(
        "httpRequest[.]referer =~ \"([^\"]+)\"",
        google_logging_project_exclusion.password_query_requests.filter
      )[0], example.referer)) == example.excluded
    ])
    error_message = "The referer clause must independently match non-empty password query values, including encoded keys, without matching empty values, other keys or fragments."
  }

  assert {
    condition = alltrue([
      for example in [
        { method = "GET", url = "/read", referer = "/page?password=example", excluded = true },
        { method = "HEAD", url = "/read", referer = "/page?password=example", excluded = true },
        { method = "POST", url = "/client/new", referer = "/page?password=example", excluded = false },
        { method = "POST", url = "/client/new?password=example", referer = "/page", excluded = true },
        { method = "POST", url = "/client/new?%25%37%30assword=x", referer = "/page", excluded = true },
        { method = "GET", url = "/read", referer = "/page?pa%25%37%33sword=x", excluded = true },
        { method = "POST", url = "/client/new", referer = "/page?pa%25%37%33sword=x", excluded = false },
        { method = "GET", url = "/read", referer = "/page?password%2531=x", excluded = true },
        { method = "HEAD", url = "/read", referer = "/page?password%32=x", excluded = true },
        { method = "POST", url = "/client/new", referer = "/page?password3=x", excluded = false },
        { method = "POST", url = "/client/new?password3=x", referer = "/page", excluded = true },
        ] : (
        can(regex(regex(
          "httpRequest[.]requestUrl =~ \"([^\"]+)\"",
          google_logging_project_exclusion.password_query_requests.filter
          )[0], example.url)) || (
          contains(flatten(regexall(
            "httpRequest[.]requestMethod=\"([^\"]+)\"",
            google_logging_project_exclusion.password_query_requests.filter
            )), example.method) && can(regex(regex(
            "httpRequest[.]referer =~ \"([^\"]+)\"",
            google_logging_project_exclusion.password_query_requests.filter
          )[0], example.referer))
        )
      ) == example.excluded
    ])
    error_message = "Keep write request logs when only the Referer matches, but suppress them when the request URL matches."
  }
}

run "preserve_existing_service_audit_exemptions" {
  command = plan

  variables {
    audit_log_exempted_members = {
      "cloudsql.googleapis.com" = {
        DATA_READ = ["serviceAccount:reporting-reader@snowman-test.iam.gserviceaccount.com"]
      }
      "secretmanager.googleapis.com" = {
        ADMIN_READ = ["user:audit-reader@example.org"]
        DATA_WRITE = ["serviceAccount:rotation-agent@snowman-test.iam.gserviceaccount.com"]
      }
    }
  }

  assert {
    condition = (
      toset(keys(google_project_iam_audit_config.data_access)) == toset(["cloudsql.googleapis.com", "secretmanager.googleapis.com"]) &&
      alltrue([
        for service, audit in google_project_iam_audit_config.data_access :
        audit.project == var.project_id && audit.service == service &&
        toset([for config in audit.audit_log_config : config.log_type]) == toset(["ADMIN_READ", "DATA_READ", "DATA_WRITE"]) &&
        alltrue([
          for config in audit.audit_log_config :
          coalesce(config.exempted_members, toset([])) == lookup(var.audit_log_exempted_members[service], config.log_type, toset([]))
        ])
      ])
    )
    error_message = "Keep each configured exemption on only its original service and log type, with all three log types enabled for both services."
  }
}

run "programmatic_iap_is_opt_in" {
  command = plan

  assert {
    condition = (
      length(google_compute_backend_service.predns) == 0 &&
      length(google_compute_region_network_endpoint_group.predns) == 0 &&
      length(google_iap_web_backend_service_iam_member.predns) == 0 &&
      length(google_iap_settings.predns_programmatic_access) == 0 &&
      output.predns_backend_iap_audience == null
    )
    error_message = "Keep the pre-DNS backend, NEG, and IAP access absent unless the hostname is configured."
  }

  assert {
    condition     = length(google_iap_settings.app_programmatic_access) == 0 && output.iap_programmatic_client_id == null
    error_message = "Do not change IAP settings when no OAuth client is configured."
  }

  assert {
    condition = (
      length(google_monitoring_uptime_check_config.iap_probe) == 0 &&
      length(google_monitoring_alert_policy.iap_probe) == 0 &&
      length(google_cloudfunctions2_function.iap_probe) == 0 &&
      length(output.maintenance_snooze_policy_names) == 5 &&
      google_monitoring_alert_policy.health_uptime.enabled &&
      one(google_monitoring_uptime_check_config.health.http_check).path == "/health"
    )
    error_message = "Without a programmatic client, keep public health monitoring and paging available for health-only rollback without a signed-in probe."
  }

  assert {
    condition = (
      length(google_project_iam_custom_role.iap_probe_build) == 0 &&
      length(random_id.iap_probe_build_role) == 0 &&
      length(google_project_iam_member.iap_probe_build) == 0 &&
      length(google_artifact_registry_repository.iap_probe) == 0 &&
      length(google_artifact_registry_repository_iam_member.iap_probe_build) == 0 &&
      length(google_storage_bucket_iam_member.iap_probe_build) == 0 &&
      length(google_project_iam_member.iap_probe_staged_source) == 0 &&
      length(time_sleep.iap_probe_build_iam) == 0
    )
    error_message = "Do not create the custom build role, its ID suffix, probe build grants, or IAM propagation wait when the probe is disabled."
  }

  assert {
    condition     = length(google_iap_web_backend_service_iam_member.synthetic_probe) == 0
    error_message = "Do not grant IAP access for an unconfigured synthetic probe."
  }
}

run "allow_programmatic_iap_on_the_api_backend" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_access_members = [
      "group:snowman@example.org",
      "serviceAccount:snowman-caller@snowman-test.iam.gserviceaccount.com",
    ]
  }

  assert {
    condition = (
      one(google_iap_settings.app_programmatic_access).name == "projects/123456789012/iap_web/compute/services/987654321" &&
      toset(one(one(one(google_iap_settings.app_programmatic_access).access_settings).oauth_settings).programmatic_clients) == toset([var.iap_programmatic_client_id]) &&
      length(google_iap_settings.dc_programmatic_access) == 0 &&
      output.iap_programmatic_client_id == var.iap_programmatic_client_id &&
      google_iap_web_backend_service_iam_member.access["serviceAccount:snowman-caller@snowman-test.iam.gserviceaccount.com"].web_backend_service == google_compute_backend_service.app.name &&
      google_iap_web_backend_service_iam_member.access["serviceAccount:snowman-caller@snowman-test.iam.gserviceaccount.com"].role == "roles/iap.httpsResourceAccessor"
    )
    error_message = "Register the custom client and authorize the configured service caller only on the main API backend."
  }

  assert {
    condition = (
      one(google_iap_web_backend_service_iam_member.synthetic_probe).web_backend_service == google_compute_backend_service.app.name &&
      one(google_iap_web_backend_service_iam_member.synthetic_probe).role == "roles/iap.httpsResourceAccessor" &&
      one(google_iap_web_backend_service_iam_member.synthetic_probe).member == "serviceAccount:snowman-probe@snowman-test.iam.gserviceaccount.com" &&
      one(one(google_iap_web_backend_service_iam_member.synthetic_probe).condition).expression == "request.path == \"/app/info\"" &&
      !contains(keys(google_iap_web_backend_service_iam_member.access), "serviceAccount:snowman-probe@snowman-test.iam.gserviceaccount.com") &&
      one([
        for rule in google_compute_security_policy.app["app"].rule : one(one(rule.match).expr).expression
        if rule.action == "deny(403)" && rule.priority == 1020
      ]) == "request.path == '/app/info' && request.method != 'GET' && request.method != 'HEAD'"
    )
    error_message = "The primary probe may reach only exact /app/info via IAP and only with GET or HEAD through Cloud Armor."
  }

  assert {
    condition     = length(google_iap_web_backend_service_iam_member.dc_synthetic_probe) == 0
    error_message = "Do not grant DC IAP access to the configured synthetic probe when DC verification is disabled."
  }
}

run "reject_duplicate_synthetic_probe_grant" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_access_members                        = ["serviceAccount:snowman-probe@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_synthetic_probe_as_predns_writer" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    predns_hostname                           = "pre.snowman.example.org"
    predns_iap_access_members                 = ["serviceAccount:Snowman-Probe@snowman-test.iam.gserviceaccount.com"]
    predns_iap_audience                       = "/projects/123456789012/global/backendServices/987654325"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_synthetic_probe_as_dc_writer" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324,/projects/123456789012/global/backendServices/987654326"
    }
    dc_writer_replacement = {
      hostname    = "writers.snowman.example.org"
      iap_members = ["serviceAccount:snowman-probe@snowman-test.iam.gserviceaccount.com"]
    }
  }

  expect_failures = [var.dc_writer_replacement]
}

run "reject_duplicate_dc_synthetic_probe_grant" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_verification_iap_members               = ["group:snowman-migration@example.org", "serviceAccount:snowman-probe@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.dc_verification_iap_members]
}

run "reject_invalid_synthetic_probe_email" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "probe@example.org"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_builder_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [google_service_account.iap_probe_build["read"]]
}

run "reject_app_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-app@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_liquibase_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-liquibase@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_liquibase_executor_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-liquibase-executor@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_liquibase_status_operator_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-status-operator@snowman-test.iam.gserviceaccount.com"
    enable_liquibase_job                      = true
    liquibase_status_operator_member          = "serviceAccount:snowman-status-operator@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_liquibase_executor_impersonator_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    enable_liquibase_job                      = true
    liquibase_executor_impersonators          = ["serviceAccount:Snowman-Probe@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_ci_deployer_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-ci@snowman-test.iam.gserviceaccount.com"
    ci_deploy_service_account_email           = "snowman-ci@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_return_verifier_as_synthetic_probe_runtime_account" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-return-verifier@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "monitor_signed_in_iap_read" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_paging_enabled        = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  override_resource {
    target          = google_compute_global_address.app
    override_during = plan
    values          = { address = "192.0.2.10" }
  }

  override_resource {
    target          = random_id.iap_probe_build_role["read"]
    override_during = plan
    values          = { hex = "0123456789abcdef" }
  }

  override_resource {
    target          = google_project_iam_custom_role.iap_probe_build["read"]
    override_during = plan
    values = {
      name = "projects/snowman-test/roles/snowmanIapProbeBuilder_0123456789abcdef"
    }
  }

  override_resource {
    target          = google_service_account.iap_probe_build["read"]
    override_during = plan
    values = {
      name   = "projects/snowman-test/serviceAccounts/snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_artifact_registry_repository.iap_probe["read"]
    override_during = plan
    values = {
      id = "projects/snowman-test/locations/us-central1/repositories/snowman-iap-probe"
    }
  }

  override_resource {
    target          = google_cloudfunctions2_function.iap_probe["read"]
    override_during = plan
    values = {
      id = "projects/snowman-test/locations/us-central1/functions/snowman-iap-probe"
    }
  }

  override_resource {
    target          = google_monitoring_uptime_check_config.iap_probe["read"]
    override_during = plan
    values = {
      uptime_check_id = "snowman-iap-read-test"
    }
  }

  assert {
    condition     = google_project_service.iap_probe["pubsub.googleapis.com"].service == "pubsub.googleapis.com"
    error_message = "Enable the Pub/Sub API required by Cloud Monitoring synthetic monitors."
  }

  assert {
    condition = (
      google_project_iam_custom_role.iap_probe_build["read"].role_id == "snowmanIapProbeBuilder_0123456789abcdef" &&
      toset(google_project_iam_custom_role.iap_probe_build["read"].permissions) == toset(["logging.logEntries.create"]) &&
      google_project_iam_member.iap_probe_build["read"].role == google_project_iam_custom_role.iap_probe_build["read"].name &&
      google_project_iam_member.iap_probe_build["read"].member == google_service_account.iap_probe_build["read"].member &&
      one(google_cloudfunctions2_function.iap_probe["read"].build_config).service_account == google_service_account.iap_probe_build["read"].name
    )
    error_message = "Grant only logging permissions at project scope to the dedicated function build account."
  }

  assert {
    condition = (
      google_artifact_registry_repository.iap_probe["read"].format == "DOCKER" &&
      google_artifact_registry_repository.iap_probe["read"].repository_id != google_artifact_registry_repository.snowman.repository_id &&
      one(google_cloudfunctions2_function.iap_probe["read"].build_config).docker_repository == google_artifact_registry_repository.iap_probe["read"].id &&
      google_artifact_registry_repository_iam_member.iap_probe_build["read"].repository == google_artifact_registry_repository.iap_probe["read"].repository_id &&
      google_artifact_registry_repository_iam_member.iap_probe_build["read"].project == var.project_id &&
      google_artifact_registry_repository_iam_member.iap_probe_build["read"].location == var.region &&
      google_artifact_registry_repository_iam_member.iap_probe_build["read"].role == "roles/artifactregistry.writer" &&
      google_artifact_registry_repository_iam_member.iap_probe_build["read"].member == google_service_account.iap_probe_build["read"].member
    )
    error_message = "Write probe images to the dedicated Docker repository; do not grant the builder access to the Snowman application repository."
  }

  assert {
    condition = (
      one(one(one(google_cloudfunctions2_function.iap_probe["read"].build_config).source).storage_source).bucket == google_storage_bucket.iap_probe["read"].name &&
      google_storage_bucket_iam_member.iap_probe_build["read"].bucket == google_storage_bucket.iap_probe["read"].name &&
      google_storage_bucket_iam_member.iap_probe_build["read"].role == "roles/storage.objectViewer" &&
      google_storage_bucket_iam_member.iap_probe_build["read"].member == google_service_account.iap_probe_build["read"].member &&
      google_project_iam_member.iap_probe_staged_source["read"].role == "roles/storage.objectViewer" &&
      google_project_iam_member.iap_probe_staged_source["read"].member == google_service_account.iap_probe_build["read"].member &&
      one(google_project_iam_member.iap_probe_staged_source["read"].condition).expression == "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('projects/_/buckets/gcf-v2-sources-123456789012-us-central1/objects/snowman-iap-probe/')"
    )
    error_message = "Grant object reads on the probe source bucket and limit reads on the managed staging bucket to this function's objects."
  }

  assert {
    condition = (
      time_sleep.iap_probe_build_iam["read"].create_duration == "120s" &&
      toset(keys(time_sleep.iap_probe_build_iam["read"].triggers)) == toset(["logs", "images", "source", "staged_source"])
    )
    error_message = "Wait for all four categories of build grants before deploying the probe functions."
  }

  assert {
    condition = (
      toset([for source in data.archive_file.iap_probe["read"].source : source.filename]) ==
      toset(["index.js", "read.js", "package.json", "package-lock.json"])
    )
    error_message = "Package only the probe entry point, read handler, and npm manifests."
  }

  assert {
    condition = (
      basename(data.archive_file.iap_probe["read"].output_path) ==
      "snowman-iap-probe-${sha256(jsonencode({
        for source in data.archive_file.iap_probe["read"].source : source.filename => source.content
      }))}.zip" &&
      google_storage_bucket_object.iap_probe["read"].source == data.archive_file.iap_probe["read"].output_path &&
      google_storage_bucket_object.iap_probe["read"].name == "${data.archive_file.iap_probe["read"].output_sha256}.zip"
    )
    error_message = "Isolate the local ZIP by packaged source content while naming the uploaded object by the ZIP's SHA-256."
  }

  assert {
    condition = (
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info" &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_AUDIENCE"] == output.iap_programmatic_client_id &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_LB_IP"] == output.load_balancer_ip &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).service_account_email == var.iap_synthetic_probe_service_account_email &&
      one(google_iap_web_backend_service_iam_member.synthetic_probe).member == "serviceAccount:${var.iap_synthetic_probe_service_account_email}" &&
      one(google_iap_web_backend_service_iam_member.synthetic_probe).web_backend_service == google_compute_backend_service.app.name &&
      one(google_iap_web_backend_service_iam_member.synthetic_probe).role == "roles/iap.httpsResourceAccessor" &&
      one(one(google_iap_web_backend_service_iam_member.synthetic_probe).condition).expression == "request.path == \"/app/info\""
    )
    error_message = "Use the foundation OAuth audience and keep the signed-in read within the probe account's exact-path IAP grant."
  }

  assert {
    condition = (
      one(one(google_monitoring_uptime_check_config.iap_probe["read"].synthetic_monitor).cloud_function_v2).name == google_cloudfunctions2_function.iap_probe["read"].id &&
      google_monitoring_uptime_check_config.iap_probe["read"].period == "60s" &&
      toset(keys(google_monitoring_uptime_check_config.iap_probe)) == toset(["read"]) &&
      one(google_monitoring_uptime_check_config.health.http_check).path == "/health"
    )
    error_message = "Run the synthetic function every minute alongside the separate /health check."
  }

  assert {
    condition = (
      contains(google_monitoring_alert_policy.iap_probe["read"].notification_channels, "projects/snowman-test/notificationChannels/12345") &&
      strcontains(one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).filter, "metric.label.check_id = \"snowman-iap-read-test\"") &&
      one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).threshold_value == 1 &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "401/403")
    )
    error_message = "Alert through the existing channels on probe failure, with IAP triage guidance."
  }

  assert {
    condition = (
      one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).duration == "120s" &&
      one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).evaluation_missing_data == "EVALUATION_MISSING_DATA_ACTIVE" &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "only after the check has emitted its first result")
    )
    error_message = "Treat missing data as a failure for an established series and document the first-result prerequisite."
  }

  assert {
    condition = (
      one(one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).aggregations).per_series_aligner == "ALIGN_FRACTION_TRUE" &&
      one(one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).aggregations).cross_series_reducer == "REDUCE_MIN" &&
      toset(one(one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).aggregations).group_by_fields) == toset(["metric.label.check_id"]) &&
      one(one(google_monitoring_alert_policy.iap_probe["read"].conditions).condition_threshold).comparison == "COMPARISON_LT"
    )
    error_message = "Evaluate one series per check, not per revision, and preserve failures from any reporting revision."
  }
}

run "reject_upload_with_mismatched_probe_source_checksum" {
  command   = apply
  state_key = "mismatched_probe_archive"

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
  }

  plan_options {
    target = [google_storage_bucket_object.iap_probe["read"]]
  }

  override_resource {
    target = google_storage_bucket_object.iap_probe["read"]
    values = { md5hash = "1B2M2Y8AsgTpgAmY7PhCfg==" }
  }

  expect_failures = [google_storage_bucket_object.iap_probe["read"]]
}

run "defer_signed_in_iap_paging_before_dns_cutover" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
    maintenance_mode                          = false
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  override_resource {
    target          = google_monitoring_alert_policy.iap_probe["read"]
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/12345" }
  }

  assert {
    condition = (
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      length(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == 0 &&
      contains(keys(google_monitoring_uptime_check_config.iap_probe), "read") &&
      contains(output.maintenance_snooze_policy_names, google_monitoring_alert_policy.iap_probe["read"].name)
    )
    error_message = "Keep the signed-in probe running and snoozable without attaching on-call channels before DNS cutover."
  }

  assert {
    condition = alltrue([
      for policy in concat(
        values(google_monitoring_alert_policy.slo_burn),
        [google_monitoring_alert_policy.app_backend_5xx, google_monitoring_alert_policy.health_uptime, google_monitoring_alert_policy.latency],
      ) : toset(policy.notification_channels) == toset(var.notification_channels)
    ])
    error_message = "Deferring signed-in probe paging must not detach other policies' notification channels."
  }
}

run "reject_muted_signed_in_probe_after_dns_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = true
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  expect_failures = [var.iap_synthetic_probe_paging_enabled]
}

run "reject_missing_signed_in_probe_channels_after_dns_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = true
    iap_synthetic_probe_paging_enabled        = true
    notification_channels                     = []
  }

  expect_failures = [var.project_id]
}

run "attach_signed_in_probe_channels_after_dns_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = true
    iap_synthetic_probe_paging_enabled        = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  assert {
    condition = (
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      toset(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == toset(var.notification_channels)
    )
    error_message = "The live probe policy must have the approved on-call channels after handoff."
  }
}

run "bootstrap_first_production_probe_after_rollback_window" {
  command = plan

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_bootstrap             = true
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  assert {
    condition = (
      contains(keys(google_monitoring_uptime_check_config.iap_probe), "read") &&
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      length(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == 0
    )
    error_message = "The first production probe after rollback-window closure must be able to run before its passing result enables paging."
  }
}

run "reject_cleared_probe_handoff_after_production_rollback_window" {
  command = plan

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  expect_failures = [var.iap_synthetic_probe_dns_handoff_verified]
}

run "reject_muted_probe_after_production_rollback_window" {
  command = plan

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  expect_failures = [var.iap_synthetic_probe_paging_enabled]
}

run "reject_cleared_handoff_and_muted_probe_during_production_return_to_cloud_run" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    return_api_read_only                      = true
    rollback_window_open                      = true
    dc_failback = {
      ip_address   = "10.80.2.25"
      port         = 8090
      zone         = "us-central1-a"
      route_health = false
      route_api    = false
    }
  }

  expect_failures = [var.iap_synthetic_probe_dns_handoff_verified]
}

run "reject_cleared_probe_handoff_on_production_dc_route" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
      route_health            = true
      route_api               = true
      api_read_only           = true
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  expect_failures = [var.iap_synthetic_probe_dns_handoff_verified]
}

run "reject_cross_project_synthetic_probe_email" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@other-project.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_main_synthetic_probe_without_oauth_client" {
  command = plan

  variables {
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.iap_programmatic_client_id]
}

run "reject_programmatic_iap_without_settings_ownership" {
  command = plan

  variables {
    iap_programmatic_client_id = "123456789012-fixture.apps.googleusercontent.com"
  }

  expect_failures = [var.iap_programmatic_client_id]
}

run "reject_invalid_iap_programmatic_client_id" {
  command = plan

  variables {
    manage_app_iap_settings    = true
    iap_programmatic_client_id = "/projects/123456789012/global/backendServices/987654321"
  }

  expect_failures = [var.iap_programmatic_client_id]
}

run "protected_foundation" {
  command = plan

  variables {
    enable_liquibase_job     = true
    reverse_replication_host = "10.80.0.15"
  }

  override_resource {
    target          = google_project_service_identity.iap
    override_during = plan
    values = {
      member = "serviceAccount:service-123456789012@gcp-sa-iap.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_sql_database_instance.snowman
    override_during = plan
    values          = { connection_name = "snowman-test:us-central1:snowman-mysql" }
  }

  assert {
    condition = (
      google_monitoring_alert_policy.app_backend_5xx.enabled &&
      length(google_monitoring_alert_policy.dc_api_backend_5xx) == 0 &&
      one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).threshold_value == 0.05 &&
      one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).duration == "300s"
    )
    error_message = "The API backend alert must default to a 5% error ratio sustained for five minutes."
  }

  assert {
    condition = (
      google_sql_database_instance.snowman.region == "us-central1" &&
      google_sql_database_instance.snowman.settings[0].availability_type == "REGIONAL" &&
      !google_sql_database_instance.snowman.settings[0].ip_configuration[0].ipv4_enabled &&
      google_sql_database_instance.snowman.settings[0].connector_enforcement == "REQUIRED" &&
      google_sql_database_instance.snowman.settings[0].backup_configuration[0].binary_log_enabled &&
      google_sql_database_instance.snowman.settings[0].backup_configuration[0].transaction_log_retention_days == 7
    )
    error_message = "The default database must be private, connector-only, regional, and support seven days of PITR."
  }

  assert {
    condition = one([
      for flag in google_sql_database_instance.snowman.settings[0].database_flags :
      flag.value if flag.name == "cloudsql_iam_authentication"
    ]) == "on"
    error_message = "The Cloud SQL instance must enable IAM database authentication."
  }

  assert {
    condition = (
      one([
        for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
        env.value == "" && length(env.value_source) == 0 if env.name == "JDBC_PASSWORD"
      ]) == true &&
      !contains([for env in google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].env : env.name], "LIQUIBASE_COMMAND_PASSWORD")
    )
    error_message = "The app must set a literal empty JDBC password without a value source, and Liquibase must leave its password unset."
  }

  assert {
    condition = (
      google_sql_user.reverse_replication[0].type == "BUILT_IN" &&
      google_sql_user.reverse_replication[0].host == var.reverse_replication_host &&
      google_sql_user.reverse_replication[0].instance == google_sql_database_instance.snowman.name &&
      google_secret_manager_secret.reverse_replication[0].secret_id == "snowman-reverse-replication-password"
    )
    error_message = "Post-promotion replication uses a separate built-in user restricted to the DC replica address."
  }

  override_resource {
    target          = google_secret_manager_secret.reverse_replication[0]
    override_during = plan
    values          = { id = "projects/snowman-test/secrets/snowman-reverse-replication-password" }
  }

  assert {
    condition = (
      google_secret_manager_secret_version.reverse_replication[0].secret == google_secret_manager_secret.reverse_replication[0].id &&
      google_secret_manager_secret_version.reverse_replication[0].secret_data_wo_version == var.reverse_replication_password_version &&
      google_sql_user.reverse_replication[0].password_wo_version == var.reverse_replication_password_version
    )
    error_message = "Use the same write-only credential version for Secret Manager and the reverse-replication user."
  }

  assert {
    condition = (
      one([
        for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
        env.value if env.name == "JMS_BROKER_URL"
      ]) == var.jms_broker_url &&
      alltrue([
        for name in ["JMS_USERNAME", "JMS_PASSWORD"] : one([
          for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
          (env.value == null || env.value == "") &&
          one(one(env.value_source).secret_key_ref).secret == google_secret_manager_secret.app[name].secret_id &&
          one(one(env.value_source).secret_key_ref).version == var.broker_secret_versions[name]
          if env.name == name
        ]) == true
      ])
    )
    error_message = "The app must receive the credential-free broker URL and the two pinned Secret Manager credentials separately."
  }

  assert {
    condition     = strcontains(file("${path.module}/README.md"), format("`%s`", var.jms_broker_url))
    error_message = "The README broker URL example must match the fixture validated by this plan."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "CLIENT_SYSTEM_PROJECTS_URL"
    ]) == var.client_system_projects_url
    error_message = "The Cloud Run service must receive the configured client-system projects URL template."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "IAP_AUDIENCE"
    ]) == var.iap_audience
    error_message = "The Cloud Run service must receive the configured IAP backend audience."
  }

  assert {
    condition = alltrue([
      for timeout, url in {
        "30000" = one([for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.value if env.name == "JDBC_URL"])
        "0"     = one([for env in google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].env : env.value if env.name == "LIQUIBASE_COMMAND_URL"])
        } : (
        startswith(url, "jdbc:mysql:///snowman?cloudSqlInstance=") &&
        strcontains(url, "&socketFactory=com.google.cloud.sql.mysql.SocketFactory&") &&
        strcontains(url, "&enableIamAuth=true&") &&
        length(regexall("(?i)[?&;][[:space:]]*(?:user(?:name)?|password)[[:space:]]*(?:=|[&;#]|$)", url)) == 0 &&
        join("", regexall("(?i)[?&]socketTimeout(?:=[^&]*)?", url)) == "&socketTimeout=${timeout}"
      )
    ])
    error_message = "The app and Liquibase JDBC URLs must use Cloud SQL IAM authentication with no userinfo or user, username, or password parameters and set a single query-level socketTimeout of 30000 and 0, respectively."
  }

  assert {
    condition = one(regexall("[?&]cloudSqlInstance=([^&]+)", one([
      for env in google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].env :
      env.value if env.name == "LIQUIBASE_COMMAND_URL"
    ])))[0] == google_sql_database_instance.snowman.connection_name
    error_message = "The Liquibase job must connect to the Terraform-managed Cloud SQL instance used as the DMS destination."
  }

  assert {
    condition = {
      for env in google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].env :
      env.name => env.value if contains(["LIQUIBASE_COMMAND_CHANGELOG_FILE", "LIQUIBASE_SEARCH_PATH"], env.name)
      } == {
      LIQUIBASE_COMMAND_CHANGELOG_FILE = "src/main/resources/db/liquibase-changelog-schema.xml"
      LIQUIBASE_SEARCH_PATH            = "/liquibase/changelog"
    }
    error_message = "The Liquibase job must resolve changelogs from the image search root using the Maven changelog path."
  }

  assert {
    condition = (
      google_compute_backend_service.app.iap[0].enabled &&
      google_cloud_run_v2_service.app.ingress == "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER" &&
      google_cloud_run_v2_service.app.default_uri_disabled &&
      !google_cloud_run_v2_service.app.invoker_iam_disabled &&
      google_cloud_run_v2_service_iam_member.iap.role == "roles/run.invoker" &&
      google_cloud_run_v2_service_iam_member.iap.member == "serviceAccount:service-123456789012@gcp-sa-iap.iam.gserviceaccount.com"
    )
    error_message = "The application must not expose an unauthenticated load balancer or direct Cloud Run URL."
  }

  assert {
    condition = (
      google_cloud_run_v2_service.app.template[0].scaling[0].min_instance_count == 1 &&
      google_cloud_run_v2_service.app.template[0].scaling[0].max_instance_count == 1 &&
      google_cloud_run_v2_service.app.template[0].containers[0].ports[0].container_port == 8090 &&
      !google_cloud_run_v2_service.app.template[0].containers[0].resources[0].cpu_idle &&
      google_cloud_run_v2_job.liquibase[0].template[0].task_count == 1
    )
    error_message = "The app needs one always-on instance on port 8090 and the Liquibase job needs a single task."
  }

  assert {
    condition     = !google_cloud_run_v2_job.liquibase[0].deletion_protection
    error_message = "An enabled Liquibase job must be removable when it is disabled later."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "QUARTZ_ENABLED"
    ]) == "false"
    error_message = "Keep Quartz off before reverse replication is verified."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "MAINTENANCE_MODE"
    ]) == "true"
    error_message = "Keep the default Cloud Run revision in maintenance mode before reverse replication is verified."
  }

  assert {
    condition     = !contains(google_cloud_run_v2_service.app.template[0].containers[0].env[*].name, "ALLOWED_WRITE_ORIGINS")
    error_message = "Leave ALLOWED_WRITE_ORIGINS unset with the default empty allowlist."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "USER_OWNERSHIP_ENFORCED"
    ]) == "true"
    error_message = "Set user ownership enforcement explicitly on the normal Cloud Run revision."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "IAP_ADMIN_SUBJECTS"
    ]) == ""
    error_message = "No subject should be granted application admin privileges by default."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "REQUEST_BODY_MAX_BYTES"
    ]) == "65536"
    error_message = "Pin the application request body limit to 64 KiB."
  }

  assert {
    condition = tomap({
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.name => env.value
      if contains(["CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS", "REQUEST_BODY_READ_TIMEOUT_MS"], env.name)
      }) == tomap({
      CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS = "4"
      REQUEST_BODY_READ_TIMEOUT_MS             = "10000"
    })
    error_message = "Pin the upstream enrichment limit and request body read timeout on the Cloud Run revision."
  }

  assert {
    condition = (
      google_cloud_run_v2_job.liquibase[0].template[0].template[0].timeout == "1080s" &&
      google_cloud_run_v2_job.liquibase_status[0].template[0].template[0].timeout == "1080s"
    )
    error_message = "Both Liquibase tasks must default to 18 minutes to leave headroom in the CI deploy window."
  }

  assert {
    condition = (
      google_cloud_run_v2_service.app.template[0].containers[0].image == var.app_image &&
      google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].image == var.liquibase_image
    )
    error_message = "Explicit initial images must override the workload placeholders."
  }

  assert {
    condition = (
      length(module.ha_vpn.tunnels) == 2 &&
      module.ha_vpn.tunnels["0"].gateway_interface == 0 &&
      module.ha_vpn.tunnels["1"].gateway_interface == 1 &&
      module.ha_vpn.tunnels["0"].peer_interface == 0 &&
      module.ha_vpn.tunnels["1"].peer_interface == 1 &&
      module.ha_vpn.tunnels["0"].bgp_peer_ip == "169.254.10.2" &&
      module.ha_vpn.tunnels["1"].bgp_peer_ip == "169.254.10.6"
    )
    error_message = "The HA VPN must pair both gateway interfaces with distinct DC BGP peers."
  }
}

run "configure_iap_admin_subjects" {
  command = plan

  variables {
    iap_admin_subjects = ["accounts.google.com:12345678", "accounts.google.com:87654321"]
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "IAP_ADMIN_SUBJECTS"
    ]) == "accounts.google.com:12345678,accounts.google.com:87654321"
    error_message = "The Cloud Run revision must receive exactly the verified IAP admin subjects."
  }
}

run "reject_combined_iap_admin_subjects" {
  command = plan

  variables {
    iap_admin_subjects = ["subject-one,subject-two"]
  }

  expect_failures = [var.iap_admin_subjects]
}

run "adopt_named_return_database" {
  command = plan

  variables {
    cloud_sql_instance_name  = "snowman-return"
    enable_liquibase_job     = true
    reverse_replication_host = "10.80.0.15"
  }

  override_resource {
    target          = google_sql_database_instance.snowman
    override_during = plan
    values          = { connection_name = "snowman-test:us-central1:snowman-return" }
  }

  assert {
    condition = (
      google_sql_database_instance.snowman.name == "snowman-return" &&
      output.cloud_sql_instance_name == "snowman-return" &&
      output.cloud_sql_connection_name == "snowman-test:us-central1:snowman-return" &&
      toset(keys(google_sql_user.runtime)) == toset(["app", "liquibase"]) &&
      alltrue([for user in google_sql_user.runtime : user.instance == "snowman-return"]) &&
      google_sql_user.reverse_replication[0].instance == "snowman-return"
    )
    error_message = "The adopted Cloud SQL name must be used for the instance, its outputs, and all managed database users."
  }

  assert {
    condition = length(google_project_iam_member.cloud_sql) == 4 && alltrue([
      for grant in google_project_iam_member.cloud_sql :
      one(grant.condition).expression == "resource.name == 'projects/snowman-test/instances/snowman-return'"
    ])
    error_message = "Both workloads' connector and IAM login grants must be scoped to the adopted instance."
  }

  assert {
    condition = alltrue([
      for url in [
        one([for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.value if env.name == "JDBC_URL"]),
        one([for env in google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].env : env.value if env.name == "LIQUIBASE_COMMAND_URL"]),
      ] : startswith(url, "jdbc:mysql:///snowman?cloudSqlInstance=snowman-test:us-central1:snowman-return&")
    ])
    error_message = "Both workload connector URLs must use the adopted Cloud SQL instance."
  }
}

run "reject_invalid_cloud_sql_instance_name" {
  command = plan

  variables {
    cloud_sql_instance_name = "Snowman_Return"
  }

  expect_failures = [var.cloud_sql_instance_name]
}

run "configure_liquibase_socket_timeout" {
  command = plan

  variables {
    enable_liquibase_job        = true
    liquibase_socket_timeout_ms = 600000
  }

  override_resource {
    target          = google_sql_database_instance.snowman
    override_during = plan
    values          = { connection_name = "snowman-test:us-central1:snowman-mysql" }
  }

  assert {
    condition = (
      length(google_logging_log_view.liquibase_status) == 0 &&
      length(google_project_iam_member.liquibase_status_operator_logs) == 0
    )
    error_message = "Enabling the jobs without a named operator must not create a log view or grant log access."
  }

  assert {
    condition = (
      join("", regexall("(?i)[?&]socketTimeout(?:=[^&]*)?", one([
        for env in google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].env :
        env.value if env.name == "LIQUIBASE_COMMAND_URL"
      ]))) == "&socketTimeout=600000" &&
      join("", regexall("(?i)[?&]socketTimeout(?:=[^&]*)?", one([
        for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
        env.value if env.name == "JDBC_URL"
      ]))) == "&socketTimeout=30000"
    )
    error_message = "Changing the Liquibase socket timeout must not change the app timeout."
  }
}

run "reject_negative_liquibase_socket_timeout" {
  command = plan

  variables {
    liquibase_socket_timeout_ms = -1
  }

  expect_failures = [var.liquibase_socket_timeout_ms]
}

run "accept_maximum_liquibase_task_timeout" {
  command = plan

  variables {
    enable_liquibase_job           = true
    liquibase_task_timeout_seconds = 1180
  }

  assert {
    condition     = google_cloud_run_v2_job.liquibase[0].template[0].template[0].timeout == "1180s"
    error_message = "The job must use the configured timeout up to the CI budget limit."
  }
}

run "reject_liquibase_task_timeout_above_limit" {
  command = plan

  variables {
    liquibase_task_timeout_seconds = 1181
  }

  expect_failures = [var.liquibase_task_timeout_seconds]
}

run "bootstrap_cloud_run_without_published_workload_images" {
  command = plan

  variables {
    app_image            = null
    liquibase_image      = null
    enable_liquibase_job = true
  }

  assert {
    condition = (
      can(regex("^us-docker[.]pkg[.]dev/cloudrun/container/hello@sha256:[0-9a-f]{64}$", var.cloud_run_bootstrap_image)) &&
      google_cloud_run_v2_service.app.template[0].containers[0].image == var.cloud_run_bootstrap_image &&
      google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].image == var.cloud_run_bootstrap_image
    )
    error_message = "Fresh staging must create the service and enabled job without a published workload image."
  }

  assert {
    condition     = length(google_cloud_run_v2_job_iam_member.liquibase_ci_execution_reader) == 0
    error_message = "An enabled job without a configured CI publisher must not create CI execution-reader grants."
  }

  assert {
    condition     = length(google_cloud_run_v2_service_iam_member.app_ci) == 0 && length(google_service_account_iam_member.app_ci) == 0
    error_message = "Without a configured CI identity, do not grant deployer access to the app service or runtime account."
  }

  assert {
    condition     = length(google_artifact_registry_repository_iam_member.ci_writer) == 0
    error_message = "Without a configured CI identity, do not grant deployer access to the image repository."
  }

  assert {
    condition     = length(google_project_iam_custom_role.ci_backend_reader) == 0 && length(google_compute_backend_service_iam_member.app_ci) == 0
    error_message = "Without a configured CI identity, do not create the backend reader role or grant."
  }
}

run "seed_ci_owned_workload_images" {
  command   = apply
  state_key = "ci_image_handoff"

  variables {
    enable_liquibase_job = true
  }

  plan_options {
    target = [google_cloud_run_v2_service.app, google_cloud_run_v2_job.liquibase]
  }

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
    values = {
      name   = "projects/snowman-test/serviceAccounts/snowman-liquibase@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com"
    }
  }
}

run "preserve_ci_owned_images_when_workload_settings_change" {
  command   = plan
  state_key = "ci_image_handoff"

  variables {
    app_image                      = null
    liquibase_image                = null
    enable_liquibase_job           = true
    app_max_instances              = 3
    liquibase_task_timeout_seconds = 1140
  }

  plan_options {
    target = [google_cloud_run_v2_service.app, google_cloud_run_v2_job.liquibase]
  }

  assert {
    condition = (
      google_cloud_run_v2_service.app.template[0].containers[0].image == "us-central1-docker.pkg.dev/snowman-test/snowman/app@sha256:${strrev(format("%064d", 1))}" &&
      google_cloud_run_v2_job.liquibase[0].template[0].template[0].containers[0].image == "us-central1-docker.pkg.dev/snowman-test/snowman/liquibase@sha256:${strrev(format("%064d", 2))}" &&
      google_cloud_run_v2_service.app.template[0].scaling[0].max_instance_count == 3 &&
      google_cloud_run_v2_job.liquibase[0].template[0].template[0].timeout == "1140s"
    )
    error_message = "Terraform must update workload settings without reverting CI-owned images to the bootstrap image."
  }
}

run "allow_direct_tls_for_dc_reverse_replication" {
  command = plan

  variables {
    require_cloud_sql_connector = false
    reverse_replication_host    = "100.64.10.20"
    reverse_replication_grants_verified = {
      host             = "100.64.10.20"
      password_version = 1
    }
  }

  assert {
    condition = (
      google_sql_database_instance.snowman.database_version == "MYSQL_8_0" &&
      google_sql_database_instance.snowman.settings[0].connector_enforcement == "NOT_REQUIRED" &&
      !google_sql_database_instance.snowman.settings[0].ip_configuration[0].ipv4_enabled &&
      google_sql_database_instance.snowman.settings[0].ip_configuration[0].server_ca_mode == "GOOGLE_MANAGED_CAS_CA" &&
      google_sql_database_instance.snowman.settings[0].ip_configuration[0].ssl_mode == "TRUSTED_CLIENT_CERTIFICATE_REQUIRED" &&
      one(google_sql_database_instance.snowman.settings[0].ip_configuration[0].authorized_networks).value == "100.64.10.20/32"
    )
    error_message = "Reverse replication must stay on MySQL 8.0, use the shared CA for PSA DNS identity verification, and require a trusted client certificate over private TLS."
  }
}

run "reject_mysql_84_during_rollback_window" {
  command = plan

  variables {
    cloud_sql_database_version = "MYSQL_8_4"
  }

  expect_failures = [var.cloud_sql_database_version]
}

run "forced_failback_fences_cloud_run_and_preserves_replication" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    forced_failback_fence                     = true
    enable_liquibase_job                      = true
    require_cloud_sql_connector               = false
    reverse_replication_host                  = "10.80.0.15"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    reverse_replication_grants_verified = {
      host             = "10.80.0.15"
      password_version = 1
    }
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  assert {
    condition = (
      one([for rule in google_compute_security_policy.app["app"].rule : rule.action if rule.priority == 0]) == "deny(502)" &&
      one([for rule in google_compute_security_policy.app["app"].rule : one(rule.match).versioned_expr if rule.priority == 0]) == "SRC_IPS_V1" &&
      one([for rule in google_compute_security_policy.app["app"].rule : toset(one(one(rule.match).config).src_ip_ranges) if rule.priority == 0]) == toset(["*"]) &&
      alltrue([for key, policy in google_compute_security_policy.app : alltrue([for rule in policy.rule : rule.action != "deny(502)"]) if key != "app"])
    )
    error_message = "Only the Cloud Run API must have an unconditional highest-priority 502 deny."
  }

  assert {
    condition = (
      length(google_project_iam_member.cloud_sql) == 0 &&
      toset(keys(google_sql_user.runtime)) == toset(["app", "liquibase"]) &&
      one(google_sql_user.reverse_replication).name == "snowman_reverse_replica" &&
      one(google_sql_user.reverse_replication).host == var.reverse_replication_host &&
      one(google_sql_user.reverse_replication).password_wo_version == var.reverse_replication_password_version &&
      one(google_secret_manager_secret.reverse_replication).secret_id == "snowman-reverse-replication-password" &&
      one(google_secret_manager_secret_version.reverse_replication).secret_data_wo_version == var.reverse_replication_password_version
    )
    error_message = "The fence must remove workload IAM roles without removing either database user or changing the reverse-replication account or secret."
  }
}

run "restore_workload_iam_while_forced_api_remains_fenced" {
  command = plan

  variables {
    api_rate_limit                         = { count = 1200, interval_sec = 60 }
    forced_failback_fence                  = true
    restore_workload_iam_under_forced_deny = true
  }

  assert {
    condition = (
      length(google_project_iam_member.cloud_sql) == 4 &&
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([0])
    )
    error_message = "Restoring workload IAM must keep the forced API deny without installing the return deny yet."
  }
}

run "reject_workload_iam_restore_under_forced_deny_outside_maintenance" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    forced_failback_fence                     = true
    restore_workload_iam_under_forced_deny    = true
    maintenance_mode                          = false
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
  }

  expect_failures = [var.restore_workload_iam_under_forced_deny]
}

run "forced_failback_fence_is_off_by_default" {
  command = plan

  assert {
    condition = (
      alltrue([for rule in google_compute_security_policy.app["app"].rule : rule.action != "deny(502)"]) &&
      tomap({ for key, grant in google_project_iam_member.cloud_sql : key => grant.role }) == tomap({
        app_connect       = "roles/cloudsql.client"
        app_login         = "roles/cloudsql.instanceUser"
        liquibase_connect = "roles/cloudsql.client"
        liquibase_login   = "roles/cloudsql.instanceUser"
      })
    )
    error_message = "Normal operation must keep API access and both Cloud SQL IAM grants for each workload."
  }
}

run "planned_failback_fences_sql_without_forced_api_deny" {
  command = plan

  variables {
    api_rate_limit           = { count = 1200, interval_sec = 60 }
    cloud_sql_failback_fence = true
  }

  assert {
    condition = (
      length(google_project_iam_member.cloud_sql) == 0 &&
      toset(keys(google_sql_user.runtime)) == toset(["app", "liquibase"]) &&
      alltrue([for rule in google_compute_security_policy.app["app"].rule : rule.action != "deny(502)"])
    )
    error_message = "Planned failback must revoke workload Cloud SQL IAM access without deleting users or applying the forced API deny."
  }
}

run "seed_targeted_cloud_sql_fence_grants" {
  command   = apply
  state_key = "targeted_cloud_sql_fence"

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  override_resource {
    target = google_service_account.run["app"]
    values = { member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target = google_service_account.run["liquibase"]
    values = { member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com" }
  }

  assert {
    condition     = length(google_project_iam_member.cloud_sql) == 4
    error_message = "The unfenced workload IAM target must create the four grants."
  }

  assert {
    condition = alltrue([
      for grant in google_project_iam_member.cloud_sql :
      one(grant.condition).expression == "resource.name == 'projects/snowman-test/instances/snowman-mysql'"
    ])
    error_message = "Seed the four IAM grants on the former instance before planning PITR adoption."
  }
}

run "replace_workload_grant_instance_conditions_under_forced_deny" {
  command   = plan
  state_key = "targeted_cloud_sql_fence"

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  variables {
    api_rate_limit                         = { count = 1200, interval_sec = 60 }
    cloud_sql_instance_name                = "snowman-restored"
    forced_failback_fence                  = true
    restore_workload_iam_under_forced_deny = true
    maintenance_mode                       = true
    quartz_enabled                         = false
  }

  override_resource {
    target          = google_service_account.run["app"]
    override_during = plan
    values          = { member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target          = google_service_account.run["liquibase"]
    override_during = plan
    values          = { member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com" }
  }

  assert {
    condition = (
      length(google_project_iam_member.cloud_sql) == 4 &&
      alltrue([
        for key, grant in google_project_iam_member.cloud_sql :
        one(grant.condition).expression == "resource.name == 'projects/snowman-test/instances/snowman-restored'" &&
        one(grant.condition).title == "snowman-active-cloud-sql-instance" &&
        grant.project == "snowman-test" &&
        grant.role == (endswith(key, "_connect") ? "roles/cloudsql.client" : "roles/cloudsql.instanceUser") &&
        grant.member == "serviceAccount:snowman-${split("_", key)[0]}@snowman-test.iam.gserviceaccount.com"
      ])
    )
    error_message = "PITR must keep all four existing IAM grants' identities and retarget only their instance conditions."
  }
}

run "reject_targeted_cloud_sql_fence_without_api_throttle" {
  command   = plan
  state_key = "targeted_cloud_sql_fence"

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  variables {
    cloud_sql_failback_fence = true
  }

  expect_failures = [var.api_rate_limit]
}

run "accept_targeted_cloud_sql_fence_with_api_throttle" {
  command   = plan
  state_key = "targeted_cloud_sql_fence"

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  variables {
    api_rate_limit           = { count = 1200, interval_sec = 60 }
    cloud_sql_failback_fence = true
  }

  assert {
    condition     = length(google_project_iam_member.cloud_sql) == 0
    error_message = "The targeted database fence must remove all four workload IAM grants."
  }
}

run "return_safeguards_are_off_by_default" {
  command = plan

  assert {
    condition = (
      length(google_cloud_run_v2_job.return_verification) == 0 &&
      length(google_cloud_run_v2_job_iam_member.return_verification) == 0 &&
      length(google_cloud_run_v2_service_iam_member.return_verification) == 0 &&
      google_cloud_run_v2_service.app.default_uri_disabled &&
      length(google_cloud_run_v2_service_iam_member.public) == 1 &&
      alltrue([for rule in google_compute_security_policy.app["app"].rule : rule.priority != 10])
    )
    error_message = "Normal operation must not expose the tag, provision a verifier, or block API writes."
  }
}

run "reject_return_tag_preparation_without_dc_health" {
  command = plan

  variables {
    return_verification_image = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access         = "prepared"
  }

  expect_failures = [var.return_tag_access]
}

run "reject_private_return_tag_with_dc_health_off" {
  command = plan

  variables {
    return_verification_image = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access         = "private"
    dc_failback = {
      ip_address   = "10.80.2.25"
      port         = 8090
      zone         = "us-central1-a"
      route_health = false
    }
  }

  expect_failures = [var.return_tag_access]
}

run "prepare_private_return_tag_access" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "prepared"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  assert {
    condition     = google_cloud_run_v2_service.app.default_uri_disabled && length(google_cloud_run_v2_service_iam_member.public) == 0
    error_message = "Remove the public invoker before enabling the direct URL."
  }
}

run "prepare_predns_verification_with_only_health_on_dc" {
  command = plan

  variables {
    predns_hostname                           = "preflight.snowman.example.org"
    predns_iap_access_members                 = ["user:canary@example.org"]
    predns_iap_audience                       = "/projects/123456789012/global/backendServices/987654325"
    iap_access_members                        = ["user:ordinary@example.org"]
    additional_certificate_domains            = ["old.snowman.example.org"]
    manage_cloud_run_ingress_policy           = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "prepared"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      route_health            = true
      route_api               = false
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman", generated_id = 987654321 }
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-predns", generated_id = 987654325 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_health[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-health" }
  }

  assert {
    condition = (
      google_cloud_run_v2_service.app.default_uri_disabled &&
      length(google_cloud_run_v2_service_iam_member.public) == 0 &&
      one(google_compute_backend_service.app.iap).enabled &&
      one(google_compute_backend_service.predns[0].iap).enabled &&
      !one(google_compute_backend_service.dc_health[0].iap).enabled &&
      { for matcher in google_compute_url_map.app.path_matcher : matcher.name => matcher.default_service
        if contains(["snowman", "snowman-predns", "snowman-retained-api"], matcher.name) } == {
        "snowman"              = google_compute_backend_service.app.id
        "snowman-predns"       = google_compute_backend_service.predns[0].id
        "snowman-retained-api" = google_compute_backend_service.app.id
      } &&
      toset(keys(google_iap_web_backend_service_iam_member.predns)) == var.predns_iap_access_members &&
      length(setintersection(toset(keys(google_iap_web_backend_service_iam_member.predns)), var.iap_access_members)) == 0 &&
      { for test in google_compute_url_map.app.test : test.host => test.service if test.path == "/health" } == {
        "snowman.example.org"           = google_compute_backend_service.dc_health[0].id
        "preflight.snowman.example.org" = google_compute_backend_service.dc_health[0].id
        "old.snowman.example.org"       = google_compute_backend_service.app.id
      }
    )
    error_message = "While preparing the verifier, remove the public invoker, route exact primary and pre-DNS /health to unauthenticated DC health, and isolate pre-DNS API grants from primary callers."
  }

  assert {
    condition = (
      one(google_monitoring_uptime_check_config.health.monitored_resource).labels.host == "snowman.example.org" &&
      one(google_monitoring_uptime_check_config.health.http_check).path == "/health" &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info" &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).environment_variables["IAP_READ_URL"] == "https://verify.snowman.example.org/app/info"
    )
    error_message = "Moving only health to DC must not retarget the uptime check or either signed-in probe."
  }

  assert {
    condition = (
      toset(keys(google_cloudfunctions2_function.iap_probe)) == toset(["read", "dc"]) &&
      alltrue([for probe in google_cloudfunctions2_function.iap_probe :
        one(probe.service_config).ingress_settings == "ALLOW_INTERNAL_AND_GCLB"
      ])
    )
    error_message = "Both probe functions must use internal and Cloud Load Balancing ingress to satisfy run.allowedIngress."
  }
}

run "reject_quartz_before_reverse_replication_is_verified" {
  command = plan

  variables {
    quartz_enabled = true
  }

  expect_failures = [var.maintenance_mode]
}

run "reject_open_api_before_reverse_replication_is_verified" {
  command = plan

  variables {
    maintenance_mode = false
  }

  expect_failures = [var.maintenance_mode]
}

run "configure_allowed_write_origins_in_maintenance" {
  command = plan

  variables {
    allowed_write_origins = [" https://browser.example.org ", "HTTPS://WRITER.example.org:8443", "https://127.0.0.1:443", "https://[::1]", "https://[fe80::1%eth0]:443", "https://[::ffff:192.0.2.1]"]
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "ALLOWED_WRITE_ORIGINS"
    ]) == "https://browser.example.org,HTTPS://WRITER.example.org:8443,https://127.0.0.1:443,https://[::1],https://[fe80::1%eth0]:443,https://[::ffff:192.0.2.1]"
    error_message = "Serialize the configured HTTPS origins as one comma-separated environment variable in maintenance."
  }
}

run "reject_write_origin_with_http" {
  command = plan

  variables {
    allowed_write_origins = ["http://browser.example.org"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_userinfo" {
  command = plan

  variables {
    allowed_write_origins = ["https://operator@browser.example.org"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_path" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser.example.org/"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_query" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser.example.org?"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_fragment" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser.example.org#"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_port_zero" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser.example.org:0"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_port_out_of_range" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser.example.org:65536"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_invalid_host" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser_example.org"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_invalid_ipv4" {
  command = plan

  variables {
    allowed_write_origins = ["https://256.0.0.1"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_invalid_ipv6" {
  command = plan

  variables {
    allowed_write_origins = ["https://[2001:::1]"]
  }

  expect_failures = [var.allowed_write_origins]
}

run "reject_write_origin_with_comma_list" {
  command = plan

  variables {
    allowed_write_origins = ["https://browser.example.org,https://other.example.org"]
  }

  expect_failures = [var.allowed_write_origins]
}


run "cloud_run_only_pitr_keeps_public_health_and_restores_iam_under_forced_deny" {
  command = plan

  variables {
    pitr_cloud_run_only                    = true
    api_rate_limit                         = { count = 1200, interval_sec = 60 }
    forced_failback_fence                  = true
    restore_workload_iam_under_forced_deny = true
    return_api_read_only                   = true
  }

  assert {
    condition = (
      length(google_cloud_run_v2_service_iam_member.public) == 1 &&
      google_cloud_run_v2_service.app.default_uri_disabled &&
      length(google_project_iam_member.cloud_sql) == 4 &&
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([0, 10])
    )
    error_message = "Cloud Run-only PITR must keep public health available and permit maintenance IAM restoration with both API denies live."
  }
}

run "cloud_run_only_pitr_can_enable_quartz_without_dc_attestation" {
  command = plan

  variables {
    pitr_cloud_run_only                = true
    api_rate_limit                     = { count = 1200, interval_sec = 60 }
    return_api_read_only               = true
    maintenance_mode                   = false
    quartz_enabled                     = true
    allowed_write_origins              = ["https://browser.example.org:8443"]
    browser_writer_canary_enabled      = true
    browser_writer_canary_members      = ["user:pitr-canary@example.org"]
    browser_writer_canary_iap_audience = "/projects/123456789012/global/backendServices/12345"
  }

  override_resource {
    target          = google_compute_backend_service.browser_canary[0]
    override_during = plan
    values          = { generated_id = 12345, id = "isolated-pitr-backend" }
  }

  assert {
    condition = (
      length(google_compute_global_forwarding_rule.browser_canary) == 1 &&
      one(google_compute_url_map.browser_canary).default_service == "isolated-pitr-backend" &&
      google_compute_url_map.app.default_service != "isolated-pitr-backend" &&
      one(google_compute_backend_service.browser_canary).iap[0].enabled &&
      toset(keys(google_iap_web_backend_service_iam_member.browser_canary)) == toset(["user:pitr-canary@example.org"])
    )
    error_message = "PITR writes must use the isolated IAP listener and admit only the approved recovery canary while ordinary writes remain fenced."
  }

  assert {
    condition = (
      tomap({ for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
        env.name => env.value if contains(["MAINTENANCE_MODE", "QUARTZ_ENABLED"], env.name)
      }) == tomap({ MAINTENANCE_MODE = "false", QUARTZ_ENABLED = "true" }) &&
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([10])
    )
    error_message = "Cloud Run-only PITR must allow the normal Quartz configuration while DC replication is unattested and writes remain fenced during verification."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "ALLOWED_WRITE_ORIGINS"
    ]) == "https://browser.example.org:8443"
    error_message = "Keep the Terraform-managed allowlist on the normal-mode recovery revision."
  }
}

run "cloud_run_only_pitr_blocks_dc_routing" {
  command = plan

  variables {
    pitr_cloud_run_only                       = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
      route_health        = true
      route_api           = true
      api_read_only       = true
    }
  }

  expect_failures = [var.dc_failback]
}

run "cloud_run_only_pitr_blocks_targeted_planned_failback_fence" {
  command = plan

  variables {
    pitr_cloud_run_only      = true
    api_rate_limit           = { count = 1200, interval_sec = 60 }
    cloud_sql_failback_fence = true
  }

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  expect_failures = [var.cloud_sql_failback_fence]
}

run "enable_cloud_run_after_reverse_replication_is_verified" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    cloud_sql_instance_name                   = "snowman-restored"
    cutover_reverse_replication_instance_name = "snowman-restored"
    cutover_reverse_replication_verified      = true
    maintenance_mode                          = false
    quartz_enabled                            = true
  }

  assert {
    condition = tomap({
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.name => env.value
      if contains(["QUARTZ_ENABLED", "MAINTENANCE_MODE"], env.name)
    }) == tomap({ QUARTZ_ENABLED = "true", MAINTENANCE_MODE = "false" })
    error_message = "A verified cutover can exit maintenance and enable Quartz."
  }
}

run "plan_forced_return_with_cleared_reverse_replication_attestation" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    forced_failback_fence                     = true
    cloud_sql_instance_name                   = "snowman-restored"
    cutover_reverse_replication_instance_name = null
    cutover_reverse_replication_verified      = false
    maintenance_mode                          = true
    quartz_enabled                            = false
  }

  assert {
    condition = tomap({
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.name => env.value
      if contains(["QUARTZ_ENABLED", "MAINTENANCE_MODE"], env.name)
    }) == tomap({ QUARTZ_ENABLED = "false", MAINTENANCE_MODE = "true" })
    error_message = "A forced return must be plannable with a cleared attestation, maintenance on, and Quartz off."
  }
}

run "reject_reverse_replication_attestation_for_former_primary" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    cloud_sql_instance_name                   = "snowman-restored"
    cutover_reverse_replication_instance_name = "snowman-mysql"
    cutover_reverse_replication_verified      = true
    maintenance_mode                          = false
    quartz_enabled                            = true
  }

  expect_failures = [var.cutover_reverse_replication_verified]
}

run "reject_reverse_replication_attestation_without_instance" {
  command = plan

  variables {
    api_rate_limit                       = { count = 1200, interval_sec = 60 }
    cutover_reverse_replication_verified = true
  }

  expect_failures = [var.cutover_reverse_replication_verified]
}

run "reject_production_attestation_without_paging_channels" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
  }

  expect_failures = [var.project_id]
}

run "reject_targeted_production_fence_without_paging_channels" {
  command = plan

  variables {
    deployment_environment   = "production"
    api_rate_limit           = { count = 1200, interval_sec = 60 }
    cloud_sql_failback_fence = true
    notification_channels    = [" "]
  }

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  expect_failures = [var.project_id]
}

run "allow_targeted_production_pitr_deny_without_probe_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    forced_failback_fence                     = true
    pitr_cloud_run_only                       = true
  }

  plan_options {
    target = [google_compute_security_policy.app["app"]]
  }

  assert {
    condition = one([
      for rule in google_compute_security_policy.app["app"].rule :
      rule.action == "deny(502)" &&
      one(rule.match).versioned_expr == "SRC_IPS_V1" &&
      toset(one(one(rule.match).config).src_ip_ranges) == toset(["*"])
      if rule.priority == 0
    ])
    error_message = "A targeted PITR plan must install the unconditional Cloud Run API deny before the probe DNS handoff."
  }
}

run "allow_production_healthy_dc_pitr_write_deny_without_probe_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    forced_failback_fence                     = true
    return_api_read_only                      = true
    pitr_healthy_dc                           = true
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      route_api               = false
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  assert {
    condition = (
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([0, 10]) &&
      one([
        for rule in google_compute_security_policy.app["app"].rule : one(one(rule.match).expr).expression
        if rule.priority == 10
      ]) == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
    )
    error_message = "Healthy-DC PITR must install the write deny under priority 0 before the probe DNS handoff."
  }
}

run "healthy_dc_pitr_keeps_recovery_mode_when_opening_writes_for_canary" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    pitr_healthy_dc                           = true
    return_api_read_only                      = false
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  assert {
    condition     = !anytrue([for rule in google_compute_security_policy.app["app"].rule : rule.priority == 10 && rule.action == "deny(502)"])
    error_message = "Healthy-DC PITR must retain recovery mode while allowing the write canary."
  }
}

run "healthy_dc_pitr_abort_restores_write_deny_before_probe_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    pitr_healthy_dc                           = true
    return_api_read_only                      = true
    forced_failback_fence                     = false
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
    }
  }

  plan_options {
    target = [google_compute_security_policy.app["app"]]
  }

  assert {
    condition = (
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([10]) &&
      one([
        for rule in google_compute_security_policy.app["app"].rule : one(one(rule.match).expr).expression
        if rule.priority == 10
      ]) == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
    )
    error_message = "Aborting the PITR canary must be able to restore the write deny alone before probe DNS handoff."
  }
}

run "allow_production_cloud_run_only_pitr_write_deny_without_probe_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = false
    iap_synthetic_probe_paging_enabled        = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    forced_failback_fence                     = true
    return_api_read_only                      = true
    pitr_cloud_run_only                       = true
  }

  assert {
    condition = (
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([0, 10]) &&
      one([
        for rule in google_compute_security_policy.app["app"].rule : one(one(rule.match).expr).expression
        if rule.priority == 10
      ]) == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
    )
    error_message = "Cloud Run-only PITR must install the write deny under priority 0 before the probe DNS handoff."
  }
}

run "reject_targeted_production_database_fence_without_probe_handoff" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
    cloud_sql_failback_fence                  = true
  }

  plan_options {
    target = [google_project_iam_member.cloud_sql]
  }

  expect_failures = [var.cloud_sql_failback_fence]
}

run "allow_production_cutover_fence_with_paging_channels" {
  command = plan

  variables {
    deployment_environment                    = "production"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    cutover_api_read_only                     = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/123"]
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_access_members                        = ["user:writer@example.org", "serviceAccount:writer@snowman-test.iam.gserviceaccount.com"]
  }

  assert {
    condition     = toset(google_monitoring_alert_policy.health_uptime.notification_channels) == toset(var.notification_channels)
    error_message = "The production health uptime alert must use the configured on-call channels."
  }

  assert {
    condition = (
      toset(keys(google_iap_web_backend_service_iam_member.access)) == var.iap_access_members &&
      alltrue([for grant in google_iap_web_backend_service_iam_member.access :
        grant.web_backend_service == google_compute_backend_service.app.name &&
        grant.role == "roles/iap.httpsResourceAccessor"
      ]) &&
      length(google_iap_web_backend_service_iam_member.predns) == 0
    )
    error_message = "Configured writers must have primary backend IAP access without needing pre-DNS grants to sign off."
  }

  assert {
    condition = one([
      for rule in google_compute_security_policy.app["app"].rule :
      rule.action == "deny(502)" && !rule.preview && one(one(rule.match).expr).expression == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
      if rule.priority == 10
    ])
    error_message = "The cutover fence must also deny the legacy project-delete path on GET and HEAD."
  }

  assert {
    condition = alltrue([
      for policy in concat(values(google_monitoring_alert_policy.slo_burn), [
        google_monitoring_alert_policy.latency,
      ]) : toset(policy.notification_channels) == toset(var.notification_channels)
    ]) && length(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == 0
    error_message = "Production SLO burn and latency alerts must use on-call channels while the pre-handoff probe remains unpaged."
  }
}

run "stage_missing_production_alerts_with_channels_before_startup_snooze" {
  command = plan

  variables {
    deployment_environment                      = "production"
    notification_channels                       = ["projects/snowman-test/notificationChannels/123"]
    startup_maintenance_pending_snooze_policies = ["app-backend-5xx", "availability-fast", "iap-probe"]
    iap_programmatic_client_id                  = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email   = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                     = true
  }

  assert {
    condition = (
      !google_monitoring_alert_policy.app_backend_5xx.enabled &&
      toset(google_monitoring_alert_policy.app_backend_5xx.notification_channels) == toset(var.notification_channels) &&
      alltrue([
        for key, policy in google_monitoring_alert_policy.slo_burn :
        policy.enabled == (key != "availability-fast") && toset(policy.notification_channels) == toset(var.notification_channels)
      ]) &&
      !google_monitoring_alert_policy.iap_probe["read"].enabled &&
      length(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == 0 &&
      google_monitoring_alert_policy.health_uptime.enabled &&
      google_monitoring_alert_policy.latency.enabled &&
      length(output.maintenance_snooze_policy_names) == 6
    )
    error_message = "Stage only the missing policies without changing paging channels or excluding them from the snooze output."
  }
}

run "reject_production_cutover_fence_with_pending_snooze_policies" {
  command = plan

  variables {
    deployment_environment                      = "production"
    notification_channels                       = ["projects/snowman-test/notificationChannels/123"]
    api_rate_limit                              = { count = 1200, interval_sec = 60 }
    cutover_api_read_only                       = true
    startup_maintenance_pending_snooze_policies = ["app-backend-5xx"]
  }

  expect_failures = [var.startup_maintenance_pending_snooze_policies]
}

run "allow_nonproduction_fence_without_paging_channels" {
  command = plan

  variables {
    deployment_environment = "local"
    api_rate_limit         = { count = 1200, interval_sec = 60 }
    cutover_api_read_only  = true
  }

  assert {
    condition     = length(google_monitoring_alert_policy.health_uptime.notification_channels) == 0
    error_message = "Nonproduction can leave paging channels empty."
  }
}

run "stage_closed_browser_canary_listener" {
  command = plan

  variables {
    browser_writer_canary_members = ["user:canary@example.org"]
  }

  assert {
    condition = (
      length(google_compute_global_forwarding_rule.browser_canary) == 0 &&
      length(google_compute_backend_service.browser_canary) == 1 &&
      length(google_compute_backend_service_iam_member.browser_canary_ci) == 0 &&
      one([for rule in google_compute_security_policy.app["browser-canary"].rule :
      rule.action == "deny(502)" && one(one(rule.match).expr).expression == "true" if rule.priority == 0])
    )
    error_message = "Preparing the isolated backend must not open its listener or grant CI access without a deployer."
  }
}

run "grant_ci_backend_reader_on_configured_browser_canary" {
  command = plan

  variables {
    browser_writer_canary_members   = ["user:canary@example.org"]
    ci_deploy_service_account_email = "github-deploy@snowman-test.iam.gserviceaccount.com"
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_backend_reader[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiBackendReader" }
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_backend_reader).permissions == toset(["compute.backendServices.get"]) &&
      one(google_compute_backend_service_iam_member.browser_canary_ci).project == var.project_id &&
      one(google_compute_backend_service_iam_member.browser_canary_ci).name == one(google_compute_backend_service.browser_canary).name &&
      one(google_compute_backend_service_iam_member.browser_canary_ci).name == "snowman-browser-canary" &&
      one(google_compute_backend_service_iam_member.browser_canary_ci).role == one(google_project_iam_custom_role.ci_backend_reader).name &&
      one(google_compute_backend_service_iam_member.browser_canary_ci).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "Grant the CI deployer only backendServices.get on the configured canary backend, even with its listener closed."
  }
}

run "open_only_isolated_browser_listener_during_cutover" {
  command = plan

  variables {
    browser_writer_canary_enabled             = true
    browser_writer_canary_members             = ["user:canary@example.org"]
    browser_writer_canary_iap_audience        = "/projects/123456789012/global/backendServices/12345"
    cutover_api_read_only                     = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    maintenance_mode                          = false
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
  }

  override_resource {
    target          = google_compute_backend_service.browser_canary[0]
    override_during = plan
    values          = { generated_id = 12345, id = "isolated-browser-backend" }
  }

  assert {
    condition = (
      output.browser_writer_canary_endpoint.iap_audience == var.browser_writer_canary_iap_audience &&
      one([for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.value if env.name == "IAP_AUDIENCE"]) == join(",", [var.iap_audience, var.browser_writer_canary_iap_audience]) &&
      length(google_compute_global_forwarding_rule.browser_canary) == 1 &&
      one(google_compute_url_map.browser_canary).default_service == "isolated-browser-backend" &&
      google_compute_url_map.app.default_service != "isolated-browser-backend" &&
      alltrue([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service != "isolated-browser-backend"]) &&
      one(google_compute_backend_service.browser_canary).iap[0].enabled &&
      toset(keys(google_iap_web_backend_service_iam_member.browser_canary)) == var.browser_writer_canary_members &&
      google_iap_web_backend_service_iam_member.browser_canary["user:canary@example.org"].web_backend_service == "snowman-browser-canary" &&
      one([for rule in google_compute_security_policy.app["app"].rule : rule.action if rule.priority == 10]) == "deny(502)" &&
      one([for rule in google_compute_security_policy.app["browser-canary"].rule :
        one(one(rule.match).expr).expression if rule.priority == 0
      ]) == "!has(request.headers['host']) || request.headers['host'].lower() != \"snowman.example.org\""
    )
    error_message = "Only the separate IAP listener may accept canary writes; the public priority-10 deny must remain."
  }
}

run "keep_public_and_predns_fenced_during_browser_recutover" {
  command = plan

  variables {
    browser_writer_canary_enabled             = true
    browser_writer_canary_members             = ["user:canary@example.org"]
    browser_writer_canary_iap_audience        = "/projects/123456789012/global/backendServices/12345"
    return_api_read_only                      = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    maintenance_mode                          = false
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
    predns_hostname                           = "predns.snowman.example.org"
    predns_iap_access_members                 = ["user:predns@example.org"]
    predns_iap_audience                       = "/projects/123456789012/global/backendServices/54321"
  }

  override_resource {
    target          = google_compute_backend_service.browser_canary[0]
    override_during = plan
    values          = { generated_id = 12345 }
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 54321 }
  }

  assert {
    condition = (
      length(google_compute_global_forwarding_rule.browser_canary) == 1 &&
      alltrue([for key in ["app", "predns"] :
        one([for rule in google_compute_security_policy.app[key].rule : rule.action if rule.priority == 10]) == "deny(502)"
      ]) &&
      toset(keys(google_iap_web_backend_service_iam_member.browser_canary)) == var.browser_writer_canary_members &&
      toset(keys(google_iap_web_backend_service_iam_member.predns)) == var.predns_iap_access_members
    )
    error_message = "Re-cutover must preserve both return denies and keep the pre-DNS and browser IAP allowlists separate."
  }
}

run "reject_open_browser_canary_without_write_fence" {
  command = plan

  variables {
    browser_writer_canary_enabled             = true
    browser_writer_canary_members             = ["user:canary@example.org"]
    browser_writer_canary_iap_audience        = "/projects/123456789012/global/backendServices/12345"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    maintenance_mode                          = false
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
  }

  expect_failures = [var.browser_writer_canary_enabled]
}

run "reject_retired_production_without_paging_channels" {
  command = plan

  variables {
    deployment_environment  = "production"
    rollback_window_open    = false
    reverse_replica_retired = true
    maintenance_mode        = false
    quartz_enabled          = true
    api_rate_limit          = { count = 1200, interval_sec = 60 }
    notification_channels   = []
  }

  expect_failures = [var.project_id]
}

run "allow_retired_production_with_paging_channels" {
  command = plan

  variables {
    deployment_environment  = "production"
    rollback_window_open    = false
    reverse_replica_retired = true
    maintenance_mode        = false
    quartz_enabled          = true
    api_rate_limit          = { count = 1200, interval_sec = 60 }
    notification_channels   = ["projects/snowman-test/notificationChannels/123"]
  }

  assert {
    condition = (
      toset(google_monitoring_alert_policy.health_uptime.notification_channels) == toset(var.notification_channels) &&
      toset(google_monitoring_alert_policy.app_backend_5xx.notification_channels) == toset(var.notification_channels)
    )
    error_message = "Both production alerts must keep paging after reverse replica retirement."
  }
}

run "reject_cutover_attestation_without_api_throttle" {
  command = plan

  variables {
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_cutover_write_fence_without_api_throttle" {
  command = plan

  variables {
    cutover_api_read_only = true
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_return_write_fence_without_api_throttle" {
  command = plan

  variables {
    return_api_read_only = true
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_forced_failback_fence_without_api_throttle" {
  command = plan

  variables {
    forced_failback_fence = true
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_planned_failback_fence_without_api_throttle" {
  command = plan

  variables {
    cloud_sql_failback_fence = true
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_invalid_api_throttle_count" {
  command = plan

  variables {
    api_rate_limit = { count = 1.5, interval_sec = 60 }
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_invalid_api_throttle_interval" {
  command = plan

  variables {
    api_rate_limit = { count = 1200, interval_sec = 11 }
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_production_retirement_without_api_throttle" {
  command = plan

  variables {
    deployment_environment  = "production"
    rollback_window_open    = false
    reverse_replica_retired = true
    maintenance_mode        = false
    quartz_enabled          = true
    notification_channels   = ["projects/snowman-test/notificationChannels/123"]
  }

  expect_failures = [var.api_rate_limit]
}

run "enable_cloud_run_after_reverse_replica_retirement" {
  command = plan

  variables {
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    pitr_cloud_run_only                       = false
    maintenance_mode                          = false
    quartz_enabled                            = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_paging_enabled        = true
    manage_app_iap_settings                   = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/123"]
  }

  assert {
    condition = tomap({
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.name => env.value
      if contains(["QUARTZ_ENABLED", "MAINTENANCE_MODE"], env.name)
    }) == tomap({ QUARTZ_ENABLED = "true", MAINTENANCE_MODE = "false" }) && length(google_sql_user.reverse_replication) == 0
    error_message = "A retired replica permits normal API and Quartz operation without a reverse-replication account or verified live channel."
  }

  assert {
    condition = (
      google_monitoring_slo.availability.goal == 0.995 &&
      google_monitoring_slo.latency.goal == 0.95 &&
      google_monitoring_alert_policy.health_uptime.enabled &&
      one(google_monitoring_uptime_check_config.health.http_check).path == "/health" &&
      google_monitoring_alert_policy.app_backend_5xx.enabled &&
      google_monitoring_alert_policy.latency.enabled &&
      length(google_monitoring_alert_policy.slo_burn) == 4 &&
      alltrue([for policy in google_monitoring_alert_policy.slo_burn : policy.enabled]) &&
      toset(keys(google_monitoring_alert_policy.iap_probe)) == toset(["read"]) &&
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      toset(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == toset(var.notification_channels) &&
      toset(keys(google_monitoring_uptime_check_config.iap_probe)) == toset(["read"]) &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info" &&
      length(google_compute_backend_service.dc_verification) == 0 &&
      length(google_monitoring_alert_policy.dc_api_backend_5xx) == 0 &&
      length(output.maintenance_snooze_policy_names) == 6
    )
    error_message = "Retirement must preserve Cloud Run SLOs, normal paging, and the maintenance snooze list without DC verification or DC paging resources."
  }
}

run "reject_reverse_replica_retirement_with_cloud_run_only_pitr" {
  command = plan

  variables {
    rollback_window_open    = false
    reverse_replica_retired = true
    pitr_cloud_run_only     = true
    maintenance_mode        = false
    quartz_enabled          = true
  }

  expect_failures = [var.pitr_cloud_run_only]
}

run "reject_reverse_replica_retirement_during_rollback_window" {
  command = plan

  variables {
    reverse_replica_retired = true
  }

  expect_failures = [var.reverse_replica_retired]
}

run "reject_reverse_replica_retirement_with_replication_account" {
  command = plan

  variables {
    rollback_window_open     = false
    reverse_replica_retired  = true
    reverse_replication_host = "10.80.0.15"
  }

  expect_failures = [var.reverse_replica_retired]
}

run "reject_reverse_replica_retirement_with_failback_fence" {
  command = plan

  variables {
    api_rate_limit          = { count = 1200, interval_sec = 60 }
    rollback_window_open    = false
    reverse_replica_retired = true
    forced_failback_fence   = true
  }

  expect_failures = [var.reverse_replica_retired]
}

run "reject_cloud_sql_failback_fence_after_reverse_replica_retirement" {
  command = plan

  variables {
    rollback_window_open     = false
    reverse_replica_retired  = true
    cloud_sql_failback_fence = true
    api_rate_limit           = { count = 1200, interval_sec = 60 }
  }

  expect_failures = [var.cloud_sql_failback_fence]
}

run "reject_reverse_replica_retirement_with_cutover_fence" {
  command = plan

  variables {
    api_rate_limit          = { count = 1200, interval_sec = 60 }
    rollback_window_open    = false
    reverse_replica_retired = true
    cutover_api_read_only   = true
  }

  expect_failures = [var.reverse_replica_retired]
}

run "post_retirement_pitr_keeps_health_public_and_fences_api_writes" {
  command = plan

  variables {
    api_rate_limit          = { count = 1200, interval_sec = 60 }
    rollback_window_open    = false
    reverse_replica_retired = true
    return_api_read_only    = true
  }

  assert {
    condition = (
      length(google_cloud_run_v2_service_iam_member.public) == 1 &&
      google_cloud_run_v2_service.app.default_uri_disabled &&
      length(google_sql_user.reverse_replication) == 0 &&
      length(google_project_iam_member.cloud_sql) == 4 &&
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([10])
    )
    error_message = "PITR after retirement must keep Cloud Run health public through the load balancer, retain workload grants, and fence writes without DC or tag access."
  }
}

run "plan_post_retirement_pitr_fence_before_probe_attestation" {
  command = plan

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    return_api_read_only                      = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  assert {
    condition     = toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([10])
    error_message = "An unattested probe must not prevent the post-retirement PITR write deny."
  }
}

run "deploy_probe_before_post_retirement_pitr" {
  command   = apply
  state_key = "retired_pitr_probe"

  plan_options {
    target = [google_cloudfunctions2_function.iap_probe["read"]]
  }

  override_resource {
    target = google_service_account.iap_probe_build["read"]
    values = { member = "serviceAccount:snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com" }
  }

  override_data {
    target = data.archive_file.iap_probe["read"]
    values = {
      output_md5    = "d41d8cd98f00b204e9800998ecf8427e"
      output_sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
  }

  override_resource {
    target = google_storage_bucket_object.iap_probe["read"]
    values = { md5hash = "1B2M2Y8AsgTpgAmY7PhCfg==" }
  }

  override_resource {
    target = google_cloudfunctions2_function.iap_probe["read"]
    values = { id = "projects/snowman-test/locations/us-central1/functions/snowman-iap-probe" }
  }

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_bootstrap             = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }
}

run "plan_post_retirement_pitr_during_first_probe_bootstrap" {
  command   = plan
  state_key = "retired_pitr_probe"

  plan_options {
    target = [google_compute_security_policy.app, google_cloudfunctions2_function.iap_probe["read"]]
  }

  override_data {
    target = data.archive_file.iap_probe["read"]
    values = {
      output_md5    = "d41d8cd98f00b204e9800998ecf8427e"
      output_sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
  }

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    return_api_read_only                      = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_bootstrap             = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  assert {
    condition = (
      toset([for rule in google_compute_security_policy.app["app"].rule : rule.priority if rule.action == "deny(502)"]) == toset([10]) &&
      google_cloudfunctions2_function.iap_probe["read"].id == "projects/snowman-test/locations/us-central1/functions/snowman-iap-probe"
    )
    error_message = "Post-retirement PITR must permit the write deny without replacing the deployed first probe."
  }
}

run "reject_post_retirement_pitr_deny_lift_without_probe_attestation" {
  command   = plan
  state_key = "retired_pitr_probe"

  override_data {
    target = data.archive_file.iap_probe["read"]
    values = {
      output_md5    = "d41d8cd98f00b204e9800998ecf8427e"
      output_sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
  }

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    return_api_read_only                      = false
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_paging_enabled        = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  expect_failures = [var.iap_synthetic_probe_dns_handoff_verified]
}

run "plan_post_retirement_pitr_deny_lift_after_probe_attestation" {
  command   = plan
  state_key = "retired_pitr_probe"

  override_data {
    target = data.archive_file.iap_probe["read"]
    values = {
      output_md5    = "d41d8cd98f00b204e9800998ecf8427e"
      output_sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    }
  }

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    return_api_read_only                      = false
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = true
    iap_synthetic_probe_paging_enabled        = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  assert {
    condition = (
      !contains([for rule in google_compute_security_policy.app["app"].rule : rule.priority], 10) &&
      toset(google_monitoring_alert_policy.iap_probe["read"].notification_channels) == toset(var.notification_channels)
    )
    error_message = "After a passing probe is attested, the deny can lift with probe paging attached."
  }
}

run "reject_muted_attested_probe_during_post_retirement_pitr" {
  command = plan

  variables {
    deployment_environment                    = "production"
    rollback_window_open                      = false
    reverse_replica_retired                   = true
    return_api_read_only                      = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_synthetic_probe_dns_handoff_verified  = true
    notification_channels                     = ["projects/snowman-test/notificationChannels/12345"]
  }

  expect_failures = [var.iap_synthetic_probe_paging_enabled]
}

run "reject_verifier_target_when_tag_access_returns_to_prepared" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "prepared"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
    return_verification_target = {
      tag_url           = "https://return-check---snowman-example-uc.a.run.app"
      service_url       = "https://snowman-example-uc.a.run.app"
      expected_revision = "snowman-00001-example"
      invoker_member    = "user:migration-operator@example.org"
    }
  }

  expect_failures = [var.return_verification_target]
}

run "deduplicate_return_verifier_operator_and_ci_grants" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "private"
    ci_deploy_service_account_email           = "github-deploy@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
    return_verification_target = {
      tag_url           = "https://return-check---snowman-example-uc.a.run.app"
      service_url       = "https://snowman-example-uc.a.run.app"
      expected_revision = "snowman-00001-example"
      invoker_member    = "serviceAccount:github-deploy@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_data {
    target          = data.google_cloud_run_v2_service_iam_policy.return_tag_access[0]
    override_during = plan
    values = {
      policy_data = <<-JSON
        {"bindings":[
          {"role":"roles/run.invoker","members":["serviceAccount:service-123456789012@gcp-sa-iap.iam.gserviceaccount.com","serviceAccount:snowman-return-verifier@snowman-test.iam.gserviceaccount.com"]},
          {"role":"projects/snowman-test/roles/snowmanCiAppDeployer","members":["serviceAccount:github-deploy@snowman-test.iam.gserviceaccount.com"]}
        ]}
      JSON
    }
  }

  assert {
    condition = (
      length(google_cloud_run_v2_job_iam_member.return_verification) == 0 &&
      one(google_cloud_run_v2_job_iam_member.ci_return_verification).member == var.return_verification_target.invoker_member
    )
    error_message = "When CI is also the designated operator, only the CI resource may manage the job grant."
  }
}

run "reject_private_return_tag_while_live_public_invoker_exists" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "private"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_data {
    target          = data.google_cloud_run_v2_service_iam_policy.return_tag_access[0]
    override_during = plan
    values          = { policy_data = "{\"bindings\":[{\"role\":\"roles/run.invoker\",\"members\":[\"allUsers\"]}]}" }
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "reject_private_return_tag_with_unapproved_service_invoker" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "private"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_data {
    target          = data.google_cloud_run_v2_service_iam_policy.return_tag_access[0]
    override_during = plan
    values          = { policy_data = "{\"bindings\":[{\"role\":\"roles/run.invoker\",\"members\":[\"user:other@example.org\"]}]}" }
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "reject_return_verifier_in_main_iap" {
  command = plan

  variables {
    iap_access_members = ["serviceAccount:snowman-return-verifier@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.iap_access_members]
}

run "reject_return_verifier_in_predns_iap" {
  command = plan

  variables {
    predns_hostname           = "preflight.snowman.example.org"
    predns_iap_access_members = ["serviceAccount:snowman-return-verifier@snowman-test.iam.gserviceaccount.com"]
    predns_iap_audience       = "/projects/123456789012/global/backendServices/987654325"
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 987654325 }
  }

  expect_failures = [var.predns_iap_access_members]
}

run "reject_return_verifier_in_dc_verification_operators" {
  command = plan

  variables {
    dc_verification_iap_members = ["serviceAccount:snowman-return-verifier@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.dc_verification_iap_members]
}

run "reject_return_verifier_in_ci_deployer" {
  command = plan

  variables {
    ci_deploy_service_account_email = "snowman-return-verifier@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.ci_deploy_service_account_email]
}

run "reject_return_verifier_as_iap_admin" {
  command = plan

  variables {
    return_verification_image = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    iap_admin_subjects        = ["accounts.google.com:123456789012345678901"]
  }

  override_resource {
    target          = google_service_account.return_verification[0]
    override_during = plan
    values          = { unique_id = "123456789012345678901" }
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "verify_return_revision_while_blocking_api_writes" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_verification_image                 = "us-central1-docker.pkg.dev/snowman-test/snowman/verifier@sha256:${strrev(format("%064d", 3))}"
    return_tag_access                         = "private"
    return_api_read_only                      = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    ci_deploy_service_account_email           = "github-deploy@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
    return_verification_target = {
      tag_url           = "https://return-check---snowman-example-uc.a.run.app"
      service_url       = "https://snowman-example-uc.a.run.app"
      expected_revision = "snowman-00001-example"
      invoker_member    = "user:migration-operator@example.org"
    }
  }

  override_resource {
    target          = google_service_account.return_verification[0]
    override_during = plan
    values = {
      email  = "snowman-return-verifier@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-return-verifier@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_return_verification[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiReturnVerification" }
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_return_security_policy_reader[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiReturnSecurityPolicyReader" }
  }

  assert {
    condition = (
      !google_cloud_run_v2_service.app.default_uri_disabled &&
      google_cloud_run_v2_service.app.ingress == "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER" &&
      !google_cloud_run_v2_service.app.invoker_iam_disabled &&
      length(google_cloud_run_v2_service_iam_member.public) == 0 &&
      one(google_cloud_run_v2_service_iam_member.return_verification).role == "roles/run.invoker" &&
      one(google_cloud_run_v2_service_iam_member.return_verification).name == google_cloud_run_v2_service.app.name &&
      one(google_cloud_run_v2_service_iam_member.return_verification).member == one(google_service_account.return_verification).member
    )
    error_message = "Tag access must still require internal ingress and authenticated invocation."
  }

  assert {
    condition = (
      one(google_cloud_run_v2_job_iam_member.return_verification).role == one(google_project_iam_custom_role.ci_return_verification).name &&
      one(google_cloud_run_v2_job_iam_member.return_verification).name == one(google_cloud_run_v2_job.return_verification).name &&
      one(google_cloud_run_v2_job_iam_member.return_verification).member == var.return_verification_target.invoker_member
    )
    error_message = "Grant the designated operator the same job-scoped execution and execution-read permissions as CI, without overrides."
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_return_verification).permissions == toset([
        "run.jobs.get", "run.jobs.run", "run.executions.get", "run.executions.list"
      ]) &&
      one(google_cloud_run_v2_job_iam_member.ci_return_verification).project == var.project_id &&
      one(google_cloud_run_v2_job_iam_member.ci_return_verification).location == var.region &&
      one(google_cloud_run_v2_job_iam_member.ci_return_verification).name == one(google_cloud_run_v2_job.return_verification).name &&
      one(google_cloud_run_v2_job_iam_member.ci_return_verification).role == one(google_project_iam_custom_role.ci_return_verification).name &&
      one(google_cloud_run_v2_job_iam_member.ci_return_verification).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "CI may execute only the verifier job without overrides and read its executions."
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_return_security_policy_reader).permissions == toset(["compute.securityPolicies.get"]) &&
      one(google_project_iam_member.ci_return_security_policy_reader).project == var.project_id &&
      one(google_project_iam_member.ci_return_security_policy_reader).role == one(google_project_iam_custom_role.ci_return_security_policy_reader).name &&
      one(google_project_iam_member.ci_return_security_policy_reader).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "CI may get the Cloud Armor policy during return, but not list or modify policies."
  }

  assert {
    condition = (
      one(google_cloud_run_v2_job.return_verification).template[0].template[0].vpc_access[0].egress == "ALL_TRAFFIC" &&
      one(google_cloud_run_v2_job.return_verification).template[0].template[0].vpc_access[0].network_interfaces[0].network == google_compute_network.snowman.name &&
      one(google_cloud_run_v2_job.return_verification).template[0].template[0].vpc_access[0].network_interfaces[0].subnetwork == google_compute_subnetwork.run["app"].name &&
      google_compute_subnetwork.run["app"].private_ip_google_access &&
      one(google_cloud_run_v2_job.return_verification).template[0].template[0].service_account == one(google_service_account.return_verification).email &&
      one(google_cloud_run_v2_job.return_verification).template[0].template[0].containers[0].image == var.return_verification_image &&
      !one(google_cloud_run_v2_job.return_verification).deletion_protection &&
      one(google_cloud_run_v2_job.return_verification).template[0].template[0].containers[0].args[1] == file("${path.module}/verify-return-revision.py")
    )
    error_message = "The verifier must execute its probe in the app subnet through Direct VPC egress."
  }

  assert {
    condition = tomap({
      for env in one(google_cloud_run_v2_job.return_verification).template[0].template[0].containers[0].env : env.name => env.value
      }) == tomap({
      TAG_URL           = var.return_verification_target.tag_url
      SERVICE_URL       = var.return_verification_target.service_url
      EXPECTED_REVISION = var.return_verification_target.expected_revision
    })
    error_message = "Store all verifier inputs on the job so execution does not require overrides."
  }

  assert {
    condition = (
      length([
        for rule in google_compute_security_policy.app["app"].rule : rule
        if rule.priority == 10 && rule.action == "deny(502)" &&
        try(one(one(rule.match).expr).expression == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')", false)
      ]) == 1 &&
      alltrue([for rule in google_compute_security_policy.app["health"].rule : rule.priority != 10])
    )
    error_message = "The return fence must deny writes and the legacy project-delete path on the Cloud Run API, not health."
  }
}

run "reject_mysql_84_with_dc_failback_configured" {
  command = plan

  variables {
    cloud_sql_database_version = "MYSQL_8_4"
    rollback_window_open       = false
    dc_failback = {
      ip_address = "10.80.2.25"
      port       = 8090
      zone       = "us-central1-a"
    }
  }

  expect_failures = [var.cloud_sql_database_version]
}

run "reject_mysql_84_with_reverse_replication_configured" {
  command = plan

  variables {
    cloud_sql_database_version = "MYSQL_8_4"
    rollback_window_open       = false
    reverse_replication_host   = "10.80.0.15"
  }

  expect_failures = [var.cloud_sql_database_version]
}

run "allow_mysql_84_after_rollback_cleanup" {
  command = plan

  variables {
    cloud_sql_database_version = "MYSQL_8_4"
    rollback_window_open       = false
  }

  assert {
    condition     = google_sql_database_instance.snowman.database_version == "MYSQL_8_4"
    error_message = "Cloud SQL must accept MySQL 8.4 LTS only after the rollback window is closed and failback and reverse replication are removed."
  }
}

run "do_not_rely_on_authorized_networks_for_private_rfc1918_replica" {
  command = plan

  variables {
    require_cloud_sql_connector = false
    reverse_replication_host    = "10.80.0.15"
    reverse_replication_grants_verified = {
      host             = "10.80.0.15"
      password_version = 1
    }
  }

  assert {
    condition     = length(google_sql_database_instance.snowman.settings[0].ip_configuration[0].authorized_networks) == 0
    error_message = "Cloud SQL does not use authorized networks to restrict private RFC 1918 clients."
  }
}

run "reject_cloud_sql_connector_opt_out_without_replica" {
  command = plan

  variables {
    require_cloud_sql_connector = false
  }

  expect_failures = [var.require_cloud_sql_connector]
}

run "reject_cloud_sql_connector_opt_out_without_verified_grants" {
  command = plan

  variables {
    require_cloud_sql_connector = false
    reverse_replication_host    = "10.80.0.15"
  }

  expect_failures = [var.require_cloud_sql_connector]
}

run "reject_cloud_sql_connector_opt_out_with_stale_grant_verification" {
  command = plan

  variables {
    require_cloud_sql_connector          = false
    reverse_replication_host             = "10.80.0.15"
    reverse_replication_password_version = 2
    reverse_replication_grants_verified = {
      host             = "10.80.0.15"
      password_version = 1
    }
  }

  expect_failures = [var.require_cloud_sql_connector]
}

run "empty_dms_destination" {
  command = plan

  variables {
    ci_deploy_service_account_email = "github-deploy@snowman-test.iam.gserviceaccount.com"
    register_iam_db_users           = false
    reverse_replication_host        = "10.80.0.15"
  }

  assert {
    condition = (
      length(google_cloud_run_v2_job.liquibase) == 0 &&
      length(google_cloud_run_v2_job.liquibase_status) == 0 &&
      length(google_cloud_run_v2_job_iam_member.liquibase_ci_execution_reader) == 0 &&
      length(google_service_account.liquibase_executor) == 0 &&
      length(google_project_iam_custom_role.liquibase_executor) == 0 &&
      length(google_cloud_run_v2_job_iam_member.liquibase_executor) == 0 &&
      length(google_service_account_iam_member.liquibase_executor_impersonator) == 0 &&
      length(google_logging_metric.liquibase_job_changes) == 0 &&
      length(google_monitoring_alert_policy.liquibase_job_changes) == 0 &&
      length(google_cloud_run_v2_job_iam_member.liquibase_status_operator) == 0 &&
      length(google_logging_log_view.liquibase_status) == 0 &&
      length(google_project_iam_member.liquibase_status_operator_logs) == 0 &&
      output.liquibase_job == null
    )
    error_message = "Before migration the default configuration must not even provision the Liquibase job."
  }

  assert {
    condition     = length(google_sql_user.runtime) == 0
    error_message = "A fresh DMS destination must not register either IAM database user."
  }

  assert {
    condition = (
      length(google_sql_user.reverse_replication) == 0 &&
      length(google_secret_manager_secret.reverse_replication) == 0 &&
      length(google_secret_manager_secret_version.reverse_replication) == 0
    )
    error_message = "A fresh DMS destination must not provision a reverse-replication user or password."
  }

  assert {
    condition = (
      length(google_cloud_run_v2_job_iam_member.liquibase_executor_update) == 0 &&
      length(google_service_account_iam_member.liquibase_executor_runtime) == 0 &&
      length(google_artifact_registry_repository_iam_member.liquibase_executor_reader) == 0
    )
    error_message = "A disabled job must not grant the executor job update, runtime actAs, or repository read access."
  }

  assert {
    condition = (
      length(google_cloud_run_v2_job_iam_member.ci_return_verification) == 0 &&
      length(google_project_iam_member.ci_return_security_policy_reader) == 0
    )
    error_message = "CI must not receive the temporary verifier or Cloud Armor grants outside the return."
  }

  override_resource {
    target          = google_service_account.run["app"]
    override_during = plan
    values = {
      name   = "projects/snowman-test/serviceAccounts/snowman-app@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_app_deployer[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiAppDeployer" }
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_app_deployer).permissions == toset([
        "run.operations.get", "run.revisions.get", "run.services.get", "run.services.update"
      ]) &&
      one(google_cloud_run_v2_service_iam_member.app_ci).project == var.project_id &&
      one(google_cloud_run_v2_service_iam_member.app_ci).location == var.region &&
      one(google_cloud_run_v2_service_iam_member.app_ci).name == google_cloud_run_v2_service.app.name &&
      one(google_cloud_run_v2_service_iam_member.app_ci).role == one(google_project_iam_custom_role.ci_app_deployer).name &&
      one(google_cloud_run_v2_service_iam_member.app_ci).member == "serviceAccount:${var.ci_deploy_service_account_email}" &&
      one(google_service_account_iam_member.app_ci).service_account_id == google_service_account.run["app"].name &&
      one(google_service_account_iam_member.app_ci).role == "roles/iam.serviceAccountUser" &&
      one(google_service_account_iam_member.app_ci).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "Grant the configured deployer access to the app service and its runtime identity even when Liquibase is disabled."
  }

  assert {
    condition = (
      one(google_artifact_registry_repository_iam_member.ci_writer).project == var.project_id &&
      one(google_artifact_registry_repository_iam_member.ci_writer).location == var.region &&
      one(google_artifact_registry_repository_iam_member.ci_writer).repository == google_artifact_registry_repository.snowman.repository_id &&
      one(google_artifact_registry_repository_iam_member.ci_writer).role == "roles/artifactregistry.writer" &&
      one(google_artifact_registry_repository_iam_member.ci_writer).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "Grant the configured deployer write access to the shared image repository even when Liquibase is disabled."
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_backend_reader[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiBackendReader" }
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_backend_reader).project == var.project_id &&
      one(google_project_iam_custom_role.ci_backend_reader).permissions == toset(["compute.backendServices.get"]) &&
      one(google_compute_backend_service_iam_member.app_ci).project == var.project_id &&
      one(google_compute_backend_service_iam_member.app_ci).name == google_compute_backend_service.app.name &&
      one(google_compute_backend_service_iam_member.app_ci).role == one(google_project_iam_custom_role.ci_backend_reader).name &&
      one(google_compute_backend_service_iam_member.app_ci).member == "serviceAccount:${var.ci_deploy_service_account_email}" &&
      length(google_compute_backend_service_iam_member.predns_ci) == 0 &&
      length(google_compute_backend_service_iam_member.browser_canary_ci) == 0
    )
    error_message = "Grant the configured deployer only backendServices.get on the main backend even when Liquibase is disabled."
  }
}

run "grant_ci_access_to_liquibase" {
  command = plan

  variables {
    enable_liquibase_job                         = true
    ci_deploy_service_account_email              = "github-deploy@snowman-test.iam.gserviceaccount.com"
    ci_liquibase_publisher_service_account_email = "github-liquibase@snowman-test.iam.gserviceaccount.com"
    liquibase_terraform_deployer_email           = "terraform@example.com"
    liquibase_status_operator_member             = "user:operator@example.com"
    liquibase_status_log_bucket_location         = "us"
    notification_channels                        = ["projects/snowman-test/notificationChannels/123"]
  }

  override_resource {
    target          = google_logging_log_view.liquibase_status[0]
    override_during = plan
    values          = { id = "projects/snowman-test/locations/us/buckets/_Default/views/snowman-liquibase-status" }
  }

  override_resource {
    target          = google_service_account.liquibase_executor[0]
    override_during = plan
    values          = { member = "serviceAccount:snowman-liquibase-executor@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target          = google_sql_database_instance.snowman
    override_during = plan
    values          = { connection_name = "snowman-test:us-central1:snowman-mysql" }
  }

  override_resource {
    target          = google_service_account.run["app"]
    override_during = plan
    values = {
      name   = "projects/snowman-test/serviceAccounts/snowman-app@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_service_account.run["liquibase"]
    override_during = plan
    values = {
      name   = "projects/snowman-test/serviceAccounts/snowman-liquibase@snowman-test.iam.gserviceaccount.com"
      email  = "snowman-liquibase@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_project_iam_custom_role.liquibase_status_operator[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanLiquibaseStatusOperator" }
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_liquibase_execution_reader[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiLiquibaseExecutionReader" }
  }

  assert {
    condition = (
      one(google_cloud_run_v2_job.liquibase).template[0].template[0].containers[0].command == tolist(["/liquibase/docker-entrypoint.sh"]) &&
      one(google_cloud_run_v2_job.liquibase).template[0].template[0].containers[0].args == tolist(["update"]) &&
      one(google_cloud_run_v2_job.liquibase_status).name == "snowman-liquibase-status" &&
      one(google_cloud_run_v2_job.liquibase_status).template[0].template[0].containers[0].command == tolist(["/liquibase/docker-entrypoint.sh"]) &&
      one(google_cloud_run_v2_job.liquibase_status).template[0].template[0].containers[0].args == tolist(["status", "--verbose"]) &&
      one(google_cloud_run_v2_job.liquibase_status).template[0].template[0].containers[0].image == var.liquibase_image &&
      { for e in one(google_cloud_run_v2_job.liquibase_status).template[0].template[0].containers[0].env : e.name => e.value } ==
      { for e in one(google_cloud_run_v2_job.liquibase).template[0].template[0].containers[0].env : e.name => e.value } &&
      one(google_cloud_run_v2_job.liquibase_status).template[0].template[0].service_account == one(google_cloud_run_v2_job.liquibase).template[0].template[0].service_account
    )
    error_message = "Liquibase jobs must share their database configuration and run only their respective fixed commands."
  }

  assert {
    condition = var.enable_liquibase_job && one([
      for jobs in [split("resource \"google_cloud_run_v2_job\" ", file("run.tf"))] : (
        {
          for job in jobs : split("\"", job)[1] => flatten(regexall("(?m)^[ \\t]+ignore_changes[ \\t]*=[ \\t]*(.*)$", job))
          if startswith(job, "\"liquibase\"") || startswith(job, "\"liquibase_status\"")
          } == {
          liquibase        = ["[template[0].template[0].containers[0].image]"]
          liquibase_status = []
        }
      )
    ])
    error_message = "The update job must ignore only image drift, and the status job must ignore nothing."
  }

  assert {
    condition = (
      strcontains(one(google_logging_metric.liquibase_job_changes).filter, "log_id(\"cloudaudit.googleapis.com/activity\")") &&
      strcontains(one(google_logging_metric.liquibase_job_changes).filter, "resource.labels.job_name = (\"snowman-liquibase\" OR \"snowman-liquibase-status\")") &&
      strcontains(one(google_logging_metric.liquibase_job_changes).filter, "(UpdateJob|ReplaceJob)") &&
      strcontains(one(google_logging_metric.liquibase_job_changes).filter, "NOT protoPayload.authenticationInfo.principalEmail = \"terraform@example.com\"") &&
      !strcontains(one(google_logging_metric.liquibase_job_changes).filter, var.ci_deploy_service_account_email) &&
      one(google_monitoring_alert_policy.liquibase_job_changes).enabled &&
      toset(one(google_monitoring_alert_policy.liquibase_job_changes).notification_channels) == toset(var.notification_channels) &&
      one(one(one(google_monitoring_alert_policy.liquibase_job_changes).conditions).condition_threshold).filter == "resource.type = \"cloud_run_job\" AND metric.type = \"logging.googleapis.com/user/${one(google_logging_metric.liquibase_job_changes).name}\""
    )
    error_message = "Alert on updates to either Liquibase job by any writer other than Terraform, including CI, and notify the configured channels."
  }

  assert {
    condition     = length(output.maintenance_snooze_policy_names) == 5
    error_message = "Liquibase job changes must stay outside the maintenance snooze list."
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.liquibase_status_operator).permissions == toset([
        "run.executions.get", "run.executions.list", "run.jobs.get", "run.jobs.run", "run.operations.get"
      ]) &&
      one(google_cloud_run_v2_job_iam_member.liquibase_status_operator).project == var.project_id &&
      one(google_cloud_run_v2_job_iam_member.liquibase_status_operator).location == var.region &&
      one(google_cloud_run_v2_job_iam_member.liquibase_status_operator).name == "snowman-liquibase-status" &&
      one(google_cloud_run_v2_job_iam_member.liquibase_status_operator).role == one(google_project_iam_custom_role.liquibase_status_operator).name &&
      one(google_cloud_run_v2_job_iam_member.liquibase_status_operator).member == var.liquibase_status_operator_member
    )
    error_message = "The operator must receive only execution and monitoring permissions on the status job, without overrides."
  }

  assert {
    condition = (
      one(google_logging_log_view.liquibase_status).bucket == "projects/snowman-test/locations/us/buckets/_Default" &&
      one(google_logging_log_view.liquibase_status).name == "snowman-liquibase-status" &&
      one(google_logging_log_view.liquibase_status).filter == join(" AND ", [
        "SOURCE(\"projects/snowman-test\")",
        "resource.type = \"cloud_run_job\"",
        "resource.labels.location = \"us-central1\"",
        "resource.labels.job_name = \"snowman-liquibase-status\"",
      ]) &&
      one(google_project_iam_member.liquibase_status_operator_logs).project == var.project_id &&
      one(google_project_iam_member.liquibase_status_operator_logs).role == "roles/logging.viewAccessor" &&
      one(google_project_iam_member.liquibase_status_operator_logs).member == var.liquibase_status_operator_member &&
      one(one(google_project_iam_member.liquibase_status_operator_logs).condition).expression == "resource.name == \"projects/snowman-test/locations/us/buckets/_Default/views/snowman-liquibase-status\""
    )
    error_message = "The named operator must have log access only to the view for this project's status job in its Cloud Run region."
  }

  assert {
    condition = (
      one(google_service_account_iam_member.liquibase_executor_runtime).service_account_id == google_service_account.run["liquibase"].name &&
      one(google_service_account_iam_member.liquibase_executor_runtime).role == "roles/iam.serviceAccountUser" &&
      one(google_service_account_iam_member.liquibase_executor_runtime).member == one(google_service_account.liquibase_executor).member &&
      !contains(["serviceAccount:${var.ci_deploy_service_account_email}", "serviceAccount:${var.ci_liquibase_publisher_service_account_email}"], one(google_service_account_iam_member.liquibase_executor_runtime).member) &&
      one(google_service_account_iam_member.app_ci).service_account_id == google_service_account.run["app"].name &&
      one(google_cloud_run_v2_service_iam_member.app_ci).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "Only the executor may act as the Liquibase runtime. CI actAs is limited to the app runtime."
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_liquibase_execution_reader).permissions == toset(["run.executions.get", "run.executions.list"]) &&
      toset([for grant in google_cloud_run_v2_job_iam_member.liquibase_ci_execution_reader : grant.name]) == toset(["snowman-liquibase", "snowman-liquibase-status"]) &&
      alltrue([
        for grant in google_cloud_run_v2_job_iam_member.liquibase_ci_execution_reader :
        grant.project == var.project_id && grant.location == var.region &&
        grant.role == one(google_project_iam_custom_role.ci_liquibase_execution_reader).name &&
        grant.member == "serviceAccount:${var.ci_liquibase_publisher_service_account_email}"
      ])
    )
    error_message = "CI must be able to read executions of only the two Liquibase jobs without changing, canceling, or starting them."
  }

  assert {
    condition = (
      one(google_service_account.liquibase_executor).account_id == "snowman-liquibase-executor" &&
      length(google_service_account_iam_member.liquibase_executor_impersonator) == 0
    )
    error_message = "The Liquibase executor must be separate and have no impersonators by default."
  }
}

run "grant_guarded_liquibase_execution" {
  command = plan

  variables {
    enable_liquibase_job             = true
    liquibase_executor_impersonators = ["user:release-operator@example.com", "serviceAccount:guarded-release@snowman-test.iam.gserviceaccount.com"]
  }

  override_resource {
    target          = google_service_account.liquibase_executor[0]
    override_during = plan
    values = {
      name   = "projects/snowman-test/serviceAccounts/snowman-liquibase-executor@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-liquibase-executor@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_project_iam_custom_role.liquibase_executor[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanLiquibaseExecutor" }
  }

  override_resource {
    target          = google_project_iam_custom_role.liquibase_executor_update[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanLiquibaseExecutorUpdate" }
  }

  assert {
    condition = (
      one(google_artifact_registry_repository_iam_member.liquibase_executor_reader).project == var.project_id &&
      one(google_artifact_registry_repository_iam_member.liquibase_executor_reader).location == var.region &&
      one(google_artifact_registry_repository_iam_member.liquibase_executor_reader).repository == google_artifact_registry_repository.snowman.repository_id &&
      one(google_artifact_registry_repository_iam_member.liquibase_executor_reader).role == "roles/artifactregistry.reader" &&
      one(google_artifact_registry_repository_iam_member.liquibase_executor_reader).member == one(google_service_account.liquibase_executor).member
    )
    error_message = "The executor must have read-only image access on the Snowman repository."
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.liquibase_executor_update).permissions == toset(["run.jobs.update"]) &&
      one(google_cloud_run_v2_job_iam_member.liquibase_executor_update).name == output.liquibase_job &&
      one(google_cloud_run_v2_job_iam_member.liquibase_executor_update).role == one(google_project_iam_custom_role.liquibase_executor_update).name &&
      one(google_cloud_run_v2_job_iam_member.liquibase_executor_update).member == one(google_service_account.liquibase_executor).member
    )
    error_message = "Only the executor receives the update permission, scoped to the update job rather than the status job."
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.liquibase_executor).permissions == toset([
        "run.executions.get", "run.executions.list", "run.jobs.get", "run.jobs.run", "run.operations.get"
      ]) &&
      toset([for grant in google_cloud_run_v2_job_iam_member.liquibase_executor : grant.name]) == toset(["snowman-liquibase", "snowman-liquibase-status"]) &&
      alltrue([
        for grant in google_cloud_run_v2_job_iam_member.liquibase_executor :
        grant.project == var.project_id && grant.location == var.region &&
        grant.role == one(google_project_iam_custom_role.liquibase_executor).name &&
        grant.member == one(google_service_account.liquibase_executor).member
      ])
    )
    error_message = "The executor must receive only guarded execution and read/polling grants on the two Liquibase jobs."
  }

  assert {
    condition = (
      toset([for grant in google_service_account_iam_member.liquibase_executor_impersonator : grant.member]) == var.liquibase_executor_impersonators &&
      alltrue([
        for grant in google_service_account_iam_member.liquibase_executor_impersonator :
        grant.service_account_id == one(google_service_account.liquibase_executor).name && grant.role == "roles/iam.serviceAccountTokenCreator"
      ])
    )
    error_message = "Only the configured members must be allowed to impersonate the executor."
  }
}

run "reject_ci_as_liquibase_executor_impersonator" {
  command = plan

  variables {
    enable_liquibase_job             = true
    ci_deploy_service_account_email  = "github-deploy@snowman-test.iam.gserviceaccount.com"
    liquibase_executor_impersonators = ["serviceAccount:GITHUB-DEPLOY@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.liquibase_executor_impersonators]
}

run "reject_publisher_as_app_deployer" {
  command = plan

  variables {
    ci_deploy_service_account_email              = "github-deploy@snowman-test.iam.gserviceaccount.com"
    ci_liquibase_publisher_service_account_email = "github-deploy@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.ci_liquibase_publisher_service_account_email]
}

run "reject_publisher_as_liquibase_executor_impersonator" {
  command = plan

  variables {
    enable_liquibase_job                         = true
    ci_liquibase_publisher_service_account_email = "github-liquibase@snowman-test.iam.gserviceaccount.com"
    liquibase_executor_impersonators             = ["serviceAccount:github-liquibase@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.liquibase_executor_impersonators]
}

run "reject_ci_controlled_runtime_as_liquibase_executor_impersonator" {
  command = plan

  variables {
    enable_liquibase_job             = true
    liquibase_executor_impersonators = ["serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com"]
  }

  expect_failures = [var.liquibase_executor_impersonators]
}

run "reject_liquibase_executor_as_ci_deployer" {
  command = plan

  variables {
    enable_liquibase_job            = true
    ci_deploy_service_account_email = "snowman-liquibase-executor@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.ci_deploy_service_account_email]
}

run "reject_invalid_ci_deploy_service_account_email" {
  command = plan

  variables {
    ci_deploy_service_account_email = "operator@example.org"
  }

  expect_failures = [var.ci_deploy_service_account_email]
}

run "private_dms_routes" {
  command = plan

  override_resource {
    target          = google_compute_global_address.services
    override_during = plan
    values          = { address = "10.90.0.0" }
  }

  override_resource {
    target          = google_service_networking_connection.private_services
    override_during = plan
    values          = { peering = "servicenetworking-googleapis-com" }
  }

  assert {
    condition = (
      google_compute_network_peering_routes_config.private_services.network == google_compute_network.snowman.name &&
      google_compute_network_peering_routes_config.private_services.peering == google_service_networking_connection.private_services.peering &&
      google_compute_network_peering_routes_config.private_services.export_custom_routes &&
      !google_compute_network_peering_routes_config.private_services.import_custom_routes &&
      !google_compute_network_peering_routes_config.private_services.import_subnet_routes_with_public_ip
    )
    error_message = "Private services access must export custom routes to the Cloud SQL producer without importing custom routes."
  }

  assert {
    condition     = module.ha_vpn.advertised_cidrs == setunion(toset(values(var.subnet_cidrs)), toset(["10.90.0.0/16"]))
    error_message = "The HA VPN Cloud Router must advertise the allocated private services range alongside the workload subnets."
  }
}

run "reject_dc_broker_5_17_7" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "5.17.7"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_5_18_6" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "5.18.6"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_5_18_7" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "5.18.7"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_5_19_0" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "5.19.0"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_6_0_1" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.0.1"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_6_1_5" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.1.5"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_6_1_6" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.1.6"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_6_2_0" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.2.0"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_5_19_10" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "5.19.10"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "accept_dc_broker_5_19_11" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "5.19.11"
    }
  }
}

run "reject_dc_broker_6_2_7" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.2.7"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_6_3_1" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.3.1"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "accept_dc_broker_6_3_2" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.3.2"
    }
  }
}

run "reject_dc_broker_7_0_0" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "7.0.0"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_broker_6_3_2_snapshot" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.80.0.0/24", "10.80.1.0/24", "10.80.2.0/24"]
      broker_version = "6.3.2-SNAPSHOT"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_route_equal_to_app_subnet" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.72.0.0/24"]
      broker_version = "5.19.11"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "reject_dc_route_inside_liquibase_subnet" {
  command = plan

  variables {
    dc_vpn = {
      gateway_ips    = ["192.0.2.10", "192.0.2.11"]
      bgp_cidrs      = ["169.254.10.0/30", "169.254.10.4/30"]
      peer_asn       = 64515
      route_cidrs    = ["10.72.1.128/25"]
      broker_version = "5.19.11"
    }
  }

  expect_failures = [var.dc_vpn]
}

run "bootstrap_vpn_peer_gateway_after_compute_api" {
  command = plan

  plan_options {
    target = [module.ha_vpn.google_compute_external_vpn_gateway.dc]
  }

  assert {
    condition     = google_project_service.foundation["compute.googleapis.com"].service == "compute.googleapis.com"
    error_message = "The standalone external VPN gateway target must include Compute API enablement."
  }
}

run "bootstrap_dms_without_app_inputs" {
  command = plan

  plan_options {
    target = [
      google_compute_subnetwork.run,
      google_compute_network_peering_routes_config.private_services,
      module.ha_vpn,
      google_sql_database_instance.snowman,
      google_service_account.run,
      google_project_iam_member.cloud_sql,
      google_project_iam_audit_config.data_access,
    ]
  }

  variables {
    register_iam_db_users      = false
    app_image                  = null
    iap_audience               = null
    liquibase_image            = null
    broker_secret_versions     = null
    jms_broker_url             = null
    client_system_projects_url = null
    private_services_range = {
      address       = "10.91.0.0"
      prefix_length = 20
    }
  }

  override_resource {
    target          = google_service_networking_connection.private_services
    override_during = plan
    values          = { peering = "servicenetworking-googleapis-com" }
  }

  override_resource {
    target          = google_service_account.run["app"]
    override_during = plan
    values          = { member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target          = google_service_account.run["liquibase"]
    override_during = plan
    values          = { member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com" }
  }

  assert {
    condition = (
      google_sql_database_instance.snowman.name == "snowman-mysql" &&
      !google_sql_database_instance.snowman.settings[0].ip_configuration[0].ipv4_enabled &&
      length(google_compute_subnetwork.run) == 2 &&
      google_compute_network_peering_routes_config.private_services.peering == "servicenetworking-googleapis-com" &&
      google_compute_network_peering_routes_config.private_services.export_custom_routes
    )
    error_message = "The targeted DMS bootstrap must plan private SQL, workload subnets, and PSA route export without app inputs."
  }

  assert {
    condition = output.vpn_tunnel_names == null || output.vpn_advertised_cidrs == null ? false : (
      google_compute_global_address.services.address == "10.91.0.0" &&
      google_compute_global_address.services.prefix_length == 20 &&
      toset(output.vpn_tunnel_names) == toset(["snowman-dc-0", "snowman-dc-1"]) &&
      contains(output.vpn_advertised_cidrs, "10.91.0.0/20")
    )
    error_message = "The targeted DMS bootstrap must reserve the pinned PSA range, include both HA VPN tunnels, and advertise that range from the VPN Cloud Router."
  }

  assert {
    condition = alltrue([
      for service in ["cloudsql.googleapis.com", "secretmanager.googleapis.com"] : try(
        output.data_access_audit_log_types[service] == toset(["ADMIN_READ", "DATA_READ", "DATA_WRITE"]),
        false
      )
    ])
    error_message = "The targeted DMS bootstrap must configure Cloud SQL and Secret Manager data access audit logging."
  }

  assert {
    condition = (
      toset([for account in google_service_account.run : account.account_id]) == toset(["snowman-app", "snowman-liquibase"]) &&
      tomap({ for key, grant in google_project_iam_member.cloud_sql : key => grant.role }) == tomap({
        app_connect       = "roles/cloudsql.client"
        app_login         = "roles/cloudsql.instanceUser"
        liquibase_connect = "roles/cloudsql.client"
        liquibase_login   = "roles/cloudsql.instanceUser"
      }) &&
      tomap({ for key, grant in google_project_iam_member.cloud_sql : key => grant.member }) == tomap({
        app_connect       = google_service_account.run["app"].member
        app_login         = google_service_account.run["app"].member
        liquibase_connect = google_service_account.run["liquibase"].member
        liquibase_login   = google_service_account.run["liquibase"].member
      })
    )
    error_message = "The targeted DMS bootstrap must grant each workload service account both Cloud SQL IAM roles."
  }
}

run "reconcile_dms_backups_without_app_inputs" {
  command = plan

  plan_options {
    target = [
      google_sql_database_instance.snowman,
      google_service_account.run,
      google_project_iam_member.cloud_sql,
      google_sql_user.runtime,
    ]
  }

  variables {
    app_image                  = null
    iap_audience               = null
    liquibase_image            = null
    broker_secret_versions     = null
    jms_broker_url             = null
    client_system_projects_url = null
  }

  override_resource {
    target          = google_service_account.run["app"]
    override_during = plan
    values = {
      email  = "snowman-app@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com"
    }
  }

  override_resource {
    target          = google_service_account.run["liquibase"]
    override_during = plan
    values = {
      email  = "snowman-liquibase@snowman-test.iam.gserviceaccount.com"
      member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com"
    }
  }

  assert {
    condition = (
      tomap({ for workload, user in google_sql_user.runtime : workload => user.name }) == tomap({
        app       = "snowman-app@snowman-test.iam.gserviceaccount.com"
        liquibase = "snowman-liquibase@snowman-test.iam.gserviceaccount.com"
      }) &&
      alltrue([for user in google_sql_user.runtime :
        user.type == "CLOUD_IAM_SERVICE_ACCOUNT" && user.instance == google_sql_database_instance.snowman.name
      ])
    )
    error_message = "The post-promotion plan must register both service accounts as IAM database users on the DMS destination."
  }

  assert {
    condition = (
      google_sql_database_instance.snowman.settings[0].backup_configuration[0].enabled &&
      google_sql_database_instance.snowman.settings[0].backup_configuration[0].binary_log_enabled &&
      google_sql_database_instance.snowman.settings[0].backup_configuration[0].transaction_log_retention_days == 7
    )
    error_message = "The targeted post-DMS plan must enable backups and seven-day PITR without deploying the app."
  }

  assert {
    condition = (
      toset([for account in google_service_account.run : account.account_id]) == toset(["snowman-app", "snowman-liquibase"]) &&
      tomap({ for key, grant in google_project_iam_member.cloud_sql : key => grant.role }) == tomap({
        app_connect       = "roles/cloudsql.client"
        app_login         = "roles/cloudsql.instanceUser"
        liquibase_connect = "roles/cloudsql.client"
        liquibase_login   = "roles/cloudsql.instanceUser"
      }) &&
      tomap({ for key, grant in google_project_iam_member.cloud_sql : key => grant.member }) == tomap({
        app_connect       = google_service_account.run["app"].member
        app_login         = google_service_account.run["app"].member
        liquibase_connect = google_service_account.run["liquibase"].member
        liquibase_login   = google_service_account.run["liquibase"].member
      })
    )
    error_message = "The targeted post-DMS plan must grant each workload service account both Cloud SQL IAM roles."
  }
}

run "pinned_private_services_range" {
  command = plan

  variables {
    private_services_range = {
      address       = "10.91.0.0"
      prefix_length = 20
    }
  }

  assert {
    condition = (
      google_compute_global_address.services.address == "10.91.0.0" &&
      google_compute_global_address.services.prefix_length == 20 &&
      contains(module.ha_vpn.advertised_cidrs, "10.91.0.0/20")
    )
    error_message = "The explicit private services range must be reserved and advertised to the DC."
  }
}

run "deny_cloud_sql_maintenance_through_rollback_window" {
  command = plan

  variables {
    deny_maintenance_period = {
      start_date = "2030-01-01"
      end_date   = "2030-04-01"
      time       = "02:00:00"
    }
  }

  assert {
    condition     = one(google_sql_database_instance.snowman.settings[0].deny_maintenance_period) == var.deny_maintenance_period
    error_message = "Apply the exact UTC maintenance blackout to the Cloud SQL instance."
  }
}

run "reject_cloud_sql_maintenance_blackout_over_90_days" {
  command = plan

  variables {
    deny_maintenance_period = {
      start_date = "2030-01-01"
      end_date   = "2030-04-02"
      time       = "02:00:00"
    }
  }

  expect_failures = [var.deny_maintenance_period]
}

run "import_privately_used_public_service_subnet_routes" {
  command = plan

  variables {
    private_services_range = {
      address       = "11.0.0.0"
      prefix_length = 24
    }
  }

  assert {
    condition = (
      google_compute_network_peering_routes_config.private_services.import_subnet_routes_with_public_ip &&
      !google_compute_network_peering_routes_config.private_services.import_custom_routes
    )
    error_message = "Import privately used public subnet routes from the Cloud SQL producer without importing custom routes."
  }
}

run "reject_unaligned_private_services_range" {
  command = plan

  variables {
    private_services_range = {
      address       = "10.91.0.1"
      prefix_length = 20
    }
  }

  expect_failures = [var.private_services_range]
}

run "reject_private_services_range_overlapping_dc" {
  command = plan

  variables {
    private_services_range = {
      address       = "10.80.0.0"
      prefix_length = 20
    }
  }

  expect_failures = [var.private_services_range]
}

run "accept_minimum_workload_subnets" {
  command = plan

  variables {
    subnet_cidrs = {
      app       = "10.72.2.0/26"
      liquibase = "10.72.2.64/26"
    }
  }

  assert {
    condition = (
      google_compute_subnetwork.run["app"].ip_cidr_range == var.subnet_cidrs.app &&
      google_compute_subnetwork.run["liquibase"].ip_cidr_range == var.subnet_cidrs.liquibase
    )
    error_message = "Both workload subnets must accept and use the configured /26 CIDRs."
  }
}

run "reject_undersized_workload_subnet" {
  command = plan

  variables {
    subnet_cidrs = {
      app       = "10.72.0.0/26"
      liquibase = "10.72.1.0/27"
    }
  }

  expect_failures = [var.subnet_cidrs]
}

run "accept_supported_non_rfc1918_workload_subnets" {
  command = plan

  variables {
    subnet_cidrs = {
      app       = "100.64.0.0/26"
      liquibase = "240.0.0.0/26"
    }
  }
}

run "reject_unsupported_workload_subnet" {
  command = plan

  variables {
    subnet_cidrs = {
      app       = "8.8.8.0/24"
      liquibase = "10.72.1.0/26"
    }
  }

  expect_failures = [var.subnet_cidrs]
}

run "reject_workload_subnet_spanning_unsupported_addresses" {
  command = plan

  variables {
    subnet_cidrs = {
      app       = "100.64.0.0/9"
      liquibase = "10.72.1.0/26"
    }
  }

  expect_failures = [var.subnet_cidrs]
}

run "reject_private_services_range_overlapping_workload_subnets" {
  command = plan

  variables {
    private_services_range = {
      address       = "10.72.0.0"
      prefix_length = 20
    }
  }

  expect_failures = [var.private_services_range]
}

run "monitoring_only_health_route" {
  command = plan

  override_resource {
    target          = google_compute_security_policy.app["health"]
    override_during = plan
    values = {
      id = "projects/snowman-test/global/securityPolicies/snowman-health"
    }
  }

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values = {
      id           = "projects/snowman-test/global/backendServices/snowman"
      generated_id = 987654321
    }
  }

  override_resource {
    target          = google_compute_backend_service.health
    override_during = plan
    values = {
      id = "projects/snowman-test/global/backendServices/snowman-health"
    }
  }

  assert {
    condition = (
      google_compute_backend_service.app.iap[0].enabled &&
      length(google_compute_backend_service.dc_health) == 0 &&
      !google_compute_backend_service.health.iap[0].enabled &&
      google_compute_url_map.app.default_service == google_compute_backend_service.app.id &&
      one(google_compute_url_map.app.path_matcher).default_service == google_compute_backend_service.app.id &&
      one(one(google_compute_url_map.app.path_matcher).path_rule).service == google_compute_backend_service.health.id &&
      one(one(one(google_compute_url_map.app.path_matcher).path_rule).paths) == "/health" &&
      one(one(google_compute_url_map.app.host_rule).hosts) == var.domain
    )
    error_message = "Only the configured hostname's exact /health path may bypass IAP."
  }

  assert {
    condition = (
      google_compute_backend_service.health.security_policy == google_compute_security_policy.app["health"].id &&
      alltrue([for rule in google_compute_security_policy.app["app"].rule : rule.action != "throttle"]) &&
      length([
        for rule in google_compute_security_policy.app["health"].rule : rule
        if rule.priority == 1011 && rule.action == "deny(403)" &&
        try(one(one(rule.match).expr).expression == "!(request.path == '/health' && (request.method == 'GET' || request.method == 'HEAD'))", false)
      ]) == 1 &&
      length([
        for rule in google_compute_security_policy.app["health"].rule : rule
        if rule.priority == 2147483647 &&
        rule.action == "deny(403)" &&
        try(one(rule.match).versioned_expr == "SRC_IPS_V1" && toset(one(one(rule.match).config).src_ip_ranges) == toset(["*"]), false)
      ]) == 1 &&
      length([for rule in google_compute_security_policy.app["health"].rule : rule if rule.action == "allow"]) == 0 &&
      toset(flatten([
        for rule in google_compute_security_policy.app["health"].rule : one(one(rule.match).config).src_ip_ranges
        if rule.action == "throttle" && rule.priority > 1011 && rule.priority < 2000 &&
        try(one(rule.match).versioned_expr == "SRC_IPS_V1" && length(one(one(rule.match).config).src_ip_ranges) <= 10, false) &&
        try(one(rule.rate_limit_options).conform_action == "allow", false) &&
        try(one(rule.rate_limit_options).enforce_on_key == "IP", false) &&
        try(one(rule.rate_limit_options).exceed_action == "deny(429)", false) &&
        try(one(one(rule.rate_limit_options).rate_limit_threshold).count == 10, false) &&
        try(one(one(rule.rate_limit_options).rate_limit_threshold).interval_sec == 60, false)
      ])) == toset(concat([for host in range(10) : "192.0.2.${host + 1}/32"], ["2001:db8::17/128"])) &&
      length([for rule in google_compute_security_policy.app["health"].rule : rule if rule.action == "throttle"]) == 3 &&
      length([
        for rule in google_compute_security_policy.app["health"].rule : rule
        if rule.action == "throttle" && rule.priority == 2000 &&
        try(one(one(rule.match).expr).expression == "request.path == '/health' && (request.method == 'GET' || request.method == 'HEAD')", false) &&
        try(one(rule.rate_limit_options).conform_action == "allow", false) &&
        try(one(rule.rate_limit_options).enforce_on_key == "ALL", false) &&
        try(one(rule.rate_limit_options).exceed_action == "deny(429)", false) &&
        try(one(one(rule.rate_limit_options).rate_limit_threshold).count == 60, false) &&
        try(one(one(rule.rate_limit_options).rate_limit_threshold).interval_sec == 60, false)
      ]) == 1
    )
    error_message = "The health policy must allow only exact /health GET/HEAD, throttle published checker ranges per IP, and throttle other clients in aggregate."
  }

  assert {
    condition = (
      one(google_cloud_run_v2_service_iam_member.public).role == "roles/run.invoker" &&
      one(google_cloud_run_v2_service_iam_member.public).member == "allUsers" &&
      one(google_cloud_run_v2_service_iam_member.public).name == google_cloud_run_v2_service.app.name &&
      google_cloud_run_v2_service.app.ingress == "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER" &&
      google_cloud_run_v2_service.app.default_uri_disabled &&
      !google_cloud_run_v2_service.app.invoker_iam_disabled
    )
    error_message = "The public invoker grant must be restricted to the load-balanced service with no default URL."
  }

  assert {
    condition = (
      google_monitoring_uptime_check_config.health.monitored_resource[0].labels.host == lower(var.domain) &&
      google_monitoring_uptime_check_config.health.monitored_resource[0].labels.project_id == var.project_id &&
      google_monitoring_uptime_check_config.health.http_check[0].path == "/health" &&
      google_monitoring_uptime_check_config.health.http_check[0].port == 443 &&
      google_monitoring_uptime_check_config.health.http_check[0].use_ssl &&
      google_monitoring_uptime_check_config.health.http_check[0].validate_ssl &&
      length(google_monitoring_uptime_check_config.health.http_check[0].auth_info) == 0 &&
      length(google_monitoring_uptime_check_config.health.http_check[0].service_agent_authentication) == 0
    )
    error_message = "The health probe must use the load balancer's HTTPS /health endpoint without credentials."
  }

  assert {
    condition = (
      one(google_monitoring_uptime_check_config.health.content_matchers).matcher == "MATCHES_JSON_PATH" &&
      one(google_monitoring_uptime_check_config.health.content_matchers).content == "\"UP\"" &&
      one(one(google_monitoring_uptime_check_config.health.content_matchers).json_path_matcher).json_path == "$.status" &&
      one(one(google_monitoring_uptime_check_config.health.content_matchers).json_path_matcher).json_matcher == "EXACT_MATCH"
    )
    error_message = "An HTTP 200 with a DOWN status must not pass the health check."
  }
}

run "cloud_run_observability" {
  command = plan

  variables {
    notification_channels                      = ["projects/snowman-test/notificationChannels/12345"]
    request_latency_threshold_ms               = 800
    dual_publish_harness_resource_type         = "gce_instance"
    dual_publish_harness_instance_id           = "1234567890"
    dual_publish_harness_location              = "us-central1-a"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  override_resource {
    target          = google_monitoring_uptime_check_config.health
    override_during = plan
    values = {
      uptime_check_id = "snowman-health-test"
    }
  }

  assert {
    condition = (
      google_monitoring_slo.availability.goal == 0.995 &&
      google_monitoring_slo.availability.rolling_period_days == 30 &&
      google_monitoring_slo.availability.service == google_monitoring_custom_service.snowman.service_id &&
      one(one(google_monitoring_slo.availability.request_based_sli).good_total_ratio).total_service_filter == "metric.type = \"loadbalancing.googleapis.com/https/backend_request_count\" AND resource.type = \"https_lb_rule\" AND resource.label.project_id = \"snowman-test\" AND resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"" &&
      one(one(google_monitoring_slo.availability.request_based_sli).good_total_ratio).bad_service_filter == "${one(one(google_monitoring_slo.availability.request_based_sli).good_total_ratio).total_service_filter} AND metric.label.response_code_class = \"500\"" &&
      google_monitoring_slo.latency.goal == 0.95 &&
      google_monitoring_slo.latency.rolling_period_days == 30 &&
      google_monitoring_slo.latency.service == google_monitoring_custom_service.snowman.service_id &&
      one(one(google_monitoring_slo.latency.request_based_sli).distribution_cut).distribution_filter == "metric.type = \"loadbalancing.googleapis.com/https/backend_latencies\" AND resource.type = \"https_lb_rule\" AND resource.label.project_id = \"snowman-test\" AND resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"" &&
      one(one(one(google_monitoring_slo.latency.request_based_sli).distribution_cut).range).max == 800
    )
    error_message = "Both rolling SLOs must use HTTPS load balancer metrics for the Cloud Run API backend only."
  }

  assert {
    condition = (
      length(google_monitoring_alert_policy.slo_burn) == 4 &&
      alltrue(flatten([
        for key, expected in {
          availability-fast = { windows = ["1h", "5m"], metric = "backend_request_count", signal = "response_code_class=\"500\"", threshold = " > 0.07200000" }
          availability-slow = { windows = ["6h", "30m"], metric = "backend_request_count", signal = "response_code_class=\"500\"", threshold = " > 0.03000000" }
          latency-fast      = { windows = ["1h", "5m"], metric = "backend_latencies_bucket", signal = "histogram_quantile(0.28000000,", threshold = " > 800" }
          latency-slow      = { windows = ["6h", "30m"], metric = "backend_latencies_bucket", signal = "histogram_quantile(0.70000000,", threshold = " > 800" }
          } : [
          for index, window in expected.windows :
          strcontains(split("\nand\n", one(one(google_monitoring_alert_policy.slo_burn[key].conditions).condition_prometheus_query_language).query)[index], "[${window}] offset 4m") &&
          strcontains(split("\nand\n", one(one(google_monitoring_alert_policy.slo_burn[key].conditions).condition_prometheus_query_language).query)[index], "\"loadbalancing.googleapis.com/https/${expected.metric}\", monitored_resource=\"https_lb_rule\", project_id=\"snowman-test\", backend_target_name=\"${google_compute_backend_service.app.name}\"") &&
          strcontains(split("\nand\n", one(one(google_monitoring_alert_policy.slo_burn[key].conditions).condition_prometheus_query_language).query)[index], expected.signal) &&
          endswith(split("\nand\n", one(one(google_monitoring_alert_policy.slo_burn[key].conditions).condition_prometheus_query_language).query)[index], expected.threshold) &&
          length(split("\nand\n", one(one(google_monitoring_alert_policy.slo_burn[key].conditions).condition_prometheus_query_language).query)) == 2
        ]
      ])) &&
      alltrue([
        for policy in concat(
          values(google_monitoring_alert_policy.slo_burn),
          [
            google_monitoring_alert_policy.health_uptime,
            google_monitoring_alert_policy.latency,
          ]
        ) :
        toset(policy.notification_channels) == toset(var.notification_channels) &&
        length(one(policy.documentation).content) > 0
      ])
    )
    error_message = "Both objectives need one API-backend-scoped condition per tier joining the correct windows; policies must route to the existing channel and include triage documentation."
  }

  assert {
    condition = (
      google_monitoring_alert_policy.health_uptime.enabled &&
      endswith(one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).filter, "metric.label.check_id = \"snowman-health-test\"") &&
      one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).threshold_value == 1 &&
      one(one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).aggregations).cross_series_reducer == "REDUCE_COUNT_FALSE" &&
      one(one(google_monitoring_alert_policy.latency.conditions).condition_threshold).threshold_value == 800 &&
      one(one(one(google_monitoring_alert_policy.latency.conditions).condition_threshold).aggregations).cross_series_reducer == "REDUCE_PERCENTILE_95"
    )
    error_message = "Direct incidents must fire on public uptime failures or service-wide p95."
  }

  assert {
    condition = (
      google_project_service.foundation["logging.googleapis.com"].service == "logging.googleapis.com" &&
      length(google_logging_metric.integration_events) == 5 &&
      alltrue([
        for key, event in {
          jms_transport_interrupted = "activemq_transport_interrupted"
          jms_transport_resumed     = "activemq_transport_resumed"
          rest_retries              = "client_system_rest_retry"
        } :
        strcontains(google_logging_metric.integration_events[key].filter, "resource.labels.service_name = \"snowman\"") &&
        endswith(google_logging_metric.integration_events[key].filter, "jsonPayload.formattedMessage = \"${event}\"") &&
        one(google_logging_metric.integration_events[key].metric_descriptor).metric_kind == "DELTA" &&
        one(google_logging_metric.integration_events[key].metric_descriptor).value_type == "INT64" &&
        strcontains(google_monitoring_dashboard.snowman.dashboard_json, "logging.googleapis.com/user/${google_logging_metric.integration_events[key].name}")
      ]) &&
      length(jsondecode(google_monitoring_dashboard.snowman.dashboard_json).gridLayout.widgets) == 12
    )
    error_message = "The dashboard must present uptime, request health and all four scoped integration event counters."
  }

  assert {
    condition = alltrue([
      for metric in [google_logging_metric.integration_events["dual_publish_unconfirmed"]] :
      metric.filter == "resource.type = \"gce_instance\" AND resource.labels.instance_id = \"1234567890\" AND resource.labels.zone = \"us-central1-a\" AND jsonPayload.loggerName = \"com.mycompany.entapp.snowman.messaging.DualPublishUnconfirmed\" AND severity = ERROR" &&
      one(metric.metric_descriptor).metric_kind == "DELTA" &&
      one(metric.metric_descriptor).value_type == "INT64" &&
      one(one(metric.metric_descriptor).labels).key == "port" &&
      metric.label_extractors == tomap({ port = "REGEXP_EXTRACT(jsonPayload.formattedMessage, \"^(payroll|invoice|notification) message \")" }) &&
      one([
        for widget in jsondecode(google_monitoring_dashboard.snowman.dashboard_json).gridLayout.widgets :
        widget.xyChart.dataSets[0].timeSeriesQuery.timeSeriesFilter.filter
        if widget.title == "Pub/Sub dual publishes unconfirmed (5m count)"
      ]) == "metric.type = \"logging.googleapis.com/user/${metric.name}\" AND resource.type = \"gce_instance\" AND resource.label.instance_id = \"1234567890\" AND resource.label.zone = \"us-central1-a\" AND project = \"snowman-test\"" &&
      alltrue([
        for alert in [one(google_monitoring_alert_policy.dual_publish_unconfirmed)] :
        alert.enabled &&
        toset(alert.notification_channels) == toset(var.notification_channels) &&
        length(output.maintenance_snooze_policy_names) == 5 &&
        alltrue([
          for threshold in one(alert.conditions).condition_threshold :
          threshold.filter == "metric.type = \"logging.googleapis.com/user/${metric.name}\" AND resource.type = \"gce_instance\" AND resource.label.instance_id = \"1234567890\" AND resource.label.zone = \"us-central1-a\" AND project = \"snowman-test\"" &&
          threshold.comparison == "COMPARISON_GT" &&
          threshold.threshold_value == 0 &&
          threshold.duration == "0s" &&
          one(threshold.aggregations).alignment_period == "300s" &&
          one(threshold.aggregations).per_series_aligner == "ALIGN_SUM"
        ])
      ])
    ])
    error_message = "Count scoped unconfirmed Pub/Sub copies by port only and page on any count without snoozing the alert."
  }

  assert {
    condition = alltrue([
      for metric in [google_logging_metric.integration_events["dual_publish_confirmed"]] :
      metric.filter == "resource.type = \"gce_instance\" AND resource.labels.instance_id = \"1234567890\" AND resource.labels.zone = \"us-central1-a\" AND jsonPayload.loggerName = \"com.mycompany.entapp.snowman.messaging.DualPublishConfirmed\" AND severity = INFO" &&
      one(metric.metric_descriptor).metric_kind == "DELTA" &&
      one(metric.metric_descriptor).value_type == "INT64" &&
      one(one(metric.metric_descriptor).labels).key == "port" &&
      metric.label_extractors == tomap({ port = "REGEXP_EXTRACT(jsonPayload.formattedMessage, \"^(payroll|invoice|notification) message \")" })
    ])
    error_message = "Count confirmed Pub/Sub copies from the same harness resource with a port label only."
  }

  assert {
    condition = alltrue([
      for scope in ["monitored_resource=\"https_lb_rule\", project_id=\"snowman-test\", backend_target_name=\"${google_compute_backend_service.app.name}\""] :
      alltrue([
        for rate in ["sum(rate({\"loadbalancing.googleapis.com/https/backend_request_count\", ${scope}}[5m] offset 4m))"] :
        alltrue([
          for title, query in {
            "API backend request rate (req/s)" = rate
            "API backend 5xx fraction"         = "(sum(rate({\"loadbalancing.googleapis.com/https/backend_request_count\", ${scope}, response_code_class=\"500\"}[5m] offset 4m)) or 0 * ${rate}) / (${rate} > 0)"
            "API backend p95 latency (ms)"     = "histogram_quantile(0.95, sum by (le) (rate({\"loadbalancing.googleapis.com/https/backend_latencies_bucket\", ${scope}}[5m] offset 4m)))"
          } :
          one([
            for widget in jsondecode(google_monitoring_dashboard.snowman.dashboard_json).gridLayout.widgets :
            widget.xyChart.dataSets[0].timeSeriesQuery.prometheusQuery if widget.title == title
          ]) == query
        ])
      ])
    ])
    error_message = "The dashboard must chart request rate, zero-filled 5xx fraction, and p95 latency for the Cloud Run API backend only."
  }

  assert {
    condition = (
      strcontains(google_logging_metric.integration_events["jms_transport_resumed"].description, "including initial connections") &&
      one([
        for widget in jsondecode(google_monitoring_dashboard.snowman.dashboard_json).gridLayout.widgets :
        strcontains(widget.xyChart.dataSets[0].timeSeriesQuery.timeSeriesFilter.filter, "logging.googleapis.com/user/${google_logging_metric.integration_events["jms_transport_resumed"].name}")
        if widget.title == "JMS transport resumed (includes initial connects; 5m count)"
      ])
    )
    error_message = "The resumed metric and its chart must identify initial connections as part of the count."
  }

  assert {
    condition = one([
      for widget in jsondecode(google_monitoring_dashboard.snowman.dashboard_json).gridLayout.widgets :
      (
        widget.xyChart.dataSets[0].timeSeriesQuery.timeSeriesFilter.filter == one(one(google_monitoring_alert_policy.latency.conditions).condition_threshold).filter &&
        widget.xyChart.dataSets[0].timeSeriesQuery.timeSeriesFilter.aggregation.crossSeriesReducer == "REDUCE_PERCENTILE_95" &&
        toset(widget.xyChart.dataSets[0].timeSeriesQuery.timeSeriesFilter.aggregation.groupByFields) == toset(["resource.label.revision_name"])
      )
      if widget.title == "Cloud Run p95 latency by revision (ms)"
    ])
    error_message = "The dashboard must show p95 grouped by revision using the same metric filter as the latency alert."
  }

  assert {
    condition = one([
      for widget in jsondecode(google_monitoring_dashboard.snowman.dashboard_json).gridLayout.widgets :
      (
        strcontains(widget.xyChart.dataSets[0].timeSeriesQuery.prometheusQuery, "response_code_class=\"5xx\"") &&
        strcontains(widget.xyChart.dataSets[0].timeSeriesQuery.prometheusQuery, " or 0 * sum(rate(") &&
        endswith(widget.xyChart.dataSets[0].timeSeriesQuery.prometheusQuery, " > 0)")
      )
      if widget.title == "Cloud Run 5xx fraction"
    ])
    error_message = "The 5xx chart must show zero without a 5xx series when there is traffic and leave the fraction undefined without traffic."
  }
}

run "reject_harness_resource_type_that_changes_in_monitoring" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "dataflow_step"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_resource_type]
}

run "scope_dual_publish_metrics_to_cloud_run_job" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "cloud_run_job"
    dual_publish_harness_job_name              = "snowman-harness"
    dual_publish_harness_location              = "us-central1"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  assert {
    condition = alltrue([
      for key in ["dual_publish_confirmed", "dual_publish_unconfirmed"] :
      startswith(google_logging_metric.integration_events[key].filter, "resource.type = \"cloud_run_job\" AND resource.labels.job_name = \"snowman-harness\" AND resource.labels.location = \"us-central1\" AND ")
      ]) && strcontains(
      one(one(one(google_monitoring_alert_policy.dual_publish_unconfirmed).conditions).condition_threshold).filter,
      "resource.label.job_name = \"snowman-harness\" AND resource.label.location = \"us-central1\""
    )
    error_message = "Dual-publish metrics and paging must only match the configured Cloud Run job."
  }
}

run "reject_cloud_run_harness_without_job_name" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "cloud_run_job"
    dual_publish_harness_location              = "us-central1"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_job_name]
}

run "reject_gce_harness_without_instance_id" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "gce_instance"
    dual_publish_harness_location              = "us-central1-a"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_instance_id]
}

run "reject_cloud_run_harness_without_location" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "cloud_run_job"
    dual_publish_harness_job_name              = "snowman-harness"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_location]
}

run "reject_gce_harness_without_zone" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "gce_instance"
    dual_publish_harness_instance_id           = "1234567890"
    dual_publish_harness_service_account_email = "snowman-harness@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_location]
}

run "reject_harness_without_writer_identity" {
  command = plan

  variables {
    dual_publish_harness_resource_type = "cloud_run_job"
    dual_publish_harness_job_name      = "snowman-harness"
    dual_publish_harness_location      = "us-central1"
  }

  expect_failures = [var.dual_publish_harness_service_account_email]
}

run "reject_probe_build_account_as_harness_writer" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "cloud_run_job"
    dual_publish_harness_job_name              = "snowman-harness"
    dual_publish_harness_location              = "us-central1"
    dual_publish_harness_service_account_email = "snowman-iap-probe-build@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_service_account_email]
}

run "reject_probe_runtime_account_as_harness_writer" {
  command = plan

  variables {
    dual_publish_harness_resource_type         = "gce_instance"
    dual_publish_harness_instance_id           = "1234567890"
    dual_publish_harness_location              = "us-central1-a"
    dual_publish_harness_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                    = true
    iap_programmatic_client_id                 = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email  = "snowman-probe@snowman-test.iam.gserviceaccount.com"
  }

  expect_failures = [var.dual_publish_harness_service_account_email]
}

run "omit_dual_publish_monitoring_without_harness" {
  command = plan

  override_resource {
    target          = google_monitoring_uptime_check_config.health
    override_during = plan
    values = {
      uptime_check_id = "snowman-health-test"
    }
  }

  assert {
    condition = (
      !contains(keys(google_logging_metric.integration_events), "dual_publish_confirmed") &&
      !contains(keys(google_logging_metric.integration_events), "dual_publish_unconfirmed") &&
      length(google_monitoring_alert_policy.dual_publish_unconfirmed) == 0 &&
      !strcontains(google_monitoring_dashboard.snowman.dashboard_json, "Pub/Sub dual publishes")
    )
    error_message = "No dual-publish metrics, alert or dashboard chart should exist without a scoped harness."
  }
}

run "reject_invalid_monitoring_inputs" {
  command = plan

  variables {
    request_latency_threshold_ms = 0
  }

  expect_failures = [var.request_latency_threshold_ms]
}

run "reject_latency_threshold_at_one_hour" {
  command = plan

  variables {
    request_latency_threshold_ms = 3600000
  }

  expect_failures = [var.request_latency_threshold_ms]
}

run "public_health_uptime_pages_the_on_call_channels" {
  command = plan

  variables {
    notification_channels = ["projects/snowman-test/notificationChannels/123"]
  }

  override_resource {
    target          = google_monitoring_uptime_check_config.health
    override_during = plan
    values = {
      uptime_check_id = "snowman-health-fixture"
    }
  }

  assert {
    condition = (
      google_monitoring_alert_policy.health_uptime.enabled &&
      toset(google_monitoring_alert_policy.health_uptime.notification_channels) == toset(var.notification_channels) &&
      one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).filter == "resource.type = \"uptime_url\" AND metric.type = \"monitoring.googleapis.com/uptime_check/check_passed\" AND metric.label.check_id = \"snowman-health-fixture\"" &&
      one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).comparison == "COMPARISON_GT" &&
      one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).threshold_value == 1 &&
      one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).duration == "60s" &&
      alltrue([
        for aggregation in one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold[0].aggregations :
        aggregation.alignment_period == "60s" &&
        aggregation.per_series_aligner == "ALIGN_NEXT_OLDER" &&
        aggregation.cross_series_reducer == "REDUCE_COUNT_FALSE" &&
        toset(aggregation.group_by_fields) == toset(["metric.label.check_id"])
      ]) &&
      length(one(one(google_monitoring_alert_policy.health_uptime.conditions).condition_threshold).aggregations) == 1
    )
    error_message = "The existing public health check must page on-call only when more than one checker location fails."
  }
}

run "failback_prepares_dc_without_switching_health" {
  command = plan

  variables {
    maintenance_mode                          = true
    quartz_enabled                            = false
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address = "10.80.2.25"
      port       = 8090
      zone       = "us-central1-a"
    }
  }

  override_resource {
    target          = google_compute_backend_service.health
    override_during = plan
    values = {
      id = "projects/snowman-test/global/backendServices/snowman-health"
    }
  }

  assert {
    condition = (
      length(google_compute_backend_service.dc_health) == 1 &&
      length(google_compute_backend_service.dc_verification) == 0 &&
      length(google_network_security_backend_authentication_config.dc_verification) == 0 &&
      length(google_iap_web_backend_service_iam_member.dc_verification) == 0 &&
      length(google_iap_web_backend_service_iam_member.dc_api) == 0 &&
      length(google_compute_backend_service.dc_writer) == 0 &&
      length(google_iap_web_backend_service_iam_member.dc_writer) == 0 &&
      output.dc_app_iap_audience == null &&
      output.dc_verification_endpoint == null &&
      output.dc_writer_replacement_endpoint == null &&
      length(google_compute_url_map.app.host_rule) == 1 &&
      google_compute_network.snowman.routing_mode == "GLOBAL" &&
      google_compute_network_endpoint_group.dc_health[0].network_endpoint_type == "NON_GCP_PRIVATE_IP_PORT" &&
      google_compute_network_endpoint.dc_health[0].ip_address == "10.80.2.25" &&
      google_compute_network_endpoint.dc_health[0].port == 8090 &&
      google_compute_backend_service.dc_health[0].protocol == "HTTP" &&
      length(google_compute_backend_service.dc_health[0].tls_settings) == 0 &&
      one(one(google_compute_url_map.app.path_matcher).path_rule).service == google_compute_backend_service.health.id
    )
    error_message = "Preparing the hybrid DC backend must leave the uptime check on Cloud Run."
  }

  assert {
    condition = (
      google_monitoring_alert_policy.health_uptime.enabled &&
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "before applying the Cloud Armor fence on the forced path") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "DC listener access log") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "while return tag access is prepared or private") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "X-Snowman-Health-Origin: cloud-run") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "10 requests per minute per source IP throttle on Cloud Run and DC") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "current published checker ranges and deployed rule priority") &&
      alltrue([for alert in google_monitoring_alert_policy.slo_burn :
        strcontains(one(alert.documentation).content, "maintenance_snooze_policy_names") &&
        strcontains(one(alert.documentation).content, "applied both marker transactions") &&
        strcontains(one(alert.documentation).content, "Cloud Armor API throttle 429s also stop at the edge and do not enter either backend SLO.")
      ]) &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "End the failback snooze before applying the route rollback.") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "For either rollback, apply dc_failback.route_api = false and leave /health on DC.") &&
      strcontains(one(google_monitoring_alert_policy.health_uptime.documentation).content, "API maintenance response for planned rollback or HTTP 502 for forced rollback with the Cloud Armor fence active") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "DRAINED") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "Protected API returned HTTP 429") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "frontend `https/request_count` if available") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "HTTP results below and above the threshold") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "do not require a Cloud Armor request log") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "a fresh passing result from this monitor on the serving backend") &&
      strcontains(one(google_monitoring_alert_policy.iap_probe["read"].documentation).content, "If failback is aborted, end the snooze before applying the route rollback; do not wait for a passing read.") &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info"
    )
    error_message = "Keep both alerts enabled during the drain, and document the expected maintenance response and health route rollback."
  }
}

run "failback_switches_only_the_existing_uptime_route" {
  command = plan

  variables {
    maintenance_mode                          = true
    quartz_enabled                            = false
    notification_channels                     = ["projects/snowman-test/notificationChannels/123"]
    app_backend_5xx_ratio_threshold           = 0.1
    app_backend_5xx_duration_seconds          = 600
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values = {
      id           = "projects/snowman-test/global/backendServices/snowman"
      generated_id = 987654321
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_health[0]
    override_during = plan
    values = {
      id = "projects/snowman-test/global/backendServices/snowman-dc-health"
    }
  }

  override_resource {
    target          = google_compute_security_policy.app["health"]
    override_during = plan
    values = {
      id = "projects/snowman-test/global/securityPolicies/snowman-health"
    }
  }

  assert {
    condition = (
      google_compute_backend_service.app.iap[0].enabled &&
      !google_compute_backend_service.dc_health[0].iap[0].enabled &&
      google_compute_backend_service.dc_health[0].protocol == "HTTPS" &&
      one(google_compute_backend_service.dc_health[0].tls_settings).sni == var.dc_failback.verification_domain &&
      google_compute_url_map.app.default_service == google_compute_backend_service.app.id &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman"]) == google_compute_backend_service.app.id &&
      one(flatten([for matcher in google_compute_url_map.app.path_matcher : [for rule in matcher.path_rule : rule.service if one(rule.paths) == "/health"] if matcher.name == "snowman"])) == google_compute_backend_service.dc_health[0].id &&
      one([for host in google_compute_url_map.app.host_rule : one(host.hosts) if host.path_matcher == "snowman"]) == lower(var.domain) &&
      google_compute_backend_service.dc_health[0].security_policy == google_compute_security_policy.app["health"].id &&
      google_compute_backend_service.dc_health[0].security_policy == google_compute_backend_service.health.security_policy &&
      length(google_compute_backend_service.health.custom_response_headers) == 1 &&
      one(google_compute_backend_service.health.custom_response_headers) == "X-Snowman-Health-Origin: cloud-run" &&
      length(coalesce(google_compute_backend_service.dc_health[0].custom_response_headers, [])) == 0 &&
      google_monitoring_uptime_check_config.health.http_check[0].path == "/health"
    )
    error_message = "Failback must move the IAP-free, rate-limited uptime route to DC without moving other traffic or sending the Cloud Run health-origin header."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "QUARTZ_ENABLED"
    ]) == "false"
    error_message = "Keep Quartz disabled on Cloud Run while the uptime route points to the DC."
  }

  assert {
    condition = (
      google_cloud_run_v2_service.app.template[0].scaling[0].min_instance_count == 1 &&
      !google_cloud_run_v2_service.app.template[0].containers[0].resources[0].cpu_idle
    )
    error_message = "Maintenance revisions keep one minimum instance with always-allocated CPU even with Quartz disabled."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "MAINTENANCE_MODE"
    ]) == "true"
    error_message = "Keep the Cloud Run API drained while the uptime route points to the DC."
  }

  assert {
    condition = one([
      for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
      env.value if env.name == "USER_OWNERSHIP_ENFORCED"
    ]) == "true"
    error_message = "Keep user ownership enforcement enabled on the maintenance revision."
  }

  assert {
    condition = (
      google_monitoring_alert_policy.app_backend_5xx.enabled &&
      toset(split(" AND ", one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).filter)) == toset([
        "resource.type = \"https_lb_rule\"",
        "resource.label.project_id = \"${var.project_id}\"",
        "metric.type = \"loadbalancing.googleapis.com/https/request_count\"",
        "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"",
        "metric.label.response_code_class = \"500\"",
      ]) &&
      toset(split(" AND ", one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).denominator_filter)) == toset([
        "resource.type = \"https_lb_rule\"",
        "resource.label.project_id = \"${var.project_id}\"",
        "metric.type = \"loadbalancing.googleapis.com/https/request_count\"",
        "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"",
      ]) &&
      one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).comparison == "COMPARISON_GT" &&
      one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).threshold_value == 0.1 &&
      one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).duration == "600s" &&
      one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).evaluation_missing_data == "EVALUATION_MISSING_DATA_INACTIVE" &&
      alltrue([
        for aggregation in [
          one(one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).aggregations),
          one(one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).denominator_aggregations),
          ] : (
          aggregation.alignment_period == "60s" &&
          aggregation.per_series_aligner == "ALIGN_SUM" &&
          aggregation.cross_series_reducer == "REDUCE_SUM"
        )
      ])
    )
    error_message = "Failback must keep the configured sustained 5xx ratio alert enabled on the Cloud Run API backend, not the DC health backend."
  }

  assert {
    condition     = toset(google_monitoring_alert_policy.app_backend_5xx.notification_channels) == toset(var.notification_channels)
    error_message = "The Cloud Run API backend alert must use the configured notification channels."
  }

  assert {
    condition     = google_monitoring_alert_policy.health_uptime.enabled
    error_message = "Public uptime paging must stay enabled after the health route switches to DC."
  }
}

run "keep_alerting_after_dc_health_handoff" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    maintenance_mode                          = true
    quartz_enabled                            = false
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      route_health            = true
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  override_resource {
    target          = google_monitoring_uptime_check_config.health
    override_during = plan
    values = {
      uptime_check_id = "snowman-health-test"
    }
  }

  override_resource {
    target          = google_monitoring_alert_policy.slo_burn["availability-fast"]
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/1" }
  }

  override_resource {
    target          = google_monitoring_alert_policy.slo_burn["availability-slow"]
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/2" }
  }

  override_resource {
    target          = google_monitoring_alert_policy.slo_burn["latency-fast"]
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/3" }
  }

  override_resource {
    target          = google_monitoring_alert_policy.slo_burn["latency-slow"]
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/4" }
  }

  override_resource {
    target          = google_monitoring_alert_policy.iap_probe["read"]
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/5" }
  }

  override_resource {
    target          = google_monitoring_alert_policy.app_backend_5xx
    override_during = plan
    values          = { name = "projects/snowman-test/alertPolicies/6" }
  }

  assert {
    condition = (
      length(output.maintenance_snooze_policy_names) == 6 &&
      toset(output.maintenance_snooze_policy_names) == toset([
        for id in range(1, 7) : "projects/snowman-test/alertPolicies/${id}"
      ])
    )
    error_message = "The freeze snooze must target only Cloud Run API backend 5xx, the four SLO burn policies, and the main signed-in policy."
  }

  assert {
    condition = toset(output.ticket_8_staging_snooze_policy_names) == toset([
      for id in [1, 2, 3, 4, 6] : "projects/snowman-test/alertPolicies/${id}"
    ])
    error_message = "The Ticket 8 staging snooze must exclude the signed-in policy while covering backend 5xx and all burn policies."
  }

  assert {
    condition = (
      google_monitoring_alert_policy.health_uptime.enabled &&
      one(google_monitoring_uptime_check_config.health.http_check).path == "/health" &&
      google_monitoring_alert_policy.app_backend_5xx.enabled &&
      google_monitoring_alert_policy.latency.enabled &&
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info" &&
      one(google_iap_web_backend_service_iam_member.synthetic_probe).web_backend_service == google_compute_backend_service.app.name &&
      length(google_monitoring_alert_policy.slo_burn) == 4 &&
      alltrue([
        for policy in google_monitoring_alert_policy.slo_burn :
        policy.enabled && strcontains(one(one(policy.conditions).condition_prometheus_query_language).query, "backend_target_name=\"snowman\"")
      ]) &&
      strcontains(google_monitoring_dashboard.snowman.dashboard_json, "resource.label.revision_name")
    )
    error_message = "Keep public uptime and Cloud Run API alerting enabled after DC takes the health route, with revision diagnostics intact."
  }
}

run "configure_signed_in_dc_verification" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_verification_iap_members = [
      "group:snowman-migration@example.org",
      "serviceAccount:snowman-caller@snowman-test.iam.gserviceaccount.com",
    ]
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_resource {
    target          = google_storage_bucket_object.iap_probe["read"]
    override_during = plan
    values          = { generation = 1735689600123456, md5hash = "1B2M2Y8AsgTpgAmY7PhCfg==" }
  }

  override_data {
    target          = data.archive_file.iap_probe["read"]
    override_during = plan
    values          = { output_md5 = "d41d8cd98f00b204e9800998ecf8427e" }
  }

  override_resource {
    target          = google_cloudfunctions2_function.iap_probe["dc"]
    override_during = plan
    values          = { id = "projects/snowman-test/locations/us-central1/functions/snowman-iap-probe-dc" }
  }

  override_resource {
    target          = google_network_security_backend_authentication_config.dc_verification[0]
    override_during = plan
    values          = { id = "projects/snowman-test/locations/global/backendAuthenticationConfigs/snowman-dc-verification" }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values = {
      id           = "projects/snowman-test/global/backendServices/snowman-dc-verification"
      generated_id = 987654322
    }
  }

  override_resource {
    target          = google_compute_network_endpoint_group.dc_health[0]
    override_during = plan
    values          = { id = "projects/snowman-test/zones/us-central1-a/networkEndpointGroups/snowman-dc-health" }
  }

  override_resource {
    target          = google_compute_security_policy.app["dc-verification"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-dc-verification" }
  }

  override_resource {
    target          = google_compute_global_address.app
    override_during = plan
    values          = { address = "192.0.2.50" }
  }

  override_resource {
    target          = google_compute_managed_ssl_certificate.app["snowman.example.org"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/sslCertificates/main" }
  }

  override_resource {
    target          = google_compute_managed_ssl_certificate.app["verify.snowman.example.org"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/sslCertificates/verify" }
  }

  assert {
    condition = (
      google_compute_backend_service.dc_verification[0].iap[0].enabled &&
      !google_compute_backend_service.dc_health[0].iap[0].enabled &&
      google_compute_backend_service.dc_verification[0].protocol == "HTTPS" &&
      google_compute_backend_service.dc_health[0].protocol == "HTTPS" &&
      google_compute_network_endpoint.dc_health[0].port == 443 &&
      one(google_compute_health_check.dc[0].https_health_check).request_path == "/health" &&
      one(google_compute_health_check.dc[0].https_health_check).host == "verify.snowman.example.org" &&
      one(google_compute_backend_service.dc_verification[0].backend).group == one(google_compute_backend_service.dc_health[0].backend).group &&
      google_compute_backend_service.dc_verification[0].security_policy == google_compute_security_policy.app["dc-verification"].id &&
      toset(keys(google_iap_web_backend_service_iam_member.dc_verification)) == var.dc_verification_iap_members &&
      alltrue([
        for grant in google_iap_web_backend_service_iam_member.dc_verification :
        grant.role == "roles/iap.httpsResourceAccessor" &&
        grant.web_backend_service == google_compute_backend_service.dc_verification[0].name &&
        length(grant.condition) == 0
      ])
    )
    error_message = "The DC verification backend must use the health NEG and grant IAP access only to the configured callers."
  }

  assert {
    condition = (
      google_network_security_backend_authentication_config.dc_verification[0].well_known_roots == "PUBLIC_ROOTS" &&
      google_network_security_backend_authentication_config.dc_verification[0].location == "global" &&
      one(google_compute_backend_service.dc_verification[0].tls_settings).authentication_config == "//networksecurity.googleapis.com/projects/snowman-test/locations/global/backendAuthenticationConfigs/snowman-dc-verification" &&
      one(google_compute_backend_service.dc_verification[0].tls_settings).sni == "verify.snowman.example.org" &&
      one(one(google_compute_backend_service.dc_verification[0].tls_settings).subject_alt_names).dns_name == "verify.snowman.example.org"
    )
    error_message = "The DC verification backend must authenticate the server certificate chain and verification hostname."
  }

  assert {
    condition = (
      one(google_compute_backend_service.dc_health[0].tls_settings).authentication_config == one(google_compute_backend_service.dc_verification[0].tls_settings).authentication_config &&
      one(google_compute_backend_service.dc_health[0].tls_settings).sni == var.dc_failback.verification_domain &&
      one(one(google_compute_backend_service.dc_health[0].tls_settings).subject_alt_names).dns_name == var.dc_failback.verification_domain
    )
    error_message = "The DC health backend must authenticate the server certificate chain and stable DC hostname."
  }

  assert {
    condition = (
      one([for host in google_compute_url_map.app.host_rule : one(host.hosts) if host.path_matcher == "dc-verification"]) == "verify.snowman.example.org" &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "dc-verification"]) == google_compute_backend_service.dc_verification[0].id &&
      one([for matcher in google_compute_url_map.app.path_matcher : length(matcher.path_rule) if matcher.name == "dc-verification"]) == 0 &&
      one([for matcher in google_compute_url_map.app.path_matcher : one(one(matcher.path_rule).paths) if matcher.name == "snowman"]) == "/health" &&
      one([for matcher in google_compute_url_map.app.path_matcher : length(matcher.default_url_redirect) if matcher.name == "dc-verification"]) == 0 &&
      contains(keys(google_compute_managed_ssl_certificate.app), "verify.snowman.example.org") &&
      one([for rule in google_compute_security_policy.app["dc-verification"].rule : rule.action if rule.priority == 2147483647]) == "deny(403)" &&
      alltrue([for rule in google_compute_security_policy.app["dc-verification"].rule : rule.action != "throttle"]) &&
      toset([
        for rule in google_compute_security_policy.app["dc-verification"].rule : one(one(rule.match).expr).expression
        if rule.action == "allow"
        ]) == toset([
        "has(request.headers['host']) && request.headers['host'].lower() == \"verify.snowman.example.org\" && (request.method == 'GET' || request.method == 'HEAD') && request.path.matches('^/user/[0-9]+$')",
        "has(request.headers['host']) && request.headers['host'].lower() == \"verify.snowman.example.org\" && (request.method == 'GET' || request.method == 'HEAD') && request.path == '/app/info'",
      ])
    )
    error_message = "The verification host must allow only the approved read paths and must not redirect other requests to the primary API."
  }

  assert {
    condition = (
      output.dc_verification_endpoint.dns_record == {
        name  = "verify.snowman.example.org"
        type  = "A"
        value = "192.0.2.50"
      } &&
      output.dc_verification_endpoint.certificate_name == google_compute_managed_ssl_certificate.app["verify.snowman.example.org"].name &&
      one(one(google_compute_managed_ssl_certificate.app["verify.snowman.example.org"].managed).domains) == "verify.snowman.example.org" &&
      one(one(google_compute_managed_ssl_certificate.app["snowman.example.org"].managed).domains) == "snowman.example.org" &&
      tolist(google_compute_target_https_proxy.app.ssl_certificates) == tolist([
        google_compute_managed_ssl_certificate.app["snowman.example.org"].id,
        google_compute_managed_ssl_certificate.app["verify.snowman.example.org"].id,
      ])
    )
    error_message = "Expose the verification DNS record and attach separate certificates for the main and verification hostnames."
  }

  assert {
    condition = (
      one([
        for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
        env.value if env.name == "IAP_AUDIENCE"
      ]) == "/projects/123456789012/global/backendServices/987654321" &&
      output.dc_app_iap_audience == "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    )
    error_message = "Cloud Run must keep its single audience, while the DC app output contains all three exact backend audiences in order."
  }

  assert {
    condition = (
      one(google_iap_settings.dc_programmatic_access).name == "projects/123456789012/iap_web/compute/services/987654322" &&
      toset(one(one(one(google_iap_settings.dc_programmatic_access).access_settings).oauth_settings).programmatic_clients) == toset([output.iap_programmatic_client_id]) &&
      one(google_iap_settings.dc_api_programmatic_access).name == "projects/123456789012/iap_web/compute/services/987654324" &&
      toset(one(one(one(google_iap_settings.dc_api_programmatic_access).access_settings).oauth_settings).programmatic_clients) == toset([output.iap_programmatic_client_id]) &&
      toset(one(one(one(google_iap_settings.app_programmatic_access).access_settings).oauth_settings).programmatic_clients) == toset([output.iap_programmatic_client_id]) &&
      google_iap_web_backend_service_iam_member.dc_verification["serviceAccount:snowman-caller@snowman-test.iam.gserviceaccount.com"].role == "roles/iap.httpsResourceAccessor"
    )
    error_message = "The shared OAuth client must be registered on all three IAP backends, with the test caller authorized for DC verification."
  }

  assert {
    condition = (
      one(google_iap_web_backend_service_iam_member.dc_synthetic_probe).web_backend_service == google_compute_backend_service.dc_verification[0].name &&
      one(google_iap_web_backend_service_iam_member.dc_synthetic_probe).role == "roles/iap.httpsResourceAccessor" &&
      one(google_iap_web_backend_service_iam_member.dc_synthetic_probe).member == one(google_iap_web_backend_service_iam_member.synthetic_probe).member &&
      one(one(google_iap_web_backend_service_iam_member.dc_synthetic_probe).condition).expression == "request.path == \"/app/info\"" &&
      !contains(keys(google_iap_web_backend_service_iam_member.dc_verification), one(google_iap_web_backend_service_iam_member.dc_synthetic_probe).member) &&
      one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).web_backend_service == google_compute_backend_service.dc_api[0].name &&
      one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).member == one(google_iap_web_backend_service_iam_member.synthetic_probe).member &&
      one(one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).condition).expression == "request.path == \"/app/info\""
    )
    error_message = "Pre-provision exact-path probe grants on both DC IAP backends, separately from migration callers and before API routing moves."
  }

  assert {
    condition     = one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info"
    error_message = "Enabling DC verification must not retarget the signed-in synthetic read from the main API."
  }

  assert {
    condition = (
      google_storage_bucket_object.iap_probe["read"].source_md5hash == null &&
      google_storage_bucket_object.iap_probe["read"].md5hash == local.iap_probe_archive_base64md5["read"]
    )
    error_message = "Use the planned archive MD5 for the upload check without overriding the provider's drift detection."
  }

  assert {
    condition = alltrue([
      for probe in google_cloudfunctions2_function.iap_probe :
      one(one(one(probe.build_config).source).storage_source).generation == google_storage_bucket_object.iap_probe["read"].generation
    ])
    error_message = "Pin both signed-in probe builds to the exact generation of the uploaded archive."
  }

  assert {
    condition = (
      google_cloudfunctions2_function.iap_probe["dc"].name == "snowman-iap-probe-dc" &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).environment_variables == tomap({
        IAP_READ_URL = "https://verify.snowman.example.org/app/info"
        IAP_AUDIENCE = output.iap_programmatic_client_id
        IAP_LB_IP    = output.load_balancer_ip
      }) &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).service_account_email == var.iap_synthetic_probe_service_account_email &&
      one(one(google_monitoring_uptime_check_config.iap_probe["dc"].synthetic_monitor).cloud_function_v2).name == google_cloudfunctions2_function.iap_probe["dc"].id &&
      google_monitoring_uptime_check_config.iap_probe["dc"].period == "60s" &&
      toset(keys(google_monitoring_alert_policy.iap_probe)) == toset(["read"]) &&
      one(google_project_iam_member.iap_probe_staged_source["dc"].condition).expression == "resource.type == 'storage.googleapis.com/Object' && resource.name.startsWith('projects/_/buckets/gcf-v2-sources-123456789012-us-central1/objects/snowman-iap-probe-dc/')"
    )
    error_message = "Monitor the DC read with the existing IAP identity and narrowly scoped build access, without paging for DC verification."
  }
}

run "reject_dc_verification_without_synthetic_probe" {
  command = plan

  variables {
    manage_app_iap_settings    = true
    manage_dc_iap_settings     = true
    iap_programmatic_client_id = "123456789012-fixture.apps.googleusercontent.com"
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
    }
  }

  expect_failures = [var.iap_synthetic_probe_service_account_email]
}

run "reject_dc_verification_without_programmatic_client" {
  command = plan

  variables {
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  expect_failures = [var.iap_programmatic_client_id]
}

run "reject_programmatic_dc_iap_without_settings_ownership" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654324"
    }
  }

  expect_failures = [var.iap_programmatic_client_id]
}

run "warn_when_dc_verification_audience_is_stale" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654323,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  expect_failures = [check.dc_iap_audience]

  assert {
    condition     = length(google_iap_web_backend_service_iam_member.dc_synthetic_probe) == 1
    error_message = "Preparing DC verification must grant the dedicated probe access before the write freeze."
  }

  assert {
    condition     = length(google_iap_settings.dc_programmatic_access) == 1
    error_message = "Preparing DC verification must register the shared programmatic client before the write freeze."
  }

  assert {
    condition = toset([
      for rule in google_compute_security_policy.app["dc-verification"].rule : one(one(rule.match).expr).expression
      if rule.action == "allow"
      ]) == toset([
      "has(request.headers['host']) && request.headers['host'].lower() == \"verify.snowman.example.org\" && (request.method == 'GET' || request.method == 'HEAD') && request.path.matches('^/user/[0-9]+$')",
      "has(request.headers['host']) && request.headers['host'].lower() == \"verify.snowman.example.org\" && (request.method == 'GET' || request.method == 'HEAD') && request.path == '/app/info'",
    ])
    error_message = "The default verification policy must not permit any POST before the write freeze."
  }
}

run "grant_primary_api_callers_access_to_dc" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    iap_access_members = [
      "user:snowman-caller@example.org",
      "serviceAccount:snowman-api-caller@snowman-test.iam.gserviceaccount.com",
    ]
    dc_verification_reader_iap_members = ["user:snowman-reader@example.org"]
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
    }
  }

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values = {
      id           = "projects/snowman-test/global/backendServices/snowman"
      generated_id = 987654321
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  assert {
    condition = (
      toset([for grant in google_iap_web_backend_service_iam_member.access : grant.member]) == var.iap_access_members &&
      toset([for grant in google_iap_web_backend_service_iam_member.dc_api : grant.member]) == var.iap_access_members &&
      alltrue([for grant in google_iap_web_backend_service_iam_member.dc_api :
        grant.web_backend_service == google_compute_backend_service.dc_api[0].name &&
        grant.role == "roles/iap.httpsResourceAccessor" &&
        length(grant.condition) == 0
      ]) &&
      toset([for grant in google_iap_web_backend_service_iam_member.dc_verification : grant.member]) == setunion(var.dc_verification_iap_members, var.dc_verification_reader_iap_members) &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman"]) == google_compute_backend_service.app.id &&
      { for test in google_compute_url_map.app.test : test.path => test.service if test.host == var.domain && test.path != "/health" } == {
        "/user/1"       = google_compute_backend_service.app.id
        "/health/other" = google_compute_backend_service.app.id
      }
    )
    error_message = "Pre-provision both backends' caller grants without routing the primary hostname to DC or changing the DC operator grants."
  }

  assert {
    condition = (
      strcontains(one(one(google_monitoring_slo.availability.request_based_sli).good_total_ratio).total_service_filter, "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"") &&
      strcontains(one(one(google_monitoring_slo.latency.request_based_sli).distribution_cut).distribution_filter, "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"") &&
      alltrue([
        for policy in google_monitoring_alert_policy.slo_burn :
        strcontains(one(one(policy.conditions).condition_prometheus_query_language).query, "backend_target_name=\"${google_compute_backend_service.app.name}\"")
      ]) &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://snowman.example.org/app/info" &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).environment_variables["IAP_READ_URL"] == "https://verify.snowman.example.org/app/info" &&
      toset(keys(google_monitoring_alert_policy.iap_probe)) == toset(["read"])
    )
    error_message = "Granting primary callers access on DC must not retarget Cloud Run SLOs or either signed-in monitor, or add a DC verification alert."
  }
}

run "route_primary_api_and_health_to_dc" {
  command = plan

  variables {
    domain                                    = "new.snowman.example.org"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    additional_certificate_domains            = ["OLD.snowman.example.org"]
    detached_certificate_domains              = ["retired.snowman.example.org"]
    predns_hostname                           = "Preflight.snowman.example.org"
    predns_iap_access_members                 = ["user:snowman-canary@example.org", "serviceAccount:snowman-canary@snowman-test.iam.gserviceaccount.com"]
    predns_iap_audience                       = "/projects/123456789012/global/backendServices/987654325"
    cutover_api_read_only                     = true
    api_rate_limit                            = { count = 1200, interval_sec = 30 }
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      route_health            = true
      route_api               = true
      api_read_only           = true
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324,/projects/123456789012/global/backendServices/987654326"
    }
    dc_writer_replacement = {
      hostname        = "canary.snowman.example.org"
      iap_members     = ["serviceAccount:failback-canary@snowman-test.iam.gserviceaccount.com"]
      failback_canary = true
    }
  }

  assert {
    condition = (
      one([
        for rule in google_compute_security_policy.app["dc-api"].rule :
        rule.action == "deny(502)" && !rule.preview &&
        one(one(rule.match).expr).expression == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
        if rule.priority == 10
      ]) &&
      length([for rule in google_compute_security_policy.app["dc-writer"].rule : rule if rule.priority == 10]) == 0 &&
      one([for rule in google_compute_url_map.app.host_rule : one(rule.hosts) if rule.path_matcher == "dc-writer"]) == "canary.snowman.example.org" &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "dc-writer"]) == google_compute_backend_service.dc_writer[0].id &&
      one(google_compute_backend_service.dc_writer[0].iap).enabled &&
      toset([for grant in google_iap_web_backend_service_iam_member.dc_writer : grant.member]) == var.dc_writer_replacement.iap_members
    )
    error_message = "While the public DC API denies writes, only the dedicated IAP canary backend permits them."
  }

  override_resource {
    target          = google_compute_backend_service.dc_writer[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-writer", generated_id = 987654326 }
  }

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman", generated_id = 987654321 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-verification", generated_id = 987654322 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_health[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-health" }
  }

  override_resource {
    target          = google_compute_security_policy.app["dc-api"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-dc-api" }
  }

  override_resource {
    target          = google_compute_security_policy.app["dc-verification"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-dc-verification" }
  }

  override_resource {
    target          = google_compute_managed_ssl_certificate.app["preflight.snowman.example.org"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/sslCertificates/predns" }
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-predns", generated_id = 987654325 }
  }

  override_resource {
    target          = google_compute_region_network_endpoint_group.predns[0]
    override_during = plan
    values          = { id = "projects/snowman-test/regions/us-central1/networkEndpointGroups/snowman-predns" }
  }

  override_resource {
    target          = google_compute_security_policy.app["app"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman" }
  }

  override_resource {
    target          = google_compute_security_policy.app["predns"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-predns" }
  }

  assert {
    condition = (
      one(google_compute_backend_service.predns[0].iap).enabled &&
      one(google_compute_backend_service.predns[0].backend).group == google_compute_region_network_endpoint_group.predns[0].id &&
      one(google_compute_region_network_endpoint_group.predns[0].cloud_run).service == google_cloud_run_v2_service.app.name &&
      google_compute_region_network_endpoint_group.predns[0].network_endpoint_type == "SERVERLESS" &&
      google_compute_backend_service.predns[0].security_policy == google_compute_security_policy.app["predns"].id &&
      google_compute_backend_service.predns[0].security_policy != google_compute_backend_service.app.security_policy &&
      length(google_compute_backend_service_iam_member.predns_ci) == 0 &&
      toset([for grant in google_iap_web_backend_service_iam_member.predns : grant.member]) == var.predns_iap_access_members &&
      alltrue([for grant in google_iap_web_backend_service_iam_member.predns :
      grant.role == "roles/iap.httpsResourceAccessor" && grant.web_backend_service == google_compute_backend_service.predns[0].name]) &&
      google_iap_settings.predns_programmatic_access[0].name == "projects/123456789012/iap_web/compute/services/987654325" &&
      toset(one(one(google_iap_settings.predns_programmatic_access[0].access_settings).oauth_settings).programmatic_clients) == toset([var.iap_programmatic_client_id]) &&
      output.predns_backend_iap_audience == var.predns_iap_audience &&
      one([for env in google_cloud_run_v2_service.app.template[0].containers[0].env : env.value if env.name == "IAP_AUDIENCE"]) == "${var.iap_audience},${output.predns_backend_iap_audience}"
    )
    error_message = "The pre-DNS backend must isolate canary grants and its WAF and send an audience accepted by the same Cloud Run app."
  }

  assert {
    condition = (
      one(google_compute_backend_service.app.log_config).enable &&
      one(google_compute_backend_service.app.log_config).sample_rate == 1 &&
      length([for rule in google_compute_security_policy.app["app"].rule : rule if rule.priority == 10 && rule.action == "deny(502)" && !rule.preview]) == 1 &&
      toset(google_compute_security_policy.app["predns"].rule) == toset([
        for rule in google_compute_security_policy.app["app"].rule : rule if rule.priority != 1020
      ])
    )
    error_message = "Log every primary request and keep both host write denies and the primary-only paging probe rule."
  }

  assert {
    condition = alltrue([
      for key in ["app", "predns", "dc-api"] :
      one([
        for rule in google_compute_security_policy.app[key].rule :
        rule.priority == 2000 && !rule.preview &&
        one(rule.match).versioned_expr == "SRC_IPS_V1" &&
        toset(one(one(rule.match).config).src_ip_ranges) == toset(["*"]) &&
        one(rule.rate_limit_options).enforce_on_key == "IP" &&
        one(rule.rate_limit_options).conform_action == "allow" &&
        one(rule.rate_limit_options).exceed_action == "deny(429)" &&
        one(one(rule.rate_limit_options).rate_limit_threshold).count == 1200 &&
        one(one(rule.rate_limit_options).rate_limit_threshold).interval_sec == 30
        if rule.action == "throttle"
      ])
    ])
    error_message = "Each primary, pre-DNS, and DC API policy must throttle all sources by IP after its deny rules."
  }

  assert {
    condition = one([
      for rule in google_compute_security_policy.app["dc-verification"].rule :
      rule.priority == 2000 && !rule.preview &&
      one(one(rule.match).expr).expression == "has(request.headers['host']) && request.headers['host'].lower() == \"verify.snowman.example.org\" && (request.method == 'GET' || request.method == 'HEAD') && request.path.matches('^/(user/[0-9]+|app/info)$')" &&
      one(rule.rate_limit_options).enforce_on_key == "IP" &&
      one(rule.rate_limit_options).conform_action == "allow" &&
      one(rule.rate_limit_options).exceed_action == "deny(429)" &&
      one(one(rule.rate_limit_options).rate_limit_threshold).count == 1200 &&
      one(one(rule.rate_limit_options).rate_limit_threshold).interval_sec == 30
      if rule.action == "throttle"
    ])
    error_message = "Approved DC verification reads and the synthetic probe must share a single source-IP quota at the configured API threshold."
  }

  assert {
    condition = (
      one([for host in google_compute_url_map.app.host_rule : one(host.hosts) if host.path_matcher == "snowman-predns"]) == "preflight.snowman.example.org" &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman-predns"]) == google_compute_backend_service.predns[0].id &&
      one([for matcher in google_compute_url_map.app.path_matcher : one(matcher.path_rule).paths if matcher.name == "snowman-predns"]) == toset(["/health"]) &&
      one([for matcher in google_compute_url_map.app.path_matcher : one(matcher.path_rule).service if matcher.name == "snowman-predns"]) == google_compute_backend_service.dc_health[0].id &&
      { for test in google_compute_url_map.app.test : test.path => test.service if test.host == "preflight.snowman.example.org" } == {
        "/health"       = google_compute_backend_service.dc_health[0].id
        "/health/other" = google_compute_backend_service.predns[0].id
        "/user/1"       = google_compute_backend_service.predns[0].id
      } &&
      one(one(google_compute_managed_ssl_certificate.app["preflight.snowman.example.org"].managed).domains) == "preflight.snowman.example.org" &&
      contains(google_compute_target_https_proxy.app.ssl_certificates, google_compute_managed_ssl_certificate.app["preflight.snowman.example.org"].id)
    )
    error_message = "The pre-DNS host must attach its certificate, use the active health backend for exact /health only, and send API traffic only to the pre-DNS IAP backend."
  }

  assert {
    condition = (
      one(google_monitoring_uptime_check_config.health.monitored_resource).labels.host == "new.snowman.example.org" &&
      one(google_monitoring_uptime_check_config.health.http_check).path == "/health" &&
      one([for route in google_compute_url_map.app.test : route.service if route.host == "new.snowman.example.org" && route.path == "/health"]) == google_compute_backend_service.dc_health[0].id &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://new.snowman.example.org/app/info" &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).environment_variables["IAP_READ_URL"] == "https://verify.snowman.example.org/app/info"
    )
    error_message = "Keep uptime on primary /health through the DC route move and keep both signed-in probes on their own hostnames when a pre-DNS host is configured."
  }

  assert {
    condition = (
      one([for rule in google_compute_security_policy.app["dc-verification"].rule : rule.action if rule.priority == 2147483647]) == "deny(403)" &&
      alltrue([for rule in google_compute_security_policy.app["dc-verification"].rule : rule.action != "allow"])
    )
    error_message = "The DC verification policy must remain read-only when public API traffic routes to DC."
  }

  assert {
    condition = (
      google_compute_url_map.app.default_service == google_compute_backend_service.app.id &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman"]) == google_compute_backend_service.dc_api[0].id &&
      toset(one([for host in google_compute_url_map.app.host_rule : host.hosts if host.path_matcher == "snowman-retained-api"])) == toset(["old.snowman.example.org"]) &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman-retained-api"]) == google_compute_backend_service.dc_api[0].id &&
      { for test in google_compute_url_map.app.test : test.path => test.service if test.host == "old.snowman.example.org" } == {
        "/user/1" = google_compute_backend_service.dc_api[0].id
        "/health" = google_compute_backend_service.dc_api[0].id
      } &&
      one([for matcher in google_compute_url_map.app.path_matcher : one(matcher.path_rule).service if matcher.name == "snowman"]) == google_compute_backend_service.dc_health[0].id &&
      { for test in google_compute_url_map.app.test : test.path => test.service if test.host == var.domain } == {
        "/user/1"       = google_compute_backend_service.dc_api[0].id
        "/health/other" = google_compute_backend_service.dc_api[0].id
        "/health"       = google_compute_backend_service.dc_health[0].id
      } &&
      one([for test in google_compute_url_map.app.test : test.service if test.host == "verify.snowman.example.org" && test.path == "/user/1"]) == google_compute_backend_service.dc_verification[0].id
    )
    error_message = "Failback must update the primary hostname's route and test expectations together without changing the unmatched-host default or verification route."
  }

  assert {
    condition = (
      google_compute_backend_service.dc_api[0].iap[0].enabled &&
      google_compute_backend_service.dc_api[0].security_policy == google_compute_security_policy.app["dc-api"].id &&
      google_compute_backend_service.dc_verification[0].security_policy == google_compute_security_policy.app["dc-verification"].id &&
      one(one(google_compute_backend_service.dc_api[0].tls_settings).subject_alt_names).dns_name == var.dc_failback.verification_domain &&
      one(google_compute_backend_service.dc_api[0].tls_settings).sni == var.dc_failback.verification_domain &&
      one(one(google_compute_backend_service.dc_health[0].tls_settings).subject_alt_names).dns_name == var.dc_failback.verification_domain &&
      one(google_compute_backend_service.dc_health[0].tls_settings).sni == var.dc_failback.verification_domain
    )
    error_message = "Keep both active DC backend TLS identities pinned to the verification hostname rather than the public API hostname."
  }

  assert {
    condition = (
      one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).web_backend_service == google_compute_backend_service.dc_api[0].name &&
      one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).role == "roles/iap.httpsResourceAccessor" &&
      one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).member == "serviceAccount:${var.iap_synthetic_probe_service_account_email}" &&
      one(one(google_iap_web_backend_service_iam_member.dc_api_synthetic_probe).condition).expression == "request.path == \"/app/info\"" &&
      one([
        for rule in google_compute_security_policy.app["dc-api"].rule : one(one(rule.match).expr).expression
        if rule.action == "deny(403)" && rule.priority == 1020
      ]) == "request.path == '/app/info' && request.method != 'GET' && request.method != 'HEAD'" &&
      one([for rule in google_compute_security_policy.app["dc-api"].rule : rule.action if rule.priority == 2147483647]) == "allow"
    )
    error_message = "The paging probe must have exact /app/info access on the routed DC API backend, with Cloud Armor allowing only GET and HEAD on that path."
  }

  assert {
    condition = (
      google_monitoring_alert_policy.app_backend_5xx.enabled &&
      one(google_monitoring_alert_policy.dc_api_backend_5xx).enabled &&
      alltrue([for name, policy in {
        (google_compute_backend_service.app.name)       = google_monitoring_alert_policy.app_backend_5xx
        (google_compute_backend_service.dc_api[0].name) = one(google_monitoring_alert_policy.dc_api_backend_5xx)
        } : length(policy.conditions) == 1 && alltrue([
          for condition in policy.conditions :
          contains(split(" AND ", one(condition.condition_threshold).denominator_filter), "resource.label.backend_target_name = \"${name}\"") &&
          one(condition.condition_threshold).filter == "${one(condition.condition_threshold).denominator_filter} AND metric.label.response_code_class = \"500\""
        ])
      ])
    )
    error_message = "Keep the Cloud Run alert unchanged and create a separate DC API alert when routing moves."
  }

  assert {
    condition = (
      toset(one(one(one(google_iap_settings.dc_api_programmatic_access).access_settings).oauth_settings).programmatic_clients) == toset([var.iap_programmatic_client_id]) &&
      toset(one(one(one(google_iap_settings.dc_programmatic_access).access_settings).oauth_settings).programmatic_clients) == toset([var.iap_programmatic_client_id]) &&
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_AUDIENCE"] == var.iap_programmatic_client_id &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).environment_variables["IAP_AUDIENCE"] == var.iap_programmatic_client_id
    )
    error_message = "Both probes must mint caller ID tokens for the shared OAuth client registered on the two distinct DC IAP backends, not for their assertion audiences."
  }

  assert {
    condition = (
      one(google_cloudfunctions2_function.iap_probe["read"].service_config).environment_variables["IAP_READ_URL"] == "https://new.snowman.example.org/app/info" &&
      one(google_cloudfunctions2_function.iap_probe["dc"].service_config).environment_variables["IAP_READ_URL"] == "https://verify.snowman.example.org/app/info" &&
      google_monitoring_alert_policy.iap_probe["read"].enabled &&
      toset(keys(google_monitoring_alert_policy.iap_probe)) == toset(["read"]) &&
      strcontains(one(one(google_monitoring_slo.availability.request_based_sli).good_total_ratio).total_service_filter, "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"") &&
      strcontains(one(one(google_monitoring_slo.latency.request_based_sli).distribution_cut).distribution_filter, "resource.label.backend_target_name = \"${google_compute_backend_service.app.name}\"") &&
      alltrue([
        for policy in google_monitoring_alert_policy.slo_burn :
        strcontains(one(one(policy.conditions).condition_prometheus_query_language).query, "backend_target_name=\"${google_compute_backend_service.app.name}\"")
      ])
    )
    error_message = "After API failback, the existing paging probe must stay on the primary hostname while the SLOs and burn alerts remain Cloud Run-only."
  }

  assert {
    condition     = length(output.maintenance_snooze_policy_names) == 6
    error_message = "Routing the API to DC must not add the separate DC 5xx policy to the freeze snooze."
  }
}

run "reject_dc_api_route_without_verification_backend" {
  command = plan

  variables {
    api_rate_limit = { count = 1200, interval_sec = 60 }
    dc_failback = {
      ip_address = "10.80.2.25"
      port       = 8090
      zone       = "us-central1-a"
      route_api  = true
    }
  }

  expect_failures = [var.dc_failback]
}

run "reject_dc_api_route_without_api_throttle" {
  command = plan

  variables {
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
      route_health        = true
      route_api           = true
      api_read_only       = true
    }
  }

  expect_failures = [var.api_rate_limit]
}

run "reject_dc_api_writes_before_failback_canary_verification" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
      route_health        = true
      route_api           = true
    }
  }

  expect_failures = [var.dc_failback]
}

run "restore_read_only_dc_routes_after_failed_cloud_run_return" {
  command = plan

  variables {
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    return_api_read_only                      = true
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324"
      route_health            = true
      route_api               = true
      api_read_only           = true
      write_canary_verified   = false
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_health[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-health" }
  }

  override_resource {
    target          = google_compute_security_policy.app["dc-api"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-dc-api" }
  }

  assert {
    condition = (
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman"]) == google_compute_backend_service.dc_api[0].id &&
      one(flatten([for matcher in google_compute_url_map.app.path_matcher : [for rule in matcher.path_rule : rule.service if one(rule.paths) == "/health"] if matcher.name == "snowman"])) == google_compute_backend_service.dc_health[0].id &&
      one([for rule in google_compute_security_policy.app["dc-api"].rule : rule.action == "deny(502)" && !rule.preview if rule.priority == 10]) &&
      length(google_compute_backend_service.dc_writer) == 0
    )
    error_message = "A failed return must allow both routes to be restored to DC with writes fenced and no canary backend."
  }
}

run "reject_dc_health_route_without_verification_backend" {
  command = plan

  variables {
    dc_failback = {
      ip_address   = "10.80.2.25"
      port         = 8090
      zone         = "us-central1-a"
      route_health = true
    }
  }

  expect_failures = [google_compute_backend_service.dc_health]
}

run "reject_dc_verification_without_migration_operators" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_verification_iap_members               = []
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
    }
  }

  expect_failures = [var.dc_verification_iap_members, check.dc_iap_audience]
}

run "reject_dc_verification_on_application_domain" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "SNOWMAN.example.org"
    }
  }

  expect_failures = [var.dc_failback]
}

run "accept_maximum_backend_5xx_duration" {
  command = plan

  variables {
    app_backend_5xx_duration_seconds = 89940
  }

  assert {
    condition     = one(one(google_monitoring_alert_policy.app_backend_5xx.conditions).condition_threshold).duration == "89940s"
    error_message = "The retest window may use all but one minute of the 25-hour evaluation period."
  }
}

run "reject_backend_5xx_duration_above_limit" {
  command = plan

  variables {
    app_backend_5xx_duration_seconds = 90000
  }

  expect_failures = [var.app_backend_5xx_duration_seconds]
}

run "bootstrap_iap_backend_before_its_audience_is_known" {
  command = plan

  plan_options {
    target = [google_compute_backend_service.app]
  }

  variables {
    iap_audience = "/projects/0/global/backendServices/0"
  }

  assert {
    condition = (
      google_compute_backend_service.app.iap[0].enabled &&
      one([
        for env in google_cloud_run_v2_service.app.template[0].containers[0].env :
        env.value if env.name == "IAP_AUDIENCE"
      ]) == "/projects/0/global/backendServices/0"
    )
    error_message = "The targeted bootstrap must plan the IAP backend and app with a nonmatching temporary audience."
  }
}

run "reject_iap_audience_with_backend_name" {
  command = plan

  variables {
    iap_audience = "/projects/123456789012/global/backendServices/snowman"
  }

  expect_failures = [var.iap_audience]
}

run "reject_malformed_dc_iap_audience_entry" {
  command = plan

  variables {
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"
    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/snowman"
    }
  }

  expect_failures = [var.dc_failback]
}

run "warn_when_iap_backend_replacement_makes_audience_stale" {
  command = plan

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  expect_failures = [check.iap_audience]
}

run "reject_app_without_iap_audience" {
  command = plan

  variables {
    iap_audience = null
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "reject_public_iap_grant" {
  command = plan

  variables {
    iap_access_members = ["allUsers"]
  }

  expect_failures = [var.iap_access_members]
}

run "reject_mutable_image_tags" {
  command = plan

  variables {
    app_image       = "us-central1-docker.pkg.dev/snowman-test/snowman/app:mutable"
    liquibase_image = "us-central1-docker.pkg.dev/snowman-test/snowman/liquibase:mutable"
  }

  expect_failures = [var.app_image, var.liquibase_image]
}

run "bootstrap_without_broker_secret_versions" {
  command = plan

  plan_options {
    target = [
      google_artifact_registry_repository.snowman,
      google_secret_manager_secret.app,
      google_sql_database_instance.snowman,
      google_service_account.run,
      google_project_iam_member.cloud_sql,
      google_sql_user.runtime,
      google_project_iam_audit_config.data_access,
      google_compute_subnetwork.run,
      google_compute_network_peering_routes_config.private_services,
      module.ha_vpn,
    ]
  }

  variables {
    iap_audience               = null
    broker_secret_versions     = null
    jms_broker_url             = null
    client_system_projects_url = null
    private_services_range = {
      address       = "10.92.0.0"
      prefix_length = 20
    }
  }

  override_resource {
    target          = google_service_account.run["app"]
    override_during = plan
    values          = { member = "serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com" }
  }

  override_resource {
    target          = google_service_account.run["liquibase"]
    override_during = plan
    values          = { member = "serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com" }
  }

  assert {
    condition     = length(google_secret_manager_secret.app) == 2
    error_message = "Bootstrap must create both secret containers before their versions exist."
  }

  assert {
    condition     = toset(keys(google_sql_user.runtime)) == toset(["app", "liquibase"])
    error_message = "The staging bootstrap must register both runtime IAM database users before CI runs."
  }

  assert {
    condition = toset([
      for grant in google_project_iam_member.cloud_sql : "${grant.role} ${grant.member}"
      ]) == toset([
      "roles/cloudsql.client serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com",
      "roles/cloudsql.instanceUser serviceAccount:snowman-app@snowman-test.iam.gserviceaccount.com",
      "roles/cloudsql.client serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com",
      "roles/cloudsql.instanceUser serviceAccount:snowman-liquibase@snowman-test.iam.gserviceaccount.com",
    ])
    error_message = "Staging bootstrap must grant Cloud SQL connection and IAM login to both workloads."
  }

  assert {
    condition = alltrue([
      for service in ["cloudsql.googleapis.com", "secretmanager.googleapis.com"] : try(
        output.data_access_audit_log_types[service] == toset(["ADMIN_READ", "DATA_READ", "DATA_WRITE"]),
        false
      )
    ])
    error_message = "The targeted staging bootstrap must configure Cloud SQL and Secret Manager data access audit logging."
  }

  assert {
    condition = output.vpn_tunnel_names == null || output.vpn_advertised_cidrs == null ? false : (
      toset(output.vpn_tunnel_names) == toset(["snowman-dc-0", "snowman-dc-1"]) &&
      contains(output.vpn_advertised_cidrs, "10.92.0.0/20") &&
      google_compute_network_peering_routes_config.private_services.export_custom_routes
    )
    error_message = "The targeted staging bootstrap must advertise the private services range over HA VPN and export DC routes to Cloud SQL."
  }
}

run "reject_app_without_broker_secret_versions" {
  command = plan

  variables {
    broker_secret_versions = null
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "reject_broker_url_userinfo" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://fixture-user:fixture-password@broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_url_password_parameter" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&jms.Password=fixture"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_url_username_parameter" {
  command = plan

  variables {
    jms_broker_url = "ssl://broker.example.org:61617?username=fixture"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_url_encoded_parameter" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&%70assword=fixture"
  }

  expect_failures = [var.jms_broker_url]
}

run "accept_broker_tls_endpoint" {
  command = plan

  variables {
    jms_broker_url = "ssl://broker.example.org:61617"
  }
}

run "accept_broker_loopback_transport" {
  command = plan

  variables {
    jms_broker_url = "tcp://127.23.42.5:61616"
  }
}

run "reject_uppercase_broker_transport" {
  command = plan

  variables {
    jms_broker_url = "SSL://broker.example.org:61617"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_uppercase_broker_failover_scheme" {
  command = plan

  variables {
    jms_broker_url = "FAILOVER:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_uppercase_broker_failover_member_scheme" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617,SSL://backup.example.org:61617)?reconnectSupported=false&updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_socket_hostname_verification_disabled" {
  command = plan

  variables {
    jms_broker_url = "ssl://broker.example.org:61617?socket.VERIFYHOSTNAME=FaLsE"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_member_hostname_verification_disabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617,ssl://backup.example.org:61617?verifyHostName=false)?reconnectSupported=false&updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_nested_hostname_verification_disabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&nested.socket.verifyHostName=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_member_hostname_verification_non_boolean" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617?transport.verifyHostName=truex)?reconnectSupported=false&updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_nested_hostname_verification_empty" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&nested.transport.VERIFYHOSTNAME="
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_hostname_verification_uppercase_value" {
  command = plan

  variables {
    jms_broker_url = "ssl://broker.example.org:61617?verifyHostName=TRUE"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_hostname_verification_semicolon_suffix" {
  command = plan

  variables {
    jms_broker_url = "ssl://broker.example.org:61617?socket.verifyHostName=true;yes"
  }

  expect_failures = [var.jms_broker_url]
}

run "accept_broker_hostname_verification_enabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617?socket.verifyHostName=true)?reconnectSupported=false&updateURIsSupported=false&rebalanceUpdateURIs=false&nested.verifyHostName=true"
  }
}

run "reject_broker_remote_plaintext" {
  command = plan

  variables {
    jms_broker_url = "tcp://broker.example.org:61616"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_mixed_failover_transports" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617,tcp://backup.example.org:61616)?reconnectSupported=false&updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_dynamic_failover_endpoints" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&updateURIsURL=file:/broker-list"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_without_uri_updates_disabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_member_option_instead_of_disabling_uri_updates" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617?updateURIsSupported=false)?reconnectSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_with_uri_updates_enabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&updateURIsSupported=true"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_with_uri_update_rebalancing" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?reconnectSupported=false&updateURIsSupported=false&rebalanceUpdateURIs=TrUe"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_without_reconnect_disabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?updateURIsSupported=false"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_broker_failover_with_reconnect_enabled" {
  command = plan

  variables {
    jms_broker_url = "failover:(ssl://broker.example.org:61617)?updateURIsSupported=false&reconnectSupported=true"
  }

  expect_failures = [var.jms_broker_url]
}

run "reject_app_without_broker_url" {
  command = plan

  variables {
    jms_broker_url = null
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "accept_client_system_localhost_http" {
  command = plan

  variables {
    client_system_projects_url = "http://LOCALHOST.:8080/client/{clientId}/projects"
  }
}

run "accept_client_system_ipv4_loopback_http" {
  command = plan

  variables {
    client_system_projects_url = "http://127.23.42.5/client/{clientId}/projects"
  }
}

run "accept_client_system_ipv6_loopback_http" {
  command = plan

  variables {
    client_system_projects_url = "http://[::1]/client/{clientId}/projects"
  }
}

run "reject_client_system_dotted_ipv4_mapped_ipv6_host" {
  command = plan

  variables {
    client_system_projects_url = "https://[::ffff:1.2.3.4]/client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "accept_client_system_hex_ipv4_mapped_ipv6_host_over_https" {
  command = plan

  variables {
    client_system_projects_url = "https://[::ffff:102:304]/client/{clientId}/projects"
  }
}

run "accept_client_system_https_with_noncredential_query" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?sort=name&page=2"
  }
}

run "accept_client_system_query_words_containing_credential_substrings" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/projects?design=compact&keyword=active&clientId={clientId}"
  }
}

run "accept_client_system_url_valid_percent_escapes" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects%2Farchived?filter=one%20two%2fthree"
  }
}

run "accept_client_system_url_java_query_and_fragment_characters" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/café?filter=[été]?ref#section[1]"
  }
}

run "reject_client_system_url_query_pipe" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one|two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_caret" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one^two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_backtick" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one`two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_less_than" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one<two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_greater_than" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one>two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_quote" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one\"two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_backslash" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one\\two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_path_open_bracket" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects[1"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_path_close_bracket" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects1]"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_non_ascii_space" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one\u00a0two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_query_non_ascii_control" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=one\u0085two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_extra_fragment_delimiter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects#one#two"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_unescaped_space" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/project list"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_bare_percent" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects%"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_short_percent_escape" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=%4"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_non_hex_percent_escape" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?filter=%zz"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_userinfo_with_password" {
  command = plan

  variables {
    client_system_projects_url = "https://fixture-user:fixture-password@client-system.example.org/client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_username_only_userinfo" {
  command = plan

  variables {
    client_system_projects_url = "https://fixture-user@client-system.example.org/client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_credential_query" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?sort=name&ApI_KeY=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_url_encoded_credential_query" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?%74oken=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_access_token_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?access_token=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_camel_case_api_key_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?apiKey=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_camel_case_token_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?accessToken=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_authentication_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?request_AuTh=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_signature_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?X-Amz-SiGnAtUrE=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_short_signature_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?X-Amz-sIg=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_bare_sig_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?sig=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_dot_delimited_signature_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?x.signature=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_credential_query_parameter" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/client/{clientId}/projects?X-Amz-CrEdEnTiAl=fixture"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_remote_http" {
  command = plan

  variables {
    client_system_projects_url = "http://localhost.example.org/client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_nonloopback_ipv6_http" {
  command = plan

  variables {
    client_system_projects_url = "http://[::2]/client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_missing_host" {
  command = plan

  variables {
    client_system_projects_url = "https:///client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_out_of_range_port" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org:65536/client/{clientId}/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_duplicate_client_id_in_query" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/projects?client={clientId}&filter={clientId}"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_without_client_id" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/projects"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_client_id_in_fragment_only" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/projects#{clientId}"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_extra_template_placeholder" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/{clientId}/{other}"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_client_id_placeholder_with_pattern" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/{clientId}/projects?filter={clientId:digits}"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_stray_opening_brace" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/{clientId}/projects?filter={"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_client_system_stray_closing_brace" {
  command = plan

  variables {
    client_system_projects_url = "https://client-system.example.org/{clientId}/projects?filter=}"
  }

  expect_failures = [var.client_system_projects_url]
}

run "reject_app_without_client_system_url" {
  command = plan

  variables {
    client_system_projects_url = null
  }

  expect_failures = [google_cloud_run_v2_service.app]
}

run "reject_unpinned_broker_credentials" {
  command = plan

  variables {
    broker_secret_versions = {
      JMS_USERNAME = "2"
      JMS_PASSWORD = "latest"
    }
  }

  expect_failures = [var.broker_secret_versions]
}

run "overlap_certificates_for_hostname_cutover" {
  command = plan

  variables {
    additional_certificate_domains = ["new.snowman.example.org"]
  }

  override_resource {
    target          = google_compute_backend_service.app
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman", generated_id = 987654321 }
  }

  assert {
    condition = (
      toset(keys(google_compute_managed_ssl_certificate.app)) == toset(["snowman.example.org", "new.snowman.example.org"]) &&
      length(google_compute_target_https_proxy.app.ssl_certificates) == 2
    )
    error_message = "The HTTPS proxy must keep both hostname certificates attached during cutover."
  }

  assert {
    condition = (
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "snowman-retained-api"]) == google_compute_backend_service.app.id &&
      toset([for test in google_compute_url_map.app.test : test.path if test.host == "new.snowman.example.org" && test.service == google_compute_backend_service.app.id]) == toset(["/user/1", "/health"])
    )
    error_message = "Retained hostnames and their URL-map tests must point back to the Cloud Run API when DC API routing is off."
  }
}

run "reject_predns_hostname_collision" {
  command = plan

  variables {
    additional_certificate_domains = ["old.snowman.example.org"]
    predns_hostname                = "OLD.snowman.example.org"
    predns_iap_access_members      = ["user:snowman-canary@example.org"]
    predns_iap_audience            = "/projects/123456789012/global/backendServices/987654325"
  }

  expect_failures = [var.predns_hostname]
}

run "grant_ci_backend_reader_on_optional_predns_backend" {
  command = plan

  variables {
    predns_hostname                 = "preflight.snowman.example.org"
    predns_iap_access_members       = ["user:snowman-canary@example.org"]
    predns_iap_audience             = "/projects/123456789012/global/backendServices/987654325"
    ci_deploy_service_account_email = "github-deploy@snowman-test.iam.gserviceaccount.com"
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 987654325 }
  }

  override_resource {
    target          = google_project_iam_custom_role.ci_backend_reader[0]
    override_during = plan
    values          = { name = "projects/snowman-test/roles/snowmanCiBackendReader" }
  }

  assert {
    condition = (
      one(google_project_iam_custom_role.ci_backend_reader).permissions == toset(["compute.backendServices.get"]) &&
      one(google_compute_backend_service_iam_member.predns_ci).project == var.project_id &&
      one(google_compute_backend_service_iam_member.predns_ci).name == google_compute_backend_service.predns[0].name &&
      one(google_compute_backend_service_iam_member.predns_ci).name == "snowman-predns" &&
      one(google_compute_backend_service_iam_member.predns_ci).role == one(google_project_iam_custom_role.ci_backend_reader).name &&
      one(google_compute_backend_service_iam_member.predns_ci).member == "serviceAccount:${var.ci_deploy_service_account_email}"
    )
    error_message = "Grant the configured CI identity only backendServices.get on the optional pre-DNS backend."
  }
}

run "deny_predns_writes_after_promotion_without_cutover_fences" {
  command = plan

  variables {
    predns_hostname                           = "preflight.snowman.example.org"
    predns_iap_access_members                 = ["serviceAccount:predns-verifier@snowman-test.iam.gserviceaccount.com"]
    predns_iap_audience                       = "/projects/123456789012/global/backendServices/987654325"
    maintenance_mode                          = false
    cutover_reverse_replication_verified      = true
    cutover_reverse_replication_instance_name = "snowman-mysql"
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-predns", generated_id = 987654325 }
  }

  override_resource {
    target          = google_compute_region_network_endpoint_group.predns[0]
    override_during = plan
    values          = { id = "projects/snowman-test/regions/us-central1/networkEndpointGroups/snowman-predns" }
  }

  override_resource {
    target          = google_compute_security_policy.app["predns"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-predns" }
  }

  assert {
    condition = (
      toset(keys(google_iap_web_backend_service_iam_member.predns)) == var.predns_iap_access_members &&
      alltrue([for grant in google_iap_web_backend_service_iam_member.predns :
        grant.role == "roles/iap.httpsResourceAccessor" &&
        one(grant.condition).expression == "request.host == \"preflight.snowman.example.org\" && (request.path == \"/client/12\" || request.path == \"/user/34\")"
      ])
    )
    error_message = "Pre-DNS IAP must admit only configured principals on the exact host and read-probe paths."
  }

  assert {
    condition = (
      google_compute_backend_service.predns[0].security_policy == google_compute_security_policy.app["predns"].id &&
      one([
        for rule in google_compute_security_policy.app["predns"].rule : one(one(rule.match).expr).expression
        if rule.priority == 10 && rule.action == "deny(502)" && !rule.preview
      ]) == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
    )
    error_message = "Pre-DNS must deny writes after promotion even without the cutover or return fences."
  }
}

run "reject_predns_probe_path_that_is_not_an_exact_read_fixture" {
  command = plan

  variables {
    predns_hostname           = "preflight.snowman.example.org"
    predns_iap_access_members = ["user:snowman-canary@example.org"]
    predns_read_probe_paths   = ["/user/34/delete"]
    predns_iap_audience       = "/projects/123456789012/global/backendServices/987654325"
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 987654325 }
  }

  expect_failures = [var.predns_read_probe_paths]
}

run "fence_predns_and_primary_for_return" {
  command = plan

  variables {
    predns_hostname           = "preflight.snowman.example.org"
    predns_iap_access_members = ["user:snowman-canary@example.org"]
    predns_iap_audience       = "/projects/123456789012/global/backendServices/987654325"
    return_api_read_only      = true
    api_rate_limit            = { count = 1200, interval_sec = 60 }
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 987654325 }
  }

  override_resource {
    target          = google_compute_security_policy.app["app"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman" }
  }

  override_resource {
    target          = google_compute_security_policy.app["predns"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-predns" }
  }

  assert {
    condition = alltrue([
      for key in ["app", "predns"] :
      try(one([
        for rule in google_compute_security_policy.app[key].rule : one(one(rule.match).expr).expression
        if rule.priority == 10 && rule.action == "deny(502)" && !rule.preview
      ]), null) == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
    ])
    error_message = "Both Cloud Run API policies must deny writes and the legacy project-delete path during return."
  }

  assert {
    condition = (
      length(google_project_iam_member.cloud_sql) == 4 &&
      alltrue([
        for key in ["app", "predns"] :
        toset([for rule in google_compute_security_policy.app[key].rule : rule.priority if rule.action == "deny(502)"]) == toset([10])
      ])
    )
    error_message = "After dropping the forced deny, both API policies must retain only the return deny and all four IAM grants."
  }
}

run "overlap_forced_and_method_specific_api_denies" {
  command = plan

  variables {
    predns_hostname                        = "preflight.snowman.example.org"
    predns_iap_access_members              = ["user:snowman-canary@example.org"]
    predns_iap_audience                    = "/projects/123456789012/global/backendServices/987654325"
    api_rate_limit                         = { count = 1200, interval_sec = 60 }
    forced_failback_fence                  = true
    restore_workload_iam_under_forced_deny = true
    return_api_read_only                   = true
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 987654325 }
  }

  assert {
    condition = (
      length(google_project_iam_member.cloud_sql) == 4 &&
      alltrue([
        for key in ["app", "predns"] :
        toset([for rule in google_compute_security_policy.app[key].rule : rule.priority if rule.action == "deny(502)"]) == toset([0, 10]) &&
        try(one([
          for rule in google_compute_security_policy.app[key].rule : one(one(rule.match).expr).expression
          if rule.priority == 10
        ]), null) == "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
      ])
    )
    error_message = "Installing the return deny must retain the forced deny and restored IAM on both API hosts."
  }
}

run "reject_public_predns_access" {
  command = plan

  variables {
    predns_hostname           = "preflight.snowman.example.org"
    predns_iap_access_members = ["allAuthenticatedUsers"]
    predns_iap_audience       = "/projects/123456789012/global/backendServices/987654325"
  }

  override_resource {
    target          = google_compute_backend_service.predns[0]
    override_during = plan
    values          = { generated_id = 987654325 }
  }

  expect_failures = [var.predns_iap_access_members]
}

run "detach_drained_certificate_before_deletion" {
  command = plan

  variables {
    domain                       = "new.snowman.example.org"
    detached_certificate_domains = ["snowman.example.org"]
  }

  assert {
    condition = (
      toset(keys(google_compute_managed_ssl_certificate.app)) == toset(["snowman.example.org", "new.snowman.example.org"]) &&
      length(google_compute_target_https_proxy.app.ssl_certificates) == 1
    )
    error_message = "Draining an old certificate must detach it without deleting it in the same apply."
  }
}

run "attach_only_primary_cutover_certificate" {
  command = plan

  variables {
    primary_cutover_certificate_name = "snowman-primary-cutover"
    additional_certificate_domains   = ["retained.snowman.example.org"]
  }

  override_data {
    target          = data.google_compute_ssl_certificate.primary_cutover[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/sslCertificates/snowman-primary-cutover" }
  }

  override_data {
    target          = data.external.primary_cutover_certificate[0]
    override_during = plan
    values          = { result = { valid = "true" } }
  }

  override_resource {
    target          = google_compute_managed_ssl_certificate.app["snowman.example.org"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/sslCertificates/primary" }
  }

  override_resource {
    target          = google_compute_managed_ssl_certificate.app["retained.snowman.example.org"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/sslCertificates/retained" }
  }

  assert {
    condition = google_compute_target_https_proxy.app.ssl_certificates == tolist([
      google_compute_managed_ssl_certificate.app["snowman.example.org"].id,
      google_compute_managed_ssl_certificate.app["retained.snowman.example.org"].id,
      data.google_compute_ssl_certificate.primary_cutover[0].id,
    ])
    error_message = "The temporary certificate must be appended without replacing the managed certificates."
  }

  assert {
    condition     = data.external.primary_cutover_certificate[0].query.domain == var.domain
    error_message = "Certificate validation must use the primary hostname."
  }
}

run "reject_cutover_certificate_with_wrong_scope" {
  command = plan

  variables {
    primary_cutover_certificate_name = "snowman-primary-cutover"
  }

  override_data {
    target          = data.external.primary_cutover_certificate[0]
    override_during = plan
    values          = { result = { valid = "false" } }
  }

  expect_failures = [google_compute_target_https_proxy.app]
}

run "configure_separate_iap_dc_writer_replacements" {
  command = plan

  variables {
    cutover_api_read_only                     = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"

    dc_failback = {
      ip_address              = "10.80.2.25"
      port                    = 8090
      zone                    = "us-central1-a"
      verification_domain     = "verify.snowman.example.org"
      configured_iap_audience = "/projects/123456789012/global/backendServices/987654321,/projects/123456789012/global/backendServices/987654322,/projects/123456789012/global/backendServices/987654324,/projects/123456789012/global/backendServices/987654326"
    }

    dc_writer_replacement = {
      hostname    = "writers.snowman.example.org"
      iap_members = ["serviceAccount:client-writer@snowman-test.iam.gserviceaccount.com"]
    }
  }

  override_resource {
    target          = google_compute_backend_service.dc_verification[0]
    override_during = plan
    values          = { generated_id = 987654322 }
  }

  override_resource {
    target          = google_compute_backend_service.dc_writer[0]
    override_during = plan
    values          = { id = "projects/snowman-test/global/backendServices/snowman-dc-writer", generated_id = 987654326 }
  }

  override_resource {
    target          = google_compute_security_policy.app["dc-writer"]
    override_during = plan
    values          = { id = "projects/snowman-test/global/securityPolicies/snowman-dc-writer" }
  }

  override_resource {
    target          = google_compute_network_endpoint_group.dc_health[0]
    override_during = plan
    values          = { id = "projects/snowman-test/zones/us-central1-a/networkEndpointGroups/snowman-dc-health" }
  }

  assert {
    condition = (
      one([for host in google_compute_url_map.app.host_rule : one(host.hosts) if host.path_matcher == "dc-writer"]) == "writers.snowman.example.org" &&
      one([for matcher in google_compute_url_map.app.path_matcher : matcher.default_service if matcher.name == "dc-writer"]) == google_compute_backend_service.dc_writer[0].id &&
      one(google_compute_backend_service.dc_writer[0].iap).enabled &&
      google_compute_backend_service.dc_writer[0].security_policy == google_compute_security_policy.app["dc-writer"].id &&
      one(google_compute_backend_service.dc_writer[0].tls_settings).sni == var.dc_failback.verification_domain &&
      one(google_compute_backend_service.dc_writer[0].backend).group == google_compute_network_endpoint_group.dc_health[0].id &&
      google_compute_network_endpoint_group.dc_health[0].network_endpoint_type == "NON_GCP_PRIVATE_IP_PORT" &&
      toset([for grant in google_iap_web_backend_service_iam_member.dc_writer : grant.member]) == var.dc_writer_replacement.iap_members &&
      alltrue([for grant in google_iap_web_backend_service_iam_member.dc_writer : grant.web_backend_service == "snowman-dc-writer" && grant.role == "roles/iap.httpsResourceAccessor"]) &&
      google_iap_settings.dc_writer_programmatic_access[0].name == "projects/123456789012/iap_web/compute/services/987654326" &&
      toset(one(one(google_iap_settings.dc_writer_programmatic_access[0].access_settings).oauth_settings).programmatic_clients) == toset([var.iap_programmatic_client_id]) &&
      output.dc_writer_replacement_endpoint.iap_audience == "/projects/123456789012/global/backendServices/987654326" &&
      output.dc_app_iap_audience == var.dc_failback.configured_iap_audience
    )
    error_message = "Only inventory writers must be granted access through the dedicated TLS-authenticated DC hybrid backend and JWT audience."
  }

  assert {
    condition = one([
      for rule in google_compute_security_policy.app["dc-writer"].rule :
      rule.priority == 2000 && !rule.preview &&
      one(rule.rate_limit_options).enforce_on_key == "IP" &&
      one(one(rule.rate_limit_options).rate_limit_threshold).count == 1200 &&
      one(one(rule.rate_limit_options).rate_limit_threshold).interval_sec == 60
      if rule.action == "throttle"
    ])
    error_message = "The temporary DC writer API must also enforce the configured per-source IP throttle."
  }
}

run "reject_dc_writer_replacements_during_return" {
  command = plan

  variables {
    return_api_read_only                      = true
    api_rate_limit                            = { count = 1200, interval_sec = 60 }
    manage_app_iap_settings                   = true
    manage_dc_iap_settings                    = true
    iap_programmatic_client_id                = "123456789012-fixture.apps.googleusercontent.com"
    iap_synthetic_probe_service_account_email = "snowman-probe@snowman-test.iam.gserviceaccount.com"

    dc_failback = {
      ip_address          = "10.80.2.25"
      port                = 8090
      zone                = "us-central1-a"
      verification_domain = "verify.snowman.example.org"
    }

    dc_writer_replacement = {
      hostname    = "writers.snowman.example.org"
      iap_members = ["serviceAccount:client-writer@snowman-test.iam.gserviceaccount.com"]
    }
  }

  expect_failures = [var.dc_writer_replacement]
}
