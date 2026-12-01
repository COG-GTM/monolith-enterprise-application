locals {
  hybrid_lb_source_ranges = ["35.191.0.0/16", "130.211.0.0/22"]
  dc_verification_domain  = try(lower(var.dc_failback.verification_domain), null)
  dc_writer_domain        = local.dc_verification_domain == null ? null : try(lower(var.dc_writer_replacement.hostname), null)
  dc_writer_audience      = local.dc_writer_domain == null ? null : "/projects/${data.google_project.dc_verification[0].number}/global/backendServices/${google_compute_backend_service.dc_writer[0].generated_id}"
  dc_iap_audiences = local.dc_verification_domain == null ? null : concat([
    for id in [google_compute_backend_service.app.generated_id, google_compute_backend_service.dc_verification[0].generated_id, google_compute_backend_service.dc_api[0].generated_id] :
    "/projects/${data.google_project.dc_verification[0].number}/global/backendServices/${id}"
  ], local.dc_writer_audience[*])
}

data "google_project" "dc_verification" {
  count      = local.dc_verification_domain == null ? 0 : 1
  project_id = var.project_id
}

check "dc_iap_audience" {
  assert {
    condition = local.dc_iap_audiences == null ? true : (
      var.dc_failback.configured_iap_audience == join(",", local.dc_iap_audiences)
    )
    error_message = "Set the DC app IAP_AUDIENCE from dc_app_iap_audience and record it in dc_failback.configured_iap_audience before cutback."
  }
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
  port                   = local.dc_verification_domain == null ? var.dc_failback.port : var.dc_failback.tls_port
}

resource "google_compute_health_check" "dc" {
  count = var.dc_failback == null ? 0 : 1
  name  = "snowman-dc-health"

  dynamic "http_health_check" {
    for_each = local.dc_verification_domain == null ? [1] : []
    content {
      request_path       = local.health_path
      port_specification = "USE_SERVING_PORT"
    }
  }

  dynamic "https_health_check" {
    for_each = local.dc_verification_domain == null ? [] : [1]
    content {
      host               = local.dc_verification_domain
      request_path       = local.health_path
      port_specification = "USE_SERVING_PORT"
    }
  }
}

resource "google_compute_backend_service" "dc_health" {
  count                 = var.dc_failback == null ? 0 : 1
  name                  = "snowman-dc-health"
  protocol              = local.dc_verification_domain == null ? "HTTP" : "HTTPS"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["health"].id
  health_checks         = [google_compute_health_check.dc[0].id]

  lifecycle {
    precondition {
      condition     = !(var.dc_failback.route_health || var.dc_failback.route_api) || local.dc_verification_domain != null
      error_message = "Set a verification domain for authenticated backend TLS before routing health or API traffic to DC."
    }
  }

  dynamic "tls_settings" {
    for_each = local.dc_verification_domain[*]

    content {
      sni                   = tls_settings.value
      authentication_config = "//networksecurity.googleapis.com/${google_network_security_backend_authentication_config.dc_verification[0].id}"

      subject_alt_names {
        dns_name = tls_settings.value
      }
    }
  }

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

resource "google_network_security_backend_authentication_config" "dc_verification" {
  count            = local.dc_verification_domain == null ? 0 : 1
  name             = "snowman-dc-verification"
  location         = "global"
  well_known_roots = "PUBLIC_ROOTS"

  depends_on = [
    google_project_service.foundation["certificatemanager.googleapis.com"],
    google_project_service.foundation["compute.googleapis.com"],
    google_project_service.foundation["networksecurity.googleapis.com"],
    google_project_service.foundation["networkservices.googleapis.com"],
  ]
}

resource "google_compute_backend_service" "dc_verification" {
  count                 = local.dc_verification_domain == null ? 0 : 1
  name                  = "snowman-dc-verification"
  protocol              = "HTTPS"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["dc-verification"].id
  health_checks         = [google_compute_health_check.dc[0].id]

  tls_settings {
    sni                   = local.dc_verification_domain
    authentication_config = "//networksecurity.googleapis.com/${google_network_security_backend_authentication_config.dc_verification[0].id}"

    subject_alt_names {
      dns_name = local.dc_verification_domain
    }
  }

  backend {
    group                 = google_compute_network_endpoint_group.dc_health[0].id
    balancing_mode        = "RATE"
    max_rate_per_endpoint = 100
  }

  iap {
    enabled = true
  }

  log_config {
    enable = false
  }

  depends_on = [
    google_compute_network_endpoint.dc_health,
    google_project_service_identity.iap,
  ]
}

resource "google_compute_backend_service" "dc_api" {
  count                 = local.dc_verification_domain == null ? 0 : 1
  name                  = "snowman-dc-api"
  protocol              = "HTTPS"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["dc-api"].id
  health_checks         = [google_compute_health_check.dc[0].id]

  tls_settings {
    sni                   = local.dc_verification_domain
    authentication_config = "//networksecurity.googleapis.com/${google_network_security_backend_authentication_config.dc_verification[0].id}"

    subject_alt_names {
      dns_name = local.dc_verification_domain
    }
  }

  backend {
    group                 = google_compute_network_endpoint_group.dc_health[0].id
    balancing_mode        = "RATE"
    max_rate_per_endpoint = 100
  }

  iap {
    enabled = true
  }

  log_config {
    enable = false
  }

  depends_on = [
    google_compute_network_endpoint.dc_health,
    google_project_service_identity.iap,
  ]
}

resource "google_iap_web_backend_service_iam_member" "dc_verification" {
  for_each            = local.dc_verification_domain == null ? toset([]) : setunion(var.dc_verification_iap_members, var.dc_verification_reader_iap_members)
  web_backend_service = google_compute_backend_service.dc_verification[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value
}

resource "google_iap_web_backend_service_iam_member" "dc_api" {
  for_each            = local.dc_verification_domain == null ? toset([]) : var.iap_access_members
  web_backend_service = google_compute_backend_service.dc_api[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value
}

resource "google_iap_web_backend_service_iam_member" "dc_api_primary_reader" {
  for_each            = local.dc_verification_domain == null ? toset([]) : var.primary_reader_iap_members
  web_backend_service = google_compute_backend_service.dc_api[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value

  condition {
    title      = "snowman-primary-reader"
    expression = local.primary_reader_iap_scope
  }
}

resource "google_compute_backend_service" "dc_writer" {
  count                 = local.dc_writer_domain == null ? 0 : 1
  name                  = "snowman-dc-writer"
  protocol              = "HTTPS"
  load_balancing_scheme = "EXTERNAL_MANAGED"
  security_policy       = google_compute_security_policy.app["dc-writer"].id
  health_checks         = [google_compute_health_check.dc[0].id]

  tls_settings {
    sni                   = local.dc_verification_domain
    authentication_config = "//networksecurity.googleapis.com/${google_network_security_backend_authentication_config.dc_verification[0].id}"

    subject_alt_names {
      dns_name = local.dc_verification_domain
    }
  }

  backend {
    group                 = google_compute_network_endpoint_group.dc_health[0].id
    balancing_mode        = "RATE"
    max_rate_per_endpoint = 100
  }

  iap {
    enabled = true
  }

  depends_on = [
    google_compute_network_endpoint.dc_health,
    google_project_service_identity.iap,
  ]
}

resource "google_iap_web_backend_service_iam_member" "dc_writer" {
  for_each            = local.dc_writer_domain == null ? toset([]) : var.dc_writer_replacement.iap_members
  web_backend_service = google_compute_backend_service.dc_writer[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = each.value
}

resource "google_iap_settings" "dc_writer_programmatic_access" {
  count = local.dc_writer_domain == null ? 0 : 1
  name  = "projects/${data.google_project.dc_verification[0].number}/iap_web/compute/services/${google_compute_backend_service.dc_writer[0].generated_id}"

  access_settings {
    oauth_settings {
      programmatic_clients = [var.iap_programmatic_client_id]
    }
  }
}

resource "google_iap_web_backend_service_iam_member" "dc_synthetic_probe" {
  count               = local.dc_verification_domain == null || var.iap_synthetic_probe_service_account_email == null ? 0 : 1
  web_backend_service = google_compute_backend_service.dc_verification[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = "serviceAccount:${var.iap_synthetic_probe_service_account_email}"

  condition {
    title      = "snowman-synthetic-probe-read-path"
    expression = local.synthetic_probe_iap_path
  }
}

resource "google_iap_web_backend_service_iam_member" "dc_api_synthetic_probe" {
  count               = local.dc_verification_domain == null || var.iap_synthetic_probe_service_account_email == null ? 0 : 1
  web_backend_service = google_compute_backend_service.dc_api[0].name
  role                = "roles/iap.httpsResourceAccessor"
  member              = "serviceAccount:${var.iap_synthetic_probe_service_account_email}"

  condition {
    title      = "snowman-synthetic-probe-read-path"
    expression = local.synthetic_probe_iap_path
  }
}

resource "google_iap_settings" "dc_programmatic_access" {
  count = local.dc_verification_domain == null || var.iap_programmatic_client_id == null ? 0 : 1
  name  = "projects/${data.google_project.dc_verification[0].number}/iap_web/compute/services/${google_compute_backend_service.dc_verification[0].generated_id}"

  lifecycle {
    prevent_destroy = true
  }

  access_settings {
    oauth_settings {
      programmatic_clients = [var.iap_programmatic_client_id]
    }
  }
}

resource "google_iap_settings" "dc_api_programmatic_access" {
  count = local.dc_verification_domain == null || var.iap_programmatic_client_id == null ? 0 : 1
  name  = "projects/${data.google_project.dc_verification[0].number}/iap_web/compute/services/${google_compute_backend_service.dc_api[0].generated_id}"

  lifecycle {
    prevent_destroy = true
  }

  access_settings {
    oauth_settings {
      programmatic_clients = [var.iap_programmatic_client_id]
    }
  }
}
