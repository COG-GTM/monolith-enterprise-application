resource "google_service_account" "run" {
  for_each     = local.workload_service_accounts
  account_id   = "snowman-${each.key}"
  display_name = each.value

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

locals {
  workload_service_accounts = {
    app       = "Snowman Cloud Run service"
    liquibase = "Snowman Liquibase job"
  }

  grant_ci_deploy_access                 = var.ci_deploy_service_account_email != null
  grant_ci_liquibase_access              = var.enable_liquibase_job && var.ci_liquibase_publisher_service_account_email != null
  grant_liquibase_status_access          = var.enable_liquibase_job && var.liquibase_status_operator_member != null
  liquibase_executor_account_id          = "snowman-liquibase-executor"
  grant_ci_return_verification_access    = var.return_verification_target != null && local.grant_ci_deploy_access
  verifier_operator_is_ci                = local.grant_ci_return_verification_access ? try(lower(var.return_verification_target.invoker_member) == "serviceaccount:${var.ci_deploy_service_account_email}", false) : false
  return_verifier_account_id             = "snowman-return-verifier"
  return_verifier_email                  = "${local.return_verifier_account_id}@${var.project_id}.iam.gserviceaccount.com"
  return_verifier_member                 = "serviceaccount:${local.return_verifier_email}"
  grant_ci_return_security_policy_access = (var.return_api_read_only || var.cutover_api_read_only) && local.grant_ci_deploy_access

  sql_roles = {
    app_connect       = { workload = "app", role = "roles/cloudsql.client" }
    app_login         = { workload = "app", role = "roles/cloudsql.instanceUser" }
    liquibase_connect = { workload = "liquibase", role = "roles/cloudsql.client" }
    liquibase_login   = { workload = "liquibase", role = "roles/cloudsql.instanceUser" }
  }

  app_secrets = {
    JMS_USERNAME = "snowman-jms-username"
    JMS_PASSWORD = "snowman-jms-password"
  }
}

resource "google_artifact_registry_repository_iam_member" "ci_writer" {
  count      = local.grant_ci_deploy_access ? 1 : 0
  project    = var.project_id
  location   = google_artifact_registry_repository.snowman.location
  repository = google_artifact_registry_repository.snowman.repository_id
  role       = "roles/artifactregistry.writer"
  member     = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_project_iam_custom_role" "ci_app_deployer" {
  count   = local.grant_ci_deploy_access ? 1 : 0
  project = var.project_id
  role_id = "snowmanCiAppDeployer"
  title   = "Snowman CI app deployer"
  permissions = [
    "run.operations.get",
    "run.revisions.get",
    "run.services.get",
    "run.services.update",
  ]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_service_iam_member" "app_ci" {
  count    = local.grant_ci_deploy_access ? 1 : 0
  project  = var.project_id
  location = google_cloud_run_v2_service.app.location
  name     = google_cloud_run_v2_service.app.name
  role     = one(google_project_iam_custom_role.ci_app_deployer).name
  member   = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_project_iam_custom_role" "ci_backend_reader" {
  count       = local.grant_ci_deploy_access ? 1 : 0
  project     = var.project_id
  role_id     = "snowmanCiBackendReader"
  title       = "Snowman CI backend reader"
  permissions = ["compute.backendServices.get"]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_compute_backend_service_iam_member" "app_ci" {
  provider = google-beta
  count    = local.grant_ci_deploy_access ? 1 : 0
  project  = var.project_id
  name     = google_compute_backend_service.app.name
  role     = one(google_project_iam_custom_role.ci_backend_reader).name
  member   = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_compute_backend_service_iam_member" "predns_ci" {
  provider = google-beta
  count    = local.grant_ci_deploy_access && var.predns_hostname != null ? 1 : 0
  project  = var.project_id
  name     = google_compute_backend_service.predns[0].name
  role     = one(google_project_iam_custom_role.ci_backend_reader).name
  member   = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_compute_backend_service_iam_member" "browser_canary_ci" {
  provider = google-beta
  count    = local.grant_ci_deploy_access ? length(google_compute_backend_service.browser_canary) : 0
  project  = var.project_id
  name     = google_compute_backend_service.browser_canary[count.index].name
  role     = one(google_project_iam_custom_role.ci_backend_reader).name
  member   = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_service_account_iam_member" "app_ci" {
  count              = local.grant_ci_deploy_access ? 1 : 0
  service_account_id = google_service_account.run["app"].name
  role               = "roles/iam.serviceAccountUser"
  member             = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_artifact_registry_repository_iam_member" "liquibase_executor_reader" {
  count      = var.enable_liquibase_job ? 1 : 0
  project    = var.project_id
  location   = google_artifact_registry_repository.snowman.location
  repository = google_artifact_registry_repository.snowman.repository_id
  role       = "roles/artifactregistry.reader"
  member     = one(google_service_account.liquibase_executor).member
}

resource "google_project_iam_custom_role" "liquibase_executor_update" {
  count   = var.enable_liquibase_job ? 1 : 0
  project = var.project_id
  role_id = "snowmanLiquibaseExecutorUpdate"
  title   = "Snowman Liquibase executor image update"
  permissions = [
    "run.jobs.update",
  ]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_job_iam_member" "liquibase_executor_update" {
  count    = var.enable_liquibase_job ? 1 : 0
  project  = var.project_id
  location = google_cloud_run_v2_job.liquibase[0].location
  name     = google_cloud_run_v2_job.liquibase[0].name
  role     = one(google_project_iam_custom_role.liquibase_executor_update).name
  member   = one(google_service_account.liquibase_executor).member
}

resource "google_service_account_iam_member" "liquibase_executor_runtime" {
  count              = var.enable_liquibase_job ? 1 : 0
  service_account_id = google_service_account.run["liquibase"].name
  role               = "roles/iam.serviceAccountUser"
  member             = one(google_service_account.liquibase_executor).member
}

resource "google_project_iam_custom_role" "ci_liquibase_execution_reader" {
  count       = local.grant_ci_liquibase_access ? 1 : 0
  project     = var.project_id
  role_id     = "snowmanCiLiquibaseExecutionReader"
  title       = "Snowman CI Liquibase execution reader"
  permissions = ["run.executions.get", "run.executions.list"]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_job_iam_member" "liquibase_ci_execution_reader" {
  for_each = local.grant_ci_liquibase_access ? toset(["update", "status"]) : toset([])
  project  = var.project_id
  location = var.region
  name     = each.key == "update" ? one(google_cloud_run_v2_job.liquibase).name : one(google_cloud_run_v2_job.liquibase_status).name
  role     = one(google_project_iam_custom_role.ci_liquibase_execution_reader).name
  member   = "serviceAccount:${var.ci_liquibase_publisher_service_account_email}"
}

resource "google_service_account" "liquibase_executor" {
  count        = var.enable_liquibase_job ? 1 : 0
  account_id   = local.liquibase_executor_account_id
  display_name = "Snowman Liquibase executor"

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_project_iam_custom_role" "liquibase_executor" {
  count   = var.enable_liquibase_job ? 1 : 0
  project = var.project_id
  role_id = "snowmanLiquibaseExecutor"
  title   = "Snowman Liquibase executor"
  permissions = [
    "run.executions.get",
    "run.executions.list",
    "run.jobs.get",
    "run.jobs.run",
    "run.operations.get",
  ]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_job_iam_member" "liquibase_executor" {
  for_each = var.enable_liquibase_job ? toset(["update", "status"]) : toset([])
  project  = var.project_id
  location = var.region
  name     = each.key == "update" ? one(google_cloud_run_v2_job.liquibase).name : one(google_cloud_run_v2_job.liquibase_status).name
  role     = one(google_project_iam_custom_role.liquibase_executor).name
  member   = one(google_service_account.liquibase_executor).member
}

resource "google_service_account_iam_member" "liquibase_executor_impersonator" {
  for_each           = var.enable_liquibase_job ? var.liquibase_executor_impersonators : toset([])
  service_account_id = one(google_service_account.liquibase_executor).name
  role               = "roles/iam.serviceAccountTokenCreator"
  member             = each.value

  depends_on = [google_project_service.foundation["iamcredentials.googleapis.com"]]
}

resource "google_project_iam_custom_role" "liquibase_status_operator" {
  count   = local.grant_liquibase_status_access ? 1 : 0
  project = var.project_id
  role_id = "snowmanLiquibaseStatusOperator"
  title   = "Snowman Liquibase status operator"
  permissions = [
    "run.executions.get",
    "run.executions.list",
    "run.jobs.get",
    "run.jobs.run",
    "run.operations.get",
  ]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_job_iam_member" "liquibase_status_operator" {
  count    = local.grant_liquibase_status_access ? 1 : 0
  project  = var.project_id
  location = one(google_cloud_run_v2_job.liquibase_status).location
  name     = one(google_cloud_run_v2_job.liquibase_status).name
  role     = one(google_project_iam_custom_role.liquibase_status_operator).name
  member   = var.liquibase_status_operator_member
}

resource "google_logging_log_view" "liquibase_status" {
  count  = local.grant_liquibase_status_access ? 1 : 0
  bucket = "projects/${var.project_id}/locations/${var.liquibase_status_log_bucket_location}/buckets/_Default"
  name   = "snowman-liquibase-status"
  filter = join(" AND ", [
    "SOURCE(\"projects/${var.project_id}\")",
    "resource.type = \"cloud_run_job\"",
    "resource.labels.location = \"${one(google_cloud_run_v2_job.liquibase_status).location}\"",
    "resource.labels.job_name = \"${one(google_cloud_run_v2_job.liquibase_status).name}\"",
  ])

  depends_on = [google_project_service.foundation["logging.googleapis.com"]]
}

resource "google_project_iam_member" "liquibase_status_operator_logs" {
  count   = local.grant_liquibase_status_access ? 1 : 0
  project = var.project_id
  role    = "roles/logging.viewAccessor"
  member  = var.liquibase_status_operator_member

  condition {
    title      = "snowman-liquibase-status-log-view"
    expression = "resource.name == \"${one(google_logging_log_view.liquibase_status).id}\""
  }
}

resource "google_project_iam_member" "cloud_sql" {
  for_each = var.api_rate_limit != null && ((var.forced_failback_fence && !var.restore_workload_iam_under_forced_deny) || var.cloud_sql_failback_fence) ? {} : local.sql_roles
  project  = var.project_id
  role     = each.value.role
  member   = google_service_account.run[each.value.workload].member

  condition {
    title      = "snowman-active-cloud-sql-instance"
    expression = "resource.name == 'projects/${var.project_id}/instances/${var.cloud_sql_instance_name}'"
  }
}

resource "google_secret_manager_secret" "app" {
  for_each  = local.app_secrets
  secret_id = each.value

  replication {
    user_managed {
      replicas {
        location = var.region
      }
    }
  }

  depends_on = [google_project_service.foundation["secretmanager.googleapis.com"]]
}

resource "google_secret_manager_secret_iam_member" "app" {
  for_each  = google_secret_manager_secret.app
  secret_id = each.value.id
  role      = "roles/secretmanager.secretAccessor"
  member    = google_service_account.run["app"].member
}

resource "google_project_service_identity" "iap" {
  provider = google-beta
  service  = google_project_service.foundation["iap.googleapis.com"].service
}

resource "google_cloud_run_v2_service_iam_member" "iap" {
  location = google_cloud_run_v2_service.app.location
  name     = google_cloud_run_v2_service.app.name
  role     = "roles/run.invoker"
  member   = google_project_service_identity.iap.member
}

resource "google_cloud_run_v2_service_iam_member" "public" {
  count    = var.return_tag_access == "disabled" && google_cloud_run_v2_service.app.default_uri_disabled ? 1 : 0
  location = google_cloud_run_v2_service.app.location
  name     = google_cloud_run_v2_service.app.name
  role     = "roles/run.invoker"
  member   = "allUsers"
}

moved {
  from = google_cloud_run_v2_service_iam_member.public
  to   = google_cloud_run_v2_service_iam_member.public[0]
}

resource "google_service_account" "return_verification" {
  count        = var.return_verification_image == null ? 0 : 1
  account_id   = local.return_verifier_account_id
  display_name = "Snowman Cloud Run return verification"

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_service_iam_member" "return_verification" {
  count    = var.return_verification_target == null ? 0 : 1
  location = google_cloud_run_v2_service.app.location
  name     = google_cloud_run_v2_service.app.name
  role     = "roles/run.invoker"
  member   = google_service_account.return_verification[0].member
}

resource "google_cloud_run_v2_job_iam_member" "return_verification" {
  count    = var.return_verification_target != null && !local.verifier_operator_is_ci ? 1 : 0
  location = google_cloud_run_v2_job.return_verification[0].location
  name     = google_cloud_run_v2_job.return_verification[0].name
  role     = one(google_project_iam_custom_role.ci_return_verification).name
  member   = var.return_verification_target.invoker_member
}

resource "google_project_iam_custom_role" "ci_return_verification" {
  count   = var.return_verification_image != null || local.grant_ci_deploy_access ? 1 : 0
  project = var.project_id
  role_id = "snowmanCiReturnVerification"
  title   = "Snowman return verification"
  permissions = [
    "run.jobs.get",
    "run.jobs.run",
    "run.executions.get",
    "run.executions.list",
  ]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_cloud_run_v2_job_iam_member" "ci_return_verification" {
  count    = local.grant_ci_return_verification_access ? 1 : 0
  project  = var.project_id
  location = google_cloud_run_v2_job.return_verification[0].location
  name     = google_cloud_run_v2_job.return_verification[0].name
  role     = one(google_project_iam_custom_role.ci_return_verification).name
  member   = "serviceAccount:${var.ci_deploy_service_account_email}"
}

resource "google_project_iam_custom_role" "ci_return_security_policy_reader" {
  count       = local.grant_ci_deploy_access ? 1 : 0
  project     = var.project_id
  role_id     = "snowmanCiReturnSecurityPolicyReader"
  title       = "Snowman CI return security policy reader"
  permissions = ["compute.securityPolicies.get"]

  depends_on = [google_project_service.foundation["iam.googleapis.com"]]
}

resource "google_project_iam_member" "ci_return_security_policy_reader" {
  count   = local.grant_ci_return_security_policy_access ? 1 : 0
  project = var.project_id
  role    = one(google_project_iam_custom_role.ci_return_security_policy_reader).name
  member  = "serviceAccount:${var.ci_deploy_service_account_email}"
}
