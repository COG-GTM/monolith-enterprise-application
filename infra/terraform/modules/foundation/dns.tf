resource "google_dns_managed_zone" "snowman" {
  project     = var.project_id
  name        = "${local.name}-internal"
  dns_name    = var.private_dns_domain
  description = "Private names for Snowman dependencies (Cloud SQL, ActiveMQ, Client System)"
  visibility  = "private"

  private_visibility_config {
    networks {
      network_url = google_compute_network.vpc.id
    }
  }

  depends_on = [google_project_service.enabled]
}

resource "google_dns_record_set" "dependency" {
  for_each = local.dns_records

  project      = var.project_id
  managed_zone = google_dns_managed_zone.snowman.name
  name         = "${each.key}.${var.private_dns_domain}"
  type         = "A"
  ttl          = 300
  rrdatas      = [each.value]
}

# Resolve *.googleapis.com to the restricted VIP so Google API traffic never needs a public route.
resource "google_dns_managed_zone" "googleapis" {
  project     = var.project_id
  name        = "${local.name}-googleapis"
  dns_name    = "googleapis.com."
  description = "Private Google Access via restricted.googleapis.com"
  visibility  = "private"

  private_visibility_config {
    networks {
      network_url = google_compute_network.vpc.id
    }
  }

  depends_on = [google_project_service.enabled]
}

resource "google_dns_record_set" "restricted_googleapis_a" {
  project      = var.project_id
  managed_zone = google_dns_managed_zone.googleapis.name
  name         = "restricted.googleapis.com."
  type         = "A"
  ttl          = 300
  rrdatas      = ["199.36.153.4", "199.36.153.5", "199.36.153.6", "199.36.153.7"]
}

resource "google_dns_record_set" "googleapis_cname" {
  project      = var.project_id
  managed_zone = google_dns_managed_zone.googleapis.name
  name         = "*.googleapis.com."
  type         = "CNAME"
  ttl          = 300
  rrdatas      = ["restricted.googleapis.com."]
}
