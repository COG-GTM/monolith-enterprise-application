# Project-level organization policy guardrails (require roles/orgpolicy.policyAdmin, granted by Cloud Platform).

resource "google_org_policy_policy" "boolean" {
  for_each = toset([
    "iam.disableServiceAccountKeyCreation",
    "iam.disableServiceAccountKeyUpload",
    "sql.restrictPublicIp",
    "compute.requireOsLogin",
  ])

  name   = "projects/${var.project_id}/policies/${each.value}"
  parent = "projects/${var.project_id}"

  spec {
    rules {
      enforce = "TRUE"
    }
  }
}

resource "google_org_policy_policy" "run_allowed_ingress" {
  name   = "projects/${var.project_id}/policies/run.allowedIngress"
  parent = "projects/${var.project_id}"

  spec {
    rules {
      values {
        allowed_values = ["is:internal"]
      }
    }
  }
}

resource "google_org_policy_policy" "vm_external_ip" {
  name   = "projects/${var.project_id}/policies/compute.vmExternalIpAccess"
  parent = "projects/${var.project_id}"

  spec {
    rules {
      deny_all = "TRUE"
    }
  }
}

resource "google_org_policy_policy" "resource_locations" {
  name   = "projects/${var.project_id}/policies/gcp.resourceLocations"
  parent = "projects/${var.project_id}"

  spec {
    rules {
      values {
        allowed_values = ["in:${var.region}-locations"]
      }
    }
  }
}
