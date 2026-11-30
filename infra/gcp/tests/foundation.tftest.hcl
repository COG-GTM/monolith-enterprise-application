mock_provider "google" {}
mock_provider "google-beta" {}

variables {
  project_id         = "snowman-test"
  app_image          = "us-central1-docker.pkg.dev/snowman-test/snowman/app:fixture"
  liquibase_image    = "us-central1-docker.pkg.dev/snowman-test/snowman/liquibase:fixture"
  domain             = "snowman.example.org"
  iap_access_members = ["group:snowman@example.org"]
}

run "protected_foundation" {
  command = plan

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
    condition = (
      google_compute_backend_service.app.iap[0].enabled &&
      google_cloud_run_v2_service.app.ingress == "INGRESS_TRAFFIC_INTERNAL_LOAD_BALANCER" &&
      google_cloud_run_v2_service.app.default_uri_disabled &&
      !google_cloud_run_v2_service.app.invoker_iam_disabled
    )
    error_message = "The application must not expose an unauthenticated load balancer or direct Cloud Run URL."
  }

  assert {
    condition = (
      google_cloud_run_v2_service.app.template[0].scaling[0].min_instance_count == 1 &&
      google_cloud_run_v2_service.app.template[0].scaling[0].max_instance_count == 1 &&
      !google_cloud_run_v2_service.app.template[0].containers[0].resources[0].cpu_idle &&
      google_cloud_run_v2_job.liquibase.template[0].task_count == 1
    )
    error_message = "The app needs one always-on instance for Quartz and the Liquibase job needs a single task."
  }
}

run "reject_public_iap_grant" {
  command = plan

  variables {
    iap_access_members = ["allUsers"]
  }

  expect_failures = [var.iap_access_members]
}
