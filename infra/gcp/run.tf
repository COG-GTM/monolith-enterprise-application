data "google_cloud_run_v2_service_iam_policy" "return_tag_access" {
  count    = var.return_tag_access == "private" ? 1 : 0
  project  = var.project_id
  location = var.region
  name     = local.snowman_name
}

locals {
  liquibase_job_image = coalesce(var.liquibase_image, var.cloud_run_bootstrap_image)
  liquibase_job_env = [
    { name = "LIQUIBASE_COMMAND_URL", value = local.liquibase_jdbc_url },
    { name = "LIQUIBASE_COMMAND_USERNAME", value = google_service_account.run["liquibase"].account_id },
    { name = "LIQUIBASE_COMMAND_CHANGELOG_FILE", value = "src/main/resources/db/liquibase-changelog-schema.xml" },
    { name = "LIQUIBASE_SEARCH_PATH", value = "/liquibase/changelog" },
  ]

  return_tag_allowed_service_members = merge(
    {
      "roles/run.invoker" = concat(
        [google_project_service_identity.iap.member],
        var.return_verification_image == null ? [] : ["serviceAccount:${local.return_verifier_email}"]
      )
    },
    local.grant_ci_deploy_access ? {
      "projects/${var.project_id}/roles/${one(google_project_iam_custom_role.ci_app_deployer).role_id}" = ["serviceAccount:${var.ci_deploy_service_account_email}"]
    } : {}
  )
}

resource "google_cloud_run_v2_service" "app" {
  name                 = local.snowman_name
  location             = var.region
  ingress              = "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER"
  invoker_iam_disabled = false
  default_uri_disabled = var.return_tag_access != "private"
  provider             = google-beta

  lifecycle {
    ignore_changes = [template[0].containers[0].image]

    precondition {
      condition = var.deployment_environment == "local" || (
        var.client_system_max_project_slots_per_caller != null && var.client_max_lookup_slots_per_caller != null
      )
      error_message = "Set client_system_max_project_slots_per_caller and client_max_lookup_slots_per_caller before managing the staging or production Cloud Run API service."
    }

    precondition {
      condition = var.return_tag_access != "private" ? true : try(alltrue([
        for binding in lookup(jsondecode(one(data.google_cloud_run_v2_service_iam_policy.return_tag_access).policy_data), "bindings", []) :
        contains(keys(local.return_tag_allowed_service_members), binding.role) &&
        alltrue([
          for member in binding.members :
          contains(lookup(local.return_tag_allowed_service_members, binding.role, []), member)
        ])
      ]), false)
      error_message = "Apply return_tag_access = \"prepared\" first. Before enabling the default URI, allow only the IAP service agent and the configured verifier as direct invokers, and only the configured CI binding for its deploy-only role."
    }

    precondition {
      condition     = var.broker_secret_versions != null
      error_message = "Publish both broker secret versions and set broker_secret_versions before deploying the service."
    }

    precondition {
      condition     = var.jms_broker_url != null
      error_message = "Set jms_broker_url to the broker endpoint before deploying the service."
    }

    precondition {
      condition     = var.client_system_projects_url != null
      error_message = "Set client_system_projects_url before deploying the service."
    }

    precondition {
      condition     = var.iap_audience != null
      error_message = "Set iap_audience before deploying the service."
    }

    precondition {
      condition = var.return_verification_image == null ? true : length(setintersection(
        toset(var.iap_admin_subjects),
        toset([
          one(google_service_account.return_verification).unique_id,
          "accounts.google.com:${one(google_service_account.return_verification).unique_id}",
        ])
      )) == 0
      error_message = "Do not include the dedicated return verifier's subject in iap_admin_subjects."
    }
  }

  template {
    service_account       = google_service_account.run["app"].email
    execution_environment = "EXECUTION_ENVIRONMENT_GEN2"

    scaling {
      min_instance_count = 1
      max_instance_count = var.app_max_instances
    }

    vpc_access {
      egress = "ALL_TRAFFIC"
      network_interfaces {
        network    = google_compute_network.snowman.name
        subnetwork = google_compute_subnetwork.run["app"].name
      }
    }

    containers {
      image = coalesce(var.app_image, var.cloud_run_bootstrap_image)

      ports {
        container_port = 8090
      }

      resources {
        cpu_idle = false
      }

      env {
        name  = "JDBC_URL"
        value = local.jdbc_url
      }

      env {
        name  = "JDBC_USERNAME"
        value = google_service_account.run["app"].account_id
      }

      env {
        name  = "JDBC_PASSWORD"
        value = ""
      }

      env {
        name  = "JDBC_MAXIMUM_POOL_SIZE"
        value = tostring(local.jdbc_maximum_pool_size)
      }

      env {
        name  = "JMS_BROKER_URL"
        value = var.jms_broker_url
      }

      env {
        name  = "CLIENT_SYSTEM_PROJECTS_URL"
        value = var.client_system_projects_url
      }

      env {
        name  = "CLIENT_SYSTEM_MAX_CONCURRENT_ENRICHMENTS"
        value = tostring(local.client_system_max_concurrent_enrichments)
      }

      dynamic "env" {
        for_each = {
          for name, limit in {
            CLIENT_SYSTEM_MAX_PROJECT_SLOTS_PER_CALLER = var.client_system_max_project_slots_per_caller
            CLIENT_MAX_LOOKUP_SLOTS_PER_CALLER         = var.client_max_lookup_slots_per_caller
          } : name => limit if limit != null
        }
        content {
          name  = env.key
          value = tostring(env.value)
        }
      }

      env {
        name  = "IAP_AUDIENCE"
        value = var.iap_audience == null ? null : join(",", concat([var.iap_audience], var.predns_iap_audience[*], var.browser_writer_canary_iap_audience[*]))
      }

      dynamic "env" {
        for_each = length(local.allowed_write_origins) > 0 ? [join(",", local.allowed_write_origins)] : []
        content {
          name  = "ALLOWED_WRITE_ORIGINS"
          value = env.value
        }
      }

      env {
        name  = "QUARTZ_ENABLED"
        value = tostring(var.quartz_enabled)
      }

      env {
        name  = "MAINTENANCE_MODE"
        value = tostring(var.maintenance_mode)
      }

      env {
        name  = "USER_OWNERSHIP_ENFORCED"
        value = "true"
      }

      env {
        name  = "IAP_ADMIN_SUBJECTS"
        value = join(",", var.iap_admin_subjects)
      }

      env {
        name  = "REQUEST_BODY_MAX_BYTES"
        value = "65536"
      }

      env {
        name  = "REQUEST_BODY_READ_TIMEOUT_MS"
        value = "10000"
      }

      dynamic "env" {
        for_each = google_secret_manager_secret.app
        content {
          name = env.key
          value_source {
            secret_key_ref {
              secret  = env.value.secret_id
              version = try(var.broker_secret_versions[env.key], null)
            }
          }
        }
      }
    }
  }

  depends_on = [
    google_project_service.foundation["run.googleapis.com"],
    google_org_policy_policy.cloud_run_ingress,
    google_logging_project_exclusion.password_query_requests,
    google_compute_router_nat.snowman,
    google_project_iam_member.cloud_sql,
    google_secret_manager_secret_iam_member.app,
  ]
}

resource "google_cloud_run_v2_job" "liquibase" {
  count               = var.enable_liquibase_job ? 1 : 0
  name                = "snowman-liquibase"
  location            = var.region
  deletion_protection = false

  lifecycle {
    ignore_changes = [template[0].template[0].containers[0].image]
  }

  template {
    task_count  = 1
    parallelism = 1

    template {
      max_retries     = 0
      timeout         = "${var.liquibase_task_timeout_seconds}s"
      service_account = google_service_account.run["liquibase"].email

      vpc_access {
        egress = "ALL_TRAFFIC"
        network_interfaces {
          network    = google_compute_network.snowman.name
          subnetwork = google_compute_subnetwork.run["liquibase"].name
        }
      }

      containers {
        image   = local.liquibase_job_image
        command = ["/liquibase/docker-entrypoint.sh"]
        args    = ["update"]

        dynamic "env" {
          for_each = local.liquibase_job_env
          content {
            name  = env.value.name
            value = env.value.value
          }
        }
      }
    }
  }

  depends_on = [
    google_project_service.foundation["run.googleapis.com"],
    google_compute_router_nat.snowman,
    google_project_iam_member.cloud_sql,
  ]
}

resource "google_cloud_run_v2_job" "liquibase_status" {
  count               = var.enable_liquibase_job ? 1 : 0
  name                = "snowman-liquibase-status"
  location            = var.region
  deletion_protection = false

  template {
    task_count  = 1
    parallelism = 1

    template {
      max_retries     = 0
      timeout         = "${var.liquibase_task_timeout_seconds}s"
      service_account = google_service_account.run["liquibase"].email

      vpc_access {
        egress = "ALL_TRAFFIC"
        network_interfaces {
          network    = google_compute_network.snowman.name
          subnetwork = google_compute_subnetwork.run["liquibase"].name
        }
      }

      containers {
        image   = local.liquibase_job_image
        command = ["/liquibase/docker-entrypoint.sh"]
        args    = ["status", "--verbose"]

        dynamic "env" {
          for_each = local.liquibase_job_env
          content {
            name  = env.value.name
            value = env.value.value
          }
        }
      }
    }
  }

  depends_on = [
    google_project_service.foundation["run.googleapis.com"],
    google_compute_router_nat.snowman,
    google_project_iam_member.cloud_sql,
  ]
}

resource "google_cloud_run_v2_job" "return_verification" {
  count               = var.return_verification_target == null ? 0 : 1
  name                = "snowman-return-verification"
  location            = var.region
  deletion_protection = false

  template {
    task_count  = 1
    parallelism = 1

    template {
      max_retries     = 0
      timeout         = "60s"
      service_account = google_service_account.return_verification[0].email

      vpc_access {
        egress = "ALL_TRAFFIC"
        network_interfaces {
          network    = google_compute_network.snowman.name
          subnetwork = google_compute_subnetwork.run["app"].name
        }
      }

      containers {
        image   = var.return_verification_image
        command = ["python3"]
        args    = ["-c", file("${path.module}/verify-return-revision.py")]

        env {
          name  = "TAG_URL"
          value = var.return_verification_target.tag_url
        }

        env {
          name  = "SERVICE_URL"
          value = var.return_verification_target.service_url
        }

        env {
          name  = "EXPECTED_REVISION"
          value = var.return_verification_target.expected_revision
        }
      }
    }
  }

  depends_on = [google_project_service.foundation["run.googleapis.com"]]
}
