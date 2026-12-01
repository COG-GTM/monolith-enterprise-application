resource "google_sql_database_instance" "snowman" {
  name                = var.cloud_sql_instance_name
  database_version    = var.cloud_sql_database_version
  region              = var.region
  deletion_protection = true

  lifecycle {
    ignore_changes = [settings[0].disk_size]
  }

  settings {
    tier                        = "db-custom-2-7680"
    edition                     = "ENTERPRISE"
    availability_type           = "REGIONAL"
    disk_size                   = 50
    disk_type                   = "PD_SSD"
    connector_enforcement       = var.require_cloud_sql_connector ? "REQUIRED" : "NOT_REQUIRED"
    deletion_protection_enabled = true

    dynamic "deny_maintenance_period" {
      for_each = var.deny_maintenance_period[*]

      content {
        start_date = deny_maintenance_period.value.start_date
        end_date   = deny_maintenance_period.value.end_date
        time       = deny_maintenance_period.value.time
      }
    }

    ip_configuration {
      ipv4_enabled    = false
      private_network = google_compute_network.snowman.id
      server_ca_mode  = "GOOGLE_MANAGED_CAS_CA"
      ssl_mode        = var.require_cloud_sql_connector ? "ENCRYPTED_ONLY" : "TRUSTED_CLIENT_CERTIFICATE_REQUIRED"

      dynamic "authorized_networks" {
        for_each = local.reverse_replication_authorized_network[*]

        content {
          name  = "dc-reverse-replica"
          value = authorized_networks.value
        }
      }
    }

    database_flags {
      name  = "cloudsql_iam_authentication"
      value = "on"
    }

    backup_configuration {
      enabled                        = true
      binary_log_enabled             = true
      transaction_log_retention_days = 7
      location                       = var.region

      backup_retention_settings {
        retained_backups = 30
        retention_unit   = "COUNT"
      }
    }
  }

  depends_on = [
    google_project_service.foundation["sqladmin.googleapis.com"],
    google_service_networking_connection.private_services,
  ]
}

resource "google_sql_user" "runtime" {
  for_each = var.register_iam_db_users ? google_service_account.run : {}
  name     = each.value.email
  instance = google_sql_database_instance.snowman.name
  type     = "CLOUD_IAM_SERVICE_ACCOUNT"
}

ephemeral "random_password" "reverse_replication" {
  count            = local.enable_reverse_replication ? 1 : 0
  length           = 32
  min_lower        = 1
  min_upper        = 1
  min_numeric      = 1
  min_special      = 1
  override_special = "!#%+=_-"
}

resource "google_sql_user" "reverse_replication" {
  count               = local.enable_reverse_replication ? 1 : 0
  name                = "snowman_reverse_replica"
  instance            = google_sql_database_instance.snowman.name
  type                = "BUILT_IN"
  host                = var.reverse_replication_host
  password_wo         = ephemeral.random_password.reverse_replication[0].result
  password_wo_version = var.reverse_replication_password_version

  depends_on = [google_secret_manager_secret_version.reverse_replication]
}

resource "google_secret_manager_secret" "reverse_replication" {
  count     = local.enable_reverse_replication ? 1 : 0
  secret_id = "snowman-reverse-replication-password"

  replication {
    user_managed {
      replicas {
        location = var.region
      }
    }
  }

  depends_on = [google_project_service.foundation["secretmanager.googleapis.com"]]
}

resource "google_secret_manager_secret_version" "reverse_replication" {
  count                  = local.enable_reverse_replication ? 1 : 0
  secret                 = google_secret_manager_secret.reverse_replication[0].id
  secret_data_wo         = ephemeral.random_password.reverse_replication[0].result
  secret_data_wo_version = var.reverse_replication_password_version

  lifecycle {
    create_before_destroy = true
  }
}

locals {
  enable_reverse_replication = var.register_iam_db_users && var.reverse_replication_host != null
  reverse_replication_authorized_network = (
    !var.require_cloud_sql_connector && local.enable_reverse_replication &&
    !can(regex("^(10\\.|172\\.(1[6-9]|2[0-9]|3[01])\\.|192\\.168\\.)", var.reverse_replication_host))
  ) ? "${var.reverse_replication_host}/32" : null

  connector_jdbc_url = "jdbc:mysql:///snowman?cloudSqlInstance=${google_sql_database_instance.snowman.connection_name}&socketFactory=com.google.cloud.sql.mysql.SocketFactory&ipTypes=PRIVATE&enableIamAuth=true&sslMode=DISABLED&cloudSqlRefreshStrategy=lazy"
  jdbc_url           = "${local.connector_jdbc_url}&socketTimeout=30000"
  liquibase_jdbc_url = "${local.connector_jdbc_url}&socketTimeout=${var.liquibase_socket_timeout_ms}"
}
