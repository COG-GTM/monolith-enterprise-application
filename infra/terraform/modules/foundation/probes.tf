# Optional connectivity probes (scripts/gcp/connectivity-check.sh). The authorized probe runs as the
# runtime identity with the runtime network tag; the unauthorized probe has its own identity with no
# grants and no tag, so firewall egress rules, secret IAM and Cloud SQL IAM must all reject it.

resource "google_service_account" "probe_unauthorized" {
  count = var.enable_connectivity_probes ? 1 : 0

  project      = var.project_id
  account_id   = "snowman-probe-unauthorized"
  display_name = "Negative connectivity probe, deliberately without grants (${var.environment})"
}

resource "google_cloud_run_v2_job" "probe" {
  for_each = var.enable_connectivity_probes ? {
    authorized = {
      service_account = google_service_account.runtime.email
      tags            = [local.runtime_tag]
    }
    unauthorized = {
      service_account = google_service_account.probe_unauthorized[0].email
      tags            = ["snowman-untrusted"]
    }
  } : {}

  project             = var.project_id
  name                = "${local.name}-probe-${each.key}"
  location            = var.region
  deletion_protection = false

  template {
    template {
      service_account = each.value.service_account
      max_retries     = 0
      timeout         = "120s"

      containers {
        image   = var.probe_image
        command = ["/bin/sh", "-c"]
        args    = ["/probe/connectivity-probe.sh"]

        env {
          name  = "PROBE_DOMAIN"
          value = trimsuffix(var.private_dns_domain, ".")
        }
        env {
          name  = "PROBE_REQUIRE_DNS"
          value = "true"
        }
        env {
          name  = "PROBE_EXPECT"
          value = each.key == "authorized" ? "reachable" : "blocked"
        }
      }

      vpc_access {
        egress = "ALL_TRAFFIC"
        network_interfaces {
          network    = google_compute_network.vpc.id
          subnetwork = google_compute_subnetwork.workload.id
          tags       = each.value.tags
        }
      }
    }
  }

  lifecycle {
    precondition {
      condition     = var.probe_image != null
      error_message = "probe_image must be set when enable_connectivity_probes is true."
    }
  }
}
