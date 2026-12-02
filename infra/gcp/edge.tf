locals {
  synthetic_probe_path       = "/app/info"
  synthetic_probe_iap_path   = "request.path == ${jsonencode(local.synthetic_probe_path)}"
  dc_verification_armor_host = "has(request.headers['host']) && request.headers['host'].lower() == ${jsonencode(local.dc_verification_domain)}"
  dc_verification_read       = "${local.dc_verification_armor_host} && (request.method == 'GET' || request.method == 'HEAD')"
  dc_verification_read_path  = var.iap_synthetic_probe_service_account_email == null ? "^/user/[0-9]+$" : "^/(user/[0-9]+|${trimprefix(local.synthetic_probe_path, "/")})$"
  health_read                = "request.path == '${local.health_path}' && (request.method == 'GET' || request.method == 'HEAD')"
  api_policy_keys            = ["app", "predns", "dc-api", "dc-writer", "browser-canary"]
  api_read_only_expression   = "(request.method != 'GET' && request.method != 'HEAD') || request.path.urlDecode().lower().matches('^/project(;[^/]*)?/[^/]+/delete(;[^/]*)?/?$')"
  predns_deny_expression     = "request.method != 'GET' || !request.path.matches('^(${join("|", var.predns_read_probe_paths)})$')"
  primary_reader_iap_scopes = {
    for member, paths in var.primary_reader_iap_members :
    member => "request.host == ${jsonencode(lower(var.domain))} && (${join(" || ", [for path in coalesce(paths, toset([])) : "request.path == ${jsonencode(path)}"])})"
  }
  uptime_check_ip_batches = chunklist(distinct(sort([
    for checker in data.google_monitoring_uptime_check_ips.public.uptime_check_ips :
    "${checker.ip_address}/${strcontains(checker.ip_address, ":") ? 128 : 32}"
  ])), 10)
}

resource "google_compute_region_network_endpoint_group" "app" {
  name                  = "snowman"
  region                = var.region
  network_endpoint_type = "SERVERLESS"

  cloud_run {
    service = google_cloud_run_v2_service.app.name
  }
}

resource "google_compute_region_network_endpoint_group" "health" {
  name                  = "snowman-health"
  region                = var.region
  network_endpoint_type = "SERVERLESS"

  cloud_run {
    service = google_cloud_run_v2_service.app.name
  }
}

resource "google_compute_region_network_endpoint_group" "predns" {
  count                 = var.predns_hostname == null ? 0 : 1
  name                  = "snowman-predns"
  region                = var.region
  network_endpoint_type = "SERVERLESS"

  cloud_run {
    service = google_cloud_run_v2_service.app.name
  }
}

resource "google_compute_security_policy" "app" {
  for_each = setunion(
    ["app", "health"],
    local.dc_verification_domain == null ? [] : ["dc-api", "dc-verification"],
    local.dc_writer_domain == null ? [] : ["dc-writer"],
    var.predns_hostname == null ? [] : ["predns"],
    length(var.browser_writer_canary_members) == 0 ? [] : ["browser-canary"],
  )
  name = each.key == "app" ? "snowman" : "snowman-${each.key}"

  dynamic "rule" {
    for_each = each.key == "browser-canary" ? [1] : []

    content {
      action      = "deny(502)"
      priority    = 0
      description = "Keep the isolated browser listener closed except during the gated final-hostname rehearsal"

      match {
        expr {
          expression = var.browser_writer_canary_enabled ? "!has(request.headers['host']) || request.headers['host'].lower() != ${jsonencode(lower(var.domain))}" : "true"
        }
      }
    }
  }

  dynamic "rule" {
    for_each = contains(["app", "predns"], each.key) && var.forced_failback_fence ? [1] : []

    content {
      action      = "deny(502)"
      priority    = 0
      description = "Block the Cloud Run API during outage-forced failback"

      match {
        versioned_expr = "SRC_IPS_V1"
        config {
          src_ip_ranges = ["*"]
        }
      }
    }
  }

  dynamic "rule" {
    for_each = each.key == "dc-api" && try(var.dc_failback.api_read_only, false) ? [1] : []

    content {
      action      = "deny(502)"
      priority    = 10
      preview     = false
      description = "Keep the public DC API read-only until the failback write canary passes"

      match {
        expr {
          expression = local.api_read_only_expression
        }
      }
    }
  }

  dynamic "rule" {
    for_each = (each.key == "predns" || (each.key == "app" && (var.cutover_api_read_only || var.return_api_read_only))) ? [1] : []

    content {
      action      = "deny(502)"
      priority    = 10
      preview     = false
      description = each.key == "predns" ? "Keep pre-DNS restricted to exact GET probes" : "Keep the primary API temporarily read-only"

      match {
        expr {
          expression = each.key == "predns" ? local.predns_deny_expression : local.api_read_only_expression
        }
      }
    }
  }

  dynamic "rule" {
    for_each = contains(["app", "dc-api"], each.key) && length(var.primary_reader_iap_members) > 0 ? [1] : []

    content {
      action      = "deny(403)"
      priority    = 20
      preview     = false
      description = "Enforce GET and HEAD on numeric user and employee read routes"

      match {
        expr {
          expression = "request.path.matches('^/(user|employee)/[0-9]+$') && request.method != 'GET' && request.method != 'HEAD'"
        }
      }
    }
  }

  rule {
    action      = "deny(403)"
    priority    = 1000
    description = "Block SQL injection signatures"
    match {
      expr {
        expression = "evaluatePreconfiguredWaf('sqli-v33-stable', {'sensitivity': 1})"
      }
    }
  }

  rule {
    action      = "deny(403)"
    priority    = 1010
    description = "Block cross-site scripting signatures"
    match {
      expr {
        expression = "evaluatePreconfiguredWaf('xss-v33-stable', {'sensitivity': 1})"
      }
    }
  }

  rule {
    action   = contains(local.api_policy_keys, each.key) ? "allow" : "deny(403)"
    priority = 2147483647
    match {
      versioned_expr = "SRC_IPS_V1"
      config {
        src_ip_ranges = ["*"]
      }
    }
  }

  dynamic "rule" {
    for_each = each.key == "dc-verification" && var.api_rate_limit == null ? [1] : []

    content {
      action      = "allow"
      priority    = 1020
      description = "Allow the DC user verification read"

      match {
        expr {
          expression = "${local.dc_verification_read} && request.path.matches('^/user/[0-9]+$')"
        }
      }
    }

  }

  dynamic "rule" {
    for_each = each.key == "dc-verification" && var.api_rate_limit == null && var.iap_synthetic_probe_service_account_email != null ? [local.synthetic_probe_path] : []

    content {
      action      = "allow"
      priority    = 1030
      description = "Allow the synthetic read on the DC verification backend"

      match {
        expr {
          expression = "${local.dc_verification_read} && request.path == '${rule.value}'"
        }
      }
    }

  }

  dynamic "rule" {
    for_each = each.key == "dc-api" || (each.key == "app" && var.iap_synthetic_probe_service_account_email != null) ? [local.synthetic_probe_path] : []

    content {
      action      = "deny(403)"
      priority    = 1020
      description = "Allow only GET and HEAD on the synthetic probe path"

      match {
        expr {
          expression = "request.path == '${rule.value}' && request.method != 'GET' && request.method != 'HEAD'"
        }
      }
    }
  }

  dynamic "rule" {
    for_each = each.key == "health" ? [1] : []

    content {
      action      = "deny(403)"
      priority    = 1011
      description = "Allow only GET and HEAD on the exact health path"

      match {
        expr {
          expression = "!(${local.health_read})"
        }
      }
    }
  }

  dynamic "rule" {
    for_each = each.key == "health" ? local.uptime_check_ip_batches : []

    content {
      action      = "throttle"
      priority    = 1012 + rule.key
      description = "Limit public Cloud Monitoring uptime checks separately per source IP"

      match {
        versioned_expr = "SRC_IPS_V1"
        config {
          src_ip_ranges = rule.value
        }
      }

      rate_limit_options {
        conform_action = "allow"
        exceed_action  = "deny(429)"
        enforce_on_key = "IP"

        rate_limit_threshold {
          count        = 10
          interval_sec = 60
        }
      }
    }
  }

  dynamic "rule" {
    for_each = contains(local.api_policy_keys, each.key) || each.key == "dc-verification" ? var.api_rate_limit[*] : []

    content {
      action      = "throttle"
      priority    = 2000
      description = "Limit API requests per source IP"

      match {
        versioned_expr = each.key == "dc-verification" ? null : "SRC_IPS_V1"

        dynamic "config" {
          for_each = each.key == "dc-verification" ? [] : [1]
          content {
            src_ip_ranges = ["*"]
          }
        }

        dynamic "expr" {
          for_each = each.key == "dc-verification" ? [local.dc_verification_read_path] : []
          content {
            expression = "${local.dc_verification_read} && request.path.matches('${expr.value}')"
          }
        }
      }

      rate_limit_options {
        conform_action = "allow"
        exceed_action  = "deny(429)"
        enforce_on_key = "IP"

        rate_limit_threshold {
          count        = rule.value.count
          interval_sec = rule.value.interval_sec
        }
      }
    }
  }

  dynamic "rule" {
    for_each = each.key == "health" ? [1] : []

    content {
      action      = "throttle"
      priority    = 2000
      description = "Limit aggregate unauthenticated health requests"

      match {
        expr {
          expression = local.health_read
        }
      }

      rate_limit_options {
        conform_action = "allow"
        exceed_action  = "deny(429)"
        enforce_on_key = "ALL"

        rate_limit_threshold {
          count        = 60
          interval_sec = 60
        }
      }
    }
  }

  depends_on = [google_project_service.foundation["compute.googleapis.com"]]
}

moved {
  from = google_compute_security_policy.app
  to   = google_compute_security_policy.app["app"]
}

resource "google_compute_backend_service" "app" {
  name                  = "snowman"
  protocol              = "HTTP"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["app"].id

  backend {
    group = google_compute_region_network_endpoint_group.app.id
  }

  iap {
    enabled = true
  }

  log_config {
    enable      = true
    sample_rate = 1.0
  }

  depends_on = [
    google_cloud_run_v2_service_iam_member.iap,
    google_logging_project_exclusion.password_query_requests,
  ]
}

resource "google_iap_web_backend_service_iam_member" "access" {
  for_each            = var.iap_access_members
  web_backend_service = google_compute_backend_service.app.name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value
}

resource "google_iap_web_backend_service_iam_member" "primary_reader" {
  for_each            = local.primary_reader_iap_scopes
  web_backend_service = google_compute_backend_service.app.name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.key

  condition {
    title      = "snowman-primary-reader"
    expression = each.value
  }
}

resource "google_compute_backend_service" "predns" {
  count                 = var.predns_hostname == null ? 0 : 1
  name                  = "snowman-predns"
  protocol              = "HTTP"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["predns"].id

  backend {
    group = google_compute_region_network_endpoint_group.predns[0].id
  }

  iap {
    enabled = true
  }

  log_config {
    enable      = true
    sample_rate = 1.0
  }

  depends_on = [google_cloud_run_v2_service_iam_member.iap, google_logging_project_exclusion.password_query_requests]
}

resource "google_compute_backend_service" "browser_canary" {
  count                 = length(var.browser_writer_canary_members) == 0 ? 0 : 1
  name                  = "snowman-browser-canary"
  protocol              = "HTTP"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["browser-canary"].id

  backend {
    group = one(google_compute_region_network_endpoint_group.browser_canary).id
  }

  iap {
    enabled = true
  }

  log_config {
    enable      = true
    sample_rate = 1.0
  }

  depends_on = [google_cloud_run_v2_service_iam_member.iap, google_logging_project_exclusion.password_query_requests]
}

resource "google_compute_region_network_endpoint_group" "browser_canary" {
  count                 = length(var.browser_writer_canary_members) == 0 ? 0 : 1
  name                  = "snowman-browser-canary"
  region                = var.region
  network_endpoint_type = "SERVERLESS"

  cloud_run {
    service = google_cloud_run_v2_service.app.name
  }
}

resource "google_iap_web_backend_service_iam_member" "browser_canary" {
  for_each            = var.browser_writer_canary_members
  web_backend_service = one(google_compute_backend_service.browser_canary).name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value
}

data "google_project" "browser_canary" {
  count      = length(var.browser_writer_canary_members) == 0 ? 0 : 1
  project_id = var.project_id
}

locals {
  browser_canary_audience = length(var.browser_writer_canary_members) == 0 ? null : "/projects/${one(data.google_project.browser_canary).number}/global/backendServices/${one(google_compute_backend_service.browser_canary).generated_id}"
}

resource "google_compute_url_map" "browser_canary" {
  count           = length(var.browser_writer_canary_members) == 0 ? 0 : 1
  name            = "snowman-browser-canary"
  default_service = one(google_compute_backend_service.browser_canary).id
}

resource "google_compute_target_https_proxy" "browser_canary" {
  count   = length(var.browser_writer_canary_members) == 0 ? 0 : 1
  name    = "snowman-browser-canary"
  url_map = one(google_compute_url_map.browser_canary).id
  ssl_certificates = concat(
    [google_compute_managed_ssl_certificate.app[lower(var.domain)].id],
    data.google_compute_ssl_certificate.primary_cutover[*].id
  )
  ssl_policy = google_compute_ssl_policy.app.id
}

resource "google_compute_global_address" "browser_canary" {
  count      = length(var.browser_writer_canary_members) == 0 ? 0 : 1
  name       = "snowman-browser-canary"
  ip_version = "IPV4"
}

resource "google_compute_global_forwarding_rule" "browser_canary" {
  count                 = var.browser_writer_canary_enabled ? 1 : 0
  name                  = "snowman-browser-canary"
  target                = one(google_compute_target_https_proxy.browser_canary).id
  ip_address            = one(google_compute_global_address.browser_canary).address
  ip_protocol           = "TCP"
  port_range            = "443"
  load_balancing_scheme = "EXTERNAL_MANAGED"

  depends_on = [google_iap_web_backend_service_iam_member.browser_canary, google_iap_settings.browser_canary_programmatic_access]

  lifecycle {
    precondition {
      condition     = var.browser_writer_canary_iap_audience == local.browser_canary_audience
      error_message = "Set the browser canary IAP audience to the actual isolated backend audience before opening the listener."
    }
  }
}

data "google_project" "predns" {
  count      = var.predns_hostname == null ? 0 : 1
  project_id = var.project_id
}

locals {
  predns_backend_audience = var.predns_hostname == null ? null : "/projects/${data.google_project.predns[0].number}/global/backendServices/${google_compute_backend_service.predns[0].generated_id}"
}

resource "google_iap_web_backend_service_iam_member" "predns" {
  for_each            = var.predns_hostname == null ? toset([]) : var.predns_iap_access_members
  web_backend_service = google_compute_backend_service.predns[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value

  condition {
    title      = "snowman-predns-read-probes"
    expression = "request.host == ${jsonencode(lower(var.predns_hostname))} && (${join(" || ", [for path in var.predns_read_probe_paths : "request.path == ${jsonencode(path)}"])})"
  }
}

resource "google_iap_web_backend_service_iam_member" "synthetic_probe" {
  count               = var.iap_synthetic_probe_service_account_email == null ? 0 : 1
  web_backend_service = google_compute_backend_service.app.name
  role                = "roles/iap.httpsResourceAccessor"
  member              = "serviceAccount:${var.iap_synthetic_probe_service_account_email}"

  condition {
    title      = "snowman-synthetic-probe-read-path"
    expression = local.synthetic_probe_iap_path
  }
}

data "google_project" "iap_programmatic_access" {
  count      = var.iap_programmatic_client_id == null ? 0 : 1
  project_id = var.project_id
}

resource "google_iap_settings" "app_programmatic_access" {
  count = var.iap_programmatic_client_id == null ? 0 : 1
  name  = "projects/${data.google_project.iap_programmatic_access[0].number}/iap_web/compute/services/${google_compute_backend_service.app.generated_id}"

  lifecycle {
    prevent_destroy = true
  }

  access_settings {
    oauth_settings {
      programmatic_clients = [var.iap_programmatic_client_id]
    }
  }
}

resource "google_iap_settings" "predns_programmatic_access" {
  count = var.predns_hostname != null && var.iap_programmatic_client_id != null ? 1 : 0
  name  = "projects/${data.google_project.iap_programmatic_access[0].number}/iap_web/compute/services/${google_compute_backend_service.predns[0].generated_id}"

  access_settings {
    oauth_settings {
      programmatic_clients = [var.iap_programmatic_client_id]
    }
  }
}

resource "google_iap_settings" "browser_canary_programmatic_access" {
  count = length(var.browser_writer_canary_members) > 0 && var.iap_programmatic_client_id != null ? 1 : 0
  name  = "projects/${one(data.google_project.browser_canary).number}/iap_web/compute/services/${one(google_compute_backend_service.browser_canary).generated_id}"

  access_settings {
    oauth_settings {
      programmatic_clients = [var.iap_programmatic_client_id]
    }
  }
}

check "iap_audience" {
  data "google_project" "deployment" {
    project_id = var.project_id
  }

  assert {
    condition = var.iap_audience == null || var.iap_audience == (
      "/projects/${data.google_project.deployment.number}/global/backendServices/${google_compute_backend_service.app.generated_id}"
    )
    error_message = "iap_audience does not match the IAP-protected API backend. Update it to the current project number and numeric backend ID before admitting traffic."
  }

  assert {
    condition     = var.predns_iap_audience == local.predns_backend_audience
    error_message = "predns_iap_audience must match the pre-DNS IAP backend before publishing its hostname or running canaries."
  }
}

resource "google_compute_backend_service" "health" {
  name                  = "snowman-health"
  protocol              = "HTTP"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["health"].id
  custom_response_headers = [
    "X-Snowman-Health-Origin: cloud-run",
  ]

  backend {
    group = google_compute_region_network_endpoint_group.health.id
  }

  iap {
    enabled = false
  }
}

locals {
  active_api_backend           = try(var.dc_failback.route_api, false) ? google_compute_backend_service.dc_api[0].id : google_compute_backend_service.app.id
  active_health_backend        = try(var.dc_failback.route_health, false) ? google_compute_backend_service.dc_health[0].id : google_compute_backend_service.health.id
  retained_api_domains         = setsubtract(toset([for domain in var.additional_certificate_domains : lower(domain)]), [lower(var.domain)])
  predns_domains               = [for domain in var.predns_hostname[*] : lower(domain)]
  attached_certificate_domains = toset([for domain in setunion([var.domain], var.additional_certificate_domains, local.dc_verification_domain[*], local.dc_writer_domain[*], local.predns_domains) : lower(domain)])
}

resource "google_compute_url_map" "app" {
  name            = local.snowman_name
  default_service = google_compute_backend_service.app.id

  host_rule {
    hosts        = [lower(var.domain)]
    path_matcher = "snowman"
  }

  path_matcher {
    name            = "snowman"
    default_service = local.active_api_backend

    path_rule {
      paths   = [local.health_path]
      service = local.active_health_backend
    }
  }

  dynamic "host_rule" {
    for_each = length(local.retained_api_domains) == 0 ? [] : [local.retained_api_domains]

    content {
      hosts        = sort(tolist(host_rule.value))
      path_matcher = "snowman-retained-api"
    }
  }

  dynamic "path_matcher" {
    for_each = length(local.retained_api_domains) == 0 ? [] : [1]

    content {
      name            = "snowman-retained-api"
      default_service = local.active_api_backend
    }
  }

  dynamic "test" {
    for_each = setproduct(local.retained_api_domains, toset(["/user/1", local.health_path]))

    content {
      host    = test.value[0]
      path    = test.value[1]
      service = local.active_api_backend
    }
  }

  dynamic "host_rule" {
    for_each = local.predns_domains

    content {
      hosts        = [host_rule.value]
      path_matcher = "snowman-predns"
    }
  }

  dynamic "path_matcher" {
    for_each = local.predns_domains

    content {
      name            = "snowman-predns"
      default_service = google_compute_backend_service.predns[0].id

      path_rule {
        paths   = [local.health_path]
        service = local.active_health_backend
      }
    }
  }

  dynamic "test" {
    for_each = setproduct(toset(local.predns_domains), toset(["/user/1", local.health_path, "${local.health_path}/other"]))

    content {
      host    = test.value[0]
      path    = test.value[1]
      service = test.value[1] == local.health_path ? local.active_health_backend : google_compute_backend_service.predns[0].id
    }
  }

  dynamic "host_rule" {
    for_each = local.dc_verification_domain[*]

    content {
      hosts        = [host_rule.value]
      path_matcher = "dc-verification"
    }
  }

  dynamic "path_matcher" {
    for_each = local.dc_verification_domain[*]

    content {
      name            = "dc-verification"
      default_service = google_compute_backend_service.dc_verification[0].id
    }
  }

  dynamic "test" {
    for_each = local.dc_verification_domain[*]

    content {
      host    = test.value
      path    = "/user/1"
      service = google_compute_backend_service.dc_verification[0].id
    }
  }

  dynamic "host_rule" {
    for_each = local.dc_writer_domain[*]

    content {
      hosts        = [host_rule.value]
      path_matcher = "dc-writer"
    }
  }

  dynamic "path_matcher" {
    for_each = local.dc_writer_domain[*]

    content {
      name            = "dc-writer"
      default_service = google_compute_backend_service.dc_writer[0].id
    }
  }

  dynamic "test" {
    for_each = local.dc_writer_domain[*]

    content {
      host    = test.value
      path    = "/client/new"
      service = google_compute_backend_service.dc_writer[0].id
    }
  }

  test {
    host    = lower(var.domain)
    path    = "/user/1"
    service = local.active_api_backend
  }

  test {
    host    = lower(var.domain)
    path    = local.health_path
    service = local.active_health_backend
  }

  test {
    host    = lower(var.domain)
    path    = "${local.health_path}/other"
    service = local.active_api_backend
  }
}

resource "google_compute_managed_ssl_certificate" "app" {
  for_each = setunion(local.attached_certificate_domains, toset([for domain in var.detached_certificate_domains : lower(domain)]))
  name     = "snowman-${substr(sha256(each.key), 0, 12)}"

  managed {
    domains = [each.key]
  }

  depends_on = [google_project_service.foundation["compute.googleapis.com"]]
}

data "google_compute_ssl_certificate" "primary_cutover" {
  count = var.primary_cutover_certificate_name == null ? 0 : 1
  name  = var.primary_cutover_certificate_name
}

data "external" "primary_cutover_certificate" {
  count   = length(data.google_compute_ssl_certificate.primary_cutover)
  program = ["python3", "${path.module}/check-cutover-certificate.py"]
  query = {
    certificate = data.google_compute_ssl_certificate.primary_cutover[0].certificate
    domain      = lower(var.domain)
  }
}

resource "google_compute_target_https_proxy" "app" {
  name    = "snowman"
  url_map = google_compute_url_map.app.id
  ssl_certificates = concat(
    [google_compute_managed_ssl_certificate.app[lower(var.domain)].id],
    [for domain in local.attached_certificate_domains : google_compute_managed_ssl_certificate.app[domain].id if domain != lower(var.domain)],
    data.google_compute_ssl_certificate.primary_cutover[*].id
  )
  ssl_policy = google_compute_ssl_policy.app.id

  lifecycle {
    precondition {
      condition     = alltrue([for check in data.external.primary_cutover_certificate : check.result.valid == "true"])
      error_message = "The cutover certificate must have exactly one SAN for the primary hostname and no other common name."
    }
  }
}

resource "google_compute_ssl_policy" "app" {
  name            = "snowman"
  profile         = "MODERN"
  min_tls_version = "TLS_1_2"

  depends_on = [google_project_service.foundation["compute.googleapis.com"]]
}

resource "google_compute_global_address" "app" {
  name         = "snowman"
  address_type = "EXTERNAL"
  ip_version   = "IPV4"

  depends_on = [google_project_service.foundation["compute.googleapis.com"]]
}

resource "google_compute_global_forwarding_rule" "https" {
  name                  = "snowman-https"
  target                = google_compute_target_https_proxy.app.id
  ip_address            = google_compute_global_address.app.address
  ip_protocol           = "TCP"
  port_range            = "443"
  load_balancing_scheme = "EXTERNAL_MANAGED"
}
